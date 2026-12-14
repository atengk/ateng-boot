package io.github.atengk.boot.oauth2.server.model;

import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;

/**
 * 已通过认证的客户端上下文载体
 *
 * @param client     零秘钥客户端配置
 * @param authMethod 本次请求实际使用的认证方式
 * @author Ateng
 * @since 2026-12-14
 */
public record OAuth2ClientAuthentication(
        OAuth2Client client,
        OAuth2ClientAuthMethod authMethod
) {
    public OAuth2ClientAuthentication {
        if (client == null) {
            throw new IllegalArgumentException("OAuth2ClientAuthentication client 不能为 null");
        }
        if (authMethod == null) {
            throw new IllegalArgumentException("OAuth2ClientAuthentication authMethod 不能为 null");
        }
    }
}
