package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.social.config.OidcAppConfig;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialOidcTokenException;
import io.github.atengk.boot.social.exception.SocialUnsupportedOperationException;
import io.github.atengk.boot.social.factory.SocialAppFactory;
import io.github.atengk.boot.social.http.RestClientSocialHttpClient;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialExchangeResult;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.properties.SocialAppItemProperties;
import io.github.atengk.boot.social.provider.oidc.OidcTestKeyHelper;
import io.github.atengk.boot.social.session.NoopSocialSessionManager;
import io.github.atengk.boot.social.state.InMemorySocialStateStore;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import io.github.atengk.boot.social.ticket.InMemoryBindTicketStore;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.net.URI;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * OidcOAuthProvider 纯 JDK 17 + MockWebServer 密钥轮换、DoS 冷却、安全红线与端到端单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class OidcOAuthProviderTest {

    private MockWebServer mockWebServer;
    private RestClientSocialHttpClient httpClient;
    private AtomicLong nowMillis;
    private Clock mutableClock;
    private AtengSocialProperties.OidcGlobalConfig globalOidcConfig;
    private OidcOAuthProvider oidcProvider;

    @BeforeEach
    void setUp() throws IOException {
        mockWebServer = new MockWebServer();
        mockWebServer.start();

        httpClient = new RestClientSocialHttpClient(Duration.ofSeconds(3), Duration.ofSeconds(3), null);
        httpClient.setUrlRewriter(url -> {
            URI uri = URI.create(url);
            String pathAndQuery = (uri.getRawPath() != null ? uri.getRawPath() : "")
                    + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
            return mockWebServer.url(pathAndQuery).toString();
        });

        nowMillis = new AtomicLong(1_700_000_000_000L);
        mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(nowMillis.get());
            }
        };
        globalOidcConfig = new AtengSocialProperties.OidcGlobalConfig();
        oidcProvider = new OidcOAuthProvider(httpClient, globalOidcConfig, 1000L, mutableClock);
    }

    @AfterEach
    void tearDown() throws IOException {
        mockWebServer.shutdown();
    }

    @Test
    @DisplayName("多实例并发配置: 实例A (Discovery+RS256) 与 实例B (静态端点+ES256) 及 UserInfo 回退/强一致校验")
    void testMultipleOidcInstancesDiscoveryAndStaticEndpoints() {
        KeyPair rsaKey = OidcTestKeyHelper.generateRsaKeyPair();
        KeyPair ecKey = OidcTestKeyHelper.generateEcKeyPair("secp256r1");

        String issA = "https://idp-a.example.com/auth/realms/main";
        String issB = "https://idp-b.example.com/oauth2";

        long exp = (nowMillis.get() / 1000L) + 600L;
        Map<String, Object> claimsA = new LinkedHashMap<>();
        claimsA.put("iss", issA);
        claimsA.put("sub", "emp_1001");
        claimsA.put("aud", "client_a");
        claimsA.put("exp", exp);
        claimsA.put("nonce", "nonce_a");
        claimsA.put("email_verified", false);
        String idTokenA = OidcTestKeyHelper.signJwt("RS256", "rsa_a1", claimsA, rsaKey.getPrivate());

        Map<String, Object> claimsB = new LinkedHashMap<>();
        claimsB.put("iss", issB);
        claimsB.put("sub", "emp_1001");
        claimsB.put("aud", "client_b");
        claimsB.put("exp", exp);
        claimsB.put("nonce", "nonce_b");
        claimsB.put("preferred_username", "static_ec_user");
        claimsB.put("email", "ec@idp-b.example.com");
        claimsB.put("email_verified", true);
        String idTokenB = OidcTestKeyHelper.signJwt("ES256", "ec_b1", claimsB, ecKey.getPrivate());

        mockWebServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if ("/auth/realms/main/.well-known/openid-configuration".equals(path)) {
                    return jsonOk("{\"issuer\":\"" + issA + "\","
                            + "\"authorization_endpoint\":\"" + issA + "/authorize\","
                            + "\"token_endpoint\":\"" + issA + "/token\","
                            + "\"userinfo_endpoint\":\"" + issA + "/userinfo\","
                            + "\"jwks_uri\":\"" + issA + "/jwks\"}");
                }
                if ("/auth/realms/main/token".equals(path)) {
                    return jsonOk("{\"access_token\":\"acc_a\",\"refresh_token\":\"ref_a\","
                            + "\"expires_in\":3600,\"id_token\":\"" + idTokenA + "\"}");
                }
                if ("/auth/realms/main/jwks".equals(path)) {
                    return jsonOk(OidcTestKeyHelper.toJwksJson(List.of(
                            OidcTestKeyHelper.toRsaJwk("rsa_a1", (RSAPublicKey) rsaKey.getPublic(), "RS256", "sig"))));
                }
                if ("/auth/realms/main/userinfo".equals(path)) {
                    return jsonOk("{\"sub\":\"emp_1001\",\"name\":\"阿腾\",\"email\":\"ateng@idp-a.example.com\","
                            + "\"email_verified\":true,\"phone_number\":\"13800138000\"}");
                }
                if ("/static/token".equals(path)) {
                    return jsonOk("{\"access_token\":\"acc_b\",\"expires_in\":1800,\"id_token\":\"" + idTokenB + "\"}");
                }
                if ("/static/jwks".equals(path)) {
                    return jsonOk(OidcTestKeyHelper.toJwksJson(List.of(
                            OidcTestKeyHelper.toEcJwk("ec_b1", "P-256", (ECPublicKey) ecKey.getPublic(), "ES256"))));
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        SocialAppConfig configA = SocialAppConfig.builder()
                .appKey("oidc_a")
                .provider("OIDC")
                .clientId("client_a")
                .clientSecret("sec_a")
                .redirectUri("https://app.example.com/cb/a")
                .oidc(OidcAppConfig.builder().issuerUri(issA).build())
                .build();

        SocialAppConfig configB = SocialAppConfig.builder()
                .appKey("oidc_b")
                .provider("OIDC")
                .clientId("client_b")
                .clientSecret("sec_b")
                .redirectUri("https://app.example.com/cb/b")
                .oidc(OidcAppConfig.builder()
                        .issuerUri(issB)
                        .authorizationUri("https://idp-b.example.com/static/authorize")
                        .tokenUri("https://idp-b.example.com/static/token")
                        .jwksUri("https://idp-b.example.com/static/jwks")
                        .fetchUserInfo(false)
                        .build())
                .build();

        SocialUser userA = oidcProvider.exchangeUser(configA,
                SocialCallback.builder().code("code_a").build(),
                SocialExchangeContext.builder().appKey("oidc_a").nonce("nonce_a").build());
        assertThat(userA.getTenantScopeId()).isEqualTo(issA);
        assertThat(userA.getProviderUserId()).isEqualTo("emp_1001");
        assertThat(userA.getScopedUserId()).isEqualTo(issA + "#emp_1001");
        assertThat(userA.getEmail()).isEqualTo("ateng@idp-a.example.com");
        assertThat(userA.getEmailVerified()).isTrue();
        assertThat(userA.getPhone()).isEqualTo("13800138000");
        assertThat(userA.getPhoneVerified()).isNull();

        SocialUser userB = oidcProvider.exchangeUser(configB,
                SocialCallback.builder().code("code_b").build(),
                SocialExchangeContext.builder().appKey("oidc_b").nonce("nonce_b").build());
        assertThat(userB.getTenantScopeId()).isEqualTo(issB);
        assertThat(userB.getProviderUserId()).isEqualTo("emp_1001");
        assertThat(userB.getScopedUserId()).isEqualTo(issB + "#emp_1001");
        assertThat(userB.getUsername()).isEqualTo("static_ec_user");
        assertThat(userB.getEmailVerified()).isTrue();
    }

    @Test
    @DisplayName("密钥轮换触发单次强制刷新与单 issuer 30s 防 DoS 冷却窗口，Clock 推进后解除冷却")
    void testJwksKeyRotationAnd30sCooldownAgainstForgedKids() {
        KeyPair k1 = OidcTestKeyHelper.generateRsaKeyPair();
        KeyPair k2 = OidcTestKeyHelper.generateRsaKeyPair();
        KeyPair k3 = OidcTestKeyHelper.generateRsaKeyPair();

        String iss = "https://idp-rot.example.com";
        AtomicInteger jwksHits = new AtomicInteger(0);
        AtomicReference<String> activeJwksJson = new AtomicReference<>(OidcTestKeyHelper.toJwksJson(List.of(
                OidcTestKeyHelper.toRsaJwk("k1", (RSAPublicKey) k1.getPublic(), "RS256", "sig"))));
        AtomicReference<String> nextIdToken = new AtomicReference<>();

        mockWebServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if ("/token".equals(path)) {
                    return jsonOk("{\"access_token\":\"acc\",\"expires_in\":3600,\"id_token\":\""
                            + nextIdToken.get() + "\"}");
                }
                if ("/jwks".equals(path)) {
                    jwksHits.incrementAndGet();
                    return jsonOk(activeJwksJson.get());
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        SocialAppConfig config = SocialAppConfig.builder()
                .appKey("oidc_rot")
                .provider("OIDC")
                .clientId("rot_client")
                .clientSecret("rot_secret")
                .oidc(OidcAppConfig.builder()
                        .issuerUri(iss)
                        .authorizationUri(iss + "/authorize")
                        .tokenUri(iss + "/token")
                        .jwksUri(iss + "/jwks")
                        .fetchUserInfo(false)
                        .build())
                .build();

        long exp = (nowMillis.get() / 1000L) + 3600L;
        // 1. 首次使用 k1 -> 正常加载 1 次 JWKS
        nextIdToken.set(OidcTestKeyHelper.signJwt("RS256", "k1",
                Map.of("iss", iss, "sub", "u1", "aud", "rot_client", "exp", exp), k1.getPrivate()));
        assertThat(oidcProvider.exchangeUser(config, SocialCallback.builder().code("c1").build(), null)
                .getProviderUserId()).isEqualTo("u1");
        assertThat(jwksHits.get()).isEqualTo(1);

        // 2. 上游轮换至 k2 -> 未知 kid 触发第 1 次强制刷新成功
        activeJwksJson.set(OidcTestKeyHelper.toJwksJson(List.of(
                OidcTestKeyHelper.toRsaJwk("k2", (RSAPublicKey) k2.getPublic(), "RS256", "sig"))));
        nextIdToken.set(OidcTestKeyHelper.signJwt("RS256", "k2",
                Map.of("iss", iss, "sub", "u2", "aud", "rot_client", "exp", exp), k2.getPrivate()));
        assertThat(oidcProvider.exchangeUser(config, SocialCallback.builder().code("c2").build(), null)
                .getProviderUserId()).isEqualTo("u2");
        assertThat(jwksHits.get()).isEqualTo(2);

        // 3. 30 秒冷却窗口内高频伪造未知 kid，全部抛出 7012 且不穿透上游 JWKS (命中数仍为 2)
        for (int i = 0; i < 5; i++) {
            nextIdToken.set(OidcTestKeyHelper.signJwt("RS256", "forged_kid_" + i,
                    Map.of("iss", iss, "sub", "evil", "aud", "rot_client", "exp", exp), k3.getPrivate()));
            assertThatThrownBy(() -> oidcProvider.exchangeUser(
                    config, SocialCallback.builder().code("bad_" + System.nanoTime()).build(), null))
                    .isInstanceOf(SocialOidcTokenException.class)
                    .satisfies(ex -> assertThat(((SocialOidcTokenException) ex).getResultCode().getCode()).isEqualTo(7012));
        }
        assertThat(jwksHits.get()).isEqualTo(2);

        // 4. 推进可变 Clock +31 秒解除冷却后，轮换至 k3 强制刷新成功
        nowMillis.addAndGet(31_000L);
        activeJwksJson.set(OidcTestKeyHelper.toJwksJson(List.of(
                OidcTestKeyHelper.toRsaJwk("k3", (RSAPublicKey) k3.getPublic(), "RS256", "sig"))));
        nextIdToken.set(OidcTestKeyHelper.signJwt("RS256", "k3",
                Map.of("iss", iss, "sub", "u3", "aud", "rot_client", "exp", exp), k3.getPrivate()));
        assertThat(oidcProvider.exchangeUser(config, SocialCallback.builder().code("c3").build(), null)
                .getProviderUserId()).isEqualTo("u3");
        assertThat(jwksHits.get()).isEqualTo(3);
    }

    @Test
    @DisplayName("userinfo.sub 不一致阻断 (7012)、HTTPS 强制防卫、refreshToken 与 revokeToken 生命周期")
    void testUserInfoMismatchHttpsGuardAndTokenLifecycle() {
        KeyPair rsaKey = OidcTestKeyHelper.generateRsaKeyPair();
        String iss = "https://idp-sec.example.com";
        long exp = (nowMillis.get() / 1000L) + 600L;
        String idToken = OidcTestKeyHelper.signJwt("RS256", "k_sec",
                Map.of("iss", iss, "sub", "sub_real", "aud", "sec_client", "exp", exp), rsaKey.getPrivate());

        mockWebServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if ("/token".equals(path)) {
                    return jsonOk("{\"access_token\":\"sec_acc\",\"refresh_token\":\"sec_ref_new\","
                            + "\"expires_in\":3600,\"id_token\":\"" + idToken + "\"}");
                }
                if ("/jwks".equals(path)) {
                    return jsonOk(OidcTestKeyHelper.toJwksJson(List.of(
                            OidcTestKeyHelper.toRsaJwk("k_sec", (RSAPublicKey) rsaKey.getPublic(), "RS256", "sig"))));
                }
                if ("/userinfo".equals(path)) {
                    return jsonOk("{\"sub\":\"sub_hijacked\"}");
                }
                if ("/revoke".equals(path)) {
                    return new MockResponse().setResponseCode(200);
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        // HTTPS 默认阻断明文 http:// 端点
        SocialAppConfig httpBlockedConfig = SocialAppConfig.builder()
                .appKey("oidc_http_blocked")
                .provider("OIDC")
                .clientId("sec_client")
                .oidc(OidcAppConfig.builder().issuerUri("http://insecure-idp.example.com").build())
                .build();
        assertThatThrownBy(() -> oidcProvider.buildAuthorizeUrl(httpBlockedConfig, null))
                .isInstanceOf(SocialOidcTokenException.class)
                .satisfies(ex -> assertThat(((SocialOidcTokenException) ex).getResultCode().getCode()).isEqualTo(7012));

        // 显式开启 allowInsecureHttp=true 放行明文 HTTP 授权端点
        httpBlockedConfig.getOidc().setAllowInsecureHttp(true);
        httpBlockedConfig.getOidc().setAuthorizationUri("http://insecure-idp.example.com/authorize");
        assertThat(oidcProvider.buildAuthorizeUrl(httpBlockedConfig, null))
                .startsWith("http://insecure-idp.example.com/authorize");

        // userinfo.sub != id_token.sub 强制抛出 7012
        SocialAppConfig secConfig = SocialAppConfig.builder()
                .appKey("oidc_sec")
                .provider("OIDC")
                .clientId("sec_client")
                .clientSecret("sec_secret_mask")
                .oidc(OidcAppConfig.builder()
                        .issuerUri(iss)
                        .authorizationUri(iss + "/authorize")
                        .tokenUri(iss + "/token")
                        .userInfoUri(iss + "/userinfo")
                        .jwksUri(iss + "/jwks")
                        .revocationUri(iss + "/revoke")
                        .build())
                .build();
        assertThatThrownBy(() -> oidcProvider.exchangeUser(secConfig, SocialCallback.builder().code("c").build(), null))
                .isInstanceOf(SocialOidcTokenException.class)
                .satisfies(ex -> assertThat(((SocialOidcTokenException) ex).getResultCode().getCode()).isEqualTo(7012));

        // refreshToken 与 revokeToken
        SocialToken refreshed = oidcProvider.refreshToken(secConfig, "sec_ref_old");
        assertThat(refreshed.getAccessToken()).isEqualTo("sec_acc");
        assertThat(refreshed.getRefreshToken()).isEqualTo("sec_ref_new");
        oidcProvider.revokeToken(secConfig, "sec_acc");

        // 无 revocation_endpoint 时抛出 7011
        secConfig.getOidc().setRevocationUri(null);
        assertThatThrownBy(() -> oidcProvider.revokeToken(secConfig, "sec_acc"))
                .isInstanceOf(SocialUnsupportedOperationException.class)
                .satisfies(ex -> assertThat(((SocialUnsupportedOperationException) ex)
                        .getResultCode().getCode()).isEqualTo(7011));
    }

    @Test
    @DisplayName("经由 SocialAuthTemplate 端到端闭环: 自动生成 PKCE 与 nonce 并全流程校验")
    void testEndToEndThroughSocialAuthTemplate() {
        KeyPair rsaKey = OidcTestKeyHelper.generateRsaKeyPair();
        String iss = "https://idp-e2e.example.com";

        AtengSocialProperties props = new AtengSocialProperties();
        SocialAppItemProperties item = new SocialAppItemProperties();
        item.setProvider("OIDC");
        item.setClientId("e2e_client");
        item.setClientSecret("e2e_secret");
        item.setRedirectUri("https://app.example.com/cb/oidc");
        item.setOidc(OidcAppConfig.builder().issuerUri(iss).build());
        props.getApps().put("oidc_e2e", item);

        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        SocialAuthTemplate template = new SocialAuthTemplate(
                new SocialAppFactory(props, bf.getBeanProvider(io.github.atengk.boot.social.spi.SocialAppConfigProvider.class), httpClient),
                new SocialProviderRegistry(List.of(oidcProvider)),
                new InMemorySocialStateStore(),
                new InMemoryBindTicketStore(),
                bf.getBeanProvider(io.github.atengk.boot.social.spi.SocialUserDetailsService.class),
                new NoopSocialSessionManager(),
                props,
                null
        );

        mockWebServer.enqueue(jsonOk("{\"issuer\":\"" + iss + "\","
                + "\"authorization_endpoint\":\"" + iss + "/authorize\","
                + "\"token_endpoint\":\"" + iss + "/token\","
                + "\"jwks_uri\":\"" + iss + "/jwks\"}"));

        String authUrl = template.getAuthorizeUrl("oidc_e2e");
        String state = extractQueryParam(authUrl, "state");
        String nonce = extractQueryParam(authUrl, "nonce");
        assertThat(state).isNotBlank();
        assertThat(nonce).isNotBlank();
        assertThat(extractQueryParam(authUrl, "code_challenge_method")).isEqualTo("S256");

        long exp = (nowMillis.get() / 1000L) + 600L;
        String idToken = OidcTestKeyHelper.signJwt("RS256", "e2e_k",
                Map.of("iss", iss, "sub", "e2e_sub_1", "aud", "e2e_client", "exp", exp, "nonce", nonce),
                rsaKey.getPrivate());

        mockWebServer.enqueue(jsonOk("{\"access_token\":\"e2e_acc\",\"expires_in\":3600,\"id_token\":\"" + idToken + "\"}"));
        mockWebServer.enqueue(jsonOk(OidcTestKeyHelper.toJwksJson(List.of(
                OidcTestKeyHelper.toRsaJwk("e2e_k", (RSAPublicKey) rsaKey.getPublic(), "RS256", "sig")))));

        SocialExchangeResult result = template.exchangeUser("oidc_e2e",
                SocialCallback.builder().code("e2e_code").state(state).build());
        assertThat(result.getSocialUser().getProvider()).isEqualTo("OIDC");
        assertThat(result.getSocialUser().getProviderUserId()).isEqualTo("e2e_sub_1");
        assertThat(result.getSocialUser().getScopedUserId()).isEqualTo(iss + "#e2e_sub_1");
    }

    @Test
    @DisplayName("OIDC 授权跳转与令牌换码支持 callbackRedirectUri 按次覆写与一致回放")
    void testOidcCallbackRedirectUriOverrideAndReplay() throws InterruptedException {
        KeyPair rsaKey = OidcTestKeyHelper.generateRsaKeyPair();
        String iss = "https://idp-override.example.com";
        String overrideUri = "https://tenant-oidc.example.com/oauth/oidc/cb";

        SocialAppConfig config = SocialAppConfig.builder()
                .appKey("oidc_override")
                .provider("OIDC")
                .clientId("ov_client")
                .clientSecret("ov_secret")
                .redirectUri("https://static.example.com/cb/oidc")
                .oidc(OidcAppConfig.builder()
                        .issuerUri(iss)
                        .authorizationUri(iss + "/authorize")
                        .tokenUri(iss + "/token")
                        .jwksUri(iss + "/jwks")
                        .fetchUserInfo(false)
                        .build())
                .build();

        assertThat(oidcProvider.buildAuthorizeUrl(config,
                SocialAuthorizeContext.builder().appKey("oidc_override").state("st_0").build()))
                .contains("redirect_uri=https://static.example.com/cb/oidc");

        String overrideAuthUrl = oidcProvider.buildAuthorizeUrl(config,
                SocialAuthorizeContext.builder()
                        .appKey("oidc_override")
                        .state("st_ov")
                        .nonce("nonce_ov")
                        .callbackRedirectUri(overrideUri)
                        .build());
        assertThat(overrideAuthUrl)
                .contains("redirect_uri=" + overrideUri)
                .doesNotContain("static.example.com");

        long exp = (nowMillis.get() / 1000L) + 600L;
        String idToken = OidcTestKeyHelper.signJwt("RS256", "ov_k1",
                Map.of("iss", iss, "sub", "ov_sub_1", "aud", "ov_client", "exp", exp, "nonce", "nonce_ov"),
                rsaKey.getPrivate());

        mockWebServer.enqueue(jsonOk("{\"access_token\":\"ov_acc\",\"expires_in\":3600,\"id_token\":\"" + idToken + "\"}"));
        mockWebServer.enqueue(jsonOk(OidcTestKeyHelper.toJwksJson(List.of(
                OidcTestKeyHelper.toRsaJwk("ov_k1", (RSAPublicKey) rsaKey.getPublic(), "RS256", "sig")))));

        SocialUser user = oidcProvider.exchangeUser(config,
                SocialCallback.builder().code("ov_code").state("st_ov").build(),
                SocialExchangeContext.builder()
                        .appKey("oidc_override")
                        .stateContext(StateContext.builder()
                                .nonce("nonce_ov")
                                .callbackRedirectUri(overrideUri)
                                .build())
                        .build());
        assertThat(user.getProviderUserId()).isEqualTo("ov_sub_1");

        RecordedRequest tokenReq = mockWebServer.takeRequest();
        assertThat(tokenReq.getBody().readUtf8())
                .contains("redirect_uri=https%3A%2F%2Ftenant-oidc.example.com%2Foauth%2Foidc%2Fcb");
    }

    private static MockResponse jsonOk(String json) {
        return new MockResponse()
                .setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody(json);
    }

    private static String extractQueryParam(String url, String paramName) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String query = URI.create(url).getRawQuery();
        if (query == null || query.isBlank()) {
            return null;
        }
        for (String pair : query.split("&")) {
            int eqIdx = pair.indexOf('=');
            if (eqIdx > 0 && pair.substring(0, eqIdx).equals(paramName)) {
                return pair.substring(eqIdx + 1);
            }
        }
        return null;
    }
}
