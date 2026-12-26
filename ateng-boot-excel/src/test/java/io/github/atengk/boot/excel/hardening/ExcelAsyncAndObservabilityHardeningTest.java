package io.github.atengk.boot.excel.hardening;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.excel.async.AsyncExportTaskService;
import io.github.atengk.boot.excel.async.ExportTask;
import io.github.atengk.boot.excel.async.ExportTaskStatus;
import io.github.atengk.boot.excel.async.InMemoryAsyncExportTaskService;
import io.github.atengk.boot.excel.async.RedisAsyncExportTaskService;
import io.github.atengk.boot.excel.async.storage.ExportFileStorage;
import io.github.atengk.boot.excel.async.storage.LocalFileSystemStorage;
import io.github.atengk.boot.excel.autoconfigure.AtengExcelAutoConfiguration;
import io.github.atengk.boot.excel.autoconfigure.ExcelMetricsConfiguration;
import io.github.atengk.boot.excel.enums.AsyncOwnerIsolation;
import io.github.atengk.boot.excel.metrics.ExcelMetrics;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.properties.ExcelProperties;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 异步导出中心（有界 LRU、属主隔离、ExportTaskContext、双重取消 CAS、队列满零孤儿键）、
 * 自动装配防崩溃、多上下文生命周期隔离与 Micrometer 低基数指标对抗测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("Excel 异步导出状态机、属主隔离、多上下文生命周期与可观测性对抗测试")
class ExcelAsyncAndObservabilityHardeningTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        TenantContextHolder.clear();
        MDC.clear();
        ExcelUtil.initProperties(new ExcelProperties());
        ExcelMetricsRecorder.Holder.reset();
    }

    @Test
    @DisplayName("P0 修复：存在 Redis 但 async-export.enabled=false 时应平滑启动零异常且不装配异步中心")
    void shouldStartCleanlyWhenAsyncExportDisabledEvenWithRedisPresent() {
        StringRedisTemplate mockRedis = mock(StringRedisTemplate.class);
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengExcelAutoConfiguration.class, ExcelMetricsConfiguration.class))
                .withBean(StringRedisTemplate.class, () -> mockRedis)
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues("ateng.boot.excel.async-export.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(AsyncExportTaskService.class);
                    assertThat(context).hasSingleBean(ExcelMetricsRecorder.class);
                });
    }

    @Test
    @DisplayName("多上下文生命周期归属权隔离：Context A 关闭绝不清空 Context B 的静态配置与指标记录器")
    void shouldIsolateStaticFacadesAcrossOverlappingSpringContexts() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengExcelAutoConfiguration.class, ExcelMetricsConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new);

        runner.withPropertyValues("ateng.boot.excel.max-sync-rows=1111").run(ctxA -> {
            assertThat(ExcelUtil.getMaxSyncRows()).isEqualTo(1111);
            // 启动第二个上下文覆盖静态门面
            runner.withPropertyValues("ateng.boot.excel.max-sync-rows=2222").run(ctxB -> {
                assertThat(ExcelUtil.getMaxSyncRows()).isEqualTo(2222);
                // 关闭 ctxA：归属权已转移给 ctxB，不应重置 ctxB 的配置
                ctxA.close();
                assertThat(ExcelUtil.getMaxSyncRows()).isEqualTo(2222);
                assertThat(ExcelMetricsRecorder.Holder.get()).isNotSameAs(ExcelMetricsRecorder.NOOP);
            });
            // ctxB 也关闭后，全部对称复位回安全默认值
            assertThat(ExcelUtil.getMaxSyncRows()).isEqualTo(100_000);
            assertThat(ExcelMetricsRecorder.Holder.get()).isSameAs(ExcelMetricsRecorder.NOOP);
        });
    }

    @Test
    @DisplayName("ExportTaskContext 原生进度上报、取消检查点、双重 cancel() 原子性与有界 LRU 磁盘淘汰")
    void shouldSupportTaskContextDoubleCancelAtomicityAndBoundedLruEviction() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExcelMetricsRecorder.Holder.set(new ExcelMetrics(registry));

        ExcelProperties props = new ExcelProperties();
        props.getAsyncExport().setTempDir(tempDir.resolve("lru-test").toString());
        props.getAsyncExport().setMaxMemoryTasks(3);
        props.getAsyncExport().setCorePoolSize(2);
        props.getAsyncExport().setMaxPoolSize(2);

        LocalFileSystemStorage storage = new LocalFileSystemStorage(props);
        InMemoryAsyncExportTaskService service = new InMemoryAsyncExportTaskService(props, storage);
        try {
            // 1. ExportTaskContext 原生进度与取消感知
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch sawCancel = new CountDownLatch(1);
            AtomicBoolean progressUpdated = new AtomicBoolean(false);
            String cancelTaskId = service.submit("可取消上下文任务", (out, ctx) -> {
                assertThat(ctx.getTaskId()).isNotBlank();
                ctx.updateProgress(42);
                progressUpdated.set(true);
                started.countDown();
                for (int i = 0; i < 100; i++) {
                    if (ctx.isCancelled()) {
                        sawCancel.countDown();
                        ctx.checkCancelled();
                    }
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ie) {
                        if (ctx.isCancelled()) {
                            sawCancel.countDown();
                        }
                        throw ie;
                    }
                }
            });

            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(progressUpdated.get()).isTrue();
            assertThat(service.getTask(cancelTaskId).getProgress()).isEqualTo(42);

            // 双重 cancel()：首次返回 true，第二次严格返回 false
            assertThat(service.cancel(cancelTaskId)).isTrue();
            assertThat(service.cancel(cancelTaskId)).isFalse();
            assertThat(sawCancel.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(service.getTask(cancelTaskId).getStatus()).isEqualTo(ExportTaskStatus.CANCELLED);

            // 2. 有界 LRU（容量=3）：连续写入 4 个成功任务后，最早淘汰的任务记录与磁盘文件均自动回收
            String[] completedIds = new String[4];
            String[] storageKeys = new String[4];
            for (int i = 0; i < 4; i++) {
                final int idx = i;
                completedIds[i] = service.submit("LRU任务-" + idx, (out, ctx) ->
                        out.write(("payload-" + idx).getBytes(StandardCharsets.UTF_8)));
                ExportTask done = awaitTerminal(service, completedIds[i]);
                assertThat(done.getStatus()).isEqualTo(ExportTaskStatus.SUCCESS);
                storageKeys[i] = done.getStorageKey();
            }

            assertThat(service.getCachedTaskCount()).isLessThanOrEqualTo(3);
            assertThat(service.getTask(completedIds[0])).isNull();
            try (InputStream evictedIn = storage.getInputStream(completedIds[0], storageKeys[0])) {
                assertThat(evictedIn).isNull(); // 淘汰回调已自动清理磁盘产物
            }

            // 3. 验证 Micrometer 异步任务低基数指标
            assertThat(registry.get("ateng.excel.async.tasks.total")
                    .tag("backend", "memory").tag("outcome", "submitted").counter().count()).isEqualTo(5.0d);
            assertThat(registry.get("ateng.excel.async.tasks.total")
                    .tag("backend", "memory").tag("outcome", "cancelled").counter().count()).isEqualTo(1.0d);
            assertThat(registry.get("ateng.excel.async.tasks.total")
                    .tag("backend", "memory").tag("outcome", "success").counter().count()).isEqualTo(4.0d);
        } finally {
            service.destroy();
        }
    }

    @Test
    @DisplayName("属主隔离 USER_AND_TENANT 应对跨租户/跨用户/空上下文访问实施 Fail-Closed 403 阻断")
    void shouldEnforceFailClosedOwnerIsolationOnGetAndCancel() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExcelMetricsRecorder.Holder.set(new ExcelMetrics(registry));

        ExcelProperties props = new ExcelProperties();
        props.getAsyncExport().setTempDir(tempDir.resolve("owner-test").toString());
        props.getAsyncExport().setOwnerIsolation(AsyncOwnerIsolation.USER_AND_TENANT);
        InMemoryAsyncExportTaskService service = new InMemoryAsyncExportTaskService(props);
        try {
            TenantContextHolder.setTenantId("tenant-A");
            UserContextHolder.setUserId("user-1");
            String taskId = service.submit("机密报表", (out, ctx) -> {
                assertThat(ctx.getTenantId()).isEqualTo("tenant-A");
                assertThat(ctx.getUserId()).isEqualTo("user-1");
                out.write("secret".getBytes(StandardCharsets.UTF_8));
            });

            // 本人同租户访问正常
            ExportTask own = awaitTerminal(service, taskId);
            assertThat(own).isNotNull();
            assertThat(own.getStatus()).isEqualTo(ExportTaskStatus.SUCCESS);

            // 跨用户访问 -> 403 FORBIDDEN
            UserContextHolder.setUserId("user-2");
            assertThatThrownBy(() -> service.getTask(taskId))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(CommonResultCode.FORBIDDEN.getCode()));
            assertThatThrownBy(() -> service.cancel(taskId))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(CommonResultCode.FORBIDDEN.getCode()));

            // 跨租户访问 -> 403 FORBIDDEN
            TenantContextHolder.setTenantId("tenant-B");
            UserContextHolder.setUserId("user-1");
            assertThatThrownBy(() -> service.getTask(taskId))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(CommonResultCode.FORBIDDEN.getCode()));

            // 匿名无上下文 -> Fail-Closed 403 FORBIDDEN
            TenantContextHolder.clear();
            UserContextHolder.clear();
            assertThatThrownBy(() -> service.getTask(taskId))
                    .isInstanceOf(BusinessException.class);

            assertThat(registry.get("ateng.excel.security.blocked.total")
                    .tag("reason", "owner_denied").counter().count()).isEqualTo(4.0d);
        } finally {
            service.destroy();
        }
    }

    @Test
    @DisplayName("Redis 队列满拒绝应零孤儿键残留，拷贝型 OSS 存储完成后应确定性清理本地 staging 临时文件")
    @SuppressWarnings("unchecked")
    void shouldCleanOrphanRedisKeyOnRejectionAndStagingFileForCopyStorage() throws Exception {
        Map<String, String> kv = new ConcurrentHashMap<>();
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        ZSetOperations<String, String> zsetOps = mock(ZSetOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForZSet()).thenReturn(zsetOps);
        when(valueOps.get(anyString())).thenAnswer(inv -> kv.get(inv.getArgument(0, String.class)));
        doAnswer(inv -> {
            kv.put(inv.getArgument(0, String.class), inv.getArgument(1, String.class));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(redis.unlink(anyString())).thenAnswer(inv -> kv.remove(inv.getArgument(0, String.class)) != null);
        when(redis.delete(anyString())).thenAnswer(inv -> kv.remove(inv.getArgument(0, String.class)) != null);
        when(redis.execute(any(), any(), any(), any(), any())).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(1);
            String newJson = inv.getArgument(2);
            String allowed = String.valueOf(inv.getArgument(4));
            String current = kv.get(keys.get(0));
            if (current != null) {
                for (String s : allowed.split(",")) {
                    if (current.contains("\"status\":\"" + s + "\"")) {
                        kv.put(keys.get(0), newJson);
                        return 1L;
                    }
                }
            }
            return 0L;
        });

        // 模拟拷贝上传型 OSS 存储（不删除入参 tempFile！）
        AtomicInteger copyStoreCount = new AtomicInteger(0);
        ExportFileStorage copyOssStorage = new ExportFileStorage() {
            @Override
            public String store(String taskId, File tempFile, String fileName) throws IOException {
                copyStoreCount.incrementAndGet();
                Files.readAllBytes(tempFile.toPath());
                return "oss-bucket/2026/" + taskId + ".xlsx";
            }

            @Override
            public InputStream getInputStream(String taskId, String storageKey) {
                return null;
            }

            @Override
            public String getDownloadUrl(String taskId, String storageKey) {
                return "https://oss.example.com/" + storageKey;
            }

            @Override
            public void delete(String taskId, String storageKey) {
            }
        };

        Path stagingBase = tempDir.resolve("redis-copy-staging");
        ExcelProperties props = new ExcelProperties();
        props.getAsyncExport().setTempDir(stagingBase.toString());
        props.getAsyncExport().setCorePoolSize(1);
        props.getAsyncExport().setMaxPoolSize(1);
        props.getAsyncExport().setQueueCapacity(1);

        RedisAsyncExportTaskService service = new RedisAsyncExportTaskService(props, redis, copyOssStorage);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            // 1. 占满 1 个工作线程 + 1 个队列槽位
            String t1 = service.submit("占线程", (out, ctx) -> {
                started.countDown();
                release.await(5, TimeUnit.SECONDS);
                out.write("ok1".getBytes(StandardCharsets.UTF_8));
            });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            String t2 = service.submit("占队列", (out, ctx) -> out.write("ok2".getBytes(StandardCharsets.UTF_8)));
            assertThat(kv).hasSize(2);

            // 2. 第 3 个任务被拒绝：抛 429 且保留原始 cause 链，Redis 绝不能残留第 3 个孤儿键！
            assertThatThrownBy(() -> service.submit("溢满拒绝", (out, ctx) -> {}))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> {
                        assertThat(((BusinessException) ex).getCode()).isEqualTo(CommonResultCode.TOO_MANY_REQUESTS.getCode());
                        assertThat(ex.getCause()).isInstanceOf(java.util.concurrent.RejectedExecutionException.class);
                    });
            assertThat(kv).hasSize(2);

            // 3. 放行并等待完成，验证 OSS 拷贝后本地 temp/ 目录下零 staging .tmp 残留
            release.countDown();
            assertThat(awaitTerminal(service, t1).getStatus()).isEqualTo(ExportTaskStatus.SUCCESS);
            assertThat(awaitTerminal(service, t2).getStatus()).isEqualTo(ExportTaskStatus.SUCCESS);
            assertThat(copyStoreCount.get()).isEqualTo(2);

            Path tempSubDir = stagingBase.resolve("temp");
            try (var files = Files.list(tempSubDir)) {
                assertThat(files.toList()).isEmpty();
            }
        } finally {
            release.countDown();
            service.destroy();
        }
    }

    @Test
    @DisplayName("属主隔离应严格 Fail-Closed 且 Redis 越权查询/取消绝不能先改写他人过期任务状态")
    void shouldFailClosedOwnerAccessAndNotMutateExpiredRedisTaskOnUnauthorizedRead() throws Exception {
        // 1. 内存模式开启 TENANT 隔离：提交时若任务缺失租户归属，访问必须 Fail-Closed 抛出 403
        ExcelProperties memProps = new ExcelProperties();
        memProps.getAsyncExport().setTempDir(tempDir.resolve("fail-closed-mem").toString());
        memProps.getAsyncExport().setOwnerIsolation(AsyncOwnerIsolation.TENANT);
        LocalFileSystemStorage storage = new LocalFileSystemStorage(memProps);
        InMemoryAsyncExportTaskService memService = new InMemoryAsyncExportTaskService(memProps, storage);
        try {
            TenantContextHolder.clear();
            String orphanTaskId = memService.submit("无租户上下文任务", (out, ctx) -> out.write("x".getBytes(StandardCharsets.UTF_8)));
            TenantContextHolder.setTenantId("tenant-A");
            assertThatThrownBy(() -> memService.getTask(orphanTaskId))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(CommonResultCode.FORBIDDEN.getCode()));
        } finally {
            TenantContextHolder.clear();
            memService.destroy();
        }

        // 2. Redis 模式开启 USER_AND_TENANT 隔离：模拟租户 A 的过期 PROCESSING 任务被租户 B 越权 getTask/cancel，
        //    必须先 403 拒绝且绝对不能修改 Redis 中的状态字段！
        Map<String, String> kv = new ConcurrentHashMap<>();
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        @SuppressWarnings("unchecked")
        ZSetOperations<String, String> zSetOps = mock(ZSetOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);
        when(redis.opsForZSet()).thenReturn(zSetOps);
        when(valueOps.get(anyString())).thenAnswer(inv -> kv.get(inv.getArgument(0)));
        doAnswer(inv -> {
            kv.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(redis.execute(any(), any(), any())).thenReturn(1L);

        ExcelProperties redisProps = new ExcelProperties();
        redisProps.getAsyncExport().setTempDir(tempDir.resolve("fail-closed-redis").toString());
        redisProps.getAsyncExport().setOwnerIsolation(AsyncOwnerIsolation.USER_AND_TENANT);
        String prefix = redisProps.getAsyncExport().getRedis().getKeyPrefix();

        ExportTask expiredOwnedByA = ExportTask.builder()
                .taskId("expired-a")
                .taskName("A租户任务")
                .status(ExportTaskStatus.PROCESSING)
                .tenantId("tenant-A")
                .userId("user-A")
                .leaseExpireTime(java.time.LocalDateTime.now().minusMinutes(5))
                .createTime(java.time.LocalDateTime.now().minusMinutes(10))
                .build();
        String originalJson = io.github.atengk.boot.core.util.JsonUtil.toJsonString(expiredOwnedByA);
        kv.put(prefix + "expired-a", originalJson);

        RedisAsyncExportTaskService redisService = new RedisAsyncExportTaskService(redisProps, redis, storage);
        try {
            TenantContextHolder.setTenantId("tenant-B");
            UserContextHolder.setUserId("user-B");

            assertThatThrownBy(() -> redisService.getTask("expired-a"))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(CommonResultCode.FORBIDDEN.getCode()));
            assertThatThrownBy(() -> redisService.cancel("expired-a"))
                    .isInstanceOf(BusinessException.class)
                    .satisfies(ex -> assertThat(((BusinessException) ex).getCode()).isEqualTo(CommonResultCode.FORBIDDEN.getCode()));
            // Redis 存储的原始 JSON 必须纹丝未动（仍为 PROCESSING，未被越权方触发超时收敛）
            assertThat(kv.get(prefix + "expired-a")).isEqualTo(originalJson);
        } finally {
            TenantContextHolder.clear();
            UserContextHolder.clear();
            redisService.destroy();
        }
    }

    private static ExportTask awaitTerminal(AsyncExportTaskService service, String taskId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 8000;
        ExportTask task = service.getTask(taskId);
        while ((task == null || task.getStatus() == ExportTaskStatus.PENDING || task.getStatus() == ExportTaskStatus.PROCESSING)
                && System.currentTimeMillis() < deadline) {
            Thread.sleep(25);
            task = service.getTask(taskId);
        }
        return task;
    }
}
