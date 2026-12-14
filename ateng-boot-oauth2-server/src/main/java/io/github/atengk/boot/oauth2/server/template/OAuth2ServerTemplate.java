package io.github.atengk.boot.oauth2.server.template;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenIssuedEvent;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.model.OAuth2ClientAuthentication;
import io.github.atengk.boot.oauth2.server.model.OAuth2DiscoveryMetadata;
import io.github.atengk.boot.oauth2.server.model.OAuth2JwkSetResponse;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenResponse;
import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.spi.OAuth2JwkSetProvider;
import io.github.atengk.boot.oauth2.server.spi.OAuth2JwsSigner;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.support.OAuth2ScopeUtil;
import io.github.atengk.boot.oauth2.server.support.OAuth2TokenGenerator;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OAuth 2.0 / OIDC 1.0 Core 授权服务器对外唯一编程式核心编排门面
 * 对称承接 Discovery/JWKS 元数据生成、{@code client_credentials} 令牌签发、
 * 不透明访问令牌校验以及 JWS 签名委托，严格执行零秘钥/零明文存储契约
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class OAuth2ServerTemplate {

    private static final List<String> SUPPORTED_CLAIMS = List.of(
            "sub", "iss", "aud", "exp", "iat", "auth_time", "nonce", "azp", "at_hash",
            "name", "given_name", "family_name", "preferred_username", "nickname", "picture",
            "profile", "updated_at", "email", "email_verified", "phone_number", "phone_number_verified", "address"
    );

    private static final List<String> SUPPORTED_SCOPES = List.of(
            "openid", "profile", "email", "phone", "address"
    );

    private final OAuth2ServerProperties properties;
    private final OAuth2ClientLoader clientLoader;
    private final OAuth2JwsSigner jwsSigner;
    private final OAuth2JwkSetProvider jwkSetProvider;
    private final OAuth2TokenStore tokenStore;
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher;

    public OAuth2ServerTemplate(OAuth2ServerProperties properties,
                                OAuth2ClientLoader clientLoader,
                                OAuth2JwsSigner jwsSigner,
                                OAuth2JwkSetProvider jwkSetProvider,
                                OAuth2TokenStore tokenStore,
                                Clock clock,
                                ApplicationEventPublisher eventPublisher) {
        if (properties == null || clientLoader == null || jwsSigner == null
                || jwkSetProvider == null || tokenStore == null) {
            throw new IllegalArgumentException("OAuth2ServerTemplate 核心依赖不能为 null");
        }
        this.properties = properties;
        this.clientLoader = clientLoader;
        this.jwsSigner = jwsSigner;
        this.jwkSetProvider = jwkSetProvider;
        this.tokenStore = tokenStore;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.eventPublisher = eventPublisher;
    }

    /**
     * 基于配置 {@code issuer} 生成 OIDC Discovery 元数据
     *
     * @return {@link OAuth2DiscoveryMetadata}
     */
    public OAuth2DiscoveryMetadata getDiscoveryMetadata() {
        return getDiscoveryMetadata(null);
    }

    /**
     * 生成 OIDC Discovery 元数据（优先使用静态配置 {@code issuer}，未配置时使用请求来源基础 URL）
     *
     * @param fallbackBaseUri 请求来源基础 URL（如 https://auth.example.com）
     * @return {@link OAuth2DiscoveryMetadata}
     */
    public OAuth2DiscoveryMetadata getDiscoveryMetadata(String fallbackBaseUri) {
        String effectiveIssuer = resolveIssuer(fallbackBaseUri);
        OAuth2ServerProperties.EndpointsProperties endpoints = properties.getEndpoints();

        List<String> grantTypes = new ArrayList<>(OAuth2GrantType.values().length);
        for (OAuth2GrantType type : OAuth2GrantType.values()) {
            grantTypes.add(type.getCode());
        }

        List<String> authMethods = new ArrayList<>(OAuth2ClientAuthMethod.values().length);
        for (OAuth2ClientAuthMethod method : OAuth2ClientAuthMethod.values()) {
            authMethods.add(method.getCode());
        }

        return OAuth2DiscoveryMetadata.builder()
                .issuer(effectiveIssuer)
                .authorizationEndpoint(joinUrl(effectiveIssuer, endpoints.getAuthorizePath()))
                .tokenEndpoint(joinUrl(effectiveIssuer, endpoints.getTokenPath()))
                .userinfoEndpoint(joinUrl(effectiveIssuer, endpoints.getUserInfoPath()))
                .jwksUri(joinUrl(effectiveIssuer, endpoints.getJwksPath()))
                .revocationEndpoint(joinUrl(effectiveIssuer, endpoints.getRevokePath()))
                .endSessionEndpoint(joinUrl(effectiveIssuer, endpoints.getLogoutPath()))
                .responseTypesSupported(List.of("code"))
                .grantTypesSupported(Collections.unmodifiableList(grantTypes))
                .subjectTypesSupported(List.of("public"))
                .idTokenSigningAlgValuesSupported(List.of(jwsSigner.getAlgorithm()))
                .codeChallengeMethodsSupported(List.of("S256"))
                .tokenEndpointAuthMethodsSupported(Collections.unmodifiableList(authMethods))
                .scopesSupported(SUPPORTED_SCOPES)
                .claimsSupported(SUPPORTED_CLAIMS)
                .build();
    }

    /**
     * 获取当前对外发布的标准 JWKS 公钥集（包含 {@code ACTIVE} 与 {@code RETIRED_VERIFY_ONLY} 公钥）
     *
     * @return {@link OAuth2JwkSetResponse}
     */
    public OAuth2JwkSetResponse getJwkSet() {
        List<Map<String, Object>> jwks = jwkSetProvider.getPublicJwks();
        return new OAuth2JwkSetResponse(jwks);
    }

    /**
     * 执行 {@code client_credentials} 客户端凭证授权并签发不透明 {@link OAuth2AccessToken}
     * 严禁签发 {@code refresh_token} 与 {@code id_token}
     *
     * @param authentication 已通过认证的机密客户端上下文
     * @param requestedScope 请求的空格分隔 scope（可为空）
     * @param tenantId       可选显式租户标识（为空时回退客户端或当前租户上下文）
     * @return RFC 6749 标准令牌响应
     */
    public OAuth2TokenResponse issueClientCredentialsToken(OAuth2ClientAuthentication authentication,
                                                             String requestedScope,
                                                             String tenantId) {
        if (authentication == null) {
            throw OAuth2ProtocolException.invalidClient("客户端认证上下文不能为空");
        }
        OAuth2Client client = authentication.client();
        if (client.isPublicClient() || !client.supportsGrantType(OAuth2GrantType.CLIENT_CREDENTIALS)) {
            throw OAuth2ProtocolException.unauthorizedClient(
                    "客户端 [" + client.getClientId() + "] 未授权使用 client_credentials 模式");
        }

        Set<String> grantedScopes = resolveGrantedScopes(client, requestedScope);
        String effectiveTenantId = resolveEffectiveTenantId(tenantId, client);
        Duration accessTtl = client.getAccessTokenTtl() != null
                ? client.getAccessTokenTtl() : properties.getToken().getAccessTokenTtl();

        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(accessTtl);
        String rawAccessToken = OAuth2TokenGenerator.generateToken();
        String tokenHash = OAuth2TokenGenerator.hashToken(rawAccessToken);

        OAuth2AccessToken tokenRecord = OAuth2AccessToken.builder()
                .tokenHash(tokenHash)
                .clientId(client.getClientId())
                .subjectId(null)
                .tenantId(effectiveTenantId)
                .grantType(OAuth2GrantType.CLIENT_CREDENTIALS)
                .scopes(grantedScopes)
                .familyId(null)
                .issuedAt(issuedAt)
                .expiresAt(expiresAt)
                .build();
        tokenStore.saveAccessToken(tokenRecord, accessTtl);

        if (eventPublisher != null) {
            eventPublisher.publishEvent(new OAuth2TokenIssuedEvent(
                    this,
                    client.getClientId(),
                    null,
                    effectiveTenantId,
                    OAuth2GrantType.CLIENT_CREDENTIALS,
                    grantedScopes,
                    null,
                    issuedAt,
                    expiresAt
            ));
        }

        return OAuth2TokenResponse.builder()
                .accessToken(rawAccessToken)
                .tokenType("Bearer")
                .expiresIn(accessTtl.getSeconds())
                .scope(OAuth2ScopeUtil.formatScopes(grantedScopes))
                .build();
    }

    /**
     * 在进程内无异常探测校验原始不透明访问令牌是否有效
     *
     * @param rawAccessToken 原始 Bearer 访问令牌
     * @return 有效令牌记录；令牌为空、不存在或已过期时返回 {@code null}
     */
    public OAuth2AccessToken validateAccessToken(String rawAccessToken) {
        if (rawAccessToken == null || rawAccessToken.isBlank()) {
            return null;
        }
        String tokenHash = OAuth2TokenGenerator.hashToken(rawAccessToken.trim());
        OAuth2AccessToken token = tokenStore.findAccessTokenByHash(tokenHash);
        if (token == null) {
            return null;
        }
        if (token.isExpired(clock.instant())) {
            tokenStore.deleteAccessTokenByHash(tokenHash);
            return null;
        }
        return token;
    }

    /**
     * 强制校验原始不透明访问令牌，无效或过期时抛出 RFC 6750 401 {@link OAuth2ProtocolException}
     *
     * @param rawAccessToken 原始 Bearer 访问令牌
     * @return 有效令牌记录
     */
    public OAuth2AccessToken requireValidAccessToken(String rawAccessToken) {
        OAuth2AccessToken token = validateAccessToken(rawAccessToken);
        if (token == null) {
            throw OAuth2ProtocolException.invalidAccessToken("访问令牌无效或已过期");
        }
        return token;
    }

    /**
     * 委托当前 {@link OAuth2JwsSigner} 签发标准 Compact JWS
     *
     * @param header 附加头部参数（可为空）
     * @param claims JWT Claims 字典
     * @return 三段式 Compact JWS
     */
    public String signJwt(Map<String, Object> header, Map<String, Object> claims) {
        return jwsSigner.sign(header, claims);
    }

    /**
     * 获取客户端加载器引用
     *
     * @return {@link OAuth2ClientLoader}
     */
    public OAuth2ClientLoader getClientLoader() {
        return clientLoader;
    }

    private String resolveIssuer(String fallbackBaseUri) {
        String configured = properties.getIssuer();
        if (configured != null && !configured.isBlank()) {
            return stripTrailingSlash(configured.trim());
        }
        if (fallbackBaseUri != null && !fallbackBaseUri.isBlank()) {
            return stripTrailingSlash(fallbackBaseUri.trim());
        }
        throw new IllegalStateException("未配置 ateng.boot.oauth2.server.issuer 且当前调用缺少请求上下文基础 URL");
    }

    private static Set<String> resolveGrantedScopes(OAuth2Client client, String requestedScope) {
        Set<String> allowed = client.getAllowedScopes();
        Set<String> parsed = OAuth2ScopeUtil.parseScopes(requestedScope);
        if (parsed.isEmpty()) {
            return allowed;
        }
        Set<String> granted = new LinkedHashSet<>(parsed.size());
        for (String scope : parsed) {
            if (!allowed.contains(scope)) {
                throw OAuth2ProtocolException.invalidScope("请求的 scope 超出客户端允许范围: " + scope);
            }
            granted.add(scope);
        }
        return Collections.unmodifiableSet(granted);
    }

    private static String resolveEffectiveTenantId(String explicitTenantId, OAuth2Client client) {
        if (explicitTenantId != null && !explicitTenantId.isBlank()) {
            return explicitTenantId.trim();
        }
        if (client.getTenantId() != null && !client.getTenantId().isBlank()) {
            return client.getTenantId().trim();
        }
        String ctxTenant = TenantContextHolder.getTenantId();
        return (ctxTenant != null && !ctxTenant.isBlank()) ? ctxTenant.trim() : null;
    }

    private static String stripTrailingSlash(String uri) {
        String result = uri;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String joinUrl(String base, String path) {
        String normalizedPath = (path != null && path.startsWith("/")) ? path : ("/" + (path != null ? path : ""));
        return base + normalizedPath;
    }
}
