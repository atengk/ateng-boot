package io.github.atengk.boot.sample.social;

import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.provider.SocialProviderRegistry;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 社交登录自验应用上下文加载与七大内置 + 自定义平台注册断言测试
 *
 * @author Ateng
 * @since 2026-11-03
 */
@SpringBootTest
class SampleSocialApplicationTests {

    @Autowired(required = false)
    private SocialHttpClient socialHttpClient;

    @Autowired(required = false)
    private SocialAuthTemplate socialAuthTemplate;

    @Autowired(required = false)
    private SocialProviderRegistry socialProviderRegistry;

    @Test
    @DisplayName("上下文平滑加载并自动聚合 8 类内置与 2 类自定义平台适配器")
    void contextLoads() {
        assertNotNull(socialHttpClient, "SocialHttpClient 应由自动装配注入");
        assertNotNull(socialAuthTemplate, "SocialAuthTemplate 应由自动装配注入");
        assertNotNull(socialProviderRegistry, "SocialProviderRegistry 应由自动装配注入");
        assertThat(socialProviderRegistry.getRegisteredProviderTypes())
                .contains(
                        "GITHUB",
                        "GITEE",
                        "WECOM",
                        "DINGTALK",
                        "FEISHU",
                        "WECHAT_OPEN",
                        "APPLE",
                        "OIDC",
                        "WECHAT_MINI_PROGRAM",
                        "ENTERPRISE_SSO"
                );
    }
}
