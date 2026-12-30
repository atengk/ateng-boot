package io.github.atengk.boot.sample.excel;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.excel.async.AsyncExportTaskService;
import io.github.atengk.boot.excel.async.ExportTask;
import io.github.atengk.boot.excel.async.ExportTaskStatus;
import io.github.atengk.boot.excel.async.RedisAsyncExportTaskService;
import io.github.atengk.boot.excel.async.storage.LocalFileSystemStorage;
import io.github.atengk.boot.excel.enums.AsyncOwnerIsolation;
import io.github.atengk.boot.excel.properties.ExcelProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 真实 Redis 分布式异步导出双模联调集成测试（仅在显式激活 {@code -Dspring.profiles.active=local} 时执行）
 * <p>
 * 覆盖真实 Redis 环境下的 Lua 5.1 原子 CAS 全状态机、双重 cancel() 原子防重、跨节点取消心跳实时中断、
 * 租约超期宕机自恢复、ZSET 分批 {@code UNLINK} 清理与属主隔离防越权，并在 {@code @AfterEach} 中彻底销毁隔离测试键。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@SpringBootTest
@ActiveProfiles("local")
@EnabledIfSystemProperty(named = "spring.profiles.active", matches = ".*local.*")
@DisplayName("真实 Redis 分布式异步导出双模联调集成测试")
class SampleExcelLocalRedisIntegrationTest {

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private AsyncExportTaskService springManagedTaskService;

    @TempDir
    Path tempDir;

