package io.github.atengk.boot.job.local;

import io.github.atengk.boot.job.local.alert.AntiStormJobAlertAggregator;
import io.github.atengk.boot.job.local.alert.InMemoryJobAlertStateStore;
import io.github.atengk.boot.job.local.alert.JobAlertStateStore;
import io.github.atengk.boot.job.local.alert.RedisJobAlertStateStore;
import io.github.atengk.boot.job.local.annotation.LocalJob;
import io.github.atengk.boot.job.local.config.AtengJobLocalAutoConfiguration;
import io.github.atengk.boot.job.local.lock.JdbcJobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobLockHandle;
import io.github.atengk.boot.job.local.lock.LocalJobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.RedisJobClusterLockProvider;
import io.github.atengk.boot.job.local.model.JobExecutionRecord;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.model.LocalJobRuntimeInfo;
import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.sync.NoopLocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 企业级多实例与无中心演进特性自动装配与契约贯通集成测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
@DisplayName("LocalJobEnterpriseEvolutionTest 企业级双层身份、JDBC锁与防风暴自动装配测试")
class LocalJobEnterpriseEvolutionTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengJobLocalAutoConfiguration.class));

    @Test
    @DisplayName("AUTO 边界契约：即使存在 JdbcTemplate，cluster-lock.type=AUTO 也绝不隐式选用 JDBC 锁")
    void testAutoTypeNeverImplicitlySelectsJdbcLock() {
        JdbcTemplate h2Jdbc = createH2JdbcTemplate("auto_never_jdbc");
        contextRunner
                .withBean(JdbcTemplate.class, () -> h2Jdbc)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    JobClusterLockProvider provider = context.getBean(JobClusterLockProvider.class);
                    assertThat(provider).isInstanceOf(LocalJobClusterLockProvider.class);
                    assertThat(provider.getProviderName()).isEqualTo("LOCAL");
                });
    }

    @Test
    @DisplayName("JDBC 锁显式装配与 Fail-Fast：缺 JdbcTemplate 快速失败，配齐 H2 时正常抢锁释放且带命名空间隔离")
    void testExplicitJdbcClusterLockFailFastAndWiring() {
        contextRunner
                .withPropertyValues("ateng.boot.job.local.cluster-lock.type=JDBC")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("cluster-lock.type=JDBC requires a JdbcTemplate bean");
                });

        JdbcTemplate h2Jdbc = createH2JdbcTemplate("explicit_jdbc_lock");
        contextRunner
                .withBean(JdbcTemplate.class, () -> h2Jdbc)
                .withPropertyValues(
                        "spring.application.name=settlement-svc",
                        "ateng.boot.job.local.node-id=settlement-pod-01",
                        "ateng.boot.job.local.cluster-lock.type=JDBC",
                        "ateng.boot.job.local.cluster-lock.jdbc.auto-create-table=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    JobClusterLockProvider provider = context.getBean(JobClusterLockProvider.class);
                    assertThat(provider).isInstanceOf(JdbcJobClusterLockProvider.class);
                    assertThat(provider.getProviderName()).isEqualTo("JDBC");

                    JobLockHandle handle = provider.tryLock("dailyCloseJob", Duration.ofMinutes(1));
                    assertThat(handle.isAcquired()).isTrue();
                    assertThat(handle.getLockOwner()).startsWith("settlement-pod-01");
                    assertThat(provider.isLocked("dailyCloseJob")).isTrue();
                    provider.unlock(handle);
                    assertThat(provider.isLocked("dailyCloseJob")).isFalse();

                    LocalJobTemplate template = context.getBean(LocalJobTemplate.class);
                    LocalJobRuntimeInfo info = template.getRuntimeInfo();
                    assertThat(info.getNamespace()).isEqualTo("settlement-svc");
                    assertThat(info.getNodeId()).isEqualTo("settlement-pod-01");
                    assertThat(info.getClusterLockProvider()).isEqualTo("JDBC");
                });
    }

    @Test
    @DisplayName("防风暴状态存储装配：REDIS 缺驱动快速失败，AUTO 在 cluster-lock=LOCAL 时保底内存，有 Redis 时自动隔离前缀")
    void testJobAlertStateStoreAutoConfiguration() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.job.local.alert.enabled=true",
                        "ateng.boot.job.local.alert.anti-storm.store-type=REDIS"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("store-type=REDIS requires a StringRedisTemplate bean");
                });

        StringRedisTemplate mockRedis = mock(StringRedisTemplate.class);

        // cluster-lock.type=LOCAL -> 即使存在 StringRedisTemplate，AUTO 仍选用本地内存存储避免误跨节点污染
        contextRunner
                .withBean(StringRedisTemplate.class, () -> mockRedis)
                .withPropertyValues(
                        "spring.application.name=order-svc",
                        "ateng.boot.job.local.cluster-lock.type=LOCAL",
                        "ateng.boot.job.local.alert.enabled=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    JobAlertStateStore store = context.getBean(JobAlertStateStore.class);
                    assertThat(store).isInstanceOf(InMemoryJobAlertStateStore.class);
                    assertThat(store.getStoreName()).isEqualTo("LOCAL");
                });

        // AUTO + 存在 StringRedisTemplate -> 自动选用 RedisJobAlertStateStore 并注入应用命名空间前缀
        contextRunner
                .withBean(StringRedisTemplate.class, () -> mockRedis)
                .withPropertyValues(
                        "spring.application.name=billing-svc",
                        "ateng.boot.job.local.alert.enabled=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    JobAlertStateStore store = context.getBean(JobAlertStateStore.class);
                    assertThat(store).isInstanceOf(RedisJobAlertStateStore.class);
                    assertThat(store.getStoreName()).isEqualTo("REDIS");
                    assertThat(((RedisJobAlertStateStore) store).getKeyPrefix()).isEqualTo("ateng:job:alert:billing-svc:");
                    assertThat(context.getBean(AntiStormJobAlertAggregator.class).getStateStore()).isSameAs(store);
                });
    }

    @Test
    @DisplayName("双层身份与键空间隔离：应用名自动隔离、关闭隔离开关、自定义前缀不重复拼接及统一 nodeId 贯通")
    void testNamespaceIsolationAndUnifiedNodeIdConsistency() {
        StringRedisTemplate mockRedis = mock(StringRedisTemplate.class);

        // 1. 默认开启 isolate-by-application-name=true，自动派生前缀并统一使用顶层 nodeId
        contextRunner
                .withBean(StringRedisTemplate.class, () -> mockRedis)
                .withBean(SampleEchoJobBean.class, SampleEchoJobBean::new)
                .withPropertyValues(
                        "spring.application.name=order-service",
                        "ateng.boot.job.local.node-id=node-top-01",
                        "ateng.boot.job.local.cluster-sync.node-id=legacy-sync-99",
                        "ateng.boot.job.local.zone=Asia/Shanghai"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RedisJobClusterLockProvider lockProvider = (RedisJobClusterLockProvider) context.getBean(JobClusterLockProvider.class);
                    NoopLocalJobClusterSyncProvider syncProvider = (NoopLocalJobClusterSyncProvider) context.getBean(LocalJobClusterSyncProvider.class);
                    LocalJobTemplate template = context.getBean(LocalJobTemplate.class);

                    assertThat(lockProvider.getKeyPrefix()).isEqualTo("ateng:job:lock:order-service:");
                    assertThat(lockProvider.getProviderName()).isEqualTo("REDIS");
                    assertThat(syncProvider.getTopic()).isEqualTo("ateng:job:local:sync:order-service");
                    assertThat(syncProvider.getNodeId()).isEqualTo("node-top-01");

                    LocalJobRuntimeInfo runtimeInfo = template.getRuntimeInfo();
                    assertThat(runtimeInfo.getNamespace()).isEqualTo("order-service");
                    assertThat(runtimeInfo.getNodeId()).isEqualTo("node-top-01");
                    assertThat(runtimeInfo.getClusterLockProvider()).isEqualTo("REDIS");
                    assertThat(runtimeInfo.getZone()).isEqualTo("Asia/Shanghai");

                    JobResult result = template.trigger("sampleEchoJob");
                    assertThat(result.isSuccess()).isTrue();
                    List<JobExecutionRecord> logs = template.listRecentLogs("sampleEchoJob");
                    assertThat(logs).isNotEmpty();
                    assertThat(logs.get(0).getNodeId()).isEqualTo("node-top-01");
                });

        // 2. isolate-by-application-name=false 回退原前缀；旧 cluster-sync.node-id 平滑兼容回退
        contextRunner
                .withBean(StringRedisTemplate.class, () -> mockRedis)
                .withPropertyValues(
                        "spring.application.name=order-service",
                        "ateng.boot.job.local.isolate-by-application-name=false",
                        "ateng.boot.job.local.cluster-sync.node-id=legacy-node-02"
                )
                .run(context -> {
                    RedisJobClusterLockProvider lockProvider = (RedisJobClusterLockProvider) context.getBean(JobClusterLockProvider.class);
                    NoopLocalJobClusterSyncProvider syncProvider = (NoopLocalJobClusterSyncProvider) context.getBean(LocalJobClusterSyncProvider.class);
                    LocalJobRuntimeInfo runtimeInfo = context.getBean(LocalJobTemplate.class).getRuntimeInfo();

                    assertThat(lockProvider.getKeyPrefix()).isEqualTo("ateng:job:lock:");
                    assertThat(syncProvider.getTopic()).isEqualTo("ateng:job:local:sync");
                    assertThat(syncProvider.getNodeId()).isEqualTo("legacy-node-02");
                    assertThat(runtimeInfo.getNamespace()).isEmpty();
                    assertThat(runtimeInfo.getNodeId()).isEqualTo("legacy-node-02");
                });

        // 3. 显式自定义非默认 key-prefix 与 topic 绝不重复追加 namespace
        contextRunner
                .withBean(StringRedisTemplate.class, () -> mockRedis)
                .withPropertyValues(
                        "spring.application.name=order-service",
                        "ateng.boot.job.local.cluster-lock.key-prefix=custom:lock:",
                        "ateng.boot.job.local.cluster-sync.topic=custom:sync:topic"
                )
                .run(context -> {
                    RedisJobClusterLockProvider lockProvider = (RedisJobClusterLockProvider) context.getBean(JobClusterLockProvider.class);
                    NoopLocalJobClusterSyncProvider syncProvider = (NoopLocalJobClusterSyncProvider) context.getBean(LocalJobClusterSyncProvider.class);

                    assertThat(lockProvider.getKeyPrefix()).isEqualTo("custom:lock:");
                    assertThat(syncProvider.getTopic()).isEqualTo("custom:sync:topic");
                });
    }

    private static JdbcTemplate createH2JdbcTemplate(String namePrefix) {
        String dbName = namePrefix + "_" + UUID.randomUUID().toString().replace("-", "");
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:" + dbName + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                ""
        );
        ds.setDriverClassName("org.h2.Driver");
        return new JdbcTemplate(ds);
    }

    static class SampleEchoJobBean {

        @LocalJob(name = "sampleEchoJob", manual = true, description = "企业演化测试手动回声任务")
        public JobResult execute() {
            return JobResult.success("echo-ok");
        }
    }
}
