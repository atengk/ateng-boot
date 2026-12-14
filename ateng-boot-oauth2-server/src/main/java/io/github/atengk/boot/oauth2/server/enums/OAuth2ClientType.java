package io.github.atengk.boot.oauth2.server.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * OAuth 2.0 客户端类型枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum OAuth2ClientType implements IBaseEnum<String> {

    /**
     * 机密客户端（具备安全保存客户端秘钥能力的服务端应用）
     */
    CONFIDENTIAL("confidential", "机密客户端"),

    /**
     * 公开客户端（运行于浏览器 SPA 或移动原生端，无法安全保管客户端秘钥）
     */
    PUBLIC("public", "公开客户端");

    private final String code;
    private final String label;

    /**
     * 按编码解析客户端类型（忽略大小写与前后空白）
     *
     * @param code 类型编码
     * @return 匹配的枚举实例，未匹配返回 {@code null}
     */
    public static OAuth2ClientType fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String normalized = code.trim();
        for (OAuth2ClientType type : values()) {
            if (type.code.equalsIgnoreCase(normalized)) {
                return type;
            }
        }
        return null;
    }
}
