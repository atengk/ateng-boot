package io.github.atengk.boot.webhook.autoconfigure;

import io.github.atengk.boot.webhook.core.WebhookJsonSerializer;
import io.github.atengk.boot.webhook.core.WebhookSigner;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.properties.WebhookProperties;
import io.github.atengk.boot.webhook.security.WebhookSafeApacheDnsResolver;
import io.github.atengk.boot.webhook.security.WebhookSecurityPolicy;
import io.github.atengk.boot.webhook.spi.WebhookDnsResolver;
import io.github.atengk.boot.webhook.spi.WebhookHostAddressValidator;
import io.github.atengk.boot.webhook.spi.WebhookHttpClientCustomizer;
import io.github.atengk.boot.webhook.template.WebhookTemplate;
import io.github.atengk.boot.webhook.transport.WebhookHttpTransport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.net.InetAddress;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link AtengWebhookAutoConfiguration} 自动装配、依赖隔离与错误码号段单元测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class AtengWebhookAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengWebhookAutoConfiguration.class));

    @Test
    @DisplayName("默认自动装配全部核心与安全组件且支持 enabled=false 完全关闭")
    void shouldAutoConfigureByDefaultAndDisableWhenPropertyFalse() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(WebhookProperties.class);
            assertThat(context).hasSingleBean(WebhookDnsResolver.class);
            assertThat(context).hasSingleBean(WebhookHostAddressValidator.class);
            assertThat(context).hasSingleBean(WebhookSecurityPolicy.class);
            assertThat(context).hasSingleBean(WebhookSafeApacheDnsResolver.class);
            assertThat(context).hasSingleBean(WebhookJsonSerializer.class);
            assertThat(context).hasSingleBean(WebhookSigner.class);
            assertThat(context).hasSingleBean(WebhookHttpTransport.class);
            assertThat(context).hasSingleBean(WebhookTemplate.class);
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
                    assertThat(context).doesNotHaveBean(WebhookHttpTransport.class);
                    assertThat(context).doesNotHaveBean(WebhookTemplate.class);
                });
    }

    @Test
    @DisplayName("支持自定义安全 SPI 与定制器覆盖，并在非法安全或代理配置时启动 Fail-Fast")
    void shouldHonorConditionalOnMissingBeanAndFailFastOnInvalidConfig() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);
        WebhookSigner customSigner = new WebhookSigner(fixedClock);
        WebhookDnsResolver customDns = host -> new InetAddress[]{InetAddress.getByAddress(host, new byte[]{93, (byte) 184, (byte) 216, 34})};
        WebhookHostAddressValidator customValidator = (host, address) -> true;
        AtomicBoolean customized = new AtomicBoolean(false);
        WebhookHttpClientCustomizer customizer = (clientBuilder, cmBuilder) -> customized.set(true);

        contextRunner
                .withBean("customWebhookSigner", WebhookSigner.class, () -> customSigner)
                .withBean("customWebhookDns", WebhookDnsResolver.class, () -> customDns)
                .withBean("customWebhookValidator", WebhookHostAddressValidator.class, () -> customValidator)
                .withBean("customHttpClientCustomizer", WebhookHttpClientCustomizer.class, () -> customizer)
                .run(context -> {
                    assertThat(context).hasSingleBean(WebhookSigner.class);
                    assertThat(context.getBean(WebhookSigner.class)).isSameAs(customSigner);
                    assertThat(context.getBean(WebhookDnsResolver.class)).isSameAs(customDns);
                    assertThat(context.getBean(WebhookHostAddressValidator.class)).isSameAs(customValidator);
                    assertThat(customized.get()).isTrue();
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
}
