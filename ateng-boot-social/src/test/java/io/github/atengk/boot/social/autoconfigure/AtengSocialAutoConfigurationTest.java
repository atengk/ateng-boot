package io.github.atengk.boot.social.autoconfigure;

import io.github.atengk.boot.social.controller.SocialAuthController;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.provider.InMemoryWecomAccessTokenStore;
import io.github.atengk.boot.social.provider.SocialProviderRegistry;
import io.github.atengk.boot.social.provider.WecomAccessTokenStore;
import io.github.atengk.boot.social.session.NoopSocialSessionManager;
import io.github.atengk.boot.social.session.SaTokenSocialSessionManager;
import io.github.atengk.boot.social.session.SocialSessionManager;
import io.github.atengk.boot.social.state.InMemorySocialStateStore;
import io.github.atengk.boot.social.state.SocialStateStore;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.util.ClassUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AtengSocialAutoConfiguration 条件装配与零重型依赖校验单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class AtengSocialAutoConfigurationTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengSocialAutoConfiguration.class));

    @Test
    @DisplayName("默认非直签、控制器默认关闭、单机纯 JDK 缓存装配及依赖洁净断言")
    void testDefaultAutoConfigurationAndCleanClasspath() {
        ClassLoader cl = AtengSocialAutoConfigurationTest.class.getClassLoader();
        assertThat(ClassUtils.isPresent("org.dromara.anduin.AuthRequestBuilder", cl)).isFalse();
        assertThat(ClassUtils.isPresent("com.google.common.collect.ImmutableList", cl)).isFalse();
        assertThat(ClassUtils.isPresent("tools.jackson.databind.JsonNode", cl)).isFalse();
        assertThat(ClassUtils.isPresent("com.github.benmanes.caffeine.cache.Caffeine", cl)).isFalse();

        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(SocialHttpClient.class);
            assertThat(context).hasSingleBean(SocialProviderRegistry.class);
            assertThat(context).hasSingleBean(SocialAuthTemplate.class);
            assertThat(context).hasSingleBean(SocialStateStore.class);
            assertThat(context.getBean(SocialStateStore.class)).isInstanceOf(InMemorySocialStateStore.class);
            assertThat(context.getBean(WecomAccessTokenStore.class)).isInstanceOf(InMemoryWecomAccessTokenStore.class);
            assertThat(context.getBean(SocialSessionManager.class)).isInstanceOf(NoopSocialSessionManager.class);
            assertThat(context).doesNotHaveBean(SocialAuthController.class);
            assertThat(context.getBean(SocialProviderRegistry.class).getRegisteredProviderTypes())
                    .containsExactlyInAnyOrder("GITHUB", "GITEE", "WECOM", "DINGTALK", "FEISHU", "WECHAT_OPEN", "APPLE", "OIDC");
        });
    }

    @Test
    @DisplayName("显式开启 session.auto-issue=true 与 controller.enabled=true 时激活 SaToken 会话与控制器")
    void testExplicitAutoIssueAndControllerActivation() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.social.session.auto-issue=true",
                        "ateng.boot.social.session.default-login-type=member",
                        "ateng.boot.social.controller.enabled=true"
                )
                .run(context -> {
                    assertThat(context.getBean(SocialSessionManager.class))
                            .isInstanceOf(SaTokenSocialSessionManager.class);
                    assertThat(context).hasSingleBean(SocialAuthController.class);
                });
    }
}
