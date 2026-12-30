package io.github.atengk.boot.job.local;

import io.github.atengk.boot.job.local.actuator.LocalJobEndpoint;
import io.github.atengk.boot.job.local.actuator.LocalJobHealthIndicator;
import io.github.atengk.boot.job.local.alert.AntiStormJobAlertAggregator;
import io.github.atengk.boot.job.local.alert.InMemoryJobAlertStateStore;
import io.github.atengk.boot.job.local.alert.JobAlertContext;
import io.github.atengk.boot.job.local.alert.JobAlertHandler;
import io.github.atengk.boot.job.local.alert.JobAlertStateStore;
import io.github.atengk.boot.job.local.alert.LocalJobAlertListener;
import io.github.atengk.boot.job.local.alert.NotificationJobAlertHandler;
import io.github.atengk.boot.job.local.alert.RedisJobAlertStateStore;
import io.github.atengk.boot.job.local.config.AtengJobLocalAutoConfiguration;
import io.github.atengk.boot.job.local.enums.ClusterLockFailurePolicy;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.event.JobClusterLockRenewFailedEvent;
import io.github.atengk.boot.job.local.event.JobFailedEvent;
import io.github.atengk.boot.job.local.event.JobSlowEvent;
import io.github.atengk.boot.job.local.event.JobSuccessEvent;
import io.github.atengk.boot.job.local.lifecycle.LocalJobLifecycleManager;
import io.github.atengk.boot.job.local.lock.JdbcJobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobLockHandle;
import io.github.atengk.boot.job.local.lock.RedisJobClusterLockProvider;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.registry.LocalJobRegistry;
import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.sync.RedisLocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.template.DefaultLocalJobTemplate;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import io.github.atengk.boot.notification.model.MarkdownMessage;
import io.github.atengk.boot.notification.template.NotificationTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.unit.DataSize;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 配置强校验、健康探针、JDBC 事务隔离与列宽防溢、Redis 隔离与告警防风暴桶隔离测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("LocalJob 配置校验、健康探针、JDBC/Redis 集群锁与告警加固测试")
class LocalJobConfigHealthAndAlertHardeningTest {

