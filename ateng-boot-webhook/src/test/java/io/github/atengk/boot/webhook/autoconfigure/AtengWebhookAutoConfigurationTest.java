package io.github.atengk.boot.webhook.autoconfigure;

import io.github.atengk.boot.webhook.core.WebhookJsonSerializer;
import io.github.atengk.boot.webhook.core.WebhookSigner;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.metrics.WebhookMetrics;
import io.github.atengk.boot.webhook.metrics.WebhookMetricsRecorder;
import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;
import io.github.atengk.boot.webhook.model.WebhookEndpoint;
import io.github.atengk.boot.webhook.model.WebhookEventEnvelope;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import io.github.atengk.boot.webhook.retry.WebhookBackoffCalculator;
import io.github.atengk.boot.webhook.security.WebhookSafeApacheDnsResolver;
import io.github.atengk.boot.webhook.security.WebhookSecurityPolicy;
import io.github.atengk.boot.webhook.spi.WebhookDeadLetterHandler;
import io.github.atengk.boot.webhook.spi.WebhookDeliveryListener;
import io.github.atengk.boot.webhook.spi.WebhookDnsResolver;
import io.github.atengk.boot.webhook.spi.WebhookHostAddressValidator;
import io.github.atengk.boot.webhook.spi.WebhookHttpClientCustomizer;
import io.github.atengk.boot.webhook.spi.WebhookRetryPolicy;
import io.github.atengk.boot.webhook.template.WebhookTemplate;
import io.github.atengk.boot.webhook.transport.WebhookHttpTransport;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AtengWebhookAutoConfiguration} 自动装配、依赖隔离、Micrometer 双态与错误码号段单元测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class AtengWebhookAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengWebhookAutoConfiguration.class));

    @Test
    @DisplayName("默认自动装配全部核心、安全与退避死信 SPI 组件且支持 enabled=false 完全关闭")
    void shouldAutoConfigureByDefaultAndDisableWhenPropertyFalse() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(WebhookProperties.class);
            assertThat(context).hasSingleBean(WebhookDnsResolver.class);
            assertThat(context).hasSingleBean(WebhookHostAddressValidator.class);
            assertThat(context).hasSingleBean(WebhookSecurityPolicy.class);
            assertThat(context).hasSingleBean(WebhookSafeApacheDnsResolver.class);
            assertThat(context).hasSingleBean(WebhookJsonSerializer.class);
            assertThat(context).hasSingleBean(WebhookSigner.class);
            assertThat(context).hasSingleBean(WebhookBackoffCalculator.class);
            assertThat(context).hasSingleBean(WebhookRetryPolicy.class);
            assertThat(context).hasSingleBean(WebhookDeadLetterHandler.class);
            assertThat(context).hasSingleBean(WebhookHttpTransport.class);
            assertThat(context).hasSingleBean(WebhookTemplate.class);
            assertThat(context).doesNotHaveBean(WebhookMetricsRecorder.class);
        });

        contextRunner
                .withPropertyValues("ateng.boot.webhook.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(WebhookProperties.class);
                    assertThat(context).doesNotHaveBean(WebhookDnsResolver.class);
                    assertThat(context).doesNotHaveBean(WebhookHostAddressValidator.class);
                    assertThat(context).doesNotHaveBean(WebhookSecurityPolicy.class);
                    assertThat(context).doesNotHaveBean(WebhookSafeApacheDnsResolver.class);
                    assertThat(context).doesNotHaveBean(WebhookJsonSerializer.class);
                    assertThat(context).doesNotHaveBean(WebhookSigner.class);
                    assertThat(context).doesNotHaveBean(WebhookBackoffCalculator.class);
                    assertThat(context).doesNotHaveBean(WebhookRetryPolicy.class);
                    assertThat(context).doesNotHaveBean(WebhookDeadLetterHandler.class);
                    assertThat(context).doesNotHaveBean(WebhookHttpTransport.class);
                    assertThat(context).doesNotHaveBean(WebhookTemplate.class);
                });
    }

    @Test
    @DisplayName("支持自定义安全/重试/死信/@Order 监听器 SPI 覆盖，并在非法配置时启动 Fail-Fast")
    void shouldHonorConditionalOnMissingBeanOrderedListenersAndFailFastOnInvalidConfig() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);
        WebhookSigner customSigner = new WebhookSigner(fixedClock);
        WebhookDnsResolver customDns = host -> new InetAddress[]{InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})};
        WebhookHostAddressValidator customValidator = (host, address) -> true;
        WebhookBackoffCalculator customCalculator = new WebhookBackoffCalculator(new WebhookProperties(), fixedClock);
        WebhookRetryPolicy customRetryPolicy = (category, httpStatus) -> false;
        WebhookDeadLetterHandler customDlqHandler = deadLetter -> {
        };
        AtomicBoolean customized = new AtomicBoolean(false);
        WebhookHttpClientCustomizer customizer = (clientBuilder, cmBuilder) -> customized.set(true);

        contextRunner
                .withUserConfiguration(OrderedListenerConfig.class)
                .withBean("customWebhookSigner", WebhookSigner.class, () -> customSigner)
                .withBean("customWebhookDns", WebhookDnsResolver.class, () -> customDns)
                .withBean("customWebhookValidator", WebhookHostAddressValidator.class, () -> customValidator)
                .withBean("customBackoffCalculator", WebhookBackoffCalculator.class, () -> customCalculator)
                .withBean("customRetryPolicy", WebhookRetryPolicy.class, () -> customRetryPolicy)
                .withBean("customDeadLetterHandler", WebhookDeadLetterHandler.class, () -> customDlqHandler)
                .withBean("customHttpClientCustomizer", WebhookHttpClientCustomizer.class, () -> customizer)
                .run(context -> {
                    assertThat(context).hasSingleBean(WebhookSigner.class);
                    assertThat(context.getBean(WebhookSigner.class)).isSameAs(customSigner);
                    assertThat(context.getBean(WebhookDnsResolver.class)).isSameAs(customDns);
                    assertThat(context.getBean(WebhookHostAddressValidator.class)).isSameAs(customValidator);
                    assertThat(context.getBean(WebhookBackoffCalculator.class)).isSameAs(customCalculator);
                    assertThat(context.getBean(WebhookRetryPolicy.class)).isSameAs(customRetryPolicy);
                    assertThat(context.getBean(WebhookDeadLetterHandler.class)).isSameAs(customDlqHandler);
                    assertThat(customized.get()).isTrue();

                    WebhookTemplate template = context.getBean(WebhookTemplate.class);
                    assertThat(template.getBackoffCalculator()).isSameAs(customCalculator);
                    OrderedListenerRecorder recorder = context.getBean(OrderedListenerRecorder.class);
                    template.deliver(WebhookEndpoint.of("http://127.0.0.1:1/bad", "whsec_ord"),
                            WebhookEventEnvelope.of("test.order", "ok"));
                    assertThat(recorder.invocations).containsExactly("order-1", "order-2");
                });

        contextRunner
                .withPropertyValues(
                        "ateng.boot.webhook.pool.max-connections=10",
                        "ateng.boot.webhook.pool.max-per-route=20")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("ateng.boot.webhook.security.allowed-ports[0]=70000")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("ateng.boot.webhook.security.allowed-hosts[0]=https://hooks.example.com")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("ateng.boot.webhook.proxy.enabled=true")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("ateng.boot.webhook.retry.max-attempts=0")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("ateng.boot.webhook.retry.multiplier=0.5")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("ateng.boot.webhook.retry.schedule[0]=-5s")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("ateng.boot.webhook.batch.max-endpoints=0")
                .run(context -> assertThat(context).hasFailed());

        contextRunner
                .withPropertyValues("ateng.boot.webhook.batch.max-concurrency=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    @DisplayName("Micrometer 存在与缺失双态装配：注册低基数枚举指标且类路径缺失时零报错")
    void shouldHandleMicrometerPresentAndAbsentGracefullyWithLowCardinalityTags() {
        // 1. 存在 MeterRegistry 时自动注册 WebhookMetrics 并上报严格低基数 Tag 指标
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        contextRunner
                .withBean(MeterRegistry.class, () -> meterRegistry)
                .withPropertyValues(
                        "ateng.boot.webhook.security.http-allowed-hosts[0]=127.0.0.1",
                        "ateng.boot.webhook.security.private-address-allowed-hosts[0]=127.0.0.1")
                .run(context -> {
                    assertThat(context).hasSingleBean(WebhookMetrics.class);
                    assertThat(context).hasSingleBean(WebhookMetricsRecorder.class);

                    WebhookTemplate template = context.getBean(WebhookTemplate.class);
                    try (MockWebServer server = new MockWebServer()) {
                        server.start(InetAddress.getLoopbackAddress(), 0);
                        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));
                        server.enqueue(new MockResponse().setResponseCode(400).setBody("bad"));

                        WebhookEndpoint ep = WebhookEndpoint.builder()
                                .endpointId("ep-metrics-1")
                                .url("http://127.0.0.1:" + server.getPort() + "/metrics/hook?token=secret")
                                .secret("whsec_metrics_secret")
                                .build();
                        WebhookEventEnvelope<String> evt = WebhookEventEnvelope.<String>builder()
                                .eventType("metrics.test")
                                .tenantId("tenant-high-cardinality")
                                .data("ok")
                                .build();

                        template.deliver(ep, evt);
                        template.deliver(ep, evt);
                    }

                    Counter successCounter = meterRegistry.find(WebhookMetrics.DELIVERIES_METRIC)
                            .tag(WebhookMetrics.TAG_STATUS, "SUCCESS")
                            .tag(WebhookMetrics.TAG_FAILURE_CATEGORY, "NONE")
                            .counter();
                    assertThat(successCounter).isNotNull();
                    assertThat(successCounter.count()).isEqualTo(1.0d);

                    Counter dlqCounter = meterRegistry.find(WebhookMetrics.DELIVERIES_METRIC)
                            .tag(WebhookMetrics.TAG_STATUS, "DEAD_LETTERED")
                            .tag(WebhookMetrics.TAG_FAILURE_CATEGORY, "CLIENT_ERROR")
                            .counter();
                    assertThat(dlqCounter).isNotNull();
                    assertThat(dlqCounter.count()).isEqualTo(1.0d);

                    Timer timer = meterRegistry.find(WebhookMetrics.DELIVERY_DURATION_METRIC)
                            .tag(WebhookMetrics.TAG_STATUS, "SUCCESS")
                            .tag(WebhookMetrics.TAG_FAILURE_CATEGORY, "NONE")
                            .timer();
                    assertThat(timer).isNotNull();
                    assertThat(timer.count()).isEqualTo(1L);

                    for (Meter meter : meterRegistry.getMeters()) {
                        assertThat(meter.getId().getTags())
                                .extracting(Tag::getKey)
                                .containsExactlyInAnyOrder(
                                        WebhookMetrics.TAG_STATUS,
                                        WebhookMetrics.TAG_FAILURE_CATEGORY);
                    }
                });

        // 2. metrics.enabled=false 时关闭指标 Bean 注册
        contextRunner
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues("ateng.boot.webhook.metrics.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(WebhookMetricsRecorder.class);
                });

        // 3. 类路径缺失 MeterRegistry 时绝不抛 NoClassDefFoundError
        contextRunner
                .withClassLoader(new FilteredClassLoader(MeterRegistry.class))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(WebhookTemplate.class);
                    assertThat(context).doesNotHaveBean(WebhookMetricsRecorder.class);
                });
    }

    @Test
    @DisplayName("错误码号段 64001~64020 唯一连续且类路径无 ateng-boot-http 与 spring-web 污染")
    void shouldEnforceUniqueResultCodeSegmentAndCleanClasspath() {
        Set<Integer> seenCodes = new HashSet<>();
        for (WebhookResultCode value : WebhookResultCode.values()) {
            assertThat(value.getCode()).isBetween(64001, 64020);
            assertThat(seenCodes.add(value.getCode())).isTrue();
            assertThat(value.getMsg()).isNotBlank();
        }

        assertThatThrownBy(() -> Class.forName("io.github.atengk.boot.http.template.HttpTemplate"))
                .isInstanceOf(ClassNotFoundException.class);
        assertThatThrownBy(() -> Class.forName("org.springframework.web.client.RestClient"))
                .isInstanceOf(ClassNotFoundException.class);
    }

    private static final class OrderedListenerRecorder {
        private final List<String> invocations = new ArrayList<>();
    }

    @Configuration(proxyBeanMethods = false)
    static class OrderedListenerConfig {

        @Bean
        OrderedListenerRecorder orderedListenerRecorder() {
            return new OrderedListenerRecorder();
        }

        @Bean
        @Order(200)
        WebhookDeliveryListener secondListener(OrderedListenerRecorder recorder) {
            return (WebhookDeliveryResult result) -> recorder.invocations.add("order-2");
        }

        @Bean
        @Order(100)
        WebhookDeliveryListener firstListener(OrderedListenerRecorder recorder) {
            return (WebhookDeliveryResult result) -> recorder.invocations.add("order-1");
        }
    }
}
