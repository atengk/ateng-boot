package io.github.atengk.boot.social.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SocialUser 纯化模型与防撞车复合标识单元测试
 *
 * @author Ateng
 * @since 2026-11-03
 */
class SocialUserTest {

    @Test
    @DisplayName("验证身份四元组、getScopedUserId 防撞车键、三态验证标记与不可变 rawAttributes")
    void testPureSocialUserContract() {
        SocialToken token = SocialToken.builder()
                .accessToken("acc_001")
                .expireIn(7200)
                .build();

        SocialUser oidcUser = SocialUser.builder()
                .provider("OIDC")
                .appKey("keycloak_corp")
                .tenantScopeId("https://idp.example.com/realms/main")
                .providerUserId("sub_001")
                .email("user@example.com")
                .emailVerified(Boolean.TRUE)
                .phone("13800138000")
                .phoneVerified(Boolean.FALSE)
                .token(token)
                .rawAttributes(Map.of("sub", "sub_001"))
                .build();

        assertThat(oidcUser.getScopedUserId()).isEqualTo("https://idp.example.com/realms/main#sub_001");
        assertThat(oidcUser.getEmailVerified()).isTrue();
        assertThat(oidcUser.getPhoneVerified()).isFalse();
        assertThat(oidcUser.getToken().getAccessToken()).isEqualTo("acc_001");
        assertThatThrownBy(() -> oidcUser.getRawAttributes().put("k", "v"))
                .isInstanceOf(UnsupportedOperationException.class);

        SocialUser githubUser = SocialUser.builder()
                .provider("GITHUB")
                .providerUserId("9527")
                .build();
        assertThat(githubUser.getScopedUserId()).isEqualTo("9527");
        assertThat(githubUser.getEmailVerified()).isNull();
    }
}
