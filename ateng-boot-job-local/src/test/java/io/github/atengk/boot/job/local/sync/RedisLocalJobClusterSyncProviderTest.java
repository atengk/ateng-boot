package io.github.atengk.boot.job.local.sync;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.job.local.config.AtengJobLocalAutoConfiguration;
import io.github.atengk.boot.job.local.enums.ClusterSyncType;
import io.github.atengk.boot.job.local.enums.LocalJobSyncEventType;
import io.github.atengk.boot.job.local.event.JobClusterSyncEvent;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.Subscription;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link RedisLocalJobClusterSyncProvider} 与集群同步自动装配单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
@DisplayName("RedisLocalJobClusterSyncProvider 与自动装配测试")
class RedisLocalJobClusterSyncProviderTest {

    @Test
    @DisplayName("发布消息序列化、默认频道与 <hostname>:<8位UUID> 防碰撞节点标识校验")
    void testPublishAndDefaultNodeId() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        JobLocalProperties.ClusterSyncProperties syncProps = new JobLocalProperties.ClusterSyncProperties();
        syncProps.setEnabled(true);

        List<Object> publishedEvents = new CopyOnWriteArrayList<>();
        RedisLocalJobClusterSyncProvider provider1 = new RedisLocalJobClusterSyncProvider(
                redisTemplate, syncProps, publishedEvents::add);
        RedisLocalJobClusterSyncProvider provider2 = new RedisLocalJobClusterSyncProvider(
                redisTemplate, syncProps, null);

        assertThat(provider1.isEnabled()).isTrue();
        assertThat(provider1.getProviderName()).isEqualTo("REDIS");
        assertThat(provider1.getTopic()).isEqualTo("ateng:job:local:sync");
        assertThat(provider1.getNodeId()).contains(":");
        // 同宿主机连续实例化亦具备唯一随机后缀，避免自过滤吞掉邻居消息
        assertThat(provider1.getNodeId()).isNotEqualTo(provider2.getNodeId());

        LocalJobSyncMessage message = LocalJobSyncMessage.ofUpdateCron(provider1.getNodeId(), "syncCronJob", "0 0 3 * * ?");
        provider1.publish(message);

