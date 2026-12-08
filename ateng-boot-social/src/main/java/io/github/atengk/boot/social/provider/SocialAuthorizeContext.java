package io.github.atengk.boot.social.provider;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 构建第三方平台授权跳转地址上下文
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SocialAuthorizeContext {

    /**
     * 应用唯一标识
     */
    private String appKey;

    /**
     * 框架生成的 256-bit 高熵防伪状态码 state
     */
    private String state;

    /**
     * OAuth 2.1 PKCE 原始校验码（可选）
     */
    private String codeVerifier;

    /**
     * OAuth 2.1 PKCE S256 挑战码（可选）
     */
    private String codeChallenge;

    /**
     * OIDC 防重放 nonce（可选）
     */
    private String nonce;

    /**
     * 按次覆写应用配置的 OAuth2 / OIDC 协议级绝对回调地址（可选，为空时回退应用静态 redirectUri）
     */
    private String callbackRedirectUri;

    /**
     * 扩展参数字典
     */
    @Builder.Default
    private Map<String, Object> extraParams = new LinkedHashMap<>();

    public Map<String, Object> getExtraParams() {
        if (extraParams == null) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(extraParams);
    }
}
