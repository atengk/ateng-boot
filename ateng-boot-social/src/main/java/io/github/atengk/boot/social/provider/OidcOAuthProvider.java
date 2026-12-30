package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.social.config.OidcAppConfig;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.exception.SocialHttpException;
import io.github.atengk.boot.social.exception.SocialOidcTokenException;
import io.github.atengk.boot.social.exception.SocialUnsupportedOperationException;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.http.SocialHttpResponse;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialProviderType;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.provider.oidc.OidcDiscoveryMetadata;
import io.github.atengk.boot.social.provider.oidc.OidcJwkSet;
import io.github.atengk.boot.social.provider.oidc.OidcJwsVerifier;
import io.github.atengk.boot.social.provider.oidc.OidcMetadataManager;
import io.github.atengk.boot.social.support.SocialRandomUtil;

import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 标准通用 OpenID Connect (OIDC) 纯 JDK 17 + Spring 6 RestClient 适配器
 * <p>
 * 零第三方 JOSE 依赖实现通用 OIDC 授权码流，完整落实五道安全红线：
 * 1. 非对称 JWS 严格白名单（RS256/384/512、PS256/384/512、ES256/384/512 P1363），无条件拒绝 {@code alg=none} 与 {@code HS*}；
 * 2. 严格校验 {@code iss}、{@code sub}、{@code aud}/{@code azp}、{@code exp}/{@code nbf}（含时钟偏移）与恒定时间 {@code nonce}；
 * 3. Discovery/JWKS 纯 JDK 有界 TTL 缓存，支持未知 {@code kid} 密钥轮换刷新并按单 {@code issuer} 施加防 DoS 冷却窗口；
 * 4. {@code userinfo} 拉取与 {@code userinfo.sub == id_token.sub} 强一致校对，支持关闭或缺失端点时回退 {@code id_token}；
 * 5. 默认强制 {@code https://} 端点传输防卫（仅显式开启 {@code allow-insecure-http} 时放行 {@code http://}）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class OidcOAuthProvider extends AbstractOAuth2Provider {

    private static final List<String> DEFAULT_SCOPES = List.of("openid", "profile", "email");

    private final AtengSocialProperties.OidcGlobalConfig globalOidcConfig;
    private final Clock clock;
    private final OidcMetadataManager metadataManager;
    private final OidcJwsVerifier jwsVerifier;

    public OidcOAuthProvider(SocialHttpClient httpClient) {
        this(httpClient, new AtengSocialProperties.OidcGlobalConfig(), 10_000L, Clock.systemUTC());
    }

    public OidcOAuthProvider(SocialHttpClient httpClient,
                             AtengSocialProperties.OidcGlobalConfig oidcGlobalConfig,
                             long maxCacheSize) {
        this(httpClient, oidcGlobalConfig, maxCacheSize, Clock.systemUTC());
    }

    public OidcOAuthProvider(SocialHttpClient httpClient,
                             AtengSocialProperties.OidcGlobalConfig oidcGlobalConfig,
                             long maxCacheSize,
                             Clock clock) {
        this(httpClient,
                oidcGlobalConfig,
                new OidcMetadataManager(httpClient,
                        oidcGlobalConfig != null ? oidcGlobalConfig : new AtengSocialProperties.OidcGlobalConfig(),
                        maxCacheSize,
                        clock != null ? clock : Clock.systemUTC()),
                clock);
    }

    public OidcOAuthProvider(SocialHttpClient httpClient,
                             AtengSocialProperties.OidcGlobalConfig oidcGlobalConfig,
                             OidcMetadataManager metadataManager,
                             Clock clock) {
        super(httpClient);
        this.globalOidcConfig = oidcGlobalConfig != null
                ? oidcGlobalConfig : new AtengSocialProperties.OidcGlobalConfig();
        this.clock = clock != null ? clock : Clock.systemUTC();
        if (metadataManager == null) {
            throw new IllegalArgumentException("OidcMetadataManager 不能为空");
        }
        this.metadataManager = metadataManager;
        this.jwsVerifier = new OidcJwsVerifier();
    }

    @Override
    public String providerType() {
        return SocialProviderType.OIDC.getCode();
    }

    @Override
    public boolean supportsPkce() {
        return true;
    }

    @Override
    public boolean isPkceEnabled(SocialAppConfig config) {
        return config == null || !Boolean.FALSE.equals(config.getPkce());
    }

    @Override
    public boolean supportsNonce() {
        return true;
    }

    @Override
    public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
        String clientId = requireClientId(config, "clientId");
        String authorizationEndpoint = metadataManager.resolveAuthorizationEndpoint(config);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("response_type", "code");
        params.put("client_id", clientId);
        params.put("redirect_uri", resolveCallbackRedirectUri(config, context));
        params.put("scope", resolveScopes(config, " ", DEFAULT_SCOPES));
        if (context != null && hasText(context.getState())) {
            params.put("state", context.getState());
        }
        if (context != null && hasText(context.getNonce())) {
            params.put("nonce", context.getNonce());
        }
        appendPkceIfEnabled(params, config, context);
        return buildUrl(authorizationEndpoint, params);
    }

    @Override
    public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
        // 1. 校验授权码与必要元数据端点
        String code = validateCallbackAndExtractCode(config, callback);
        String clientId = requireClientId(config, "clientId");
        OidcDiscoveryMetadata metadata = metadataManager.resolveMetadata(config);
        if (!hasText(metadata.getTokenEndpoint()) || !hasText(metadata.getJwksUri())) {
            throw new SocialAuthException("OIDC 应用 [" + config.getAppKey()
                    + "] 元数据缺少必填的 token_endpoint 或 jwks_uri");
        }

        // 2. 向令牌端点换取 access_token、refresh_token 与 id_token
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code);
        form.put("client_id", clientId);
        if (hasText(config.getClientSecret())) {
            form.put("client_secret", config.getClientSecret());
        }
        String callbackRedirectUri = resolveCallbackRedirectUri(config, context);
        if (hasText(callbackRedirectUri)) {
            form.put("redirect_uri", callbackRedirectUri);
        }
        if (isPkceEnabled(config) && context != null) {
            String codeVerifier = context.resolveCodeVerifier();
            if (hasText(codeVerifier)) {
                form.put("code_verifier", codeVerifier);
            }
        }

        SocialHttpResponse tokenResp = httpClient.postForm(
                config.getAppKey(), metadata.getTokenEndpoint(), form, Map.of("Accept", "application/json"));
        Map<String, Object> tokenMap = parseJsonObjectOrThrow(tokenResp, config, "换取 OIDC 令牌");
        checkOAuthError(tokenMap, config, "换取 OIDC 令牌", null);

        String idToken = getString(tokenMap, "id_token");
        if (!hasText(idToken)) {
            throw new SocialOidcTokenException("OIDC 令牌响应缺少 id_token");
        }
        String accessToken = getString(tokenMap, "access_token");

        // 3. 解析并验证 id_token 算法白名单、非对称 JWS 签名（含密钥轮换冷却节流）与 Claims 集合
        OidcJwsVerifier.ParsedJwt parsedJwt = jwsVerifier.parseJwt(idToken);
        OidcJwkSet jwkSet = metadataManager.getJwkSet(config, metadata);
        OidcJwsVerifier.VerifyOutcome outcome = jwsVerifier.verifySignature(parsedJwt, jwkSet);
        if (outcome == OidcJwsVerifier.VerifyOutcome.KEY_NOT_FOUND) {
            OidcJwkSet refreshed = metadataManager.forceRefreshJwkSetIfAllowed(
                    config, metadata, parsedJwt.kid());
            if (refreshed == null) {
                throw new SocialOidcTokenException("OIDC id_token 密钥 [kid=" + parsedJwt.kid()
                        + "] 未命中缓存且处于 JWKS 强制刷新冷却窗口内");
            }
            outcome = jwsVerifier.verifySignature(parsedJwt, refreshed);
        }
        if (outcome != OidcJwsVerifier.VerifyOutcome.VERIFIED) {
            throw new SocialOidcTokenException("OIDC id_token 签名验证失败: outcome=" + outcome
                    + ", alg=" + parsedJwt.alg() + ", kid=" + parsedJwt.kid());
        }

        OidcAppConfig oidcConfig = config.getOidc();
        Duration clockSkew = (oidcConfig != null && oidcConfig.getClockSkew() != null)
                ? oidcConfig.getClockSkew() : globalOidcConfig.getClockSkew();
        String expectedIssuer = firstNonBlank(
                metadata.getIssuer(), oidcConfig != null ? oidcConfig.getIssuerUri() : null);
        String expectedNonce = context != null ? context.resolveNonce() : null;
        jwsVerifier.verifyClaims(parsedJwt.claims(), expectedIssuer, clientId, expectedNonce, clockSkew, clock);

        // 4. 按需拉取 UserInfo 并强校 userinfo.sub == id_token.sub（关闭或缺失端点时安全回退 id_token）
        Map<String, Object> claims = parsedJwt.claims();
        String idTokenSub = getString(claims, "sub");
        String verifiedIssuer = getString(claims, "iss");

        boolean fetchUserInfo = oidcConfig == null || oidcConfig.isFetchUserInfo();
        Map<String, Object> userInfoMap = Collections.emptyMap();
        if (fetchUserInfo && hasText(metadata.getUserInfoEndpoint()) && hasText(accessToken)) {
            Map<String, String> userHeaders = Map.of(
                    "Authorization", "Bearer " + accessToken,
                    "Accept", "application/json"
            );
            SocialHttpResponse userResp = httpClient.get(
                    config.getAppKey(), metadata.getUserInfoEndpoint(), null, userHeaders);
            userInfoMap = parseJsonObjectOrThrow(userResp, config, "获取 OIDC UserInfo", accessToken, idToken);
            String userInfoSub = getString(userInfoMap, "sub");
            if (!hasText(userInfoSub) || !CryptoUtil.constantTimeEquals(idTokenSub, userInfoSub)) {
                throw new SocialOidcTokenException("OIDC UserInfo 响应 sub [" + userInfoSub
                        + "] 与已验签 id_token sub [" + idTokenSub + "] 不一致");
            }
        }

        Map<String, Object> mergedRaw = new LinkedHashMap<>(claims);
        if (!userInfoMap.isEmpty()) {
            mergedRaw.putAll(userInfoMap);
        }

        String email = firstNonBlank(getString(userInfoMap, "email"), getString(claims, "email"));
        Boolean emailVerified = userInfoMap.containsKey("email_verified")
                ? getBoolean(userInfoMap, "email_verified") : getBoolean(claims, "email_verified");
        String phone = firstNonBlank(getString(userInfoMap, "phone_number"), getString(claims, "phone_number"));
        Boolean phoneVerified = userInfoMap.containsKey("phone_number_verified")
                ? getBoolean(userInfoMap, "phone_number_verified") : getBoolean(claims, "phone_number_verified");
        String nickname = firstNonBlank(
                getString(userInfoMap, "name"), getString(claims, "name"),
                getString(userInfoMap, "nickname"), getString(claims, "nickname"),
                getString(userInfoMap, "preferred_username"), getString(claims, "preferred_username")
        );
        String username = firstNonBlank(
                getString(userInfoMap, "preferred_username"), getString(claims, "preferred_username"),
                getString(userInfoMap, "nickname"), getString(claims, "nickname"),
                idTokenSub
        );
        String avatar = firstNonBlank(getString(userInfoMap, "picture"), getString(claims, "picture"));

        SocialToken token = SocialToken.builder()
                .accessToken(accessToken)
                .refreshToken(getString(tokenMap, "refresh_token"))
                .expireIn(getLong(tokenMap, "expires_in", 0L))
                .tokenType(firstNonBlank(getString(tokenMap, "token_type"), "Bearer"))
                .scope(getString(tokenMap, "scope"))
                .idToken(idToken)
                .openId(idTokenSub)
                .tenantScopeId(verifiedIssuer)
                .rawAttributes(tokenMap)
                .build();

        return SocialUser.builder()
                .provider(providerType())
                .appKey(config.getAppKey())
                .tenantScopeId(verifiedIssuer)
                .providerUserId(idTokenSub)
                .openId(idTokenSub)
                .nickname(nickname)
                .username(username)
                .avatar(avatar)
                .email(email)
                .emailVerified(emailVerified)
                .phone(phone)
                .phoneVerified(phoneVerified)
                .token(token)
                .rawAttributes(Collections.unmodifiableMap(mergedRaw))
                .build();
    }

    @Override
    public SocialToken refreshToken(SocialAppConfig config, String refreshToken) {
        String clientId = requireClientId(config, "clientId");
        if (!hasText(refreshToken)) {
            throw new IllegalArgumentException("刷新令牌 [refreshToken] 不能为空");
        }
        OidcDiscoveryMetadata metadata = metadataManager.resolveMetadata(config);
        if (!hasText(metadata.getTokenEndpoint())) {
            throw new SocialUnsupportedOperationException(providerType(), "refreshToken");
        }

        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", refreshToken);
        form.put("client_id", clientId);
        if (hasText(config.getClientSecret())) {
            form.put("client_secret", config.getClientSecret());
        }

        SocialHttpResponse response = httpClient.postForm(
                config.getAppKey(), metadata.getTokenEndpoint(), form, Map.of("Accept", "application/json"));
        Map<String, Object> tokenMap = parseJsonObjectOrThrow(response, config, "刷新 OIDC 访问令牌", refreshToken);
        checkOAuthError(tokenMap, config, "刷新 OIDC 访问令牌", refreshToken);

        String accessToken = getString(tokenMap, "access_token");
        if (!hasText(accessToken)) {
            throw new SocialAuthException("OIDC 令牌续期响应缺少 access_token");
        }
        return SocialToken.builder()
                .accessToken(accessToken)
                .refreshToken(firstNonBlank(getString(tokenMap, "refresh_token"), refreshToken))
                .expireIn(getLong(tokenMap, "expires_in", 0L))
                .tokenType(firstNonBlank(getString(tokenMap, "token_type"), "Bearer"))
                .scope(getString(tokenMap, "scope"))
                .idToken(getString(tokenMap, "id_token"))
                .tenantScopeId(metadata.getIssuer())
                .rawAttributes(tokenMap)
                .build();
    }

    @Override
    public void revokeToken(SocialAppConfig config, String token) {
        String clientId = requireClientId(config, "clientId");
        if (!hasText(token)) {
            throw new IllegalArgumentException("待吊销令牌 [token] 不能为空");
        }
        OidcDiscoveryMetadata metadata = metadataManager.resolveMetadata(config);
        if (!hasText(metadata.getRevocationEndpoint())) {
            throw new SocialUnsupportedOperationException(providerType(), "revokeToken");
        }

        Map<String, String> form = new LinkedHashMap<>();
        form.put("token", token);
        form.put("client_id", clientId);
        if (hasText(config.getClientSecret())) {
            form.put("client_secret", config.getClientSecret());
        }

        SocialHttpResponse response = httpClient.postForm(
                config.getAppKey(), metadata.getRevocationEndpoint(), form, Map.of("Accept", "application/json"));
        if (response == null) {
            throw new SocialHttpException("OIDC 吊销令牌端点未返回响应");
        }
        if (!response.isSuccess()) {
            String safeBody = SocialRandomUtil.maskSensitive(
                    response.getBody(), config.getClientSecret(), token);
            throw new SocialHttpException("OIDC 令牌吊销 HTTP 状态异常: status=" + response.getStatusCode()
                    + (hasText(safeBody) ? ", body=" + safeBody : ""));
        }
    }

    private void checkOAuthError(Map<String, Object> tokenMap,
                                 SocialAppConfig config,
                                 String sceneDesc,
                                 String extraSecret) {
        String error = getString(tokenMap, "error");
        if (error != null) {
            String desc = firstNonBlank(getString(tokenMap, "error_description"), error);
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    sceneDesc + " 失败: " + desc, config.getClientSecret(), extraSecret));
        }
    }

    private static boolean hasText(String str) {
        return str != null && !str.isBlank();
    }
}