        verify(redisTemplate).convertAndSend(eq("ateng:job:local:sync"), anyString());
    }

    @Test
    @DisplayName("发布遇到 Redis 异常时转译为 BusinessException 并 100% 保留原始 cause 链")
    void testPublishExceptionTranslationPreservesCause() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        RuntimeException rootCause = new RuntimeException("Redis broker unreachable");
        when(redisTemplate.convertAndSend(anyString(), anyString())).thenThrow(rootCause);

        JobLocalProperties.ClusterSyncProperties syncProps = new JobLocalProperties.ClusterSyncProperties();
        syncProps.setEnabled(true);
        syncProps.setNodeId("node-pub-1");

        RedisLocalJobClusterSyncProvider provider = new RedisLocalJobClusterSyncProvider(redisTemplate, syncProps, null);
        LocalJobSyncMessage message = LocalJobSyncMessage.ofPause("node-pub-1", "orderSyncJob");

        assertThatThrownBy(() -> provider.publish(message))
                .isInstanceOf(BusinessException.class)
                .hasCause(rootCause);
    }

    @Test
    @DisplayName("消费消息支持自过滤、正常回调转发、以及畸形 JSON 与回调异常安全隔离不中断监听")
    void testOnMessageFilteringAndIsolation() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        JobLocalProperties.ClusterSyncProperties syncProps = new JobLocalProperties.ClusterSyncProperties();
        syncProps.setEnabled(true);
        syncProps.setNodeId("node-local-A");

        List<Object> syncEvents = new CopyOnWriteArrayList<>();
        RedisLocalJobClusterSyncProvider provider = new RedisLocalJobClusterSyncProvider(
                redisTemplate, syncProps, syncEvents::add);

        List<LocalJobSyncMessage> received = new CopyOnWriteArrayList<>();
        provider.subscribe(msg -> {
            if ("throwJob".equals(msg.getJobName())) {
                throw new IllegalStateException("Listener failure");
            }
            received.add(msg);
        });

        // 1. 本节点自身发出的广播被过滤
        LocalJobSyncMessage selfMsg = LocalJobSyncMessage.ofPause("node-local-A", "jobSelf");
        provider.onMessage(new DefaultMessage(
                "ateng:job:local:sync".getBytes(StandardCharsets.UTF_8),
                JsonUtil.toJsonString(selfMsg).getBytes(StandardCharsets.UTF_8)), null);
        assertThat(received).isEmpty();
        assertThat(syncEvents).anySatisfy(e -> {
            assertThat(e).isInstanceOf(JobClusterSyncEvent.class);
            JobClusterSyncEvent syncEvent = (JobClusterSyncEvent) e;
            assertThat(syncEvent.getDirection()).isEqualTo("RECEIVE");
            assertThat(syncEvent.getOutcome()).isEqualTo("IGNORED");
        });

        // 2. 畸形 JSON 报文不抛未捕获异常中断监听线程
        provider.onMessage(new DefaultMessage(
                "ateng:job:local:sync".getBytes(StandardCharsets.UTF_8),
                "{bad-json-payload".getBytes(StandardCharsets.UTF_8)), null);
        assertThat(syncEvents).anySatisfy(e -> {
            JobClusterSyncEvent syncEvent = (JobClusterSyncEvent) e;
            assertThat(syncEvent.getDirection()).isEqualTo("RECEIVE");
            assertThat(syncEvent.getOutcome()).isEqualTo("FAILED");
        });

        // 3. 回调异常同样被安全隔离，不影响后续合法消息消费
        LocalJobSyncMessage throwingMsg = LocalJobSyncMessage.ofResume("node-remote-B", "throwJob");
        provider.onMessage(new DefaultMessage(
                "ateng:job:local:sync".getBytes(StandardCharsets.UTF_8),
                JsonUtil.toJsonString(throwingMsg).getBytes(StandardCharsets.UTF_8)), null);

        LocalJobSyncMessage validMsg = LocalJobSyncMessage.ofUpdateFixedRate(
                "node-remote-B", "validJob", Duration.ofSeconds(15));
        provider.onMessage(new DefaultMessage(
                "ateng:job:local:sync".getBytes(StandardCharsets.UTF_8),
                JsonUtil.toJsonString(validMsg).getBytes(StandardCharsets.UTF_8)), null);

        assertThat(received).singleElement().satisfies(msg -> {
            assertThat(msg.getEventType()).isEqualTo(LocalJobSyncEventType.UPDATE_FIXED_RATE);
            assertThat(msg.getJobName()).isEqualTo("validJob");
            assertThat(msg.getFixedRateMillis()).isEqualTo(15000L);
        });
    }

    @Test
    @DisplayName("自动装配开关矩阵：默认关闭装配 Noop；AUTO 缺依赖降级 Noop；NONE 强制关闭；REDIS 缺依赖 Fail-Fast；REDIS 齐全正常装配")
    void testClusterSyncAutoConfigurationMatrix() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengJobLocalAutoConfiguration.class));

        // 1. 默认配置（enabled=false）：装配 Noop，不创建 RedisMessageListenerContainer
        runner.withUserConfiguration(MockRedisInfraConfig.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(LocalJobClusterSyncProvider.class);
                    LocalJobClusterSyncProvider provider = context.getBean(LocalJobClusterSyncProvider.class);
                    assertThat(provider).isInstanceOf(NoopLocalJobClusterSyncProvider.class);
                    assertThat(provider.isEnabled()).isFalse();
                    assertThat(context).doesNotHaveBean(RedisMessageListenerContainer.class);
                    assertThat(context.getBean(JobLocalProperties.class).getClusterSync().isVerifyFromRepository()).isTrue();
                });

        // 2. enabled=true & type=NONE（即便 Redis Bean 齐全）：仍强制装配 Noop
        runner.withUserConfiguration(MockRedisInfraConfig.class)
                .withPropertyValues(
                        "ateng.boot.job.local.cluster-sync.enabled=true",
                        "ateng.boot.job.local.cluster-sync.type=NONE"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(LocalJobClusterSyncProvider.class))
                            .isInstanceOf(NoopLocalJobClusterSyncProvider.class);
                    assertThat(context).doesNotHaveBean(RedisMessageListenerContainer.class);
                });

        // 3. enabled=true & type=AUTO 缺少 Redis Bean：平滑降级 Noop
        runner.withPropertyValues(
                        "ateng.boot.job.local.cluster-sync.enabled=true",
                        "ateng.boot.job.local.cluster-sync.type=AUTO"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(LocalJobClusterSyncProvider.class))
                            .isInstanceOf(NoopLocalJobClusterSyncProvider.class);
                    assertThat(context).doesNotHaveBean(RedisMessageListenerContainer.class);
                });

        // 4. enabled=true & type=REDIS 缺少 Redis Bean：启动期 Fail-Fast 报错
        runner.withPropertyValues(
                        "ateng.boot.job.local.cluster-sync.enabled=true",
                        "ateng.boot.job.local.cluster-sync.type=REDIS"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class);
                });

        // 5. enabled=true & type=REDIS 类路径缺失 StringRedisTemplate：同样 Fail-Fast
        runner.withClassLoader(new FilteredClassLoader(StringRedisTemplate.class))
                .withPropertyValues(
                        "ateng.boot.job.local.cluster-sync.enabled=true",
                        "ateng.boot.job.local.cluster-sync.type=REDIS"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class);
                });

        // 6. enabled=true & type=REDIS 且 Redis 依赖齐全：正常装配 RedisLocalJobClusterSyncProvider 与监听容器
        runner.withUserConfiguration(MockRedisInfraConfig.class)
                .withPropertyValues(
                        "ateng.boot.job.local.cluster-sync.enabled=true",
                        "ateng.boot.job.local.cluster-sync.type=REDIS",
                        "ateng.boot.job.local.cluster-sync.topic=custom:job:sync",
                        "ateng.boot.job.local.cluster-sync.node-id=pod-sync-01"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    LocalJobClusterSyncProvider provider = context.getBean(LocalJobClusterSyncProvider.class);
                    assertThat(provider).isInstanceOf(RedisLocalJobClusterSyncProvider.class);
                    assertThat(provider.isEnabled()).isTrue();
                    assertThat(provider.getTopic()).isEqualTo("custom:job:sync");
                    assertThat(provider.getNodeId()).isEqualTo("pod-sync-01");
                    assertThat(context).hasBean("localJobClusterSyncRedisMessageListenerContainer");
                    assertThat(context.getBean(JobLocalProperties.class).getClusterSync().getType())
                            .isEqualTo(ClusterSyncType.REDIS);
                });

        // 7. enabled=true & type=REDIS 仅存在 StringRedisTemplate 而缺失 RedisConnectionFactory：启动期 Fail-Fast
        runner.withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .withPropertyValues(
                        "ateng.boot.job.local.cluster-sync.enabled=true",
                        "ateng.boot.job.local.cluster-sync.type=REDIS"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class);
                });

        // 8. enabled=true & type=REDIS 且 RedisConnectionFactory.getConnection() 抛异常：监听容器 Fail-Open 不阻断应用启动
        runner.withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .withBean(RedisConnectionFactory.class, () -> {
                    RedisConnectionFactory brokenFactory = mock(RedisConnectionFactory.class);
                    when(brokenFactory.getConnection()).thenThrow(new IllegalStateException("Simulated Redis connection refused"));
                    return brokenFactory;
                })
                .withPropertyValues(
                        "ateng.boot.job.local.cluster-sync.enabled=true",
                        "ateng.boot.job.local.cluster-sync.type=REDIS"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(LocalJobClusterSyncProvider.class))
                            .isInstanceOf(RedisLocalJobClusterSyncProvider.class);
                    assertThat(context).hasBean("localJobClusterSyncRedisMessageListenerContainer");
                });
    }

    @Configuration
    static class MockRedisInfraConfig {

        @Bean
        public StringRedisTemplate stringRedisTemplate() {
            return mock(StringRedisTemplate.class);
        }

        @Bean
        public RedisConnectionFactory redisConnectionFactory() {
            RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
            RedisConnection connection = mock(RedisConnection.class);
            Subscription subscription = mock(Subscription.class);
            when(subscription.isAlive()).thenReturn(true);
            when(connection.isSubscribed()).thenReturn(true);
            when(connection.getSubscription()).thenReturn(subscription);
            when(factory.getConnection()).thenReturn(connection);
            return factory;
        }
    }
}
