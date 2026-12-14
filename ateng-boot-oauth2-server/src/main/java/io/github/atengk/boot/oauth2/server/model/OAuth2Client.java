package io.github.atengk.boot.oauth2.server.model;

import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import lombok.Getter;

import java.io.Serial;
import java.io.Serializable;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 已注册 OAuth 2.0 客户端公开配置模型
 * 严格遵循零秘钥原则：模型绝不携带 {@code clientSecret} 或秘钥哈希字段，全部秘钥核验收敛至 {@code OAuth2ClientLoader}
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public final class OAuth2Client implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 客户端唯一标识
     */
    private final String clientId;

    /**
     * 客户端展示名称
     */
    private final String clientName;

    /**
     * 客户端类型（机密或公开）
     */
    private final OAuth2ClientType clientType;

    /**
     * 允许的令牌与吊销端点认证方式集合
     */
    private final Set<OAuth2ClientAuthMethod> tokenEndpointAuthMethods;

    /**
     * 允许的授权类型集合
     */
    private final Set<OAuth2GrantType> authorizedGrantTypes;

    /**
     * 精确注册的授权回调地址集合
     */
    private final Set<String> redirectUris;

    /**
     * 精确注册的登出回调地址集合
     */
    private final Set<String> postLogoutRedirectUris;

    /**
     * 允许请求的 Scope 集合
     */
    private final Set<String> allowedScopes;

    /**
     * 机密客户端是否强制要求 PKCE S256（为 null 时遵循全局配置；公开客户端始终强制）
     */
    private final Boolean requirePkce;

    /**
     * 是否允许跳过交互式同意页直接批准授权
     */
    private final boolean autoApprove;

    /**
     * 可选客户端级访问令牌有效时间覆写
     */
    private final Duration accessTokenTtl;

    /**
     * 可选客户端级刷新令牌有效时间覆写
     */
    private final Duration refreshTokenTtl;

    /**
     * 可选客户端级令牌家族绝对最长生命周期覆写
     */
    private final Duration refreshTokenMaxLifetime;

    /**
     * 可选客户端级 id_token 有效时间覆写
     */
    private final Duration idTokenTtl;

    /**
     * 可选多租户归属标识
     */
    private final String tenantId;

    /**
     * 只读扩展元数据字典
     */
    private final Map<String, Object> metadata;

    private OAuth2Client(Builder builder) {
        if (builder.clientId == null || builder.clientId.isBlank()) {
            throw new IllegalArgumentException("OAuth2Client clientId 不能为空");
        }
        this.clientId = builder.clientId.trim();
        this.clientName = (builder.clientName != null && !builder.clientName.isBlank())
                ? builder.clientName.trim() : this.clientId;
        this.clientType = builder.clientType != null ? builder.clientType : OAuth2ClientType.CONFIDENTIAL;
        this.tokenEndpointAuthMethods = copyUnmodifiableSet(builder.tokenEndpointAuthMethods);
        this.authorizedGrantTypes = copyUnmodifiableSet(builder.authorizedGrantTypes);
        this.redirectUris = copyTrimmedSet(builder.redirectUris);
        this.postLogoutRedirectUris = copyTrimmedSet(builder.postLogoutRedirectUris);
        this.allowedScopes = copyTrimmedSet(builder.allowedScopes);
        this.requirePkce = builder.requirePkce;
        this.autoApprove = builder.autoApprove;
        this.accessTokenTtl = builder.accessTokenTtl;
        this.refreshTokenTtl = builder.refreshTokenTtl;
        this.refreshTokenMaxLifetime = builder.refreshTokenMaxLifetime;
        this.idTokenTtl = builder.idTokenTtl;
        this.tenantId = (builder.tenantId != null && !builder.tenantId.isBlank())
                ? builder.tenantId.trim() : null;
        this.metadata = builder.metadata == null || builder.metadata.isEmpty()
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(builder.metadata));
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * 判断当前客户端是否为公开客户端
     *
     * @return true 表示 PUBLIC 客户端
     */
    public boolean isPublicClient() {
        return clientType == OAuth2ClientType.PUBLIC;
    }

    /**
     * 判断客户端是否被授权使用指定认证方式
     *
     * @param method 客户端认证方式
     * @return true 表示允许
     */
    public boolean supportsAuthMethod(OAuth2ClientAuthMethod method) {
        return method != null && tokenEndpointAuthMethods.contains(method);
    }

    /**
     * 判断客户端是否被授权使用指定授权模式
     *
     * @param grantType 授权类型
     * @return true 表示允许
     */
    public boolean supportsGrantType(OAuth2GrantType grantType) {
        return grantType != null && authorizedGrantTypes.contains(grantType);
    }

    private static <E> Set<E> copyUnmodifiableSet(Collection<E> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptySet();
        }
        Set<E> copy = new LinkedHashSet<>();
        for (E item : source) {
            if (item != null) {
                copy.add(item);
            }
        }
        return copy.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(copy);
    }

    private static Set<String> copyTrimmedSet(Collection<String> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> copy = new LinkedHashSet<>();
        for (String item : source) {
            if (item != null && !item.isBlank()) {
                copy.add(item.trim());
            }
        }
        return copy.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(copy);
    }

    /**
     * {@link OAuth2Client} 流式构建器
     */
    public static final class Builder {
        private String clientId;
        private String clientName;
        private OAuth2ClientType clientType = OAuth2ClientType.CONFIDENTIAL;
        private Set<OAuth2ClientAuthMethod> tokenEndpointAuthMethods = new LinkedHashSet<>();
        private Set<OAuth2GrantType> authorizedGrantTypes = new LinkedHashSet<>();
        private Set<String> redirectUris = new LinkedHashSet<>();
        private Set<String> postLogoutRedirectUris = new LinkedHashSet<>();
        private Set<String> allowedScopes = new LinkedHashSet<>();
        private Boolean requirePkce;
        private boolean autoApprove;
        private Duration accessTokenTtl;
        private Duration refreshTokenTtl;
        private Duration refreshTokenMaxLifetime;
        private Duration idTokenTtl;
        private String tenantId;
        private Map<String, Object> metadata = new LinkedHashMap<>();

        private Builder() {
        }

        public Builder clientId(String clientId) {
            this.clientId = clientId;
            return this;
        }

        public Builder clientName(String clientName) {
            this.clientName = clientName;
            return this;
        }

        public Builder clientType(OAuth2ClientType clientType) {
            this.clientType = clientType;
            return this;
        }

        public Builder tokenEndpointAuthMethods(Collection<OAuth2ClientAuthMethod> methods) {
            this.tokenEndpointAuthMethods = methods != null ? new LinkedHashSet<>(methods) : new LinkedHashSet<>();
            return this;
        }

        public Builder addAuthMethod(OAuth2ClientAuthMethod method) {
            if (method != null) {
                this.tokenEndpointAuthMethods.add(method);
            }
            return this;
        }

        public Builder authorizedGrantTypes(Collection<OAuth2GrantType> grantTypes) {
            this.authorizedGrantTypes = grantTypes != null ? new LinkedHashSet<>(grantTypes) : new LinkedHashSet<>();
            return this;
        }

        public Builder addGrantType(OAuth2GrantType grantType) {
            if (grantType != null) {
                this.authorizedGrantTypes.add(grantType);
            }
            return this;
        }

        public Builder redirectUris(Collection<String> redirectUris) {
            this.redirectUris = redirectUris != null ? new LinkedHashSet<>(redirectUris) : new LinkedHashSet<>();
            return this;
        }

        public Builder addRedirectUri(String redirectUri) {
            if (redirectUri != null && !redirectUri.isBlank()) {
                this.redirectUris.add(redirectUri);
            }
            return this;
        }

        public Builder postLogoutRedirectUris(Collection<String> postLogoutRedirectUris) {
            this.postLogoutRedirectUris = postLogoutRedirectUris != null
                    ? new LinkedHashSet<>(postLogoutRedirectUris) : new LinkedHashSet<>();
            return this;
        }

        public Builder addPostLogoutRedirectUri(String uri) {
            if (uri != null && !uri.isBlank()) {
                this.postLogoutRedirectUris.add(uri);
            }
            return this;
        }

        public Builder allowedScopes(Collection<String> allowedScopes) {
            this.allowedScopes = allowedScopes != null ? new LinkedHashSet<>(allowedScopes) : new LinkedHashSet<>();
            return this;
        }

        public Builder addAllowedScope(String scope) {
            if (scope != null && !scope.isBlank()) {
                this.allowedScopes.add(scope);
            }
            return this;
        }

        public Builder requirePkce(Boolean requirePkce) {
            this.requirePkce = requirePkce;
            return this;
        }

        public Builder autoApprove(boolean autoApprove) {
            this.autoApprove = autoApprove;
            return this;
        }

        public Builder accessTokenTtl(Duration accessTokenTtl) {
            this.accessTokenTtl = accessTokenTtl;
            return this;
        }

        public Builder refreshTokenTtl(Duration refreshTokenTtl) {
            this.refreshTokenTtl = refreshTokenTtl;
            return this;
        }

        public Builder refreshTokenMaxLifetime(Duration refreshTokenMaxLifetime) {
            this.refreshTokenMaxLifetime = refreshTokenMaxLifetime;
            return this;
        }

        public Builder idTokenTtl(Duration idTokenTtl) {
            this.idTokenTtl = idTokenTtl;
            return this;
        }

        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        public Builder metadata(Map<String, Object> metadata) {
            this.metadata = metadata != null ? new LinkedHashMap<>(metadata) : new LinkedHashMap<>();
            return this;
        }

        public OAuth2Client build() {
            return new OAuth2Client(this);
        }
    }
}
