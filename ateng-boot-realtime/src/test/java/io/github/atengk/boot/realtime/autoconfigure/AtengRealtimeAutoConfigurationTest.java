package io.github.atengk.boot.realtime.autoconfigure;

import io.github.atengk.boot.realtime.auth.RealtimeAuthHandshakeProvider;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicketAuthProvider;
import io.github.atengk.boot.realtime.auth.RealtimeStpLogicResolver;
import io.github.atengk.boot.realtime.auth.RealtimeTokenExtractor;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.SaTokenRealtimeAuthProvider;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterMetricsProvider;
import io.github.atengk.boot.realtime.cluster.RedissonClusterMetricsReporter;
import io.github.atengk.boot.realtime.cluster.RedissonRealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.StandaloneClusterMetricsProvider;
import io.github.atengk.boot.realtime.cluster.StandaloneRealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.satoken.RealtimeSaTokenListener;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.redisson.api.RMap;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 实时通信底座主自动装配测试
 *
 * @author Ateng
 * @since 2026-10-21
 */
@DisplayName("实时底座自动装配测试")
class AtengRealtimeAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengRealtimeAutoConfiguration.class));

    @Test
    @DisplayName("默认环境（无 RedissonClient）自动装配单机保底广播器")
    void testStandaloneFallbackByDefault() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(RealtimeClusterBroadcaster.class);
            RealtimeClusterBroadcaster broadcaster = context.getBean(RealtimeClusterBroadcaster.class);
            assertThat(broadcaster).isInstanceOf(StandaloneRealtimeClusterBroadcaster.class);
            assertThat(broadcaster.isClusterEnabled()).isFalse();

            assertThat(context).hasSingleBean(io.github.atengk.boot.realtime.group.RealtimeGroupManager.class);
            assertThat(context.getBean(io.github.atengk.boot.realtime.group.RealtimeGroupManager.class))
                    .isExactlyInstanceOf(io.github.atengk.boot.realtime.group.RealtimeGroupManager.class);
        });
    }

    @Test
    @DisplayName("存在 RedissonClient 且默认 AUTO 模式自动升级为 RedissonRealtimeClusterBroadcaster 与 RedissonClusterMetricsReporter")
    void testRedissonClusterAutoUpgrade() {
        runner.withUserConfiguration(MockRedissonConfiguration.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(RealtimeClusterBroadcaster.class);
                    RealtimeClusterBroadcaster broadcaster = context.getBean(RealtimeClusterBroadcaster.class);
                    assertThat(broadcaster).isInstanceOf(RedissonRealtimeClusterBroadcaster.class);
                    assertThat(broadcaster.isClusterEnabled()).isTrue();

                    assertThat(context).hasSingleBean(RealtimeClusterMetricsProvider.class);
                    RealtimeClusterMetricsProvider metricsProvider = context.getBean(RealtimeClusterMetricsProvider.class);
                    assertThat(metricsProvider).isInstanceOf(RedissonClusterMetricsReporter.class);

                    assertThat(context).hasSingleBean(io.github.atengk.boot.realtime.group.RealtimeGroupManager.class);
                    assertThat(context.getBean(io.github.atengk.boot.realtime.group.RealtimeGroupManager.class))
                            .isInstanceOf(io.github.atengk.boot.realtime.group.RedissonRealtimeGroupManager.class);

                    // 验证 SmartInitializingSingleton 确保接口声明返回类型的广播器依然作为监听器装配进 SessionManager
                    RealtimeSessionManager sessionManager = context.getBean(RealtimeSessionManager.class);
                    RedissonClient redisson = context.getBean(RedissonClient.class);
                    org.springframework.web.socket.WebSocketSession ws = mock(org.springframework.web.socket.WebSocketSession.class);
                    when(ws.isOpen()).thenReturn(true);
                    sessionManager.registerSession(RealtimeSession.ofWebSocket(SessionKey.of("auto-user-1", "web", "c1"), ws));
                    verify(redisson).getMap(eq("ateng:realtime:cluster:nodes:users:auto-user-1"), eq(org.redisson.client.codec.StringCodec.INSTANCE));
                });
    }

    @Test
    @DisplayName("存在 RedissonClient 但配置为 STANDALONE 模式时强制使用单机广播器与单机度量")
    void testRedissonStandaloneForced() {
        runner.withUserConfiguration(MockRedissonConfiguration.class)
                .withPropertyValues("ateng.boot.realtime.cluster-mode=standalone")
                .run(context -> {
                    assertThat(context).hasSingleBean(RealtimeClusterBroadcaster.class);
                    RealtimeClusterBroadcaster broadcaster = context.getBean(RealtimeClusterBroadcaster.class);
                    assertThat(broadcaster).isInstanceOf(StandaloneRealtimeClusterBroadcaster.class);
                    assertThat(broadcaster.isClusterEnabled()).isFalse();

                    assertThat(context).hasSingleBean(RealtimeClusterMetricsProvider.class);
                    RealtimeClusterMetricsProvider metricsProvider = context.getBean(RealtimeClusterMetricsProvider.class);
                    assertThat(metricsProvider).isInstanceOf(StandaloneClusterMetricsProvider.class);

                    assertThat(context).hasSingleBean(io.github.atengk.boot.realtime.group.RealtimeGroupManager.class);
                    assertThat(context.getBean(io.github.atengk.boot.realtime.group.RealtimeGroupManager.class))
                            .isExactlyInstanceOf(io.github.atengk.boot.realtime.group.RealtimeGroupManager.class);
                });
    }

    @Test
    @DisplayName("默认环境装配 RealtimeGracefulShutdownHandler 优雅停机生命周期管理器")
    void testGracefulShutdownHandlerDefaultEnabled() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(RealtimeGracefulShutdownHandler.class);
            RealtimeGracefulShutdownHandler handler = context.getBean(RealtimeGracefulShutdownHandler.class);
            assertThat(handler.getPhase()).isEqualTo(Integer.MAX_VALUE - 1000);
            assertThat(handler.isAutoStartup()).isTrue();
        });
    }

    @Test
    @DisplayName("配置 ateng.boot.realtime.shutdown.enabled=false 时不装配 RealtimeGracefulShutdownHandler")
    void testGracefulShutdownHandlerDisabled() {
        runner.withPropertyValues("ateng.boot.realtime.shutdown.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(RealtimeGracefulShutdownHandler.class);
                });
    }

    @Test
    @DisplayName("用户自定义覆盖 RealtimeGracefulShutdownHandler 满足 @ConditionalOnMissingBean")
    void testGracefulShutdownHandlerCustomOverride() {
        runner.withUserConfiguration(CustomShutdownConfiguration.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(RealtimeGracefulShutdownHandler.class);
                    assertThat(context.getBean(RealtimeGracefulShutdownHandler.class))
                            .isSameAs(context.getBean("customShutdownHandler"));
                });
    }

    @Test
    @DisplayName("用户自定义覆盖 realtimeClusterSessionListenerConfigurer 满足 @ConditionalOnMissingBean")
    void testCustomClusterSessionListenerConfigurerOverride() {
        runner.withUserConfiguration(MockRedissonConfiguration.class, CustomListenerConfigurerConfiguration.class)
                .run(context -> {
                    assertThat(context).hasBean("realtimeClusterSessionListenerConfigurer");
                    assertThat(context.getBean("realtimeClusterSessionListenerConfigurer"))
                            .isSameAs(CustomListenerConfigurerConfiguration.SENTINEL);
                });
    }

    @Test
    @DisplayName("默认自动装配 RealtimeTokenExtractor、RealtimeStpLogicResolver、RealtimeUserIdResolver 与 SaToken 组件")
    void testSaTokenMultiAccountBeansAutoConfigured() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(RealtimeTokenExtractor.class);
            assertThat(context).hasSingleBean(RealtimeStpLogicResolver.class);
            assertThat(context).hasSingleBean(RealtimeUserIdResolver.class);
            assertThat(context).hasSingleBean(SaTokenRealtimeAuthProvider.class);
            assertThat(context).hasSingleBean(RealtimeHandshakeTicketAuthProvider.class);
            assertThat(context.getBeansOfType(RealtimeAuthHandshakeProvider.class).values())
                    .hasSize(2)
                    .anyMatch(p -> p instanceof SaTokenRealtimeAuthProvider)
                    .anyMatch(p -> p instanceof RealtimeHandshakeTicketAuthProvider);
            assertThat(context).hasSingleBean(RealtimeSaTokenListener.class);
        });
    }

    @Test
    @DisplayName("用户自定义覆盖 RealtimeStpLogicResolver / RealtimeUserIdResolver / RealtimeTokenExtractor 满足 @ConditionalOnMissingBean")
    void testCustomAuthExtensionsOverride() {
        runner.withUserConfiguration(CustomAuthExtensionsConfiguration.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(RealtimeStpLogicResolver.class);
                    assertThat(context.getBean(RealtimeStpLogicResolver.class))
                            .isSameAs(CustomAuthExtensionsConfiguration.CUSTOM_LOGIC_RESOLVER);

                    assertThat(context).hasSingleBean(RealtimeUserIdResolver.class);
                    assertThat(context.getBean(RealtimeUserIdResolver.class))
                            .isSameAs(CustomAuthExtensionsConfiguration.CUSTOM_USER_ID_RESOLVER);

                    assertThat(context).hasSingleBean(RealtimeTokenExtractor.class);
                    assertThat(context.getBean(RealtimeTokenExtractor.class))
                            .isSameAs(CustomAuthExtensionsConfiguration.CUSTOM_EXTRACTOR);
                });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomAuthExtensionsConfiguration {
        static final RealtimeStpLogicResolver CUSTOM_LOGIC_RESOLVER = loginType -> null;
        static final RealtimeUserIdResolver CUSTOM_USER_ID_RESOLVER = (loginType, loginId) -> "custom-" + loginId;
        static final RealtimeTokenExtractor CUSTOM_EXTRACTOR = new RealtimeTokenExtractor(null);

        @Bean
        public RealtimeStpLogicResolver realtimeStpLogicResolver() {
            return CUSTOM_LOGIC_RESOLVER;
        }

        @Bean
        public RealtimeUserIdResolver realtimeUserIdResolver() {
            return CUSTOM_USER_ID_RESOLVER;
        }

        @Bean
        public RealtimeTokenExtractor realtimeTokenExtractor() {
            return CUSTOM_EXTRACTOR;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomListenerConfigurerConfiguration {
        static final org.springframework.beans.factory.SmartInitializingSingleton SENTINEL = () -> {};

        @Bean("realtimeClusterSessionListenerConfigurer")
        public org.springframework.beans.factory.SmartInitializingSingleton realtimeClusterSessionListenerConfigurer() {
            return SENTINEL;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomShutdownConfiguration {
        @Bean
        public RealtimeGracefulShutdownHandler customShutdownHandler() {
            return mock(RealtimeGracefulShutdownHandler.class);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class MockRedissonConfiguration {
        @Bean
        @SuppressWarnings("unchecked")
        public RedissonClient mockRedissonClient() {
            RedissonClient client = mock(RedissonClient.class);
            RTopic topic = mock(RTopic.class);
            when(client.getTopic(anyString(), eq(org.redisson.client.codec.StringCodec.INSTANCE))).thenReturn(topic);
            RMap<String, String> map = mock(RMap.class);
            when(client.<String, String>getMap(anyString(), any(org.redisson.client.codec.Codec.class))).thenReturn(map);
            org.redisson.api.RSet<String> set = mock(org.redisson.api.RSet.class);
            when(client.<String>getSet(anyString(), any(org.redisson.client.codec.Codec.class))).thenReturn(set);
            org.redisson.api.RScoredSortedSet<String> scoredSet = mock(org.redisson.api.RScoredSortedSet.class);
            when(client.<String>getScoredSortedSet(anyString(), any(org.redisson.client.codec.Codec.class))).thenReturn(scoredSet);
            return client;
        }
    }
}
