package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.social.model.StateContext;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 第三方授权码换取用户画像上下文
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialExchangeContext {

    /**
     * 应用唯一标识
     */
    private String appKey;

    /**
     * 原子消费并校验归属后还原的服务端 State 上下文
     */
    private StateContext stateContext;

    /**
     * OAuth 2.1 PKCE 原始校验码（优先显式字段，回退 stateContext.codeVerifier）
     */
    private String codeVerifier;

    /**
     * OIDC 防重放 nonce（优先显式字段，回退 stateContext.nonce）
     */
    private String nonce;

    /**
     * 解析实际生效的 PKCE code_verifier
     *
     * @return code_verifier 字符串，无则返回 null
     */
    public String resolveCodeVerifier() {
        if (codeVerifier != null && !codeVerifier.isBlank()) {
            return codeVerifier;
        }
        return stateContext != null ? stateContext.getCodeVerifier() : null;
    }

    /**
     * 解析实际生效的 OIDC nonce
     *
     * @return nonce 字符串，无则返回 null
     */
    public String resolveNonce() {
        if (nonce != null && !nonce.isBlank()) {
            return nonce;
        }
        return stateContext != null ? stateContext.getNonce() : null;
    }
}
