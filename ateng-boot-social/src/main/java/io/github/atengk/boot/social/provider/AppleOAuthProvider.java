package io.github.atengk.boot.social.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.config.AppleAppConfig;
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

import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Sign in with Apple 原生登录与令牌吊销纯 JDK 17 + Spring 6 RestClient 适配器
 * <p>
 * 零第三方 JWT/OAuth 库依赖，专注原生移动应用直传场景：
 * <ol>
 *     <li><b>{@link #directExchangeUser}</b>：复用 {@link OidcJwsVerifier} 与 {@link OidcMetadataManager} 校验
 *     Apple 原生 {@code identityToken}（非对称 {@code RS256} 签名、JWKS 缓存与 30s 防 DoS 冷却、{@code iss}/{@code aud}/{@code exp}
 *     及可选 {@code rawNonce}/{@code nonce}）；若同时携带 {@code authorizationCode} 且配置齐 {@code teamId}/{@code keyId}/{@code .p8}
 *     私钥，则基于纯 JDK 17 {@code SHA256withECDSAinP1363Format} 动态签发 {@code ES256 client_secret} 向 Apple
 *     {@code auth/token} 换取 {@code refresh_token} 并强制校对响应 {@code id_token.sub} 一致性；</li>
 *     <li><b>{@link #revokeToken}</b>：动态签发 {@code ES256 client_secret} 调用 Apple {@code auth/revoke}
 *     （{@code token_type_hint=refresh_token}）完成合规注销吊销；</li>
 *     <li>Web 重定向 {@code buildAuthorizeUrl} / {@code exchangeUser} 与 {@code refreshToken} 暂不提供，默认抛出 {@code 7011}。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class AppleOAuthProvider extends AbstractOAuth2Provider {

    private static final String PEM_PRIVATE_KEY_HEADER = "-----BEGIN PRIVATE KEY-----";
    private static final String PEM_PRIVATE_KEY_FOOTER = "-----END PRIVATE KEY-----";
    private static final Duration DEFAULT_CLIENT_SECRET_TTL = Duration.ofMinutes(5);
    private static final Duration MAX_CLIENT_SECRET_TTL = Duration.ofDays(180);
    private static final int ES256_P1363_SIGNATURE_LENGTH = 64;
    private static final ECParameterSpec P256_PARAM_SPEC = loadP256ParameterSpec();
    /**
     * 独立于全局 {@link JsonUtil#init(ObjectMapper)} 的不可变 JWT 协议序列化器。
     * 避免宿主启用 {@code ateng.boot.web.long-to-string=true} 时将 {@code iat}/{@code exp}
     * 序列化为 JSON 字符串，确保严格满足 RFC 7519 Section 2 NumericDate 数值规范。
     */
    private static final ObjectMapper JWT_OBJECT_MAPPER = JsonUtil.createDefaultObjectMapper();

    private final AtengSocialProperties.OidcGlobalConfig globalOidcConfig;
    private final OidcMetadataManager metadataManager;
    private final OidcJwsVerifier jwsVerifier;
    private final Clock clock;

    public AppleOAuthProvider(SocialHttpClient httpClient) {
        this(httpClient, new AtengSocialProperties.OidcGlobalConfig(), 10_000L);
    }

    public AppleOAuthProvider(SocialHttpClient httpClient,
                              AtengSocialProperties.OidcGlobalConfig oidcGlobalConfig,
                              long maxCacheSize) {
        this(httpClient,
                oidcGlobalConfig,
                new OidcMetadataManager(httpClient,
                        oidcGlobalConfig != null ? oidcGlobalConfig : new AtengSocialProperties.OidcGlobalConfig(),
                        maxCacheSize,
                        Clock.systemUTC()),
                Clock.systemUTC());
    }

    public AppleOAuthProvider(SocialHttpClient httpClient,
                              AtengSocialProperties.OidcGlobalConfig oidcGlobalConfig,
                              OidcMetadataManager metadataManager,
                              Clock clock) {
        super(httpClient);
        this.globalOidcConfig = oidcGlobalConfig != null
                ? oidcGlobalConfig : new AtengSocialProperties.OidcGlobalConfig();
        if (metadataManager == null) {
            throw new IllegalArgumentException("OidcMetadataManager 不能为空");
        }
        this.metadataManager = metadataManager;
        this.jwsVerifier = new OidcJwsVerifier();
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    @Override
    public String providerType() {
        return SocialProviderType.APPLE.getCode();
    }

    @Override
    public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
        throw new SocialUnsupportedOperationException(providerType(), "buildAuthorizeUrl");
    }

    @Override
    public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
        throw new SocialUnsupportedOperationException(providerType(), "exchangeUser");
    }

    @Override
    public SocialUser directExchangeUser(SocialAppConfig config, SocialCallback callback) {
        if (config == null) {
            throw new IllegalArgumentException("社交应用配置 [SocialAppConfig] 不能为空");
        }
        if (callback == null) {
            throw new IllegalArgumentException("第三方回调参数 [SocialCallback] 不能为空");
        }
        if (hasText(callback.getError())) {
            String desc = firstNonBlank(callback.getErrorDescription(), callback.getError());
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "Apple 授权拒绝或回调异常: " + callback.getError() + " - " + desc,
                    config.getClientSecret(),
                    config.getApple() != null ? config.getApple().getPrivateKeyPem() : null));
        }

        String clientId = requireClientId(config, "clientId");
        AppleAppConfig appleConfig = config.getApple() != null ? config.getApple() : new AppleAppConfig();
        boolean allowInsecureHttp = resolveAllowInsecureHttp(appleConfig);
        Duration clockSkew = resolveClockSkew(appleConfig);

        // 1. 提取原生 identityToken 与可选 nonce 参数
        Map<String, String> extraParams = callback.getExtraParams();
        String identityToken = firstNonBlank(extraParams.get("identityToken"), extraParams.get("id_token"));
        if (!hasText(identityToken)) {
            throw new SocialOidcTokenException("Apple 原生登录缺少必填参数 [identityToken]");
        }
        String rawNonce = trimToNull(extraParams.get("rawNonce"));
        String literalNonce = trimToNull(extraParams.get("nonce"));

        OidcDiscoveryMetadata metadata = buildMetadata(appleConfig);
        metadataManager.validateEndpointUrl(metadata.getIssuer(), allowInsecureHttp, "issuerUri");
        metadataManager.validateEndpointUrl(metadata.getJwksUri(), allowInsecureHttp, "jwks_uri");

        // 2. 验签原生 identityToken（RS256 + JWKS 缓存与轮换冷却 + iss/aud/exp/nonce）
        String expectedNonce = rawNonce != null ? DigestUtil.sha256Hex(rawNonce) : literalNonce;
        Map<String, Object> claims = verifyIdTokenAndClaims(
                config, metadata, clientId, identityToken, expectedNonce, allowInsecureHttp, clockSkew);
        // 若调用方同时提供 rawNonce 与 nonce，双方均须与已验签声明一致以杜绝歧义放行
        if (rawNonce != null && literalNonce != null) {
            String actualNonce = getString(claims, "nonce");
            if (!CryptoUtil.constantTimeEquals(literalNonce, actualNonce)) {
                throw new SocialOidcTokenException("Apple identityToken 防重放 nonce 校验失败");
            }
        }

        String sub = getString(claims, "sub");
        String verifiedIssuer = getString(claims, "iss");

        // 3. 若同时携带 authorizationCode 且 .p8 三件套完整，则换取 refresh_token 供后续注销吊销
        String authorizationCode = callback.resolveEffectiveCode();
        Map<String, Object> tokenExchangeRaw = Collections.emptyMap();
        String accessToken = null;
        String refreshToken = null;
        long expireIn = 0L;
        String tokenType = "Bearer";

        int configuredSecretParts = countConfiguredSecretParts(appleConfig);
        if (hasText(authorizationCode)) {
            if (configuredSecretParts == 3) {
                tokenExchangeRaw = exchangeAuthorizationCode(
                        config, appleConfig, metadata, clientId, authorizationCode,
                        identityToken, sub, allowInsecureHttp, clockSkew);
                accessToken = getString(tokenExchangeRaw, "access_token");
                refreshToken = getString(tokenExchangeRaw, "refresh_token");
                expireIn = getLong(tokenExchangeRaw, "expires_in", 0L);
                tokenType = firstNonBlank(getString(tokenExchangeRaw, "token_type"), "Bearer");
            } else if (configuredSecretParts > 0) {
                throw new SocialAuthException(
                        "Apple 授权码换取 refresh_token 需要同时配置 teamId、keyId 与 privateKeyPem 三项凭据");
            }
        }

        String email = getString(claims, "email");
        Boolean emailVerified = getBoolean(claims, "email_verified");

        SocialToken token = SocialToken.builder()
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .expireIn(expireIn)
                .tokenType(tokenType)
                .idToken(identityToken)
                .openId(sub)
                .tenantScopeId(verifiedIssuer)
                .rawAttributes(tokenExchangeRaw)
                .build();

        return SocialUser.builder()
                .provider(providerType())
                .appKey(config.getAppKey())
                .tenantScopeId(verifiedIssuer)
                .providerUserId(sub)
                .openId(sub)
                .username(firstNonBlank(email, sub))
                .email(email)
                .emailVerified(emailVerified)
                .token(token)
                .rawAttributes(Collections.unmodifiableMap(new LinkedHashMap<>(claims)))
                .build();
    }

    @Override
    public void revokeToken(SocialAppConfig config, String token) {
        if (config == null) {
            throw new IllegalArgumentException("社交应用配置 [SocialAppConfig] 不能为空");
        }
        if (!hasText(token)) {
            throw new IllegalArgumentException("待吊销令牌 [token] 不能为空");
        }
        String clientId = requireClientId(config, "clientId");
        AppleAppConfig appleConfig = config.getApple() != null ? config.getApple() : new AppleAppConfig();
        if (countConfiguredSecretParts(appleConfig) != 3) {
            throw new SocialAuthException(
                    "Apple 令牌吊销需要完整配置 teamId、keyId 与 privateKeyPem 三项凭据");
        }

        boolean allowInsecureHttp = resolveAllowInsecureHttp(appleConfig);
        OidcDiscoveryMetadata metadata = buildMetadata(appleConfig);
        metadataManager.validateEndpointUrl(metadata.getRevocationEndpoint(), allowInsecureHttp, "revocation_endpoint");

        String clientSecret = buildClientSecretJwt(appleConfig, clientId, metadata.getIssuer());
        Map<String, String> form = new LinkedHashMap<>();
        form.put("client_id", clientId);
        form.put("client_secret", clientSecret);
        form.put("token", token.trim());
        form.put("token_type_hint", "refresh_token");

        SocialHttpResponse response = httpClient.postForm(
                config.getAppKey(), metadata.getRevocationEndpoint(), form, Map.of("Accept", "application/json"));
        if (response == null) {
            throw new SocialHttpException("Apple 令牌吊销端点未返回响应");
        }
        if (!response.isSuccess()) {
            String safeBody = SocialRandomUtil.maskSensitive(
                    response.getBody(), appleConfig.getPrivateKeyPem(), clientSecret, token, config.getClientSecret());
            throw new SocialHttpException("Apple 令牌吊销 HTTP 状态异常: status=" + response.getStatusCode()
                    + (hasText(safeBody) ? ", body=" + safeBody : ""));
        }
    }

    // ==================== 内部 JWS 验签、授权码换取与 ES256 签发 ====================

    private Map<String, Object> verifyIdTokenAndClaims(SocialAppConfig config,
                                                       OidcDiscoveryMetadata metadata,
                                                       String clientId,
                                                       String idToken,
                                                       String expectedNonce,
                                                       boolean allowInsecureHttp,
                                                       Duration clockSkew) {
        OidcJwsVerifier.ParsedJwt parsedJwt = jwsVerifier.parseJwt(idToken);
        OidcJwkSet jwkSet = metadataManager.getJwkSet(config, metadata, allowInsecureHttp);
        OidcJwsVerifier.VerifyOutcome outcome = jwsVerifier.verifySignature(parsedJwt, jwkSet);
        if (outcome == OidcJwsVerifier.VerifyOutcome.KEY_NOT_FOUND) {
            OidcJwkSet refreshed = metadataManager.forceRefreshJwkSetIfAllowed(
                    config, metadata, parsedJwt.kid(), allowInsecureHttp);
            if (refreshed == null) {
                throw new SocialOidcTokenException("Apple id_token 密钥 [kid=" + parsedJwt.kid()
                        + "] 未命中缓存且处于 JWKS 强制刷新冷却窗口内");
            }
            outcome = jwsVerifier.verifySignature(parsedJwt, refreshed);
        }
        if (outcome != OidcJwsVerifier.VerifyOutcome.VERIFIED) {
            throw new SocialOidcTokenException("Apple id_token 签名验证失败: outcome=" + outcome
                    + ", alg=" + parsedJwt.alg() + ", kid=" + parsedJwt.kid());
        }
        jwsVerifier.verifyClaims(parsedJwt.claims(), metadata.getIssuer(), clientId, expectedNonce, clockSkew, clock);
        return parsedJwt.claims();
    }

    private Map<String, Object> exchangeAuthorizationCode(SocialAppConfig config,
                                                          AppleAppConfig appleConfig,
                                                          OidcDiscoveryMetadata metadata,
                                                          String clientId,
                                                          String authorizationCode,
                                                          String nativeIdentityToken,
                                                          String nativeSub,
                                                          boolean allowInsecureHttp,
                                                          Duration clockSkew) {
        metadataManager.validateEndpointUrl(metadata.getTokenEndpoint(), allowInsecureHttp, "token_endpoint");
        String clientSecret = buildClientSecretJwt(appleConfig, clientId, metadata.getIssuer());

        // 原生 iOS authorizationCode 流程不传 redirect_uri
        Map<String, String> form = new LinkedHashMap<>();
        form.put("client_id", clientId);
        form.put("client_secret", clientSecret);
        form.put("code", authorizationCode);
        form.put("grant_type", "authorization_code");

        SocialHttpResponse tokenResp = httpClient.postForm(
                config.getAppKey(), metadata.getTokenEndpoint(), form, Map.of("Accept", "application/json"));
        Map<String, Object> tokenMap = parseJsonObjectOrThrow(
                tokenResp, config, "换取 Apple 授权码令牌",
                appleConfig.getPrivateKeyPem(), clientSecret, authorizationCode, nativeIdentityToken);

        String error = getString(tokenMap, "error");
        if (error != null) {
            String desc = firstNonBlank(getString(tokenMap, "error_description"), error);
            throw new SocialAuthException(SocialRandomUtil.maskSensitive(
                    "Apple 授权码换取令牌失败: " + desc,
                    appleConfig.getPrivateKeyPem(), clientSecret, authorizationCode, config.getClientSecret()));
        }

        // 若响应附带 id_token，须经 JWKS 验签并强校 sub 一致性，防止混用他人授权码
        String exchangedIdToken = getString(tokenMap, "id_token");
        if (hasText(exchangedIdToken)) {
            Map<String, Object> exchangedClaims = verifyIdTokenAndClaims(
                    config, metadata, clientId, exchangedIdToken, null, allowInsecureHttp, clockSkew);
            String exchangedSub = getString(exchangedClaims, "sub");
            if (!CryptoUtil.constantTimeEquals(nativeSub, exchangedSub)) {
                throw new SocialOidcTokenException(
                        "Apple auth/token 响应 id_token sub 与原生 identityToken sub 不一致");
            }
        }

        if (!hasText(getString(tokenMap, "refresh_token"))) {
            throw new SocialAuthException("Apple 授权码换取响应缺少 refresh_token");
        }
        return tokenMap;
    }

    /**
     * 基于纯 JDK 17 {@code SHA256withECDSAinP1363Format} 动态签发 Apple {@code ES256 client_secret} JWT
     *
     * @param appleConfig    Apple 专有配置（teamId / keyId / privateKeyPem）
     * @param clientId       Apple 应用标识（Bundle ID 或 Services ID）
     * @param audienceIssuer 发行方受众地址（通常为 {@code https://appleid.apple.com}）
     * @return Compact JWS 格式的 {@code client_secret}
     */
    String buildClientSecretJwt(AppleAppConfig appleConfig, String clientId, String audienceIssuer) {
        Duration ttl = appleConfig.getClientSecretTtl() != null
                ? appleConfig.getClientSecretTtl() : DEFAULT_CLIENT_SECRET_TTL;
        if (ttl.isZero() || ttl.isNegative() || ttl.compareTo(MAX_CLIENT_SECRET_TTL) > 0) {
            throw new SocialAuthException("Apple clientSecretTtl 必须大于 0 且不超过 180 天");
        }

        PrivateKey privateKey = parseP256PrivateKey(appleConfig.getPrivateKeyPem());
        long nowSec = clock.instant().getEpochSecond();
        long expSec = nowSec + Math.max(1L, ttl.toSeconds());

        Map<String, Object> header = new LinkedHashMap<>();
        header.put("alg", "ES256");
        header.put("kid", appleConfig.getKeyId().trim());
        header.put("typ", "JWT");

        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", appleConfig.getTeamId().trim());
        claims.put("iat", nowSec);
        claims.put("exp", expSec);
        claims.put("aud", audienceIssuer);
        claims.put("sub", clientId);

        try {
            String headerEnc = CryptoUtil.encodeBase64Url(JWT_OBJECT_MAPPER.writeValueAsBytes(header));
            String payloadEnc = CryptoUtil.encodeBase64Url(JWT_OBJECT_MAPPER.writeValueAsBytes(claims));
            byte[] signingInput = (headerEnc + "." + payloadEnc).getBytes(StandardCharsets.US_ASCII);

            Signature signature = Signature.getInstance("SHA256withECDSAinP1363Format");
            signature.initSign(privateKey);
            signature.update(signingInput);
            byte[] sigBytes = signature.sign();
            if (sigBytes.length != ES256_P1363_SIGNATURE_LENGTH) {
                throw new SocialAuthException("Apple ES256 client_secret 签名长度异常: " + sigBytes.length);
            }
            return headerEnc + "." + payloadEnc + "." + CryptoUtil.encodeBase64Url(sigBytes);
        } catch (SocialAuthException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SocialAuthException("签发 Apple ES256 client_secret JWT 失败", ex);
        }
    }

    private static PrivateKey parseP256PrivateKey(String privateKeyPem) {
        if (!hasText(privateKeyPem)) {
            throw new SocialAuthException("Apple privateKeyPem 不能为空");
        }
        try {
            String normalized = privateKeyPem
                    .replace(PEM_PRIVATE_KEY_HEADER, "")
                    .replace(PEM_PRIVATE_KEY_FOOTER, "")
                    .replaceAll("\\s+", "");
            byte[] derBytes = Base64.getDecoder().decode(normalized);
            PrivateKey privateKey = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(derBytes));
            if (!(privateKey instanceof ECPrivateKey ecKey)) {
                throw new SocialAuthException("Apple 私钥必须为 EC PKCS#8 (.p8) 格式");
            }
            ECParameterSpec params = ecKey.getParams();
            if (params == null || !P256_PARAM_SPEC.getOrder().equals(params.getOrder())
                    || !P256_PARAM_SPEC.getGenerator().equals(params.getGenerator())) {
                throw new SocialAuthException("Apple 私钥必须使用 P-256 (secp256r1) 椭圆曲线");
            }
            return privateKey;
        } catch (SocialAuthException ex) {
            throw ex;
        } catch (Exception ex) {
            // 严禁在异常消息中回显私钥原文
            throw new SocialAuthException("解析 Apple PKCS#8 (.p8) 私钥失败，请检查 PEM 格式");
        }
    }

    private static ECParameterSpec loadP256ParameterSpec() {
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            return parameters.getParameterSpec(ECParameterSpec.class);
        } catch (Exception ex) {
            throw new IllegalStateException("JDK 17 环境不支持 secp256r1 曲线参数", ex);
        }
    }

    private OidcDiscoveryMetadata buildMetadata(AppleAppConfig appleConfig) {
        return OidcDiscoveryMetadata.builder()
                .issuer(firstNonBlank(trimToNull(appleConfig.getIssuerUri()), AppleAppConfig.DEFAULT_ISSUER_URI))
                .jwksUri(firstNonBlank(trimToNull(appleConfig.getJwksUri()), AppleAppConfig.DEFAULT_JWKS_URI))
                .tokenEndpoint(firstNonBlank(trimToNull(appleConfig.getTokenUri()), AppleAppConfig.DEFAULT_TOKEN_URI))
                .revocationEndpoint(firstNonBlank(trimToNull(appleConfig.getRevocationUri()), AppleAppConfig.DEFAULT_REVOCATION_URI))
                .build();
    }

    private boolean resolveAllowInsecureHttp(AppleAppConfig appleConfig) {
        if (appleConfig.getAllowInsecureHttp() != null) {
            return appleConfig.getAllowInsecureHttp();
        }
        return globalOidcConfig.isAllowInsecureHttp();
    }

    private Duration resolveClockSkew(AppleAppConfig appleConfig) {
        return appleConfig.getClockSkew() != null ? appleConfig.getClockSkew() : globalOidcConfig.getClockSkew();
    }

    private static int countConfiguredSecretParts(AppleAppConfig appleConfig) {
        int count = 0;
        if (hasText(appleConfig.getTeamId())) {
            count++;
        }
        if (hasText(appleConfig.getKeyId())) {
            count++;
        }
        if (hasText(appleConfig.getPrivateKeyPem())) {
            count++;
        }
        return count;
    }

    private static String trimToNull(String val) {
        return val != null && !val.isBlank() ? val.trim() : null;
    }

    private static boolean hasText(String str) {
        return str != null && !str.isBlank();
    }
}
