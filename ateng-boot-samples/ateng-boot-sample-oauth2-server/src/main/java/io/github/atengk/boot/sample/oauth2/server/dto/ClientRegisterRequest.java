package io.github.atengk.boot.sample.oauth2.server.dto;

import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 运行期动态注册 OAuth 2.0 客户端请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ClientRegisterRequest {

    /**
     * 客户端唯一标识
     */
    @NotBlank(message = "clientId 不能为空")
    private String clientId;

    /**
     * 客户端展示名称
     */
    @NotBlank(message = "clientName 不能为空")
    private String clientName;

    /**
     * 客户端类型（CONFIDENTIAL / PUBLIC）
     */
    @NotNull(message = "clientType 不能为空")
    private OAuth2ClientType clientType;

    /**
     * 机密客户端原始秘钥（注册层将使用 PasswordUtil 进行 PBKDF2 慢哈希后入库，PUBLIC 客户端留空）
     */
    private String rawClientSecret;

    /**
     * 允许的令牌端点客户端认证方式集合
     */
    @Builder.Default
    private Set<OAuth2ClientAuthMethod> tokenEndpointAuthMethods = new LinkedHashSet<>();

    /**
     * 允许的授权类型集合
     */
    @NotEmpty(message = "authorizedGrantTypes 不能为空")
    @Builder.Default
    private Set<OAuth2GrantType> authorizedGrantTypes = new LinkedHashSet<>();

    /**
     * 精确注册的授权回调地址集合
     */
    @Builder.Default
    private Set<String> redirectUris = new LinkedHashSet<>();

    /**
     * 精确注册的登出回跳地址集合
     */
    @Builder.Default
    private Set<String> postLogoutRedirectUris = new LinkedHashSet<>();

    /**
     * 允许请求的 Scope 集合
     */
    @NotEmpty(message = "allowedScopes 不能为空")
    @Builder.Default
    private Set<String> allowedScopes = new LinkedHashSet<>();

    /**
     * 机密客户端是否强制要求 PKCE S256
     */
    private Boolean requirePkce;

    /**
     * 是否跳过同意页自动批准
     */
    private boolean autoApprove;

    /**
     * 可选多租户标识
     */
    private String tenantId;
}
