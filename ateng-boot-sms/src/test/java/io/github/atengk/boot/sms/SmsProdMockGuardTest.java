package io.github.atengk.boot.sms;

import io.github.atengk.boot.sms.config.AtengSmsAutoConfiguration;
import io.github.atengk.boot.sms.model.SmsChannel;
import io.github.atengk.boot.sms.model.SmsSupplier;
import io.github.atengk.boot.sms.provider.MockSmsProvider;
import io.github.atengk.boot.sms.registry.SmsChannelProvider;
import io.github.atengk.boot.sms.registry.SmsChannelRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 生产环境禁止静默走 Mock 与测试沙箱启动防呆测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
@DisplayName("生产环境禁 Mock 防呆与启动巡检测试")
class SmsProdMockGuardTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengSmsAutoConfiguration.class));

    @Test
    @DisplayName("prod Profile 下默认 mock 渠道且未放行 allow-mock-in-prod 时启动 Fail-Fast 拦截")
    void shouldFailFastWhenDefaultChannelIsMockInProd() {
        contextRunner
                .withPropertyValues("spring.profiles.active=prod")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("SECURITY-BLOCK");
                });
    }

    @Test
    @DisplayName("prod-beijing Profile 下配置真实渠道但开启 sandbox.enabled=true 时启动 Fail-Fast 拦截")
    void shouldFailFastWhenSandboxEnabledInProd() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=prod-beijing",
                        "ateng.boot.sms.default-channel=aliyun",
                        "ateng.boot.sms.channels.aliyun.supplier=ALIYUN",
                        "ateng.boot.sms.channels.aliyun.access-key-id=AK",
                        "ateng.boot.sms.channels.aliyun.access-key-secret=SK",
                        "ateng.boot.sms.sandbox.enabled=true"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("sandbox.enabled=true");
                });
    }

    @Test
    @DisplayName("prod Profile 下配置真实渠道且关闭沙箱时正常启动，并禁用 MockSmsProvider 与隐式 mock 兜底")
    void shouldStartWithRealChannelAndDisableMockFallbackInProd() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=production",
                        "ateng.boot.sms.default-channel=aliyun",
                        "ateng.boot.sms.channels.aliyun.supplier=ALIYUN",
                        "ateng.boot.sms.channels.aliyun.access-key-id=AK",
                        "ateng.boot.sms.channels.aliyun.access-key-secret=SK"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(MockSmsProvider.class);
                    SmsChannelRegistry registry = context.getBean(SmsChannelRegistry.class);
                    assertThat(registry.isMockFallbackAllowed()).isFalse();
                    assertThat(registry.get("mock")).isNull();
                    assertThat(registry.contains("mock")).isFalse();
                    assertThat(registry.get("aliyun")).isNotNull();
                });
    }

    @Test
    @DisplayName("prod Profile 下显式配置 allow-mock-in-prod=true 时放行 Mock 与沙箱装配")
    void shouldAllowMockWhenExplicitlyPermittedInProd() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=prod",
                        "ateng.boot.sms.allow-mock-in-prod=true",
                        "ateng.boot.sms.sandbox.enabled=true",
                        "ateng.boot.sms.sandbox.log-only=true"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(MockSmsProvider.class);
                    SmsChannelRegistry registry = context.getBean(SmsChannelRegistry.class);
                    assertThat(registry.isMockFallbackAllowed()).isTrue();
                    assertThat(registry.get("mock")).isNotNull();
                });
    }

    @Test
    @DisplayName("prod Profile 下 ateng.boot.sms.enabled=false 时跳过装配且不阻断启动")
    void shouldSkipWhenSmsDisabledInProd() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=prod",
                        "ateng.boot.sms.enabled=false"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(SmsChannelRegistry.class);
                });
    }

    @Test
    @DisplayName("prod Profile 下存在 SmsChannelProvider 且未配置静态 Mock/沙箱时放行纯 DB 动态渠道模式启动")
    void shouldStartWithPureDatabaseChannelProviderInProdWhenSandboxDisabled() {
        contextRunner
                .withPropertyValues("spring.profiles.active=prod")
                .withBean(SmsChannelProvider.class, () -> channelName -> {
                    if (!"tenant-db-1".equals(channelName)) {
                        return null;
                    }
                    return SmsChannel.builder()
                            .name(channelName)
                            .supplier(SmsSupplier.ALIYUN)
                            .accessKeyId("AK")
                            .accessKeySecret("SK")
                            .signName("测试签名")
                            .defaultTemplateId("SMS_DB_001")
                            .build();
                })
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(MockSmsProvider.class);
                    SmsChannelRegistry registry = context.getBean(SmsChannelRegistry.class);
                    assertThat(registry.isMockFallbackAllowed()).isFalse();
                    assertThat(registry.get("mock")).isNull();
                    assertThat(registry.contains("mock")).isFalse();
                    assertThat(registry.get("tenant-db-1")).isNotNull();
                });
    }

    @Test
    @DisplayName("prod Profile 下存在 SmsChannelProvider 但开启 sandbox.enabled=true 时仍执行 Fail-Fast 拦截")
    void shouldFailFastWhenChannelProviderPresentAndSandboxEnabledInProd() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=production",
                        "ateng.boot.sms.sandbox.enabled=true"
                )
                .withBean(SmsChannelProvider.class, () -> channelName -> null)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("sandbox.enabled=true");
                });
    }

    @Test
    @DisplayName("prod Profile 下存在 SmsChannelProvider 但显式配置静态 channels.mock 为 Mock 时仍执行 Fail-Fast 拦截")
    void shouldFailFastWhenChannelProviderPresentAndStaticMockChannelConfiguredInProd() {
        contextRunner
                .withPropertyValues(
                        "spring.profiles.active=prod",
                        "ateng.boot.sms.channels.mock.supplier=MOCK"
                )
                .withBean(SmsChannelProvider.class, () -> channelName -> null)
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class)
                            .hasStackTraceContaining("SECURITY-BLOCK");
                });
    }
}