    private final List<String> prefixesToCleanup = new ArrayList<>();

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        TenantContextHolder.clear();
        for (String prefix : prefixesToCleanup) {
            Set<String> keys = redisTemplate.keys(prefix + "*");
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.unlink(keys);
            }
        }
        prefixesToCleanup.clear();
    }

    private String allocateIsolatedPrefix(String tag) {
        String prefix = "ateng:excel:it:" + tag + ":" + IdUtil.fastSimpleUUID().substring(0, 8) + ":";
        prefixesToCleanup.add(prefix);
        return prefix;
    }

    @Test
    @DisplayName("local Profile 下应自动升级装配 RedisAsyncExportTaskService")
    void shouldAutoWireRedisAsyncExportTaskServiceInLocalProfile() {
        assertThat(springManagedTaskService).isInstanceOf(RedisAsyncExportTaskService.class);
    }

    @Test
    @DisplayName("真实 Redis Lua CAS 全链路：ExportTaskContext 进度上报、相对 storageKey、双重取消防重与 ZSET UNLINK 分批清理")
    void shouldExecuteFullLifecycleDoubleCancelAndBatchUnlinkOnRealRedis() throws Exception {
        String prefix = allocateIsolatedPrefix("lifecycle");
        ExcelProperties props = new ExcelProperties();
        props.getAsyncExport().setTempDir(tempDir.resolve("lifecycle").toString());
        props.getAsyncExport().setRetentionPeriod(Duration.ofMillis(80));
        props.getAsyncExport().setLeaseTimeout(Duration.ofMinutes(5));
        props.getAsyncExport().getRedis().setKeyPrefix(prefix);
        props.getAsyncExport().getRedis().setTtl(Duration.ofMinutes(10));
        props.getAsyncExport().getRedis().setCleanupBatchSize(2);

        LocalFileSystemStorage storage = new LocalFileSystemStorage(props);
        RedisAsyncExportTaskService service = new RedisAsyncExportTaskService(props, redisTemplate, storage);
        try {
            // 1. 提交 3 个成功任务，验证 ExportTaskContext 进度与相对 storageKey
            List<String> taskIds = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                final int idx = i;
                String id = service.submit("真实Redis账单-" + idx, (out, ctx) -> {
                    ctx.updateProgress(55);
                    out.write(("real-redis-payload-" + idx).getBytes(StandardCharsets.UTF_8));
                });
                taskIds.add(id);
                ExportTask done = awaitTerminal(service, id);
                assertThat(done).isNotNull();
                assertThat(done.getStatus()).isEqualTo(ExportTaskStatus.SUCCESS);
                assertThat(done.getProgress()).isEqualTo(100);
                assertThat(done.getStorageKey()).isNotBlank();
                assertThat(Paths.get(done.getStorageKey()).isAbsolute()).isFalse();
                // 已完成任务调用 cancel() 必须经 Lua CAS 原子返回 false
                assertThat(service.cancel(id)).isFalse();
                try (InputStream in = storage.getInputStream(id, done.getStorageKey())) {
                    assertThat(in).isNotNull();
                    assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("real-redis-payload-" + idx);
                }
            }

            // 2. 等待越过 80ms 保留期，触发 cleanupBatchSize=2 的多轮分批 ZRANGEBYSCORE + UNLINK 清理
            Thread.sleep(150);
            service.cleanExpiredTasks(Duration.ofMillis(80));

            for (String id : taskIds) {
                assertThat(redisTemplate.hasKey(prefix + id)).isFalse();
            }
            Long remainingIndex = redisTemplate.opsForZSet().size(prefix + "expire-index");
            assertThat(remainingIndex == null || remainingIndex == 0L).isTrue();
        } finally {
            service.destroy();
        }
    }

    @Test
    @DisplayName("真实 Redis 跨节点取消传播：节点 B 取消任务后，节点 A 心跳实时中断正在运行的工作线程并防状态覆写")
    void shouldPropagateCrossNodeCancellationViaHeartbeatAndEnforceDoubleCancelAtomicity() throws Exception {
        String prefix = allocateIsolatedPrefix("cross-cancel");
        ExcelProperties props = new ExcelProperties();
        props.getAsyncExport().setTempDir(tempDir.resolve("cross-cancel").toString());
        // 设置 3 秒租约 -> 心跳间隔 1 秒，便于快速验证跨节点取消传播
        props.getAsyncExport().setLeaseTimeout(Duration.ofSeconds(3));
        props.getAsyncExport().getRedis().setKeyPrefix(prefix);
        props.getAsyncExport().getRedis().setTtl(Duration.ofMinutes(5));

        LocalFileSystemStorage storage = new LocalFileSystemStorage(props);
        RedisAsyncExportTaskService nodeA = new RedisAsyncExportTaskService(props, redisTemplate, storage);
        RedisAsyncExportTaskService nodeB = new RedisAsyncExportTaskService(props, redisTemplate, storage);
        try {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch workerStopped = new CountDownLatch(1);

            String taskId = nodeA.submit("跨节点可取消长任务", (out, ctx) -> {
                started.countDown();
                try {
                    for (int i = 0; i < 60; i++) {
                        if (ctx.isCancelled()) {
                            ctx.checkCancelled();
                        }
                        Thread.sleep(200);
                    }
                } finally {
                    workerStopped.countDown();
                }
            });

            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            // 等节点 A CAS 推进至 PROCESSING
            long waitDeadline = System.currentTimeMillis() + 3000;
            while (nodeB.getTask(taskId).getStatus() == ExportTaskStatus.PENDING && System.currentTimeMillis() < waitDeadline) {
                Thread.sleep(30);
            }
            assertThat(nodeB.getTask(taskId).getStatus()).isEqualTo(ExportTaskStatus.PROCESSING);

            // 节点 B 跨节点发起取消：首次 true，重复调用 false
            assertThat(nodeB.cancel(taskId)).isTrue();
            assertThat(nodeB.cancel(taskId)).isFalse();

            // 节点 A 的 1 秒心跳应及时探测到 CANCELLED 并中断工作线程，使工作线程远早于 12 秒退出！
            assertThat(workerStopped.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(nodeA.getTask(taskId).getStatus()).isEqualTo(ExportTaskStatus.CANCELLED);
        } finally {
            nodeA.destroy();
            nodeB.destroy();
        }
    }

    @Test
    @DisplayName("真实 Redis 租约超期宕机自恢复 + USER_AND_TENANT 属主隔离 Fail-Closed 403 阻断")
    void shouldRecoverExpiredLeaseAndEnforceOwnerIsolationOnRealRedis() {
        String prefix = allocateIsolatedPrefix("lease-owner");
        ExcelProperties props = new ExcelProperties();
        props.getAsyncExport().setTempDir(tempDir.resolve("lease-owner").toString());
        props.getAsyncExport().setOwnerIsolation(AsyncOwnerIsolation.USER_AND_TENANT);
        props.getAsyncExport().getRedis().setKeyPrefix(prefix);
        props.getAsyncExport().getRedis().setTtl(Duration.ofMinutes(5));

        RedisAsyncExportTaskService service = new RedisAsyncExportTaskService(props, redisTemplate, new LocalFileSystemStorage(props));
        try {
            // 1. 写入一条属于 tenant-1/user-1 且租约已超期的僵尸 PROCESSING 任务
            String deadTaskId = "dead-" + IdUtil.fastSimpleUUID().substring(0, 8);
            ExportTask zombie = ExportTask.builder()
                    .taskId(deadTaskId)
                    .taskName("宕机任务")
                    .status(ExportTaskStatus.PROCESSING)
                    .progress(60)
                    .tenantId("tenant-1")
                    .userId("user-1")
                    .createTime(LocalDateTime.now().minusMinutes(10))
                    .leaseExpireTime(LocalDateTime.now().minusSeconds(30))
                    .build();
            redisTemplate.opsForValue().set(prefix + deadTaskId, JsonUtil.toJsonString(zombie), Duration.ofMinutes(5));

            // 2. 跨租户查询 -> 403 阻断
            TenantContextHolder.setTenantId("tenant-2");
            UserContextHolder.setUserId("user-1");
            assertThatThrownBy(() -> service.getTask(deadTaskId))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(CommonResultCode.FORBIDDEN.getCode()));

            // 3. 属主本人查询 -> 正常返回并已通过真实 Redis Lua CAS 原子流转为 FAILED
            TenantContextHolder.setTenantId("tenant-1");
            UserContextHolder.setUserId("user-1");
            ExportTask recovered = service.getTask(deadTaskId);
            assertThat(recovered).isNotNull();
            assertThat(recovered.getStatus()).isEqualTo(ExportTaskStatus.FAILED);
            assertThat(recovered.getErrorMsg()).contains("租约超期");
        } finally {
            service.destroy();
        }
    }

    private static ExportTask awaitTerminal(AsyncExportTaskService service, String taskId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        ExportTask task = service.getTask(taskId);
        while ((task == null || task.getStatus() == ExportTaskStatus.PENDING || task.getStatus() == ExportTaskStatus.PROCESSING)
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(30);
            task = service.getTask(taskId);
        }
        return task;
    }
}
