package io.github.atengk.boot.oauth2.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.RsaUtil;
import io.github.atengk.boot.oauth2.server.autoconfigure.AtengOAuth2ServerAutoConfiguration;
import io.github.atengk.boot.oauth2.server.client.InMemoryOAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.crypto.LocalRsaJwsKeyManager;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2KeyStatus;
import io.github.atengk.boot.oauth2.server.event.OAuth2LogoutEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenRefreshedEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenReuseDetectedEvent;
import io.github.atengk.boot.oauth2.server.event.OAuth2TokenRevokedEvent;
import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthenticatedSubject;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.model.OAuth2LogoutResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2SigningKey;
import io.github.atengk.boot.oauth2.server.model.OAuth2UserClaims;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.spi.OAuth2SubjectResolver;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.spi.OAuth2UserClaimsProvider;
import io.github.atengk.boot.oauth2.server.support.OAuth2IdTokenBuilder;
import io.github.atengk.boot.oauth2.server.support.OAuth2ProtocolJsonSupport;
import io.github.atengk.boot.oauth2.server.support.OAuth2TokenGenerator;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import io.github.atengk.boot.web.autoconfigure.AtengWebAutoConfiguration;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code refresh_token} 零宽限一次一密轮换、并发 Reuse Detection 家族自毁、
 * RFC 7009 {@code /oauth2/revoke} 与 RP-Initiated Logout 离线测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class OAuth2RefreshRevokeAndLogoutEndpointTest {

    private static final String CODE_VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CODE_CHALLENGE = CryptoUtil.encodeBase64Url(
            DigestUtil.sha256(CODE_VERIFIER.getBytes(StandardCharsets.US_ASCII)));

    private final WebApplicationContextRunner webRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    JacksonAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class,
                    ValidationAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    AtengWebAutoConfiguration.class,
                    AtengOAuth2ServerAutoConfiguration.class
            ));

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        TenantContextHolder.clear();
    }

    @Test
    void shouldEnforceZeroGraceRotationScopeNarrowingMaxLifetimeAndConcurrentReuseDetection() {
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true",
                        "ateng.boot.web.long-to-string=true"
                )
                .withUserConfiguration(Slice3TestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2ServerTemplate template = context.getBean(OAuth2ServerTemplate.class);
                    OAuth2TokenStore tokenStore = context.getBean(OAuth2TokenStore.class);
                    MutableClock clock = context.getBean(MutableClock.class);
                    Slice3EventRecorder recorder = context.getBean(Slice3EventRecorder.class);

                    // 1. 授权码交换得到 AT1、RT1、id_token1（含 orig-nonce 与 auth_time）
                    JsonNode initialToken = authorizeAndExchange(
                            mockMvc, "spa-main", "https://spa.example.com/cb", "openid profile email", "orig-nonce");
                    String at1 = initialToken.get("access_token").asText();
                    String rt1 = initialToken.get("refresh_token").asText();
                    String idToken1 = initialToken.get("id_token").asText();
                    long originalAuthTime = parseJwtClaims(idToken1).get("auth_time").asLong();

                    // 2. 尝试通过 refresh_token 越权扩充 scope -> 拒绝 invalid_scope，且原 RT1 不受损
                    mockMvc.perform(post("/oauth2/token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "refresh_token")
                                    .param("client_id", "spa-main")
                                    .param("refresh_token", rt1)
                                    .param("scope", "openid profile phone"))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.error").value("invalid_scope"));

                    // 3. 合法收窄 scope（openid profile）一次一密轮换为 AT2 / RT2，并重签无 nonce 且沿用原 auth_time 的 id_token2
                    clock.advanceSeconds(30);
                    MvcResult refreshMvc = mockMvc.perform(post("/oauth2/token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "refresh_token")
                                    .param("client_id", "spa-main")
                                    .param("refresh_token", rt1)
                                    .param("scope", "openid profile"))
                            .andExpect(status().isOk())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE))
                            .andReturn();
                    JsonNode refreshedJson = JsonUtil.readTree(refreshMvc.getResponse().getContentAsString());
                    String at2 = refreshedJson.get("access_token").asText();
                    String rt2 = refreshedJson.get("refresh_token").asText();
                    String idToken2 = refreshedJson.get("id_token").asText();

                    assertThat(refreshedJson.get("expires_in").isNumber()).isTrue();
                    assertThat(refreshedJson.get("scope").asText()).isEqualTo("openid profile");
                    assertThat(rt2).isNotEqualTo(rt1);

                    // 验证 id_token2 使用 RS256 签发，含新 at_hash、沿用 auth_time 且不含 nonce
                    RSAPublicKey publicKey = RsaUtil.parsePublicKeyFromJwk(template.getJwkSet().getKeys().get(0));
                    String[] jwtParts = idToken2.split("\\.");
                    assertThat(RsaUtil.verifySha256(
                            (jwtParts[0] + "." + jwtParts[1]).getBytes(StandardCharsets.US_ASCII),
                            Base64.getUrlDecoder().decode(jwtParts[2]),
                            publicKey
                    )).isTrue();
                    JsonNode claims2 = parseJwtClaims(idToken2);
                    assertThat(claims2.get("auth_time").asLong()).isEqualTo(originalAuthTime);
                    assertThat(claims2.has("nonce")).isFalse();
                    assertThat(claims2.get("at_hash").asText())
                            .isEqualTo(OAuth2IdTokenBuilder.computeAtHash(at2, "RS256"));
                    assertThat(recorder.refreshedEvents).hasSize(1);

                    // 4. 重放已轮换的 RT1 -> 立即触发 Reuse Detection，整族自毁吊销 AT2 与 RT2 并发布事件
                    mockMvc.perform(post("/oauth2/token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "refresh_token")
                                    .param("client_id", "spa-main")
                                    .param("refresh_token", rt1))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.error").value("invalid_grant"));

                    assertThat(recorder.reuseEvents).hasSize(1);
                    assertThat(tokenStore.findAccessTokenByHash(OAuth2TokenGenerator.hashToken(at2))).isNull();
                    assertThat(tokenStore.findRefreshTokenByHash(OAuth2TokenGenerator.hashToken(rt2))).isNull();
                    mockMvc.perform(get("/oauth2/userinfo")
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + at2))
                            .andExpect(status().isUnauthorized())
                            .andExpect(jsonPath("$.error").value("invalid_token"));
                    assertThat(tokenStore.findAccessTokenByHash(OAuth2TokenGenerator.hashToken(at1))).isNull();

                    // 5. 多线程并发刷新同一枚 RT：仅允许 1 个线程成功，其余触发 Reuse Detection 并连同胜出新令牌一并自毁
                    JsonNode concurrentInitial = authorizeAndExchange(
                            mockMvc, "spa-main", "https://spa.example.com/cb", "openid", "nc-race");
                    String concurrentRt = concurrentInitial.get("refresh_token").asText();
                    String concurrentFamilyId = tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(concurrentInitial.get("access_token").asText())).getFamilyId();

                    int threads = 8;
                    ExecutorService pool = Executors.newFixedThreadPool(threads);
                    CountDownLatch ready = new CountDownLatch(threads);
                    CountDownLatch start = new CountDownLatch(1);
                    List<Future<MvcResult>> futures = new ArrayList<>();
                    for (int i = 0; i < threads; i++) {
                        futures.add(pool.submit(() -> {
                            ready.countDown();
                            start.await(5, TimeUnit.SECONDS);
                            return mockMvc.perform(post("/oauth2/token")
                                            .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                            .param("grant_type", "refresh_token")
                                            .param("client_id", "spa-main")
                                            .param("refresh_token", concurrentRt))
                                    .andReturn();
                        }));
                    }
                    ready.await(5, TimeUnit.SECONDS);
                    start.countDown();

                    int okCount = 0;
                    int errorCount = 0;
                    String winnerNewAt = null;
                    String winnerNewRt = null;
                    for (Future<MvcResult> future : futures) {
                        MvcResult res = future.get(10, TimeUnit.SECONDS);
                        if (res.getResponse().getStatus() == 200) {
                            okCount++;
                            JsonNode winNode = JsonUtil.readTree(res.getResponse().getContentAsString());
                            winnerNewAt = winNode.get("access_token").asText();
                            winnerNewRt = winNode.get("refresh_token").asText();
                        } else {
                            errorCount++;
                        }
                    }
                    pool.shutdownNow();

                    assertThat(okCount).isEqualTo(1);
                    assertThat(errorCount).isEqualTo(threads - 1);
                    assertThat(tokenStore.findTokenFamily(concurrentFamilyId).isRevoked()).isTrue();
                    assertThat(tokenStore.findAccessTokenByHash(OAuth2TokenGenerator.hashToken(winnerNewAt))).isNull();
                    assertThat(tokenStore.findRefreshTokenByHash(OAuth2TokenGenerator.hashToken(winnerNewRt))).isNull();

                    // 6. 验证 refreshTokenMaxLifetime 绝对寿命上限（短寿客户端 maxLifetime=120s）
                    JsonNode shortCapToken = authorizeAndExchange(
                            mockMvc, "short-cap-client", "https://cap.example.com/cb", "openid", "nc-cap");
                    String shortRt = shortCapToken.get("refresh_token").asText();
                    clock.advanceSeconds(70);
                    MvcResult midRefresh = mockMvc.perform(post("/oauth2/token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "refresh_token")
                                    .param("client_id", "short-cap-client")
                                    .param("refresh_token", shortRt))
                            .andExpect(status().isOk())
                            .andReturn();
                    String shortRt2 = JsonUtil.readTree(midRefresh.getResponse().getContentAsString())
                            .get("refresh_token").asText();

                    clock.advanceSeconds(60); // 累计 130s > 120s 上限
                    mockMvc.perform(post("/oauth2/token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "refresh_token")
                                    .param("client_id", "short-cap-client")
                                    .param("refresh_token", shortRt2))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.error").value("invalid_grant"));
                });
    }

    @Test
    void shouldEnforceRfc7009RevokeIdempotencyCascadeAndCrossClientIsolation() {
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true"
                )
                .withUserConfiguration(Slice3TestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2TokenStore tokenStore = context.getBean(OAuth2TokenStore.class);
                    Slice3EventRecorder recorder = context.getBean(Slice3EventRecorder.class);

                    // 1. 错误客户端凭据调用 /oauth2/revoke -> 401 invalid_client
                    mockMvc.perform(post("/oauth2/revoke")
                                    .header(HttpHeaders.AUTHORIZATION, basicAuth("conf-client", "wrong-secret"))
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("token", "any-token"))
                            .andExpect(status().isUnauthorized())
                            .andExpect(jsonPath("$.error").value("invalid_client"));

                    // 2. 不存在的随机令牌仍幂等返回 200 + no-store
                    mockMvc.perform(post("/oauth2/revoke")
                                    .header(HttpHeaders.AUTHORIZATION, basicAuth("conf-client", "secret-conf"))
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("token", "non-existent-random-token"))
                            .andExpect(status().isOk())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE));

                    // 3. client A（spa-main）签发 AT 与 RT
                    JsonNode tokenNode = authorizeAndExchange(
                            mockMvc, "spa-main", "https://spa.example.com/cb", "openid profile", "nc-rev");
                    String spaAt = tokenNode.get("access_token").asText();
                    String spaRt = tokenNode.get("refresh_token").asText();

                    // client B（conf-client）试图越权吊销 spa-main 的令牌 -> 幂等返回 200 但绝不执行吊销
                    mockMvc.perform(post("/oauth2/revoke")
                                    .header(HttpHeaders.AUTHORIZATION, basicAuth("conf-client", "secret-conf"))
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("token", spaRt)
                                    .param("token_type_hint", "refresh_token"))
                            .andExpect(status().isOk());
                    assertThat(tokenStore.findAccessTokenByHash(OAuth2TokenGenerator.hashToken(spaAt))).isNotNull();
                    assertThat(tokenStore.findRefreshTokenByHash(OAuth2TokenGenerator.hashToken(spaRt))).isNotNull();

                    // 4. 归属方 spa-main 吊销 RT -> 级联失效整个家族下所有活跃 AT 与 RT 并发布吊销事件
                    mockMvc.perform(post("/oauth2/revoke")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("client_id", "spa-main")
                                    .param("token", spaRt)
                                    .param("token_type_hint", "refresh_token"))
                            .andExpect(status().isOk())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE));

                    assertThat(recorder.revokedEvents).hasSize(1);
                    assertThat(tokenStore.findRefreshTokenByHash(OAuth2TokenGenerator.hashToken(spaRt))).isNull();
                    assertThat(tokenStore.findAccessTokenByHash(OAuth2TokenGenerator.hashToken(spaAt))).isNull();
                    mockMvc.perform(get("/oauth2/userinfo")
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + spaAt))
                            .andExpect(status().isUnauthorized());

                    // 再次提交已吊销的 RT 触发 Reuse Detection
                    mockMvc.perform(post("/oauth2/token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "refresh_token")
                                    .param("client_id", "spa-main")
                                    .param("refresh_token", spaRt))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.error").value("invalid_grant"));
                });
    }

    @Test
    void shouldVerifyIdTokenHintIncludingRetiredKeyAndExpiredTolerancePostLogoutUriAndRevocationScopes() {
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true",
                        "ateng.boot.oauth2.server.token.access-token-ttl=4h"
                )
                .withUserConfiguration(Slice3TestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    LocalRsaJwsKeyManager keyManager = context.getBean(LocalRsaJwsKeyManager.class);
                    OAuth2TokenStore tokenStore = context.getBean(OAuth2TokenStore.class);
                    MutableClock clock = context.getBean(MutableClock.class);
                    Slice3SubjectResolver subjectResolver = context.getBean(Slice3SubjectResolver.class);
                    Slice3EventRecorder recorder = context.getBean(Slice3EventRecorder.class);

                    // 签发 spa-main 与 secondary-client 两套令牌
                    JsonNode spaTokens = authorizeAndExchange(
                            mockMvc, "spa-main", "https://spa.example.com/cb", "openid", "nc-lo-1");
                    String spaAt = spaTokens.get("access_token").asText();
                    String spaIdToken = spaTokens.get("id_token").asText();

                    JsonNode secTokens = authorizeAndExchange(
                            mockMvc, "secondary-client", "https://sec.example.com/cb", "openid", "nc-lo-2");
                    String secAt = secTokens.get("access_token").asText();

                    // 1. 篡改 id_token_hint 签名 -> HTTP 400 且无 Location
                    String tamperedHint = spaIdToken.substring(0, spaIdToken.length() - 4) + "AAAA";
                    mockMvc.perform(get("/oauth2/logout")
                                    .param("id_token_hint", tamperedHint)
                                    .param("post_logout_redirect_uri", "https://spa.example.com/logout-done"))
                            .andExpect(status().isBadRequest())
                            .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
                            .andExpect(jsonPath("$.error").value("invalid_request"));

                    // 2. 未注册的 post_logout_redirect_uri 或携带 redirect 但无 id_token_hint/client_id -> HTTP 400 无 Location
                    mockMvc.perform(get("/oauth2/logout")
                                    .param("post_logout_redirect_uri", "https://evil.example.com/steal"))
                            .andExpect(status().isBadRequest())
                            .andExpect(header().doesNotExist(HttpHeaders.LOCATION));

                    mockMvc.perform(get("/oauth2/logout")
                                    .param("id_token_hint", spaIdToken)
                                    .param("post_logout_redirect_uri", "https://spa.example.com/unregistered"))
                            .andExpect(status().isBadRequest())
                            .andExpect(header().doesNotExist(HttpHeaders.LOCATION));

                    // 3. 轮换私钥（原密钥降级为 RETIRED_VERIFY_ONLY）并推进时钟使原 id_token exp 过期
                    KeyPair nextPair = RsaUtil.generateKeyPair();
                    RSAPublicKey nextPub = (RSAPublicKey) nextPair.getPublic();
                    keyManager.rotateKey(new OAuth2SigningKey(
                            RsaUtil.computeJwkThumbprint(nextPub), "RS256",
                            OAuth2KeyStatus.ACTIVE, nextPub, nextPair.getPrivate()
                    ), true);
                    clock.advanceSeconds(7200); // 超过 id_token 1h 有效期

                    // 默认 TARGET_CLIENT 策略：GET /oauth2/logout 成功 302 跳转并透传 state，吊销 spa-main、保留 secondary-client、注销主会话
                    MvcResult logoutRes = mockMvc.perform(get("/oauth2/logout")
                                    .param("id_token_hint", spaIdToken)
                                    .param("post_logout_redirect_uri", "https://spa.example.com/logout-done")
                                    .param("state", "bye-state-1"))
                            .andExpect(status().isFound())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE))
                            .andReturn();
                    assertThat(logoutRes.getResponse().getHeader(HttpHeaders.LOCATION))
                            .isEqualTo("https://spa.example.com/logout-done?state=bye-state-1");
                    assertThat(tokenStore.findAccessTokenByHash(OAuth2TokenGenerator.hashToken(spaAt))).isNull();
                    assertThat(tokenStore.findAccessTokenByHash(OAuth2TokenGenerator.hashToken(secAt))).isNotNull();
                    assertThat(subjectResolver.logoutCalls.get()).isEqualTo(1);
                    assertThat(recorder.logoutEvents).hasSize(1);
                    assertThat(recorder.logoutEvents.get(0).isPrimarySessionLoggedOut()).isTrue();
                });

        // 4. 验证 ALL_CLIENTS 全局吊销策略与关闭主会话联动开关（POST /oauth2/logout）
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true",
                        "ateng.boot.oauth2.server.logout.revocation-scope=ALL_CLIENTS",
                        "ateng.boot.oauth2.server.logout.logout-primary-session=false"
                )
                .withUserConfiguration(Slice3TestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2TokenStore tokenStore = context.getBean(OAuth2TokenStore.class);
                    Slice3SubjectResolver subjectResolver = context.getBean(Slice3SubjectResolver.class);

                    JsonNode spaTokens = authorizeAndExchange(
                            mockMvc, "spa-main", "https://spa.example.com/cb", "openid", "nc-all-1");
                    JsonNode secTokens = authorizeAndExchange(
                            mockMvc, "secondary-client", "https://sec.example.com/cb", "openid", "nc-all-2");

                    mockMvc.perform(post("/oauth2/logout")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("id_token_hint", spaTokens.get("id_token").asText()))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.logged_out").value(true))
                            .andExpect(jsonPath("$.revoked_families").value(2))
                            .andExpect(jsonPath("$.primary_session_logged_out").value(false));

                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(spaTokens.get("access_token").asText()))).isNull();
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(secTokens.get("access_token").asText()))).isNull();
                    assertThat(subjectResolver.logoutCalls.get()).isZero();
                });
    }

    @Test
    void shouldRevokeCrossTenantSharedClientFamiliesWithoutTouchingOtherTenants() {
        // 1. TARGET_CLIENT 匿名登出：共享客户端（client.tenantId="0"），用户跨 tenant-biz-a / tenant-biz-b 持有多套活跃令牌
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true",
                        "ateng.boot.oauth2.server.include-user-claims-in-id-token=true",
                        "ateng.boot.oauth2.server.custom-scope-claims.openid[0]=tenant_id",
                        "ateng.boot.oauth2.server.logout.revocation-scope=TARGET_CLIENT"
                )
                .withUserConfiguration(CrossTenantLogoutTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2TokenStore tokenStore = context.getBean(OAuth2TokenStore.class);
                    OAuth2ServerTemplate template = context.getBean(OAuth2ServerTemplate.class);
                    MutableClock clock = context.getBean(MutableClock.class);
                    MutableSubjectResolver subjectResolver = context.getBean(MutableSubjectResolver.class);
                    Slice3EventRecorder recorder = context.getBean(Slice3EventRecorder.class);

                    // 为 user-1001 在 tenant-biz-a 下签发共享客户端与第二客户端两套令牌，在 tenant-biz-b 下签发共享客户端令牌
                    subjectResolver.setSubject("user-1001", "tenant-biz-a", clock.instant().minusSeconds(10));
                    JsonNode bizAMain = authorizeAndExchange(
                            mockMvc, "shared-global", "https://shared.example.com/cb", "openid", "nc-ct-a1");
                    JsonNode bizASec = authorizeAndExchange(
                            mockMvc, "shared-secondary", "https://sec-shared.example.com/cb", "openid", "nc-ct-a2");

                    subjectResolver.setSubject("user-1001", "tenant-biz-b", clock.instant().minusSeconds(10));
                    JsonNode bizBMain = authorizeAndExchange(
                            mockMvc, "shared-global", "https://shared.example.com/cb", "openid", "nc-ct-b1");

                    // 匿名顶层跳转登出（无主会话与 TenantContextHolder）
                    subjectResolver.clear();
                    TenantContextHolder.clear();

                    String hintA = bizAMain.get("id_token").asText();
                    assertThat(parseJwtClaims(hintA).get("tenant_id").asText()).isEqualTo("tenant-biz-a");

                    MvcResult logoutRes = mockMvc.perform(get("/oauth2/logout")
                                    .param("id_token_hint", hintA)
                                    .param("post_logout_redirect_uri", "https://shared.example.com/logout-done")
                                    .param("state", "ct-1"))
                            .andExpect(status().isFound())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE))
                            .andReturn();
                    assertThat(logoutRes.getResponse().getHeader(HttpHeaders.LOCATION))
                            .isEqualTo("https://shared.example.com/logout-done?state=ct-1");

                    // 精确吊销 tenant-biz-a/shared-global，保留 tenant-biz-a/shared-secondary 与 tenant-biz-b/shared-global
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(bizAMain.get("access_token").asText()))).isNull();
                    assertThat(tokenStore.findRefreshTokenByHash(
                            OAuth2TokenGenerator.hashToken(bizAMain.get("refresh_token").asText()))).isNull();
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(bizASec.get("access_token").asText()))).isNotNull();
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(bizBMain.get("access_token").asText()))).isNotNull();
                    assertThat(recorder.logoutEvents).hasSize(1);
                    assertThat(recorder.logoutEvents.get(0).getTenantId()).isEqualTo("tenant-biz-a");

                    // 同源原子配对防混拼：主会话已切到 tenant-biz-b，持 tenant-biz-a 的 hint 仍只吊销 tenant-biz-a
                    subjectResolver.setSubject("user-1001", "tenant-biz-a", clock.instant().minusSeconds(10));
                    JsonNode bizAAgain = authorizeAndExchange(
                            mockMvc, "shared-global", "https://shared.example.com/cb", "openid", "nc-ct-sw");
                    subjectResolver.setSubject("user-1001", "tenant-biz-b", clock.instant().minusSeconds(10));

                    OAuth2LogoutResult switchTenantLogout = template.handleLogout(
                            null, bizAAgain.get("id_token").asText(), null, null, null, "https://auth.example.com");
                    assertThat(switchTenantLogout.getTenantId()).isEqualTo("tenant-biz-a");
                    assertThat(switchTenantLogout.getRevokedFamilyCount()).isEqualTo(1);
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(bizAAgain.get("access_token").asText()))).isNull();
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(bizBMain.get("access_token").asText()))).isNotNull();

                    // 同浏览器换号 + 无 tenant_id 旧版 hint：严禁混用新用户 user-2002 的 tenant-biz-b，回退 targetClient.tenantId
                    subjectResolver.setSubject("user-1001", "tenant-biz-a", clock.instant().minusSeconds(10));
                    JsonNode boundClientTokens = authorizeAndExchange(
                            mockMvc, "tenant-a-client", "https://ta.example.com/cb", "openid", "nc-ct-ta");
                    subjectResolver.setSubject("user-2002", "tenant-biz-b", clock.instant().minusSeconds(10));
                    String hintWithoutTenant = signCustomHint(
                            template, "user-1001", "tenant-a-client", clock.instant(), Map.of());

                    OAuth2LogoutResult switchUserLogout = template.handleLogout(
                            null, hintWithoutTenant, null, null, null, "https://auth.example.com");
                    assertThat(switchUserLogout.getTenantId()).isEqualTo("tenant-biz-a");
                    assertThat(switchUserLogout.getRevokedFamilyCount()).isEqualTo(1);
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(boundClientTokens.get("access_token").asText()))).isNull();
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(bizBMain.get("access_token").asText()))).isNotNull();
                });

        // 2. ALL_CLIENTS 匿名登出 + 数值型 tenant_id 声明 + HTTP JSON 零租户泄漏
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true",
                        "ateng.boot.oauth2.server.logout.revocation-scope=ALL_CLIENTS",
                        "ateng.boot.oauth2.server.logout.logout-primary-session=false"
                )
                .withUserConfiguration(CrossTenantLogoutTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2TokenStore tokenStore = context.getBean(OAuth2TokenStore.class);
                    OAuth2ServerTemplate template = context.getBean(OAuth2ServerTemplate.class);
                    MutableClock clock = context.getBean(MutableClock.class);
                    MutableSubjectResolver subjectResolver = context.getBean(MutableSubjectResolver.class);

                    subjectResolver.setSubject("user-1001", "20088", clock.instant().minusSeconds(10));
                    JsonNode t20088Main = authorizeAndExchange(
                            mockMvc, "shared-global", "https://shared.example.com/cb", "openid", "nc-num-1");
                    JsonNode t20088Sec = authorizeAndExchange(
                            mockMvc, "shared-secondary", "https://sec-shared.example.com/cb", "openid", "nc-num-2");

                    subjectResolver.setSubject("user-1001", "20099", clock.instant().minusSeconds(10));
                    JsonNode t20099Main = authorizeAndExchange(
                            mockMvc, "shared-global", "https://shared.example.com/cb", "openid", "nc-num-3");

                    subjectResolver.clear();
                    TenantContextHolder.clear();

                    String numericTenantHint = signCustomHint(
                            template, "user-1001", "shared-global", clock.instant(), Map.of("tenant_id", 20088L));
                    MvcResult logoutRes = mockMvc.perform(post("/oauth2/logout")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("id_token_hint", numericTenantHint))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.logged_out").value(true))
                            .andExpect(jsonPath("$.revoked_families").value(2))
                            .andExpect(jsonPath("$.primary_session_logged_out").value(false))
                            .andReturn();
                    String responseBody = logoutRes.getResponse().getContentAsString();
                    assertThat(responseBody).doesNotContain("tenant_id").doesNotContain("tenantId").doesNotContain("20088");

                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(t20088Main.get("access_token").asText()))).isNull();
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(t20088Sec.get("access_token").asText()))).isNull();
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(t20099Main.get("access_token").asText()))).isNotNull();
                });

        // 3. 自定义声明键名 org_tenant_id 生效验证
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true",
                        "ateng.boot.oauth2.server.logout.tenant-claim-name=org_tenant_id"
                )
                .withUserConfiguration(CrossTenantLogoutTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2TokenStore tokenStore = context.getBean(OAuth2TokenStore.class);
                    OAuth2ServerTemplate template = context.getBean(OAuth2ServerTemplate.class);
                    MutableClock clock = context.getBean(MutableClock.class);
                    MutableSubjectResolver subjectResolver = context.getBean(MutableSubjectResolver.class);

                    subjectResolver.setSubject("user-1001", "tenant-custom", clock.instant().minusSeconds(10));
                    JsonNode tokens = authorizeAndExchange(
                            mockMvc, "shared-global", "https://shared.example.com/cb", "openid", "nc-cust-1");
                    subjectResolver.clear();

                    String customHint = signCustomHint(
                            template, "user-1001", "shared-global", clock.instant(),
                            Map.of("org_tenant_id", "tenant-custom", "tenant_id", "wrong-tenant"));
                    OAuth2LogoutResult result = template.handleLogout(
                            null, customHint, null, null, null, "https://auth.example.com");
                    assertThat(result.getTenantId()).isEqualTo("tenant-custom");
                    assertThat(result.getRevokedFamilyCount()).isEqualTo(1);
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(tokens.get("access_token").asText()))).isNull();
                });

        // 4. tenant-claim-name 置空显式禁用提取：忽略 id_token_hint.tenant_id，回落 targetClient.tenantId
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true",
                        "ateng.boot.oauth2.server.logout.tenant-claim-name="
                )
                .withUserConfiguration(CrossTenantLogoutTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2TokenStore tokenStore = context.getBean(OAuth2TokenStore.class);
                    OAuth2ServerTemplate template = context.getBean(OAuth2ServerTemplate.class);
                    MutableClock clock = context.getBean(MutableClock.class);
                    MutableSubjectResolver subjectResolver = context.getBean(MutableSubjectResolver.class);

                    subjectResolver.setSubject("user-1001", "tenant-biz-b", clock.instant().minusSeconds(10));
                    JsonNode tokens = authorizeAndExchange(
                            mockMvc, "tenant-a-client", "https://ta.example.com/cb", "openid", "nc-dis-1");
                    subjectResolver.clear();

                    String hintWithTenant = signCustomHint(
                            template, "user-1001", "tenant-a-client", clock.instant(),
                            Map.of("tenant_id", "tenant-biz-b"));
                    OAuth2LogoutResult result = template.handleLogout(
                            null, hintWithTenant, null, null, null, "https://auth.example.com");
                    assertThat(result.getTenantId()).isEqualTo("tenant-biz-a");
                    assertThat(result.getRevokedFamilyCount()).isZero();
                    assertThat(tokenStore.findAccessTokenByHash(
                            OAuth2TokenGenerator.hashToken(tokens.get("access_token").asText()))).isNotNull();
                });
    }

    private static String signCustomHint(OAuth2ServerTemplate template,
                                         String subjectId,
                                         String clientId,
                                         Instant now,
                                         Map<String, Object> extraClaims) {
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", "https://auth.example.com");
        claims.put("sub", subjectId);
        claims.put("aud", clientId);
        claims.put("azp", clientId);
        claims.put("iat", now.getEpochSecond());
        claims.put("exp", now.plusSeconds(3600).getEpochSecond());
        claims.putAll(extraClaims);
        return template.signJwt(null, claims);
    }

    private static JsonNode authorizeAndExchange(MockMvc mockMvc,
                                                 String clientId,
                                                 String redirectUri,
                                                 String scope,
                                                 String nonce) throws Exception {
        MvcResult authRes = mockMvc.perform(get("/oauth2/authorize")
                        .param("client_id", clientId)
                        .param("redirect_uri", redirectUri)
                        .param("response_type", "code")
                        .param("scope", scope)
                        .param("state", "st-" + nonce)
                        .param("nonce", nonce)
                        .param("code_challenge", CODE_CHALLENGE)
                        .param("code_challenge_method", "S256"))
                .andExpect(status().isFound())
                .andReturn();
        Map<String, String> query = parseQuery(authRes.getResponse().getHeader(HttpHeaders.LOCATION));
        String code = query.get("code");
        assertThat(code).isNotBlank();

        MvcResult tokenRes = mockMvc.perform(post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "authorization_code")
                        .param("client_id", clientId)
                        .param("code", code)
                        .param("redirect_uri", redirectUri)
                        .param("code_verifier", CODE_VERIFIER))
                .andExpect(status().isOk())
                .andReturn();
        return JsonUtil.readTree(tokenRes.getResponse().getContentAsString());
    }

    private static JsonNode parseJwtClaims(String jwt) {
        String[] parts = jwt.split("\\.");
        return JsonUtil.readTree(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8));
    }

    private static Map<String, String> parseQuery(String url) {
        URI uri = URI.create(url);
        String rawQuery = uri.getRawQuery();
        Map<String, String> map = new LinkedHashMap<>();
        if (rawQuery != null && !rawQuery.isBlank()) {
            for (String pair : rawQuery.split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    map.put(
                            URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                            URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8)
                    );
                }
            }
        }
        return map;
    }

    private static String basicAuth(String clientId, String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current = new AtomicReference<>(Instant.parse("2026-12-14T10:00:00Z"));

        void advanceSeconds(long seconds) {
            current.updateAndGet(now -> now.plusSeconds(seconds));
        }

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
            return current.get();
        }
    }

    static final class Slice3SubjectResolver implements OAuth2SubjectResolver {
        private final Clock clock;
        private final AtomicInteger logoutCalls = new AtomicInteger();

        Slice3SubjectResolver(Clock clock) {
            this.clock = clock;
        }

        @Override
        public OAuth2AuthenticatedSubject resolveCurrentSubject(HttpServletRequest request) {
            return OAuth2AuthenticatedSubject.builder()
                    .subjectId("user-1001")
                    .tenantId("tenant-01")
                    .authenticatedAt(clock.instant().minusSeconds(10))
                    .build();
        }

        @Override
        public void logoutCurrentSession(HttpServletRequest request) {
            logoutCalls.incrementAndGet();
        }
    }

    static final class Slice3EventRecorder implements ApplicationListener<ApplicationEvent> {
        private final List<OAuth2TokenRefreshedEvent> refreshedEvents = new ArrayList<>();
        private final List<OAuth2TokenReuseDetectedEvent> reuseEvents = new ArrayList<>();
        private final List<OAuth2TokenRevokedEvent> revokedEvents = new ArrayList<>();
        private final List<OAuth2LogoutEvent> logoutEvents = new ArrayList<>();

        @Override
        public void onApplicationEvent(ApplicationEvent event) {
            if (event instanceof OAuth2TokenRefreshedEvent refreshed) {
                refreshedEvents.add(refreshed);
            } else if (event instanceof OAuth2TokenReuseDetectedEvent reuse) {
                reuseEvents.add(reuse);
            } else if (event instanceof OAuth2TokenRevokedEvent revoked) {
                revokedEvents.add(revoked);
            } else if (event instanceof OAuth2LogoutEvent logout) {
                logoutEvents.add(logout);
            }
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Slice3TestConfig {

        @Bean
        MutableClock clock() {
            return new MutableClock();
        }

        @Bean
        Slice3SubjectResolver oauth2SubjectResolver(MutableClock clock) {
            return new Slice3SubjectResolver(clock);
        }

        @Bean
        Slice3EventRecorder slice3EventRecorder() {
            return new Slice3EventRecorder();
        }

        @Bean
        OAuth2ClientLoader oauth2ClientLoader() {
            InMemoryOAuth2ClientLoader loader = new InMemoryOAuth2ClientLoader();
            loader.registerPublic(OAuth2Client.builder()
                    .clientId("spa-main")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    .redirectUris(Set.of("https://spa.example.com/cb"))
                    .postLogoutRedirectUris(Set.of("https://spa.example.com/logout-done"))
                    .allowedScopes(Set.of("openid", "profile", "email", "phone"))
                    .autoApprove(true)
                    .build());

            loader.registerPublic(OAuth2Client.builder()
                    .clientId("secondary-client")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    .redirectUris(Set.of("https://sec.example.com/cb"))
                    .postLogoutRedirectUris(Set.of("https://sec.example.com/logout-done"))
                    .allowedScopes(Set.of("openid"))
                    .autoApprove(true)
                    .build());

            loader.registerPublic(OAuth2Client.builder()
                    .clientId("short-cap-client")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    .redirectUris(Set.of("https://cap.example.com/cb"))
                    .allowedScopes(Set.of("openid"))
                    .refreshTokenTtl(Duration.ofSeconds(90))
                    .refreshTokenMaxLifetime(Duration.ofSeconds(120))
                    .autoApprove(true)
                    .build());

            loader.register(OAuth2Client.builder()
                    .clientId("conf-client")
                    .clientType(OAuth2ClientType.CONFIDENTIAL)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.CLIENT_SECRET_BASIC))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    .redirectUris(Set.of("https://conf.example.com/cb"))
                    .allowedScopes(Set.of("openid"))
                    .autoApprove(true)
                    .build(), "{noop}secret-conf");

            return loader;
        }
    }

    static final class MutableSubjectResolver implements OAuth2SubjectResolver {
        private final AtomicReference<OAuth2AuthenticatedSubject> current = new AtomicReference<>();

        void setSubject(String subjectId, String tenantId, Instant authenticatedAt) {
            current.set(OAuth2AuthenticatedSubject.builder()
                    .subjectId(subjectId)
                    .tenantId(tenantId)
                    .authenticatedAt(authenticatedAt)
                    .build());
        }

        void clear() {
            current.set(null);
        }

        @Override
        public OAuth2AuthenticatedSubject resolveCurrentSubject(HttpServletRequest request) {
            return current.get();
        }

        @Override
        public void logoutCurrentSession(HttpServletRequest request) {
            current.set(null);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CrossTenantLogoutTestConfig {

        @Bean
        MutableClock clock() {
            return new MutableClock();
        }

        @Bean
        MutableSubjectResolver oauth2SubjectResolver() {
            return new MutableSubjectResolver();
        }

        @Bean
        Slice3EventRecorder slice3EventRecorder() {
            return new Slice3EventRecorder();
        }

        @Bean
        OAuth2UserClaimsProvider oauth2UserClaimsProvider() {
            return (subjectId, tenantId, grantedScopes, clientId) -> OAuth2UserClaims.builder()
                    .subjectId(subjectId)
                    .additionalClaims(tenantId != null ? Map.of("tenant_id", tenantId) : Map.of())
                    .build();
        }

        @Bean
        OAuth2ClientLoader oauth2ClientLoader() {
            InMemoryOAuth2ClientLoader loader = new InMemoryOAuth2ClientLoader();
            loader.registerPublic(OAuth2Client.builder()
                    .clientId("shared-global")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tenantId("0")
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    .redirectUris(Set.of("https://shared.example.com/cb"))
                    .postLogoutRedirectUris(Set.of("https://shared.example.com/logout-done"))
                    .allowedScopes(Set.of("openid"))
                    .autoApprove(true)
                    .build());

            loader.registerPublic(OAuth2Client.builder()
                    .clientId("shared-secondary")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tenantId(null)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    .redirectUris(Set.of("https://sec-shared.example.com/cb"))
                    .allowedScopes(Set.of("openid"))
                    .autoApprove(true)
                    .build());

            loader.registerPublic(OAuth2Client.builder()
                    .clientId("tenant-a-client")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tenantId("tenant-biz-a")
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    .redirectUris(Set.of("https://ta.example.com/cb"))
                    .allowedScopes(Set.of("openid"))
                    .autoApprove(true)
                    .build());

            return loader;
        }
    }
}
