package io.github.atengk.boot.sample.oauth2.server.vo;

import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Set;

/**
 * 进程内访问令牌探测校验响应视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AccessTokenIntrospectVO {

    private boolean valid;
    private String clientId;
    private String subjectId;
    private String tenantId;
    private OAuth2GrantType grantType;
    private Set<String> scopes;
    private String familyId;
    private Instant issuedAt;
    private Instant expiresAt;

    /**
     * 根据探测结果构建视图（令牌无效时仅返回 valid=false）
     *
     * @param token 访问令牌记录（无效时为 null）
     * @return 校验视图对象
     */
    public static AccessTokenIntrospectVO from(OAuth2AccessToken token) {
        if (token == null) {
            return AccessTokenIntrospectVO.builder().valid(false).build();
        }
        return AccessTokenIntrospectVO.builder()
                .valid(true)
                .clientId(token.getClientId())
                .subjectId(token.getSubjectId())
                .tenantId(token.getTenantId())
                .grantType(token.getGrantType())
                .scopes(token.getScopes())
                .familyId(token.getFamilyId())
                .issuedAt(token.getIssuedAt())
                .expiresAt(token.getExpiresAt())
                .build();
    }
}
