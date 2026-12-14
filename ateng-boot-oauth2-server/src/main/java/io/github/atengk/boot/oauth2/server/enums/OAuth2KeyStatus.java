package io.github.atengk.boot.oauth2.server.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * OIDC JWS 非对称签名密钥生命周期状态枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum OAuth2KeyStatus implements IBaseEnum<String> {

    /**
     * 当前激活密钥：既用于签发新的 id_token，亦发布至 JWKS 端点供客户端验签
     */
    ACTIVE("ACTIVE", "激活签名与验签"),

    /**
     * 宽限退役密钥：不再用于签发新令牌，但仍保留发布于 JWKS 端点以支持存量未过期令牌无中断验签
     */
    RETIRED_VERIFY_ONLY("RETIRED_VERIFY_ONLY", "宽限仅验签");

    private final String code;
    private final String label;

    /**
     * 按编码解析密钥状态（忽略大小写与前后空白）
     *
     * @param code 状态编码
     * @return 匹配的枚举实例，未匹配返回 {@code null}
     */
    public static OAuth2KeyStatus fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String normalized = code.trim();
        for (OAuth2KeyStatus status : values()) {
            if (status.code.equalsIgnoreCase(normalized)) {
                return status;
            }
        }
        return null;
    }
}
