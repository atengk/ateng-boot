package io.github.atengk.boot.oauth2.server.model;

import lombok.Builder;
import lombok.Getter;

/**
 * OIDC RP-Initiated Logout 编排执行结果模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Builder
public final class OAuth2LogoutResult {

    /**
     * 登出响应决策状态
     */
    public enum Status {
        /**
         * 重定向回已精确匹配的 post_logout_redirect_uri（携带可选 state）
         */
        REDIRECT,
        /**
         * 未指定有效回跳地址，就地完成令牌与主会话清理
         */
        COMPLETED
    }

    private final Status status;
    private final String redirectUri;
    private final String clientId;
    private final String subjectId;
    private final String tenantId;
    private final int revokedFamilyCount;
    private final boolean primarySessionLoggedOut;

    @Override
    public String toString() {
        return "OAuth2LogoutResult{status=" + status + ", clientId='" + clientId
                + "', subjectId='" + subjectId + "', tenantId='" + tenantId
                + "', revokedFamilyCount=" + revokedFamilyCount
                + ", primarySessionLoggedOut=" + primarySessionLoggedOut + '}';
    }
}
