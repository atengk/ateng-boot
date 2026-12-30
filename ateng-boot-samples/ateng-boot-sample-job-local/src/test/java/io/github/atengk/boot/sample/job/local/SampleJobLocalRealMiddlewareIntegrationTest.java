package io.github.atengk.boot.sample.job.local;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.job.local.alert.AntiStormJobAlertAggregator;
import io.github.atengk.boot.job.local.alert.JobAlertContext;
import io.github.atengk.boot.job.local.alert.RedisJobAlertStateStore;
import io.github.atengk.boot.job.local.enums.LocalJobSyncEventType;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.lock.JdbcJobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobLockHandle;
import io.github.atengk.boot.job.local.lock.RedisJobClusterLockProvider;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.sync.LocalJobSyncMessage;
import io.github.atengk.boot.job.local.sync.RedisLocalJobClusterSyncProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 真实外部中间件（物理 Redis + 物理 MySQL / PostgreSQL）全链路联调集成测试
 * <p>
 * 仅在显式激活 {@code -Dspring.profiles.active=local}（或组合 {@code local,local-jdbc} / {@code local,local-jdbc,local-pg}）时执行：
 * <ul>
 *     <li>真实 Redis 下的 {@link RedisJobClusterLockProvider}（多节点互斥、Lua 属主校验、Watchdog 续期、
 *         非阻塞 {@code minHoldTime} 收缩与 {@code checkHealth}）；</li>
 *     <li>真实 Redis Pub/Sub 下的 {@link RedisLocalJobClusterSyncProvider}（跨节点实时消息收发、自回环过滤、
 *         {@code INTERRUPT} 广播、超大消息长度截断与 {@code checkHealth}）；</li>
 *     <li>真实 Redis Lua 下的 {@link RedisJobAlertStateStore}（分布式防风暴、孤立 {@code #SLOW} 桶与自愈恢复）；</li>
 *     <li>真实关系库（MySQL / PostgreSQL）下的 {@link JdbcJobClusterLockProvider}（自动建表、多节点互斥、
 *         {@code PROPAGATION_REQUIRES_NEW} 独立事务隔绝外层回滚不丢锁与主键冲突不毒化外层事务、
 *         超长 {@code nodeId}/{@code jobName} 安全落库、UTC 续期与 {@code checkHealth}）。</li>
 * </ul>
 * 所有测试键与临时表均在 {@code @AfterEach} 中确定性清理，确保对外部环境零残留。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@SpringBootTest(classes = SampleJobLocalApplication.class)
@AutoConfigureMockMvc
@EnabledIfSystemProperty(named = "spring.profiles.active", matches = ".*local.*")
@DisplayName("真实物理中间件 (Redis + MySQL / PostgreSQL) 全链路联调集成测试")
class SampleJobLocalRealMiddlewareIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private RedisConnectionFactory redisConnectionFactory;

    @Autowired
    private JobClusterLockProvider springClusterLockProvider;

    @Autowired
    private LocalJobClusterSyncProvider springClusterSyncProvider;

    @Autowired
    private ObjectProvider<JdbcTemplate> jdbcTemplateProvider;

    @Autowired
    private ObjectProvider<PlatformTransactionManager> transactionManagerProvider;

    @Autowired
    private Environment environment;

    private final List<String> redisPrefixesToCleanup = new ArrayList<>();
    private final List<RedisMessageListenerContainer> containersToDestroy = new ArrayList<>();
    private final List<ThreadPoolTaskExecutor> executorsToShutdown = new ArrayList<>();
    private final List<Runnable> jdbcCleanups = new ArrayList<>();

    @AfterEach
    void tearDown() {
        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();

        for (RedisMessageListenerContainer container : containersToDestroy) {
            try {
                container.stop();
                container.destroy();
            } catch (Exception ignored) {
            }
        }
        containersToDestroy.clear();

        for (ThreadPoolTaskExecutor executor : executorsToShutdown) {
            try {
                executor.shutdown();
            } catch (Exception ignored) {
            }
        }
        executorsToShutdown.clear();

        for (String prefix : redisPrefixesToCleanup) {
            Set<String> keys = redisTemplate.keys(prefix + "*");
            if (keys != null && !keys.isEmpty()) {
                redisTemplate.unlink(keys);
            }
        }
        redisPrefixesToCleanup.clear();

        for (Runnable cleanup : jdbcCleanups) {
            try {
                cleanup.run();
            } catch (Exception ignored) {
            }
        }
        jdbcCleanups.clear();
    }

    @Test
    @DisplayName("真实环境装配验证：容器已切换 REDIS/JDBC 锁、REDIS 同步与 /actuator/health 真探活 UP")
    void testLocalProfileWiringAndRealHealthProbe() throws Exception {
        boolean jdbcMode = Arrays.asList(environment.getActiveProfiles()).contains("local-jdbc");
        String expectedLockProvider = jdbcMode ? "JDBC" : "REDIS";

        assertThat(springClusterLockProvider.getProviderName()).isEqualTo(expectedLockProvider);
        assertThat(springClusterLockProvider.checkHealth()).isTrue();
        assertThat(springClusterSyncProvider.isEnabled()).isTrue();
        assertThat(springClusterSyncProvider.getProviderName()).isEqualTo("REDIS");
        assertThat(springClusterSyncProvider.checkHealth()).isTrue();

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components.localJob.status").value("UP"))
                .andExpect(jsonPath("$.components.localJob.details.clusterLockProvider").value(expectedLockProvider))
                .andExpect(jsonPath("$.components.localJob.details.clusterSyncProvider").value("REDIS"));
    }

    @Test
    @DisplayName("真实 Redis：RedisJobClusterLockProvider 多节点互斥、属主防误删、续期与非阻塞 minHoldTime 收缩")
    void testRealRedisClusterLockFullLifecycle() throws Exception {
        String runId = IdUtil.fastSimpleUUID().substring(0, 8);
        String prefix = "ateng:job:it:lock:" + runId + ":";
        redisPrefixesToCleanup.add(prefix);

        RedisJobClusterLockProvider nodeA = new RedisJobClusterLockProvider(redisTemplate, prefix, "it-node-A", Duration.ofSeconds(10));
        RedisJobClusterLockProvider nodeB = new RedisJobClusterLockProvider(redisTemplate, prefix, "it-node-B", Duration.ofSeconds(10));

        String jobName = "realRedisOrderSettlementJob";
        JobLockHandle handleA = nodeA.tryLock(jobName, Duration.ofSeconds(10));
        assertThat(handleA.isAcquired()).isTrue();
        assertThat(handleA.isError()).isFalse();
        assertThat(nodeA.isLocked(jobName)).isTrue();

        JobLockHandle handleB = nodeB.tryLock(jobName, Duration.ofSeconds(10));
        assertThat(handleB.isAcquired()).isFalse();
        assertThat(handleB.isError()).isFalse();

        assertThat(nodeA.renewWithResult(handleA, Duration.ofSeconds(15)).status())
                .isEqualTo(JobClusterLockProvider.RenewStatus.RENEWED);
        JobLockHandle fakeHandle = JobLockHandle.success(handleA.getLockKey(), "forged-owner", handleA.getLeaseExpireAt());
        assertThat(nodeB.renewWithResult(fakeHandle, Duration.ofSeconds(15)).status())
                .isEqualTo(JobClusterLockProvider.RenewStatus.NOT_HELD);

        assertThat(nodeB.unlock(fakeHandle)).isFalse();
        assertThat(nodeA.isLocked(jobName)).isTrue();

        // 4. 释放并验证非阻塞 minHoldTime 收缩（使用全新锁句柄排除前序远程 Redis RTT 干扰）
        assertThat(nodeA.unlock(handleA)).isTrue();
        assertThat(nodeA.isLocked(jobName)).isFalse();

        String minHoldJob = "realRedisMinHoldSettlementJob";
        JobLockHandle minHoldHandle = nodeA.tryLock(minHoldJob, Duration.ofSeconds(10));
        assertThat(minHoldHandle.isAcquired()).isTrue();
        long startNs = System.nanoTime();
        assertThat(nodeA.unlock(minHoldHandle, Duration.ofMillis(900))).isTrue();
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        assertThat(elapsedMs).isLessThan(700L);
        assertThat(nodeA.isLocked(minHoldJob)).isTrue();

        Thread.sleep(1050);
        assertThat(nodeA.isLocked(minHoldJob)).isFalse();
        assertThat(nodeA.checkHealth()).isTrue();
    }

    @Test
    @DisplayName("真实 Redis Pub/Sub：双节点实时同步 UPDATE_CRON / PAUSE / INTERRUPT、自过滤与大报文拦截")
    void testRealRedisPubSubClusterSyncBetweenTwoNodes() throws Exception {
        String runId = IdUtil.fastSimpleUUID().substring(0, 8);
        String topic = "ateng:job:it:sync:" + runId;

        ThreadPoolTaskExecutor listenerExecA = createDaemonExecutor("it-sync-a-");
        ThreadPoolTaskExecutor listenerExecB = createDaemonExecutor("it-sync-b-");
        RedisMessageListenerContainer containerA = createListenerContainer(listenerExecA);
        RedisMessageListenerContainer containerB = createListenerContainer(listenerExecB);

        JobLocalProperties.ClusterSyncProperties syncProps = new JobLocalProperties.ClusterSyncProperties();
        syncProps.setTopic(topic);
        syncProps.setMaxMessageBytes(DataSize.ofBytes(256));

        RedisLocalJobClusterSyncProvider nodeA = new RedisLocalJobClusterSyncProvider(
                redisTemplate, syncProps, null, topic, "it-sync-node-A");
        RedisLocalJobClusterSyncProvider nodeB = new RedisLocalJobClusterSyncProvider(
                redisTemplate, syncProps, null, topic, "it-sync-node-B");
        containerA.addMessageListener(nodeA, new ChannelTopic(topic));
        containerB.addMessageListener(nodeB, new ChannelTopic(topic));

        List<LocalJobSyncMessage> receivedByA = new CopyOnWriteArrayList<>();
        List<LocalJobSyncMessage> receivedByB = new CopyOnWriteArrayList<>();
        CountDownLatch bLatch = new CountDownLatch(3);

        nodeA.subscribe(receivedByA::add);
        nodeB.subscribe(msg -> {
            receivedByB.add(msg);
            bLatch.countDown();
        });

        Thread.sleep(250);

        nodeA.publish(LocalJobSyncMessage.ofUpdateCron("it-sync-node-A", "billingJob", "0 0 4 * * ?"));
        nodeA.publish(LocalJobSyncMessage.ofPause("it-sync-node-A", "billingJob"));
        nodeA.publish(LocalJobSyncMessage.ofInterrupt("it-sync-node-A", "billingJob"));
        // 超过 maxMessageBytes=256 的异常报文必须在解码前直接丢弃
        redisTemplate.convertAndSend(topic, "{\"sourceNodeId\":\"it-sync-node-A\",\"padding\":\"" + "X".repeat(400) + "\"}");

        assertThat(bLatch.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(200);

        assertThat(receivedByA).isEmpty();
        assertThat(receivedByB).hasSize(3);
        assertThat(receivedByB).extracting(LocalJobSyncMessage::getEventType)
                .containsExactly(LocalJobSyncEventType.UPDATE_CRON, LocalJobSyncEventType.PAUSE, LocalJobSyncEventType.INTERRUPT);
        assertThat(nodeA.checkHealth()).isTrue();
    }

    @Test
    @DisplayName("真实 Redis Lua：RedisJobAlertStateStore 分布式防风暴、#SLOW 桶隔离与自愈通知")
    void testRealRedisAlertStateStoreAndSlowBucketIsolation() {
        String runId = IdUtil.fastSimpleUUID().substring(0, 8);
        String prefix = "ateng:job:it:alert:" + runId + ":";
        redisPrefixesToCleanup.add(prefix);

        RedisJobAlertStateStore store = new RedisJobAlertStateStore(redisTemplate, prefix);
        List<JobAlertContext> dispatched = new CopyOnWriteArrayList<>();
        AntiStormJobAlertAggregator aggregator = new AntiStormJobAlertAggregator(
                dispatched::add, true, Duration.ofSeconds(30), true, store);

        String jobName = "realRedisAlertJob";
        aggregator.handleAlert(JobAlertContext.builder()
                .jobName(jobName)
                .triggerType(TriggerType.MANUAL)
                .alertType(JobAlertContext.ALERT_TYPE_SLOW)
                .errorMsg("slow 300ms")
                .traceId("trace-slow-1")
                .namespace("sample-ns")
                .nodeId("node-1")
                .build());
        assertThat(dispatched).hasSize(1);
        assertThat(dispatched.get(0).getAlertType()).isEqualTo(JobAlertContext.ALERT_TYPE_SLOW);

        aggregator.handleSuccess(jobName, TriggerType.MANUAL, "trace-ok-1", 100L, "sample-ns", "node-1");
        assertThat(dispatched).hasSize(1);

        aggregator.handleAlert(JobAlertContext.builder()
                .jobName(jobName)
                .triggerType(TriggerType.MANUAL)
                .alertType("FAILED")
                .errorMsg("db timeout 1")
                .traceId("trace-fail-1")
                .namespace("sample-ns")
                .nodeId("node-1")
                .build());
        aggregator.handleAlert(JobAlertContext.builder()
                .jobName(jobName)
                .triggerType(TriggerType.MANUAL)
                .alertType("FAILED")
                .errorMsg("db timeout 2")
                .traceId("trace-fail-2")
                .namespace("sample-ns")
                .nodeId("node-1")
                .build());
        assertThat(dispatched).hasSize(2);
        assertThat(dispatched.get(1).getAlertType()).isEqualTo("FAILED");

        aggregator.handleSuccess(jobName, TriggerType.MANUAL, "trace-ok-2", 50L, "sample-ns", "node-1");
        assertThat(dispatched).hasSize(3);
        assertThat(dispatched.get(2).getAlertType()).isEqualTo("RECOVERY");
    }

    @Test
    @DisplayName("真实关系库 (MySQL / PostgreSQL)：JdbcJobClusterLockProvider 互斥、REQUIRES_NEW 独立事务隔绝外层回滚、超长键折叠与探活")
    void testRealJdbcClusterLockRequiresNewAndEdgeCases() throws Exception {
        JdbcTemplate jdbcTemplate = jdbcTemplateProvider.getIfAvailable();
        PlatformTransactionManager txManager = transactionManagerProvider.getIfAvailable();
        Assumptions.assumeTrue(jdbcTemplate != null && txManager != null,
                "未在当前 local Profile 配置真实 spring.datasource，跳过 JDBC 真实锁用例");

        String tableName = "ateng_job_lock_it_" + IdUtil.fastSimpleUUID().substring(0, 8);
        jdbcCleanups.add(() -> jdbcTemplate.execute("DROP TABLE IF EXISTS " + tableName));

        // 1. 节点 A 故意采用超长 160 字符 nodeId 测试 <=128 安全截断保尾 UUID
        String longNodeId = "k8s-prod-finance-settlement-pod-" + "a".repeat(130);
        JdbcJobClusterLockProvider nodeA = new JdbcJobClusterLockProvider(
                jdbcTemplate, tableName, "it-ns", longNodeId, Duration.ofSeconds(15), true, txManager);
        JdbcJobClusterLockProvider nodeB = new JdbcJobClusterLockProvider(
                jdbcTemplate, tableName, "it-ns", "jdbc-node-B", Duration.ofSeconds(15), false, txManager);

        assertThat(nodeA.getProviderName()).isEqualTo("JDBC");
        assertThat(nodeA.checkHealth()).isTrue();

        // 2. 外层事务回滚验证：PROPAGATION_REQUIRES_NEW 确保锁记录独立提交，绝不随外层回滚丢失
        TransactionTemplate outerTx = new TransactionTemplate(txManager);
        String jobName = "jdbcRequiresNewSettlementJob";
        final JobLockHandle[] outerCaptured = new JobLockHandle[1];
        outerTx.executeWithoutResult(status -> {
            outerCaptured[0] = nodeA.tryLock(jobName, Duration.ofSeconds(15));
            status.setRollbackOnly();
        });
        assertThat(outerCaptured[0].isAcquired()).isTrue();
        assertThat(outerCaptured[0].getLockOwner().length()).isLessThanOrEqualTo(128);
        assertThat(nodeA.isLocked(jobName)).isTrue();

        // 3. 节点 B 在外层事务内抢锁冲突（触发 DuplicateKeyException）：REQUIRES_NEW 隔绝异常，绝不毒化外层事务
        AtomicBoolean outerCommittedCleanly = new AtomicBoolean(false);
        outerTx.executeWithoutResult(status -> {
            JobLockHandle conflict = nodeB.tryLock(jobName, Duration.ofSeconds(15));
            assertThat(conflict.isAcquired()).isFalse();
            assertThat(conflict.isError()).isFalse();
            assertThat(status.isRollbackOnly()).isFalse();
            outerCommittedCleanly.set(true);
        });
        assertThat(outerCommittedCleanly.get()).isTrue();

        // 4. UTC 续期与非属主防误删
        assertThat(nodeA.renewWithResult(outerCaptured[0], Duration.ofSeconds(20)).status())
                .isEqualTo(JobClusterLockProvider.RenewStatus.RENEWED);
        JobLockHandle forged = JobLockHandle.success(outerCaptured[0].getLockKey(), "fake", outerCaptured[0].getLeaseExpireAt());
        assertThat(nodeB.unlock(forged)).isFalse();

        // 5. 正常释放并验证非阻塞 minHoldTime 收缩与自然过期（使用全新锁句柄，排除前序远程 SQL 往返耗时干扰）
        assertThat(nodeA.unlock(outerCaptured[0])).isTrue();
        assertThat(nodeA.isLocked(jobName)).isFalse();

        String minHoldJob = "jdbcMinHoldSettlementJob";
        JobLockHandle minHoldHandle = nodeA.tryLock(minHoldJob, Duration.ofSeconds(10));
        assertThat(minHoldHandle.isAcquired()).isTrue();
        assertThat(nodeA.unlock(minHoldHandle, Duration.ofMillis(900))).isTrue();
        assertThat(nodeA.isLocked(minHoldJob)).isTrue();
        Thread.sleep(1050);
        assertThat(nodeA.isLocked(minHoldJob)).isFalse();

        // 6. 超长 260 字符任务名自动 SHA-256 折叠为 200 字符安全入库 VARCHAR(200)
        String superLongJob = "ultra_long_business_job_" + "x".repeat(240);
        JobLockHandle longHandle = nodeA.tryLock(superLongJob, Duration.ofSeconds(10));
        assertThat(longHandle.isAcquired()).isTrue();
        List<String> storedKeys = jdbcTemplate.queryForList(
                "SELECT lock_key FROM " + tableName + " WHERE lock_owner = ?",
                String.class, longHandle.getLockOwner());
        assertThat(storedKeys).hasSize(1);
        assertThat(storedKeys.get(0).length()).isEqualTo(200);
        assertThat(nodeA.isLocked(superLongJob)).isTrue();
        assertThat(nodeA.unlock(longHandle)).isTrue();
        assertThat(nodeA.isLocked(superLongJob)).isFalse();
    }

    private ThreadPoolTaskExecutor createDaemonExecutor(String prefix) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(32);
        executor.setThreadNamePrefix(prefix);
        executor.setDaemon(true);
        executor.initialize();
        executorsToShutdown.add(executor);
        return executor;
    }

    private RedisMessageListenerContainer createListenerContainer(ThreadPoolTaskExecutor taskExecutor) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redisConnectionFactory);
        container.setTaskExecutor(taskExecutor);
        container.afterPropertiesSet();
        container.start();
        containersToDestroy.add(container);
        return container;
    }
}
