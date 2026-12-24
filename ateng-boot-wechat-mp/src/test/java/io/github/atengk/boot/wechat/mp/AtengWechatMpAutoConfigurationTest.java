package io.github.atengk.boot.wechat.mp;

import io.github.atengk.boot.wechat.mp.autoconfigure.AtengWechatMpAutoConfiguration;
import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigRegistry;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AtengWechatMpAutoConfiguration} 条件装配、Bean 覆写与启动期 Fail-Fast 单元测试
 *
 * @author Ateng
 * @since 2026-12-24
 */
@DisplayName("WechatMp 自动装配与生产启动守卫测试")
class AtengWechatMpAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengWechatMpAutoConfiguration.class));

    @Test
    @DisplayName("默认条件装配自动注册 Registry、HttpClient 与 Template")
    void defaultAutoConfiguration() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.wechat.mp.default-app-key=main",
                        "ateng.boot.wechat.mp.apps.main.app-id=wx-test-01",
                        "ateng.boot.wechat.mp.apps.main.app-secret=sec-test-01"
                )
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(WechatMpConfigRegistry.class);
                    assertThat(ctx).hasSingleBean(WechatMpHttpClient.class);
                    assertThat(ctx).hasSingleBean(WechatMpTemplate.class);
                    assertThat(ctx.getBean(WechatMpTemplate.class).hasApp("main")).isTrue();
                });
    }

    @Test
    @DisplayName("enabled=false 时自动装配全量退避")
    void disabledBackOff() {
        contextRunner
                .withPropertyValues("ateng.boot.wechat.mp.enabled=false")
                .run(ctx -> {
                    assertThat(ctx).doesNotHaveBean(WechatMpConfigRegistry.class);
                    assertThat(ctx).doesNotHaveBean(WechatMpHttpClient.class);
                    assertThat(ctx).doesNotHaveBean(WechatMpTemplate.class);
                });
    }

    @Test
    @DisplayName("自定义 WechatMpTemplate Bean 覆写默认装配")
    void customBeanOverride() {
        contextRunner
                .withBean("customWechatMpTemplate", WechatMpTemplate.class, () -> {
                    WechatMpProperties props = new WechatMpProperties();
                    return new WechatMpTemplate(new WechatMpConfigRegistry(props), new WechatMpHttpClient(props, false));
                })
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(WechatMpTemplate.class);
                    assertThat(ctx).hasBean("customWechatMpTemplate");
                });
    }

    @Test
    @DisplayName("静态配置存在重复 AppId 时容器启动期 Fail-Fast")
    void duplicateAppIdFailsContextStartup() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.wechat.mp.apps.a.app-id=dup-id",
                        "ateng.boot.wechat.mp.apps.a.app-secret=sec-a",
                        "ateng.boot.wechat.mp.apps.b.app-id=dup-id",
                        "ateng.boot.wechat.mp.apps.b.app-secret=sec-b"
                )
                .run(ctx -> assertThat(ctx).hasFailed());
    }

    @Test
    @DisplayName("prod Profile 下非 HTTPS apiBaseUrl 默认阻断启动，显式放行开关生效")
    void prodProfileInsecureBaseUrlGuard() {
        contextRunner
                .withInitializer(ctx -> ctx.getEnvironment().setActiveProfiles("prod"))
                .withPropertyValues("ateng.boot.wechat.mp.api-base-url=http://mock.internal:8080")
                .run(ctx -> assertThat(ctx).hasFailed());

        contextRunner
                .withInitializer(ctx -> ctx.getEnvironment().setActiveProfiles("prod"))
                .withPropertyValues(
                        "ateng.boot.wechat.mp.api-base-url=http://mock.internal:8080",
                        "ateng.boot.wechat.mp.allow-insecure-base-url-in-prod=true"
                )
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx).hasSingleBean(WechatMpHttpClient.class);
                });
    }
}
