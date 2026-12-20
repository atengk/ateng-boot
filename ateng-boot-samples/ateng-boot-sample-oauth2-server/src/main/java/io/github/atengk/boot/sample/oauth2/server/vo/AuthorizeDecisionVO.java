package io.github.atengk.boot.sample.oauth2.server.vo;

import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizeResult;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Set;

/**
 * SPA 同意页恢复/批准/拒绝授权决策视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuthorizeDecisionVO {

    /**
     * 授权编排决策状态
     */
    private OAuth2AuthorizeResult.Status status;

    /**
     * 下一步重定向目标地址（同意页地址、含授权码的客户端回调地址或 access_denied 回调地址）
     */
    private String redirectUri;

    /**
     * 当状态为 CONSENT_REQUIRED 时下发的新待决请求标识
     */
    private String authReqId;

    /**
     * 所属客户端标识
     */
    private String clientId;

    /**
     * 防 CSRF state 参数
     */
    private String state;

    /**
     * 本次请求的全部 Scope 集合
     */
    private Set<String> requestedScopes;

    /**
     * 最终获批的 Scope 集合
     */
    private Set<String> approvedScopes;

    /**
     * 由核心结果模型映射为对外 VO
     *
     * @param result 核心授权编排结果
     * @return 视图对象
     */
    public static AuthorizeDecisionVO from(OAuth2AuthorizeResult result) {
        return AuthorizeDecisionVO.builder()
                .status(result.getStatus())
                .redirectUri(result.getRedirectUri())
                .authReqId(result.getAuthReqId())
                .clientId(result.getClientId())
                .state(result.getState())
                .requestedScopes(result.getRequestedScopes())
                .approvedScopes(result.getApprovedScopes())
                .build();
    }
}