    @Test
    @DisplayName("配置强校验：JobLocalProperties 纯 Spring 原生 Validator 覆盖非法配置快速失败、DataSize 绑定与未启用段免误杀")
    void testJobLocalPropertiesSpringValidator() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengJobLocalAutoConfiguration.class));

        // 1. pool-size = 0 -> 启动期校验失败
        runner.withPropertyValues("ateng.boot.job.local.pool-size=0")
                .run(ctx -> assertThat(ctx).hasFailed());

        // 2. min-hold-time > default-lease-time -> 校验失败
        runner.withPropertyValues(
                        "ateng.boot.job.local.cluster-lock.default-lease-time=5s",
                        "ateng.boot.job.local.cluster-lock.default-min-hold-time=10s"
                )
                .run(ctx -> assertThat(ctx).hasFailed());

        // 3. JDBC 畸形表名（连续点号 / 非法字符）-> 校验失败
        runner.withPropertyValues(
                        "ateng.boot.job.local.cluster-lock.type=JDBC",
                        "ateng.boot.job.local.cluster-lock.jdbc.table-name=bad..table"
                )
                .run(ctx -> assertThat(ctx).hasFailed());

        // 4. YAML jobs.<name> 触发源互斥（cron + fixed-rate）与 slow-threshold >= timeout -> 校验失败
        runner.withPropertyValues(
                        "ateng.boot.job.local.jobs.jobA.cron=0 0 2 * * ?",
                        "ateng.boot.job.local.jobs.jobA.fixed-rate=10s"
                )
                .run(ctx -> assertThat(ctx).hasFailed());

        runner.withPropertyValues(
                        "ateng.boot.job.local.jobs.jobB.timeout=5s",
                        "ateng.boot.job.local.jobs.jobB.slow-threshold=5s"
                )
                .run(ctx -> assertThat(ctx).hasFailed());

        // 5. retry.multiplier < 1.0 -> 校验失败
        runner.withPropertyValues("ateng.boot.job.local.retry.multiplier=0.5")
                .run(ctx -> assertThat(ctx).hasFailed());

        // 6. DataSize 强类型绑定（64KB / 纯字节数值均可正常绑定）与未启用段免误杀
        runner.withPropertyValues(
                        "ateng.boot.job.local.cluster-lock.type=LOCAL",
                        "ateng.boot.job.local.cluster-lock.jdbc.table-name=not..used",
                        "ateng.boot.job.local.cluster-sync.max-message-bytes=64KB"
                )
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    JobLocalProperties props = ctx.getBean(JobLocalProperties.class);
                    assertThat(props.getClusterSync().getMaxMessageBytes()).isEqualTo(DataSize.ofKilobytes(64));
                });

        // 7. alert.anti-storm.store-type=AUTO 在 cluster-lock.enabled=false 时选择本地内存存储
        runner.withUserConfiguration(MockRedisWithContainerConfig.class)
                .withPropertyValues(
                        "ateng.boot.job.local.cluster-lock.enabled=false",
                        "ateng.boot.job.local.alert.enabled=true",
                        "ateng.boot.job.local.alert.anti-storm.store-type=AUTO"
                )
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx.getBean(JobAlertStateStore.class)).isInstanceOf(InMemoryJobAlertStateStore.class);
                });
    }

    @Test
    @DisplayName("自动装配隔离：同步监听容器 autowireCandidate=false 彻底隔离，绝不与外部 RedisMessageListenerContainer 产生按类型冲突")
    void testSyncListenerContainerAutowireIsolation() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengJobLocalAutoConfiguration.class))
                .withUserConfiguration(MockRedisWithContainerConfig.class)
                .withPropertyValues(
                        "ateng.boot.job.local.cluster-sync.enabled=true",
                        "ateng.boot.job.local.cluster-sync.type=REDIS"
                )
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasBean("localJobClusterSyncRedisMessageListenerContainer");
                    // 按类型注入 ObjectProvider<RedisMessageListenerContainer> 仅命中用户主容器，零 NoUniqueBeanDefinitionException
                    ObjectProvider<RedisMessageListenerContainer> provider =
                            ctx.getBeanProvider(RedisMessageListenerContainer.class);
                    RedisMessageListenerContainer primary = provider.getIfUnique();
                    assertThat(primary).isNotNull();
                    assertThat(primary).isSameAs(ctx.getBean("userRedisMessageListenerContainer"));
                });
    }

    @Test
    @DisplayName("JDBC 集群锁韧性：REQUIRES_NEW 外层事务隔离、lock_owner <= 128 防溢与超长 lock_key SHA-256 折叠")
    void testJdbcClusterLockRequiresNewIsolationAndBounds() {
        String dbName = "jdbc_hardening_" + UUID.randomUUID().toString().replace("-", "");
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:" + dbName + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);
        DataSourceTransactionManager txManager = new DataSourceTransactionManager(dataSource);
        TransactionTemplate outerTx = new TransactionTemplate(txManager);

        // 1. 畸形表名拒绝
        assertThatThrownBy(() -> new JdbcJobClusterLockProvider(
                jdbcTemplate, "schema..table", "ns", "node-1", Duration.ofMinutes(1), false, txManager))
                .isInstanceOf(IllegalArgumentException.class);

        // 2. 超长 nodeId（160 字符）与超长 jobName（260 字符）在 VARCHAR(128)/VARCHAR(200) 下零溢出
        String longNodeId = "k8s-prod-order-service-deployment-" + "x".repeat(130);
        String longJobName = "superLongJobName_" + "y".repeat(250);
        JdbcJobClusterLockProvider nodeA = new JdbcJobClusterLockProvider(
                jdbcTemplate, "ateng_job_lock", "prod-order-service", longNodeId, Duration.ofMinutes(1), true, txManager);
        JdbcJobClusterLockProvider nodeB = new JdbcJobClusterLockProvider(
                jdbcTemplate, "ateng_job_lock", "prod-order-service", "node-B", Duration.ofMinutes(1), false, txManager);

        String foldedKey = nodeA.buildDbLockKey(longJobName);
        assertThat(foldedKey).hasSize(200);

        // 3. 外层事务回滚绝不撤销已在 REQUIRES_NEW 中提交的锁行，且竞争失败绝不毒化外层事务
        jdbcTemplate.execute("CREATE TABLE biz_audit_probe (id INT PRIMARY KEY)");
        JobLockHandle[] acquiredInsideTx = new JobLockHandle[1];
        try {
            outerTx.execute(status -> {
                jdbcTemplate.update("INSERT INTO biz_audit_probe (id) VALUES (1)");
                JobLockHandle h = nodeA.tryLock(longJobName, Duration.ofSeconds(30));
                assertThat(h.isAcquired()).isTrue();
                assertThat(h.getLockOwner().length()).isLessThanOrEqualTo(128);
                acquiredInsideTx[0] = h;

                // 在外层事务中模拟另一节点竞争失败（DuplicateKeyException）-> 不得毒化外层事务
                JobLockHandle contended = nodeB.tryLock(longJobName, Duration.ofSeconds(30));
                assertThat(contended.isAcquired()).isFalse();
                assertThat(contended.isError()).isFalse();

                // 主动回滚外层业务事务
                status.setRollbackOnly();
                return null;
            });
        } finally {
            // 外层业务表已回滚为 0，但锁行在 REQUIRES_NEW 中独立提交依然有效
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM biz_audit_probe", Integer.class)).isZero();
            assertThat(nodeA.isLocked(longJobName)).isTrue();
            assertThat(nodeA.checkHealth()).isTrue();
            assertThat(nodeA.unlock(acquiredInsideTx[0])).isTrue();
            assertThat(nodeA.isLocked(longJobName)).isFalse();
        }
    }

    @Test
    @DisplayName("Redis 锁与同步防卫：前缀尾冒号归一化、亚毫秒钳位、renewWithResult 保留根因与超大同步报文拦截")
    void testRedisLockPrefixClampRenewCauseAndOversizedSyncRejection() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        RedisJobClusterLockProvider lockProvider = new RedisJobClusterLockProvider(
                redisTemplate, "myapp:lock", "node-1", Duration.ofNanos(500));
        assertThat(lockProvider.getKeyPrefix()).isEqualTo("myapp:lock:");
        assertThat(lockProvider.getDefaultLeaseTime()).isEqualTo(Duration.ofMillis(1));

        JobLockHandle handle = lockProvider.tryLock("subMsJob", Duration.ofNanos(200));
        assertThat(handle.isAcquired()).isTrue();

        // renew 抛底层异常时：renew() 保持返回 false 向后兼容，renewWithResult() 完整保留原始 cause
        RuntimeException redisDown = new RuntimeException("Redis cluster failover");
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenThrow(redisDown);
        assertThat(lockProvider.renew(handle, Duration.ofSeconds(10))).isFalse();
        JobClusterLockProvider.RenewResult detail = lockProvider.renewWithResult(handle, Duration.ofSeconds(10));
        assertThat(detail.status()).isEqualTo(JobClusterLockProvider.RenewStatus.ERROR);
        assertThat(detail.cause()).isSameAs(redisDown);

        // RedisLocalJobClusterSyncProvider 拦截超过 maxMessageBytes 的恶意大包
        JobLocalProperties.ClusterSyncProperties syncProps = new JobLocalProperties.ClusterSyncProperties();
        syncProps.setMaxMessageBytes(DataSize.ofBytes(512));
        RedisLocalJobClusterSyncProvider syncProvider = new RedisLocalJobClusterSyncProvider(
                redisTemplate, syncProps, null, "sync:topic", "node-1");
        AtomicInteger callbackHits = new AtomicInteger(0);
        syncProvider.subscribe(msg -> callbackHits.incrementAndGet());

        byte[] oversized = ("{\"jobName\":\"" + "a".repeat(1024) + "\"}").getBytes(StandardCharsets.UTF_8);
        syncProvider.onMessage(new DefaultMessage("sync:topic".getBytes(StandardCharsets.UTF_8), oversized), null);
        assertThat(callbackHits.get()).isZero();
    }

    @Test
    @DisplayName("防风暴告警治理：SLOW/LOCK_RENEW 隔离桶不误发恢复、不遮蔽 FAILED 与 Markdown 转义截断")
    void testAlertBucketIsolationAndMarkdownSanitization() {
        List<JobAlertContext> received = new CopyOnWriteArrayList<>();
        JobAlertHandler collector = received::add;
        AntiStormJobAlertAggregator aggregator = new AntiStormJobAlertAggregator(
                collector, true, Duration.ofMinutes(5), true, new InMemoryJobAlertStateStore());
        LocalJobAlertListener listener = new LocalJobAlertListener(
                collector, aggregator, "billing-svc", "pod-01", true);

        // 1. 慢任务预警触发 SLOW 告警（含 namespace & nodeId），随后同一次执行成功绝不误发 RECOVERY
        listener.onJobSlow(new JobSlowEvent(this, "slowJob", TriggerType.CRON, "tr-1", 12000L, Duration.ofSeconds(10), true));
        listener.onJobSuccess(new JobSuccessEvent(this, "slowJob", TriggerType.CRON, "tr-1", 12500L, "OK"));
        assertThat(received).hasSize(1);
        assertThat(received.get(0).getAlertType()).isEqualTo(JobAlertContext.ALERT_TYPE_SLOW);
        assertThat(received.get(0).getNamespace()).isEqualTo("billing-svc");
        assertThat(received.get(0).getNodeId()).isEqualTo("pod-01");

        // 2. 紧接着真实失败（FAILED）绝不被 SLOW 静默窗吞掉！
        listener.onJobFailed(new JobFailedEvent(this, "slowJob", TriggerType.CRON, "tr-2", 50L, 0,
                new RuntimeException("DB error"), "DB error"));
        assertThat(received).hasSize(2);
        assertThat(received.get(1).getAlertType()).isEqualTo(JobAlertContext.ALERT_TYPE_FAILED);

        // 3. 锁续期失败事件接入告警且走独立桶不互相遮蔽
        listener.onClusterLockRenewFailed(new JobClusterLockRenewFailedEvent(
                this, "slowJob", TriggerType.CRON, "tr-3", "pod-01",
                new RuntimeException("Redis timeout"), "Renew failed"));
        assertThat(received).hasSize(3);
        assertThat(received.get(2).getAlertType()).isEqualTo(JobAlertContext.ALERT_TYPE_LOCK_RENEW_FAILED);

        // 4. NotificationJobAlertHandler 转义反引号/换行并截断超长错误摘要
        NotificationTemplate notificationTemplate = mock(NotificationTemplate.class);
        NotificationJobAlertHandler notifHandler = new NotificationJobAlertHandler(notificationTemplate, "ops");
        String maliciousError = "Error with `backticks`\nand newline " + "Z".repeat(1500);
        notifHandler.handleAlert(JobAlertContext.builder()
                .jobName("job`1")
                .namespace("billing-svc")
                .nodeId("pod-01")
                .alertType(JobAlertContext.ALERT_TYPE_FAILED)
                .triggerType(TriggerType.MANUAL)
                .traceId("tr-9")
                .errorMsg(maliciousError)
                .timestamp(Instant.now())
                .build());

        ArgumentCaptor<MarkdownMessage> captor = ArgumentCaptor.forClass(MarkdownMessage.class);
        verify(notificationTemplate).sendAsync(anyString(), captor.capture());
        String md = captor.getValue().getContent();
        assertThat(md).contains("billing-svc").contains("pod-01");
        assertThat(md).doesNotContain("`backticks`");
        assertThat(md.length()).isLessThan(1600);

        // 5. RedisJobAlertStateStore 遇到 LinkageError 穿透绝不吞咽
        StringRedisTemplate badRedis = mock(StringRedisTemplate.class);
        when(badRedis.execute(any(), anyList(), any(Object[].class))).thenThrow(new NoClassDefFoundError("fatal"));
        RedisJobAlertStateStore redisAlertStore = new RedisJobAlertStateStore(badRedis);
        assertThatThrownBy(() -> redisAlertStore.recordFailure("j1", Instant.now(), Duration.ofMinutes(5), "err", null, "t"))
                .isInstanceOf(LinkageError.class);
    }

    @Test
    @DisplayName("健康探针状态机：LocalJobHealthIndicator 覆盖 DISABLED / OUT_OF_SERVICE / UP / DEGRADED / DOWN 与缓存防击穿")
    void testLocalJobHealthIndicatorStateMachineAndCaching() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(1);
        scheduler.initialize();
        try {
            JobLocalProperties props = new JobLocalProperties();
            props.getHealth().setCacheTtl(Duration.ofSeconds(30));

            AtomicBoolean lockUp = new AtomicBoolean(true);
            AtomicInteger probeCalls = new AtomicInteger(0);
            JobClusterLockProvider probeableLock = new JobClusterLockProvider() {
                @Override
                public JobLockHandle tryLock(String jobName, Duration leaseTime) {
                    return JobLockHandle.failed(jobName);
                }

                @Override
                public boolean unlock(JobLockHandle handle) {
                    return false;
                }

                @Override
                public boolean checkHealth() {
                    probeCalls.incrementAndGet();
                    return lockUp.get();
                }

                @Override
                public String getProviderName() {
                    return "REDIS";
                }
            };

            LocalJobRegistry registry = new LocalJobRegistry(scheduler, null, null, null, probeableLock, props);
            LocalJobLifecycleManager lifecycle = new LocalJobLifecycleManager(registry, props);
            LocalJobHealthIndicator indicator = new LocalJobHealthIndicator(
                    props, registry, lifecycle, probeableLock, null, null);

            // 1. 未启动时 -> OUT_OF_SERVICE
            Health stopped = indicator.health();
            assertThat(stopped.getStatus()).isEqualTo(Status.OUT_OF_SERVICE);

            // 2. 启动后依赖健康 -> UP 且第二次命中缓存（probeCalls 保持 1）
            lifecycle.start();
            Health up1 = indicator.health();
            Health up2 = indicator.health();
            assertThat(up1.getStatus()).isEqualTo(Status.UP);
            assertThat(up1.getDetails().get("probeCacheHit")).isEqualTo(false);
            assertThat(up2.getStatus()).isEqualTo(Status.UP);
            assertThat(up2.getDetails().get("probeCacheHit")).isEqualTo(true);
            assertThat(probeCalls.get()).isEqualTo(1);

            // 3. 依赖不可达 + FAIL_CLOSED -> DOWN
            lockUp.set(false);
            indicator.invalidateCache();
            Health down = indicator.health();
            assertThat(down.getStatus()).isEqualTo(Status.DOWN);
            assertThat(down.getDetails().get("clusterLockHealthy")).isEqualTo(false);

            // 4. 依赖不可达 + FAIL_OPEN -> UP (degraded=true)
            props.getClusterLock().setFailurePolicy(ClusterLockFailurePolicy.FAIL_OPEN);
            indicator.invalidateCache();
            Health degraded = indicator.health();
            assertThat(degraded.getStatus()).isEqualTo(Status.UP);
            assertThat(degraded.getDetails().get("degraded")).isEqualTo(true);

            // 5. 引擎禁用 -> UP (DISABLED)
            props.setEnabled(false);
            Health disabled = indicator.health();
            assertThat(disabled.getStatus()).isEqualTo(Status.UP);
            assertThat(disabled.getDetails().get("state")).isEqualTo("DISABLED");
        } finally {
            scheduler.shutdown();
        }
    }

    @Test
    @DisplayName("Actuator 运维端点：LocalJobEndpoint 结构化异常封装与 updateCron/updateFixedRate/updateFixedDelay/interrupt 运维闭环")
    void testLocalJobEndpointStructuredErrorsAndNewActions() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.initialize();
        try {
            LocalJobRegistry registry = new LocalJobRegistry(scheduler, null);
            LocalJobTemplate template = new DefaultLocalJobTemplate(registry);
            LocalJobEndpoint endpoint = new LocalJobEndpoint(template);

            registry.register(JobDefinition.builder()
                    .jobName("timeoutEndpointJob")
                    .triggerType(TriggerType.CRON)
                    .cron("0 0 2 * * ?")
                    .timeout(Duration.ofMillis(40))
                    .build(), ctx -> {
                Thread.sleep(200);
                return "never";
            });

            // 1. 同步触发超时不再抛裸异常，而是返回结构化错误体
            Map<String, Object> timeoutResp = endpoint.executeAction("timeoutEndpointJob", "trigger", null);
            assertThat(timeoutResp.get("success")).isEqualTo(false);
            assertThat(timeoutResp.get("errorType")).isEqualTo("JobTimeoutException");

            // 2. 动态更新 Cron / FixedRate / FixedDelay
            Map<String, Object> cronResp = endpoint.executeAction("timeoutEndpointJob", "updateCron", Map.of("cron", "0 30 3 * * ?"));
            assertThat(cronResp.get("success")).isEqualTo(true);
            assertThat(template.getJob("timeoutEndpointJob").getCron()).isEqualTo("0 30 3 * * ?");

            Map<String, Object> badCronResp = endpoint.executeAction("timeoutEndpointJob", "updateCron", Map.of("cron", "BAD"));
            assertThat(badCronResp.get("success")).isEqualTo(false);

            Map<String, Object> rateResp = endpoint.executeAction("timeoutEndpointJob", "updateFixedRate", Map.of("fixedRate", "15s"));
            assertThat(rateResp.get("success")).isEqualTo(true);

            Map<String, Object> delayResp = endpoint.executeAction("timeoutEndpointJob", "updateFixedDelay", Map.of("fixedDelay", "20s"));
            assertThat(delayResp.get("success")).isEqualTo(true);

            // 3. remove 动作被显式拒绝，防止误删静态 @LocalJob
            Map<String, Object> removeResp = endpoint.executeAction("timeoutEndpointJob", "remove", null);
            assertThat(removeResp.get("success")).isEqualTo(false);
            assertThat(String.valueOf(removeResp.get("message"))).contains("Unsupported action");
        } finally {
            scheduler.shutdown();
        }
    }

    @Configuration
    static class MockRedisWithContainerConfig {
        @Bean
        StringRedisTemplate stringRedisTemplate() {
            return mock(StringRedisTemplate.class);
        }

        @Bean
        RedisConnectionFactory redisConnectionFactory() {
            return mock(RedisConnectionFactory.class);
        }

        @Bean(name = "userRedisMessageListenerContainer")
        RedisMessageListenerContainer userRedisMessageListenerContainer() {
            return mock(RedisMessageListenerContainer.class);
        }
    }
}
