package io.github.atengk.boot.oauth2.server.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * OAuth 2.0 令牌与吊销端点客户端认证方式枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum OAuth2ClientAuthMethod implements IBaseEnum<String> {

    /**
     * HTTP Basic 认证（请求头携带 Base64 编码且遵循 RFC 6749 §2.3.1 URL 编码的 client_id:client_secret）
     */
    CLIENT_SECRET_BASIC("client_secret_basic", "HTTP Basic 认证"),

    /**
     * 表单 Post 认证（请求体携带 client_id 与 client_secret）
     */
    CLIENT_SECRET_POST("client_secret_post", "表单 Post 认证"),

    /**
     * 公开客户端无秘钥认证（仅提交 client_id，须协同 PKCE S256）
     */
    NONE("none", "公开无秘钥客户端");

    private final String code;
    private final String label;

    /**
     * 按编码解析客户端认证方式（忽略大小写与前后空白）
     *
     * @param code 认证方式编码
     * @return 匹配的枚举实例，未匹配返回 {@code null}
     */
    public static OAuth2ClientAuthMethod fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String normalized = code.trim();
        for (OAuth2ClientAuthMethod method : values()) {
            if (method.code.equalsIgnoreCase(normalized)) {
                return method;
            }
        }
        return null;
    }
}
