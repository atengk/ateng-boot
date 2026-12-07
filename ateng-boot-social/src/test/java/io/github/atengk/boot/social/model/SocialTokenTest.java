package io.github.atengk.boot.social.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SocialToken 领域模型单元测试
 *
 * @author Ateng
 * @since 2026-11-07
 */
class SocialTokenTest {

    @Test
    @DisplayName("验证强类型 Duration 视图与不可变 rawAttributes")
    void testSocialTokenContract() {
        SocialToken token = SocialToken.builder()
                .accessToken("acc_123")
                .refreshToken("ref_456")
                .expireIn(3600L)
                .tokenType("Bearer")
                .scope("openid profile")
                .idToken("jwt_id_tok")
                .tenantScopeId("corp_01")
                .rawAttributes(Map.of("expires_in", 3600))
                .build();

        assertThat(token.getAccessToken()).isEqualTo("acc_123");
        assertThat(token.getExpireDuration()).isEqualTo(Duration.ofHours(1));
        assertThat(token.getIdToken()).isEqualTo("jwt_id_tok");
        assertThatThrownBy(() -> token.getRawAttributes().put("x", "y"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
