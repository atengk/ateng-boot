package io.github.atengk.boot.social.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.social.config.AppleAppConfig;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialAuthException;
import io.github.atengk.boot.social.exception.SocialHttpException;
import io.github.atengk.boot.social.exception.SocialOidcTokenException;
import io.github.atengk.boot.social.exception.SocialUnsupportedOperationException;
import io.github.atengk.boot.social.http.RestClientSocialHttpClient;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.provider.oidc.OidcJwkSet;
import io.github.atengk.boot.social.provider.oidc.OidcJwsVerifier;
import io.github.atengk.boot.social.provider.oidc.OidcMetadataManager;
import io.github.atengk.boot.social.provider.oidc.OidcTestKeyHelper;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AppleOAuthProvider 原生 identityToken 验签、ES256 client_secret 签发、授权码换取 refresh_token 与令牌吊销单元测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
class AppleOAuthProviderTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-26T08:00:00Z");
    private static final String CLIENT_ID = "com.example.ios.app";
    private static final String TEAM_ID = "TEAM123456";
    private static final String KEY_ID = "KEY9876543";

    private MockWebServer mockWebServer;
    private RestClientSocialHttpClient httpClient;
    private AppleOAuthProvider provider;
    private KeyPair appleRsaKeyPair;
    private KeyPair developerEcKeyPair;
    private String developerP8Pem;
    private String baseUrl;
    private String jwksJson;

    @BeforeEach
    void setUp() throws IOException {
        mockWebServer = new MockWebServer();
        mockWebServer.start();
        baseUrl = mockWebServer.url("").toString().replaceAll("/+$", "");

        httpClient = new RestClientSocialHttpClient(Duration.ofSeconds(3), Duration.ofSeconds(3), null);
        Clock fixedClock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        AtengSocialProperties.OidcGlobalConfig globalOidc = new AtengSocialProperties.OidcGlobalConfig();
        OidcMetadataManager metadataManager = new OidcMetadataManager(httpClient, globalOidc, 100, fixedClock);
        provider = new AppleOAuthProvider(httpClient, globalOidc, metadataManager, fixedClock);

        appleRsaKeyPair = OidcTestKeyHelper.generateRsaKeyPair();
        developerEcKeyPair = OidcTestKeyHelper.generateEcKeyPair("secp256r1");
        developerP8Pem = toPkcs8Pem(developerEcKeyPair.getPrivate());
        jwksJson = OidcTestKeyHelper.toJwksJson(List.of(
                OidcTestKeyHelper.toRsaJwk("apple-kid-1", (RSAPublicKey) appleRsaKeyPair.getPublic(), "RS256", "sig")
        ));
    }

    @AfterEach
    void tearDown() throws IOException {
        JsonUtil.reset();
        mockWebServer.shutdown();
    }

    @Test
    @DisplayName("directExchangeUser: 仅传 identityToken（含 rawNonce）验签成功并跳过 auth/token")
    void testDirectExchangeUserIdentityTokenOnlyWithRawNonce() {
        String rawNonce = "ios-raw-nonce-123456";
        String hashedNonce = DigestUtil.sha256Hex(rawNonce);
        String idToken = signAppleIdToken("apple-sub-001", CLIENT_ID, baseUrl,
                FIXED_NOW.plusSeconds(600).getEpochSecond(), hashedNonce, "u@privaterelay.appleid.com", "true");

        enqueueJwks();

        SocialAppConfig config = buildAppleConfig(false);
        SocialUser user = provider.directExchangeUser(config, SocialCallback.builder()
                .extraParams(Map.of("identityToken", idToken, "rawNonce", rawNonce))
                .build());

        assertThat(user.getProvider()).isEqualTo("APPLE");
        assertThat(user.getProviderUserId()).isEqualTo("apple-sub-001");
        assertThat(user.getOpenId()).isEqualTo("apple-sub-001");
        assertThat(user.getTenantScopeId()).isEqualTo(baseUrl);
        assertThat(user.getEmail()).isEqualTo("u@privaterelay.appleid.com");
        assertThat(user.getEmailVerified()).isTrue();
        assertThat(user.getToken().getIdToken()).isEqualTo(idToken);
        assertThat(user.getToken().getRefreshToken()).isNull();
        assertThat(mockWebServer.getRequestCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("directExchangeUser: 字面 nonce 校验、过期/aud 不匹配/nonce 不匹配与缺失 identityToken 拦截")
    void testIdentityTokenClaimValidationFailures() {
        long validExp = FIXED_NOW.plusSeconds(600).getEpochSecond();
        enqueueJwks();
        SocialAppConfig config = buildAppleConfig(false);

        // 1. 字面 nonce 匹配通过
        String okToken = signAppleIdToken("sub-lit", CLIENT_ID, baseUrl, validExp, "literal-nonce-ok", null, null);
        SocialUser okUser = provider.directExchangeUser(config, SocialCallback.builder()
                .extraParams(Map.of("id_token", okToken, "nonce", "literal-nonce-ok"))
                .build());
        assertThat(okUser.getOpenId()).isEqualTo("sub-lit");

        // 2. 缺失 identityToken
        assertThatThrownBy(() -> provider.directExchangeUser(config, SocialCallback.builder().build()))
                .isInstanceOf(SocialOidcTokenException.class);

        // 3. 已过期（超过 60s 时钟偏移）
        String expiredToken = signAppleIdToken("sub-exp", CLIENT_ID, baseUrl,
                FIXED_NOW.minusSeconds(120).getEpochSecond(), null, null, null);
        assertThatThrownBy(() -> provider.directExchangeUser(config, SocialCallback.builder()
                .extraParams(Map.of("identityToken", expiredToken))
                .build()))
                .isInstanceOf(SocialOidcTokenException.class);

        // 4. aud 不匹配
        String badAudToken = signAppleIdToken("sub-aud", "com.other.app", baseUrl, validExp, null, null, null);
        assertThatThrownBy(() -> provider.directExchangeUser(config, SocialCallback.builder()
                .extraParams(Map.of("identityToken", badAudToken))
                .build()))
                .isInstanceOf(SocialOidcTokenException.class);

        // 5. rawNonce 不匹配
        String badNonceToken = signAppleIdToken("sub-nonce", CLIENT_ID, baseUrl, validExp,
                DigestUtil.sha256Hex("expected-nonce"), null, null);
        assertThatThrownBy(() -> provider.directExchangeUser(config, SocialCallback.builder()
                .extraParams(Map.of("identityToken", badNonceToken, "rawNonce", "wrong-nonce"))
                .build()))
                .isInstanceOf(SocialOidcTokenException.class);
    }

    @Test
    @DisplayName("directExchangeUser: 携带 authorizationCode 与 .p8 换取 refresh_token 并校验 ES256 client_secret 与 sub 一致性")
    void testExchangeAuthorizationCodeAndEs256ClientSecret() throws InterruptedException {
        long validExp = FIXED_NOW.plusSeconds(600).getEpochSecond();
        String nativeIdToken = signAppleIdToken("apple-user-99", CLIENT_ID, baseUrl, validExp, null, "a@apple.example", true);
        String exchangedIdToken = signAppleIdToken("apple-user-99", CLIENT_ID, baseUrl, validExp, null, "a@apple.example", true);

        enqueueJwks();
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"apple_at_1\",\"refresh_token\":\"apple_rt_1\","
                        + "\"expires_in\":3600,\"token_type\":\"Bearer\",\"id_token\":\"" + exchangedIdToken + "\"}"));

        SocialAppConfig config = buildAppleConfig(true);
        SocialUser user = provider.directExchangeUser(config, SocialCallback.builder()
                .code("apple_auth_code_xyz")
                .extraParams(Map.of("identityToken", nativeIdToken))
                .build());

        assertThat(user.getToken().getAccessToken()).isEqualTo("apple_at_1");
        assertThat(user.getToken().getRefreshToken()).isEqualTo("apple_rt_1");
        assertThat(user.getToken().getExpireIn()).isEqualTo(3600L);

        // 跳过 JWKS 请求，核验 /auth/token 表单与动态 ES256 JWT 合法性
        mockWebServer.takeRequest();
        RecordedRequest tokenReq = mockWebServer.takeRequest();
        String formBody = tokenReq.getBody().readUtf8();
        assertThat(tokenReq.getPath()).isEqualTo("/auth/token");
        assertThat(formBody)
                .contains("grant_type=authorization_code")
                .contains("code=apple_auth_code_xyz")
                .contains("client_id=" + CLIENT_ID)
                .doesNotContain("redirect_uri");

        String clientSecret = extractFormParam(formBody, "client_secret");
        verifyEs256ClientSecret(clientSecret);
    }

    @Test
    @DisplayName("directExchangeUser: auth/token 响应 sub 不一致、缺 refresh_token 或部分配置 .p8 时 Fail-Fast 阻断")
    void testExchangeAuthorizationCodeSecurityGuards() {
        long validExp = FIXED_NOW.plusSeconds(600).getEpochSecond();
        String nativeIdToken = signAppleIdToken("apple-user-A", CLIENT_ID, baseUrl, validExp, null, null, null);
        String mismatchIdToken = signAppleIdToken("apple-user-B", CLIENT_ID, baseUrl, validExp, null, null, null);

        enqueueJwks();

        // 1. 响应 id_token.sub 与原生 identityToken.sub 不一致
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"at\",\"refresh_token\":\"rt\",\"id_token\":\"" + mismatchIdToken + "\"}"));
        SocialAppConfig fullConfig = buildAppleConfig(true);
        assertThatThrownBy(() -> provider.directExchangeUser(fullConfig, SocialCallback.builder()
                .code("code_mix")
                .extraParams(Map.of("identityToken", nativeIdToken))
                .build()))
                .isInstanceOf(SocialOidcTokenException.class);

        // 2. 响应缺少 refresh_token
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"at\"}"));
        assertThatThrownBy(() -> provider.directExchangeUser(fullConfig, SocialCallback.builder()
                .code("code_no_rt")
                .extraParams(Map.of("identityToken", nativeIdToken))
                .build()))
                .isInstanceOf(SocialAuthException.class);

        // 3. 未配置 .p8 三件套时静默跳过 auth/token
        SocialAppConfig noKeyConfig = buildAppleConfig(false);
        SocialUser skippedUser = provider.directExchangeUser(noKeyConfig, SocialCallback.builder()
                .code("code_skip")
                .extraParams(Map.of("identityToken", nativeIdToken))
                .build());
        assertThat(skippedUser.getToken().getRefreshToken()).isNull();

        // 4. 仅配置部分 .p8 凭据时 Fail-Fast
        SocialAppConfig partialConfig = buildAppleConfig(false);
        partialConfig.getApple().setTeamId(TEAM_ID);
        assertThatThrownBy(() -> provider.directExchangeUser(partialConfig, SocialCallback.builder()
                .code("code_partial")
                .extraParams(Map.of("identityToken", nativeIdToken))
                .build()))
                .isInstanceOf(SocialAuthException.class);
    }

    @Test
    @DisplayName("revokeToken: 携带 ES256 client_secret 与 token_type_hint=refresh_token 吊销，异常全量脱敏且拒绝缺失凭据")
    void testRevokeTokenAndMasking() throws InterruptedException {
        SocialAppConfig fullConfig = buildAppleConfig(true);
        mockWebServer.enqueue(new MockResponse().setResponseCode(200));

        provider.revokeToken(fullConfig, "apple_refresh_tok_secret");

        RecordedRequest revokeReq = mockWebServer.takeRequest();
        assertThat(revokeReq.getPath()).isEqualTo("/auth/revoke");
        String body = revokeReq.getBody().readUtf8();
        assertThat(body)
                .contains("token=apple_refresh_tok_secret")
                .contains("token_type_hint=refresh_token")
                .contains("client_id=" + CLIENT_ID);
        verifyEs256ClientSecret(extractFormParam(body, "client_secret"));

        // HTTP 400 错误脱敏
        mockWebServer.enqueue(new MockResponse().setResponseCode(400)
                .setBody("{\"error\":\"invalid_client\",\"detail\":\"bad apple_refresh_tok_secret " + developerP8Pem + "\"}"));
        assertThatThrownBy(() -> provider.revokeToken(fullConfig, "apple_refresh_tok_secret"))
                .isInstanceOf(SocialHttpException.class)
                .satisfies(ex -> {
                    assertThat(ex.getMessage()).doesNotContain("apple_refresh_tok_secret");
                    assertThat(ex.getMessage()).doesNotContain("BEGIN PRIVATE KEY");
                });

        // 缺少 .p8 凭据
        assertThatThrownBy(() -> provider.revokeToken(buildAppleConfig(false), "tok"))
                .isInstanceOf(SocialAuthException.class);
    }

    @Test
    @DisplayName("不支持操作 7011、clientSecretTtl 超 180 天阻断及 toString() 私钥/密钥脱敏断言")
    void testUnsupportedOperationsTtlGuardAndToStringExclusion() {
        SocialAppConfig config = buildAppleConfig(true);
        config.setClientSecret("super_secret_should_not_print");

        assertThatThrownBy(() -> provider.buildAuthorizeUrl(config, null))
                .isInstanceOf(SocialUnsupportedOperationException.class);
        assertThatThrownBy(() -> provider.exchangeUser(config, null, null))
                .isInstanceOf(SocialUnsupportedOperationException.class);
        assertThatThrownBy(() -> provider.refreshToken(config, "rt"))
                .isInstanceOf(SocialUnsupportedOperationException.class);

        assertThat(config.getApple().toString()).doesNotContain("BEGIN PRIVATE KEY").doesNotContain(developerP8Pem);
        assertThat(config.toString()).doesNotContain("super_secret_should_not_print").doesNotContain("BEGIN PRIVATE KEY");

        config.getApple().setClientSecretTtl(Duration.ofDays(181));
        assertThatThrownBy(() -> provider.buildClientSecretJwt(config.getApple(), CLIENT_ID, baseUrl))
                .isInstanceOf(SocialAuthException.class);
    }

    @Test
    @DisplayName("ES256 client_secret 隔离全局 longToString：auth/token 与 auth/revoke 载荷 iat/exp 保持 RFC 7519 整型数值")
    void testClientSecretJwtNumericClaimsIsolatedFromGlobalLongToString() throws Exception {
        long validExp = FIXED_NOW.plusSeconds(600).getEpochSecond();
        String nativeIdToken = signAppleIdToken("apple-user-long", CLIENT_ID, baseUrl, validExp, null, null, null);
        String exchangedIdToken = signAppleIdToken("apple-user-long", CLIENT_ID, baseUrl, validExp, null, null, null);

        enqueueJwks();
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"apple_at_long\",\"refresh_token\":\"apple_rt_long\","
                        + "\"expires_in\":3600,\"token_type\":\"Bearer\",\"id_token\":\"" + exchangedIdToken + "\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200));

        // 模拟宿主引入 ateng-boot-web 且启用默认 long-to-string=true 覆盖全局 JsonUtil
        JsonUtil.init(JsonUtil.createLongToStringObjectMapper());
        try {
            SocialAppConfig fullConfig = buildAppleConfig(true);
            SocialUser user = provider.directExchangeUser(fullConfig, SocialCallback.builder()
                    .code("apple_auth_code_long")
                    .extraParams(Map.of("identityToken", nativeIdToken))
                    .build());
            assertThat(user.getToken().getRefreshToken()).isEqualTo("apple_rt_long");

            provider.revokeToken(fullConfig, "apple_rt_long");
        } finally {
            JsonUtil.reset();
        }

        // 跳过 JWKS 请求，分别检查 /auth/token 与 /auth/revoke 发出的 client_secret 原始 JSON 数值类型
        mockWebServer.takeRequest();
        RecordedRequest tokenReq = mockWebServer.takeRequest();
        RecordedRequest revokeReq = mockWebServer.takeRequest();

        assertThat(tokenReq.getPath()).isEqualTo("/auth/token");
        assertThat(revokeReq.getPath()).isEqualTo("/auth/revoke");

        String tokenClientSecret = extractFormParam(tokenReq.getBody().readUtf8(), "client_secret");
        String revokeClientSecret = extractFormParam(revokeReq.getBody().readUtf8(), "client_secret");

        assertClientSecretNumericDateClaims(tokenClientSecret);
        assertClientSecretNumericDateClaims(revokeClientSecret);
        verifyEs256ClientSecret(tokenClientSecret);
        verifyEs256ClientSecret(revokeClientSecret);
    }

    private void assertClientSecretNumericDateClaims(String clientSecret) throws Exception {
        assertThat(clientSecret).isNotBlank();
        String[] parts = clientSecret.split("\\.");
        assertThat(parts).hasSize(3);

        byte[] payloadBytes = Base64.getUrlDecoder().decode(parts[1]);
        ObjectMapper strictMapper = JsonUtil.createDefaultObjectMapper();
        JsonNode payloadNode = strictMapper.readTree(payloadBytes);

        // RFC 7519 Section 2 要求 NumericDate（iat/exp）必须为标准 JSON 数值而非字符串
        assertThat(payloadNode.get("iat").isIntegralNumber())
                .as("client_secret payload iat 必须为 JSON 整型数值，实际 JSON=%s", payloadNode)
                .isTrue();
        assertThat(payloadNode.get("exp").isIntegralNumber())
                .as("client_secret payload exp 必须为 JSON 整型数值，实际 JSON=%s", payloadNode)
                .isTrue();
        assertThat(payloadNode.get("iat").asLong()).isEqualTo(FIXED_NOW.getEpochSecond());
        assertThat(payloadNode.get("exp").asLong()).isEqualTo(FIXED_NOW.plusSeconds(300).getEpochSecond());
    }

    private void enqueueJwks() {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody(jwksJson));
    }

    private SocialAppConfig buildAppleConfig(boolean withSigningKey) {
        AppleAppConfig apple = AppleAppConfig.builder()
                .issuerUri(baseUrl)
                .jwksUri(baseUrl + "/auth/keys")
                .tokenUri(baseUrl + "/auth/token")
                .revocationUri(baseUrl + "/auth/revoke")
                .allowInsecureHttp(true)
                .teamId(withSigningKey ? TEAM_ID : null)
                .keyId(withSigningKey ? KEY_ID : null)
                .privateKeyPem(withSigningKey ? developerP8Pem : null)
                .build();
        return SocialAppConfig.builder()
                .appKey("apple_ios")
                .provider("APPLE")
                .clientId(CLIENT_ID)
                .apple(apple)
                .build();
    }

    private String signAppleIdToken(String sub, String aud, String iss, long exp,
                                    String nonce, String email, Object emailVerified) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", iss);
        claims.put("sub", sub);
        claims.put("aud", aud);
        claims.put("iat", FIXED_NOW.getEpochSecond());
        claims.put("exp", exp);
        if (nonce != null) {
            claims.put("nonce", nonce);
        }
        if (email != null) {
            claims.put("email", email);
        }
        if (emailVerified != null) {
            claims.put("email_verified", emailVerified);
        }
        return OidcTestKeyHelper.signJwt("RS256", "apple-kid-1", claims, appleRsaKeyPair.getPrivate());
    }

    private void verifyEs256ClientSecret(String clientSecret) {
        OidcJwsVerifier verifier = new OidcJwsVerifier();
        OidcJwsVerifier.ParsedJwt parsed = verifier.parseJwt(clientSecret);
        assertThat(parsed.alg()).isEqualTo("ES256");
        assertThat(parsed.kid()).isEqualTo(KEY_ID);
        OidcJwkSet ecJwkSet = OidcJwkSet.parse(Map.of("keys", List.of(
                OidcTestKeyHelper.toEcJwk(KEY_ID, "P-256", (ECPublicKey) developerEcKeyPair.getPublic(), "ES256")
        )));
        assertThat(verifier.verifySignature(parsed, ecJwkSet)).isEqualTo(OidcJwsVerifier.VerifyOutcome.VERIFIED);
        verifier.verifyClaims(parsed.claims(), TEAM_ID, baseUrl, null, Duration.ofSeconds(60),
                Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
        assertThat(parsed.claims().get("iss")).isEqualTo(TEAM_ID);
        assertThat(parsed.claims().get("aud")).isEqualTo(baseUrl);
        assertThat(parsed.claims().get("sub")).isEqualTo(CLIENT_ID);
    }

    private static String extractFormParam(String formBody, String key) {
        for (String pair : formBody.split("&")) {
            String[] kv = pair.split("=", 2);
            if (kv.length == 2 && key.equals(kv[0])) {
                return URLDecoder.decode(kv[1], StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private static String toPkcs8Pem(PrivateKey privateKey) {
        String encoded = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(privateKey.getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + encoded + "\n-----END PRIVATE KEY-----";
    }
}
