package io.github.atengk.boot.wechat.mp;

import com.sun.net.httpserver.HttpServer;
import io.github.atengk.boot.wechat.mp.autoconfigure.AtengWechatMpAutoConfiguration;
import io.github.atengk.boot.wechat.mp.metrics.WechatMpMetrics;
import io.github.atengk.boot.wechat.mp.metrics.WechatMpMetricsRecorder;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.registry.LocalWechatMpConfigEvictBroadcaster;
import io.github.atengk.boot.wechat.mp.registry.RedisWechatMpConfigEvictBroadcaster;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigEvictBroadcaster;
import io.github.atengk.boot.wechat.mp.spi.WechatMpConfigProvider;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.Subscription;
import org.springframework.data.redis.connection.SubscriptionListener;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 可选 Redis Pub/Sub 集群驱逐装配与低基数 Micrometer 指标自动装配单元测试
 *
 * @author Ateng
 * @since 2026-12-24
 */
@DisplayName("WechatMp 集群广播与低基数 Micrometer 指标装配测试")
class WechatMpMetricsAndClusterAutoConfigurationTest {

    private static final Set<String> ALLOWED_TAG_KEYS = Set.of("operation", "outcome", "app_source");

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengWechatMpAutoConfiguration.class));

    private HttpServer mockServer;

    @AfterEach
    void tearDown() {
        if (mockServer != null) {
            mockServer.stop(0);
            mockServer = null;
        }
    }

    @Test
    @DisplayName("无 Redis 或关闭 evict-pub-sub-enabled 时装配本地广播器，开启 Redis 时装配集群监听容器")
    void clusterBroadcasterAutoConfiguration() {
        contextRunner.run(ctx -> {
            assertThat(ctx).hasSingleBean(LocalWechatMpConfigEvictBroadcaster.class);
            assertThat(ctx).doesNotHaveBean("wechatMpEvictRedisMessageListenerContainer");
        });

        contextRunner
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .withBean(RedisConnectionFactory.class, WechatMpMetricsAndClusterAutoConfigurationTest::mockSubscribableConnectionFactory)
                .withPropertyValues("ateng.boot.wechat.mp.registry.evict-pub-sub-enabled=false")
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(LocalWechatMpConfigEvictBroadcaster.class);
                    assertThat(ctx).doesNotHaveBean(RedisWechatMpConfigEvictBroadcaster.class);
                    assertThat(ctx).doesNotHaveBean("wechatMpEvictRedisMessageListenerContainer");
                });

        contextRunner
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .withBean(RedisConnectionFactory.class, WechatMpMetricsAndClusterAutoConfigurationTest::mockSubscribableConnectionFactory)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(RedisWechatMpConfigEvictBroadcaster.class);
                    assertThat(ctx).hasSingleBean(WechatMpConfigEvictBroadcaster.class);
                    assertThat(ctx).hasBean("wechatMpEvictRedisMessageListenerContainer");
                });
    }

    private static RedisConnectionFactory mockSubscribableConnectionFactory() {
        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
        RedisConnection mockConnection = mock(RedisConnection.class);
        Subscription mockSubscription = mock(Subscription.class);
        when(connectionFactory.getConnection()).thenReturn(mockConnection);
        when(mockConnection.getSubscription()).thenReturn(mockSubscription);
        doAnswer(inv -> {
            Object listener = inv.getArgument(0);
            if (listener instanceof SubscriptionListener subListener) {
                for (int i = 1; i < inv.getArguments().length; i++) {
                    Object arg = inv.getArgument(i);
                    if (arg instanceof byte[] channel) {
                        subListener.onChannelSubscribed(channel, 1L);
                    } else if (arg instanceof byte[][] channels) {
                        for (byte[] channel : channels) {
                            subListener.onChannelSubscribed(channel, 1L);
                        }
                    }
                }
            }
            return null;
        }).when(mockConnection).subscribe(any(), any());
        return connectionFactory;
    }

    @Test
    @DisplayName("无 MeterRegistry 时退避为 NOOP，存在 MeterRegistry 时仅暴露低基数 Tag")
    void micrometerMetricsLowCardinality() throws Exception {
        mockServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockServer.createContext("/sns/jscode2session", exchange -> {
            byte[] body = "{\"openid\":\"sensitive-openid-999\",\"session_key\":\"sk-1\"}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        mockServer.start();
        String baseUrl = "http://127.0.0.1:" + mockServer.getAddress().getPort();

        contextRunner.run(ctx -> {
            assertThat(ctx).hasSingleBean(WechatMpMetricsRecorder.class);
            assertThat(ctx.getBean(WechatMpMetricsRecorder.class)).isSameAs(WechatMpMetricsRecorder.NOOP);
        });

        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        WechatMpConfigProvider provider = key -> "tenant-dyn".equals(key)
                ? Optional.of(WechatMpAppConfig.of("tenant-dyn", "dyn-appid-888", "dyn-secret"))
                : Optional.empty();

        contextRunner
                .withBean(MeterRegistry.class, () -> registry)
                .withBean(WechatMpConfigProvider.class, () -> provider)
                .withPropertyValues(
                        "ateng.boot.wechat.mp.api-base-url=" + baseUrl,
                        "ateng.boot.wechat.mp.default-app-key=static-app",
                        "ateng.boot.wechat.mp.apps.static-app.app-id=static-appid-777",
                        "ateng.boot.wechat.mp.apps.static-app.app-secret=static-secret"
                )
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(WechatMpMetrics.class);
                    WechatMpTemplate template = ctx.getBean(WechatMpTemplate.class);
                    template.code2Session("js-static");
                    template.code2Session("tenant-dyn", "js-dyn");

                    assertThat(registry.getMeters()).isNotEmpty();
                    for (Meter meter : registry.getMeters()) {
                        for (Tag tag : meter.getId().getTags()) {
                            assertThat(ALLOWED_TAG_KEYS).contains(tag.getKey());
                            assertThat(tag.getValue())
                                    .doesNotContain("static-appid-777")
                                    .doesNotContain("dyn-appid-888")
                                    .doesNotContain("sensitive-openid-999")
                                    .doesNotContain("tenant-dyn")
                                    .doesNotContain("static-app");
                        }
                    }
                    assertThat(registry.find(WechatMpMetrics.METRIC_REQUESTS)
                            .tag("operation", "code2Session")
                            .tag("outcome", "success")
                            .tag("app_source", "static").counter()).isNotNull();
                    assertThat(registry.find(WechatMpMetrics.METRIC_REQUESTS)
                            .tag("operation", "code2Session")
                            .tag("outcome", "success")
                            .tag("app_source", "dynamic").counter()).isNotNull();
                });
    }
}
