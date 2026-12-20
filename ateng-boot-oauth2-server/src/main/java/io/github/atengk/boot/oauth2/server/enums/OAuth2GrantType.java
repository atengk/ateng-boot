package io.github.atengk.boot.oauth2.server.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * OAuth 2.0 授权类型枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum OAuth2GrantType implements IBaseEnum<String> {

    /**
     * 授权码模式（支持 PKCE S256）
     */
    AUTHORIZATION_CODE("authorization_code", "授权码模式"),

    /**
     * 刷新令牌模式（一次一密轮换与家族吊销）
     */
    REFRESH_TOKEN("refresh_token", "刷新令牌模式"),

    /**
     * 客户端凭证模式（面向 M2M 服务间授信）
     */
    CLIENT_CREDENTIALS("client_credentials", "客户端凭证模式");

    private final String code;
    private final String label;

    /**
     * 按编码解析授权类型（忽略大小写与前后空白）
     *
     * @param code 授权类型编码
     * @return 匹配的枚举实例，未匹配返回 {@code null}
     */
    public static OAuth2GrantType fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String normalized = code.trim();
        for (OAuth2GrantType type : values()) {
            if (type.code.equalsIgnoreCase(normalized)) {
                return type;
            }
        }
        return null;
    }
}
