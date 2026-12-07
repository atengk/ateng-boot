package io.github.atengk.boot.social.session;

import io.github.atengk.boot.satoken.util.LoginHelper;
import io.github.atengk.boot.social.model.SocialLoginOptions;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.test.MockSaTokenTestHelper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SaTokenSocialSessionManager 多账号体系路由单元测试
 *
 * @author Ateng
 * @since 2026-11-03
 */
class SaTokenSocialSessionManagerTest {

    @BeforeEach
    void setUp() {
        MockSaTokenTestHelper.setUp();
    }

    @AfterEach
    void tearDown() {
        MockSaTokenTestHelper.tearDown("member", "admin");
    }

    @Test
    @DisplayName("空入参防御：userId 为空时快速失败")
    void testCreateSessionWithNullUserId() {
        SaTokenSocialSessionManager sessionManager = new SaTokenSocialSessionManager();
        assertThatThrownBy(() -> sessionManager.createSession(null, null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("本地用户标识 (userId) 不能为空");
    }

    @Test
    @DisplayName("按 defaultLoginType 与显式 options.loginType 多体系路由签发会话")
    void testMultiLoginTypeSessionIssuance() {
        SaTokenSocialSessionManager manager = new SaTokenSocialSessionManager("member");
        SocialUser socialUser = SocialUser.builder().openId("u1").nickname("阿腾").build();

        // 1. 回退至管理器配置的 defaultLoginType=member
        Object memberToken = manager.createSession("user_m1",
                SocialLoginOptions.builder().deviceType("PC").timeout(Duration.ofHours(2)).build(),
                socialUser);
        assertThat(memberToken).isNotNull();
        assertThat(LoginHelper.getStpLogic("member").isLogin()).isTrue();
        assertThat(LoginHelper.getStpLogic("admin").isLogin()).isFalse();

        // 2. 请求显式覆盖为 admin
        Object adminToken = manager.createSession("user_a1",
                SocialLoginOptions.builder().loginType("admin").extraData(Map.of("tenantId", "t1")).build(),
                socialUser);
        assertThat(adminToken).isNotNull();
        assertThat(LoginHelper.getStpLogic("admin").isLogin()).isTrue();
    }
}
