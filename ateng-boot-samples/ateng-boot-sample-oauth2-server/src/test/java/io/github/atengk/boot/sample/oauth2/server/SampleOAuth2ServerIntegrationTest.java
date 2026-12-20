package io.github.atengk.boot.sample.oauth2.server;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.support.OAuth2IdTokenBuilder;
import io.github.atengk.boot.oauth2.server.template.OAuth2ServerTemplate;
import io.github.atengk.boot.sample.oauth2.server.service.OAuth2AuditEventRecorder;
import io.github.atengk.boot.social.config.OidcAppConfig;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.exception.SocialException;
import io.github.atengk.boot.social.http.RestClientSocialHttpClient;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.provider.OidcOAuthProvider;
import io.github.atengk.boot.social.provider.SocialAuthorizeContext;
import io.github.atengk.boot.social.provider.SocialExchangeContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code ateng-boot-sample-oauth2-server} 全链路集成与 {@code ateng-boot-social} 零修改 OIDC 互操作验收测试
 * <p>
 * 100% 离线自洽运行：在真实随机 HTTP 端口启动授权服务器与 Sa-Token/Web 共存栈，
 * 零修改调用 {@link OidcOAuthProvider} 验证 Discovery、PKCE {@code S256}、SPA 同意页桥接、
 * {@code RS256 id_token} 验签、UserInfo 裁剪、密钥轮换未知 {@code kid} 自动刷新、
 * Refresh Token 轮换与 Reuse Detection 自毁、RFC 7009 Revoke、RP-Initiated Logout 及防开放重定向拦截。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
class SampleOAuth2ServerIntegrationTest {

    private static final String SOCIAL_CLIENT_ID = "corp-social-rp";
    private static final String SOCIAL_CLIENT_SECRET = "DEMO_OIDC_RP_SECRET";
    private static final String SOCIAL_REDIRECT_URI = "http://localhost:8080/social/oidc/callback";
    private static final String SOCIAL_LOGOUT_URI = "http://localhost:8080/social/oidc/logged-out";
    private static final String SPA_CLIENT_ID = "erp-spa-portal";
    private static final String SPA_REDIRECT_URI = "http://localhost:3000/auth/callback";

    @LocalServerPort
    private int port;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private OAuth2AuditEventRecorder auditEventRecorder;

    @Autowired
    private OAuth2ConsentStore consentStore;

    @Autowired
    private OAuth2ServerTemplate serverTemplate;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        TenantContextHolder.clear();
        auditEventRecorder.clear();
        consentStore.revokeConsent("emp-10086", "tenant-corp", SOCIAL_CLIENT_ID);
        consentStore.revokeConsent("emp-10086", "tenant-corp", SPA_CLIENT_ID);
        consentStore.revokeConsent("emp-10086", "tenant-subsidiary", SPA_CLIENT_ID);
    }

    @Test
    void shouldCompleteEndToEndOidcInteroperabilityWithZeroModificationSocialProvider() throws Exception {
        String baseUrl = "http://localhost:" + port;
        auditEventRecorder.clear();

        // 1. 构造零修改的 ateng-boot-social OidcOAuthProvider 客户端实例（毫秒级冷却确保单测可验证未知 kid 刷新）
        AtengSocialProperties.OidcGlobalConfig oidcGlobalConfig = new AtengSocialProperties.OidcGlobalConfig();
        oidcGlobalConfig.setAllowInsecureHttp(true);
        oidcGlobalConfig.setJwksRefreshCooldown(Duration.ofMillis(1));

        OidcOAuthProvider oidcProvider = new OidcOAuthProvider(
                new RestClientSocialHttpClient(),
                oidcGlobalConfig,
                100L,
                Clock.systemUTC()
        );

        SocialAppConfig appConfig = SocialAppConfig.builder()
                .appKey("corp-social-app")
                .provider("OIDC")
                .clientId(SOCIAL_CLIENT_ID)
                .clientSecret(SOCIAL_CLIENT_SECRET)
                .redirectUri(SOCIAL_REDIRECT_URI)
                .scopes(List.of("openid", "profile", "email"))
                .pkce(true)
                .oidc(OidcAppConfig.builder()
                        .issuerUri(baseUrl)
                        .fetchUserInfo(true)
                        .allowInsecureHttp(true)
                        .build())
                .build();

        // 2. 第一轮完整 OIDC 授权流：Discovery -> 真实 HTTP /oauth2/authorize -> 登录与 SPA 同意页 -> exchangeUser 换码验签
        String codeVerifier1 = "corp-social-pkce-verifier-001-abcdefghijklmnopqrstuvwxyz123";
        String codeChallenge1 = computeS256Challenge(codeVerifier1);
        String state1 = "st-social-001";
        String nonce1 = "nc-social-001";

        String authorizeUrl1 = oidcProvider.buildAuthorizeUrl(appConfig, SocialAuthorizeContext.builder()
                .appKey("corp-social-app")
                .state(state1)
                .nonce(nonce1)
                .codeVerifier(codeVerifier1)
                .codeChallenge(codeChallenge1)
                .build());

        HttpResponse<String> unauthAuthorizeResp = sendGet(authorizeUrl1, null, null);
        assertThat(unauthAuthorizeResp.statusCode()).isEqualTo(302);
        String loginLocation = unauthAuthorizeResp.headers().firstValue(HttpHeaders.LOCATION).orElseThrow();
        assertThat(loginLocation).startsWith("http://localhost:3000/login?auth_req_id=");
        String authReqIdLogin = parseQuery(loginLocation).get("auth_req_id");
        assertThat(authReqIdLogin).isNotBlank();

        // 未登录访问受保护的同意页接口将被 Sa-Token 拦截并返回 401 业务包装（证明白名单豁免与业务拦截并存）
        mockMvc.perform(get("/sample/oauth2-server/consent/request/{id}", authReqIdLogin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(401));

        // 门户员工登录获取 Sa-Token 会话
        PortalSession session = portalLogin("emp-10086", "林知秋", "tenant-corp");

        // 凭 auth_req_id 恢复授权进入同意页阶段
        JsonNode resumeResp = postJsonWithAuth("/sample/oauth2-server/consent/resume",
                Map.of("authReqId", authReqIdLogin), session.tokenName(), session.tokenValue());
        assertThat(resumeResp.get("code").asInt()).isEqualTo(200);
        assertThat(resumeResp.at("/data/status").asText()).isEqualTo("CONSENT_REQUIRED");
        String authReqIdConsent = resumeResp.at("/data/authReqId").asText();
        assertThat(authReqIdConsent).isNotBlank();

        // 查询待决授权请求摘要
        mockMvc.perform(get("/sample/oauth2-server/consent/request/{id}", authReqIdConsent)
                        .header(session.tokenName(), session.tokenValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.clientId").value(SOCIAL_CLIENT_ID))
                .andExpect(jsonPath("$.data.clientName").value("企业统一接入 OIDC 客户端"))
                .andExpect(jsonPath("$.data.subjectId").value("emp-10086"));

        // 批准授权并提取授权码
        JsonNode approveResp = postJsonWithAuth("/sample/oauth2-server/consent/approve",
                Map.of("authReqId", authReqIdConsent, "approvedScopes", List.of("openid", "profile", "email")),
                session.tokenName(), session.tokenValue());
        assertThat(approveResp.at("/data/status").asText()).isEqualTo("AUTHORIZATION_CODE_ISSUED");
        Map<String, String> cbParams1 = parseQuery(approveResp.at("/data/redirectUri").asText());
        String code1 = cbParams1.get("code");
        assertThat(code1).isNotBlank();
        assertThat(cbParams1.get("state")).isEqualTo(state1);

        // 调用零修改 OidcOAuthProvider 完成换码、RS256 id_token 验签、at_hash/nonce 校验与 UserInfo 核对
        SocialUser user1 = oidcProvider.exchangeUser(
                appConfig,
                SocialCallback.builder().code(code1).state(state1).build(),
                SocialExchangeContext.builder()
                        .appKey("corp-social-app")
                        .codeVerifier(codeVerifier1)
                        .nonce(nonce1)
                        .build()
        );
        assertThat(user1.getProviderUserId()).isEqualTo("emp-10086");
        assertThat(user1.getTenantScopeId()).isEqualTo(baseUrl);
        assertThat(user1.getEmail()).isEqualTo("linzhiqiu@ateng-corp.example");
        assertThat(user1.getEmailVerified()).isTrue();
        assertThat(user1.getNickname()).isEqualTo("林知秋");

        String idToken1 = user1.getToken().getIdToken();
        String accessToken1 = user1.getToken().getAccessToken();
        assertThat(idToken1).isNotBlank();
        assertThat(accessToken1).isNotBlank();
        JsonNode header1 = decodeJwtPart(idToken1, 0);
        JsonNode claims1 = decodeJwtPart(idToken1, 1);
        String kid1 = header1.get("kid").asText();
        assertThat(header1.get("alg").asText()).isEqualTo("RS256");
        assertThat(kid1).isNotBlank();
        assertThat(claims1.get("iss").asText()).isEqualTo(baseUrl);
        assertThat(claims1.get("sub").asText()).isEqualTo("emp-10086");
        assertThat(claims1.get("aud").asText()).isEqualTo(SOCIAL_CLIENT_ID);
        assertThat(claims1.get("azp").asText()).isEqualTo(SOCIAL_CLIENT_ID);
        assertThat(claims1.get("nonce").asText()).isEqualTo(nonce1);
        assertThat(claims1.get("exp").isNumber()).isTrue();
        assertThat(claims1.get("iat").isNumber()).isTrue();
        assertThat(claims1.get("auth_time").isNumber()).isTrue();
        assertThat(claims1.get("at_hash").asText())
                .isEqualTo(OAuth2IdTokenBuilder.computeAtHash(accessToken1, "RS256"));

        // 3. 动态密钥轮换：触发新 ACTIVE 密钥并保留原密钥为 RETIRED_VERIFY_ONLY，验证未知 kid 自动刷新 JWKS 二次验签通过
        JsonNode rotateResp = postJson("/sample/oauth2-server/governance/keys/rotate",
                Map.of("keepPreviousAsRetired", true));
        String kid2 = rotateResp.at("/data/activeKeyId").asText();
        assertThat(kid2).isNotBlank().isNotEqualTo(kid1);
        assertThat(rotateResp.at("/data/keyCount").asInt()).isGreaterThanOrEqualTo(2);

        Thread.sleep(20L);

        String codeVerifier2 = "corp-social-pkce-verifier-002-abcdefghijklmnopqrstuvwxyz456";
        String code2 = silentAuthorizeOverHttp(oidcProvider, appConfig, session, codeVerifier2, "st-social-002", "nc-social-002");
        SocialUser user2 = oidcProvider.exchangeUser(
                appConfig,
                SocialCallback.builder().code(code2).state("st-social-002").build(),
                SocialExchangeContext.builder()
                        .appKey("corp-social-app")
                        .codeVerifier(codeVerifier2)
                        .nonce("nc-social-002")
                        .build()
        );
        String idToken2 = user2.getToken().getIdToken();
        assertThat(decodeJwtPart(idToken2, 0).get("kid").asText()).isEqualTo(kid2);
        assertThat(user2.getProviderUserId()).isEqualTo("emp-10086");

        // 4. Refresh Token 一次一密轮换 + Reuse Detection 全家族自毁
        String rt1 = user2.getToken().getRefreshToken();
        assertThat(rt1).isNotBlank();
        SocialToken refreshedToken = oidcProvider.refreshToken(appConfig, rt1);
        String at2 = refreshedToken.getAccessToken();
        String rt2 = refreshedToken.getRefreshToken();
        assertThat(at2).isNotBlank().isNotEqualTo(user2.getToken().getAccessToken());
        assertThat(rt2).isNotBlank().isNotEqualTo(rt1);
        assertThat(refreshedToken.getExpireIn()).isPositive();
        assertThat(refreshedToken.getIdToken()).isNotBlank();

        JsonNode refreshedClaims = decodeJwtPart(refreshedToken.getIdToken(), 1);
        assertThat(refreshedClaims.has("auth_time")).isTrue();
        assertThat(refreshedClaims.has("nonce")).isFalse();
        assertTokenValid(at2, true);

        // 重放旧 RT1 -> 触发 Reuse Detection 全家族吊销（含派生的 at2 立即失效）
        assertThatThrownBy(() -> oidcProvider.refreshToken(appConfig, rt1))
                .isInstanceOf(SocialException.class)
                .hasMessageContaining("invalid_grant");
        assertTokenValid(at2, false);

        // 5. RFC 7009 Revoke 令牌吊销闭环
        String codeVerifier3 = "corp-social-pkce-verifier-003-abcdefghijklmnopqrstuvwxyz789";
        String code3 = silentAuthorizeOverHttp(oidcProvider, appConfig, session, codeVerifier3, "st-social-003", "nc-social-003");
        SocialUser user3 = oidcProvider.exchangeUser(
                appConfig,
                SocialCallback.builder().code(code3).state("st-social-003").build(),
                SocialExchangeContext.builder()
                        .appKey("corp-social-app")
                        .codeVerifier(codeVerifier3)
                        .nonce("nc-social-003")
                        .build()
        );
        String at3 = user3.getToken().getAccessToken();
        assertTokenValid(at3, true);
        oidcProvider.revokeToken(appConfig, at3);
        assertTokenValid(at3, false);

        // 6. RP-Initiated Logout：校验 id_token_hint 并回跳登出完成页，联动吊销令牌与 Sa-Token 主会话
        String codeVerifier4 = "corp-social-pkce-verifier-004-abcdefghijklmnopqrstuvwxyz999";
        String code4 = silentAuthorizeOverHttp(oidcProvider, appConfig, session, codeVerifier4, "st-social-004", "nc-social-004");
        SocialUser user4 = oidcProvider.exchangeUser(
                appConfig,
                SocialCallback.builder().code(code4).state("st-social-004").build(),
                SocialExchangeContext.builder()
                        .appKey("corp-social-app")
                        .codeVerifier(codeVerifier4)
                        .nonce("nc-social-004")
                        .build()
        );
        String idToken4 = user4.getToken().getIdToken();
        String at4 = user4.getToken().getAccessToken();

        String logoutUrl = baseUrl + "/oauth2/logout?id_token_hint="
                + encodeUrl(idToken4)
                + "&post_logout_redirect_uri=" + encodeUrl(SOCIAL_LOGOUT_URI)
                + "&state=bye-rp";
        HttpResponse<String> logoutResp = sendGet(logoutUrl, session.tokenName(), session.tokenValue());
        assertThat(logoutResp.statusCode()).isEqualTo(302);
        assertThat(logoutResp.headers().firstValue(HttpHeaders.LOCATION).orElse(""))
                .isEqualTo(SOCIAL_LOGOUT_URI + "?state=bye-rp");

        assertTokenValid(at4, false);
        mockMvc.perform(get("/sample/oauth2-server/consent/session")
                        .header(session.tokenName(), session.tokenValue()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.loggedIn").value(false));

        // 7. 审计事件接口验证全部零凭据事件均已记录
        MvcResult eventsRes = mockMvc.perform(get("/sample/oauth2-server/audit/events"))
                .andExpect(status().isOk())
                .andReturn();
        List<String> eventTypes = new java.util.ArrayList<>();
        for (JsonNode item : JsonUtil.readTree(eventsRes.getResponse().getContentAsString()).get("data")) {
            eventTypes.add(item.get("eventType").asText());
        }
        assertThat(eventTypes).contains(
                "TOKEN_ISSUED",
                "TOKEN_REFRESHED",
                "TOKEN_REUSE_DETECTED",
                "TOKEN_REVOKED",
                "LOGOUT"
        );
    }

    @Test
    void shouldRejectOpenRedirectAndCoverSpaConsentNarrowingDenyGovernanceAndM2m() throws Exception {
        String baseUrl = "http://localhost:" + port;
        auditEventRecorder.clear();

        // 1. 对抗验证：开放重定向与 #fragment 拦截（HTTP 400 且不执行 302 跳转）
        HttpResponse<String> badRedirect = sendGet(
                baseUrl + "/oauth2/authorize?client_id=" + SPA_CLIENT_ID
                        + "&redirect_uri=" + encodeUrl("https://evil.attacker.example/steal")
                        + "&response_type=code",
                null, null);
        assertThat(badRedirect.statusCode()).isEqualTo(400);
        assertThat(badRedirect.headers().firstValue(HttpHeaders.CACHE_CONTROL).orElse("")).contains("no-store");
        assertThat(JsonUtil.readTree(badRedirect.body()).get("error").asText()).isEqualTo("invalid_request");

        HttpResponse<String> fragmentRedirect = sendGet(
                baseUrl + "/oauth2/authorize?client_id=" + SPA_CLIENT_ID
                        + "&redirect_uri=" + encodeUrl("http://localhost:3000/auth/callback#frag")
                        + "&response_type=code",
                null, null);
        assertThat(fragmentRedirect.statusCode()).isEqualTo(400);

        HttpResponse<String> badLogoutRedirect = sendGet(
                baseUrl + "/oauth2/logout?client_id=" + SPA_CLIENT_ID
                        + "&post_logout_redirect_uri=" + encodeUrl("https://evil.attacker.example/logout"),
                null, null);
        assertThat(badLogoutRedirect.statusCode()).isEqualTo(400);

        // 2. SPA 同意页拒绝授权与 Scope 子集裁剪闭环
        PortalSession session = portalLogin("emp-10086", "林知秋", "tenant-corp");
        String verifier = "erp-spa-pkce-verifier-001-abcdefghijklmnopqrstuvwxyz123456";
        String challenge = computeS256Challenge(verifier);

        // 2.1 先演练拒绝授权
        String denyAuthorizeUrl = baseUrl + "/oauth2/authorize?client_id=" + SPA_CLIENT_ID
                + "&redirect_uri=" + encodeUrl(SPA_REDIRECT_URI)
                + "&response_type=code&scope=" + encodeUrl("openid profile email dept")
                + "&state=st-deny&code_challenge=" + challenge + "&code_challenge_method=S256";
        HttpResponse<String> consentRedirect1 = sendGet(denyAuthorizeUrl, session.tokenName(), session.tokenValue());
        assertThat(consentRedirect1.statusCode()).isEqualTo(302);
        String authReqIdDeny = parseQuery(consentRedirect1.headers().firstValue(HttpHeaders.LOCATION).orElseThrow())
                .get("auth_req_id");

        JsonNode denyRes = postJsonWithAuth("/sample/oauth2-server/consent/deny",
                Map.of("authReqId", authReqIdDeny, "reason", "user_cancelled"),
                session.tokenName(), session.tokenValue());
        assertThat(denyRes.at("/data/status").asText()).isEqualTo("AUTHORIZATION_DENIED");
        Map<String, String> denyCbParams = parseQuery(denyRes.at("/data/redirectUri").asText());
        assertThat(denyCbParams.get("error")).isEqualTo("access_denied");
        assertThat(denyCbParams.get("state")).isEqualTo("st-deny");

        // 2.2 再演练 Scope 缩窄批准：请求 openid profile email dept，仅勾选批准 openid dept
        String approveAuthorizeUrl = baseUrl + "/oauth2/authorize?client_id=" + SPA_CLIENT_ID
                + "&redirect_uri=" + encodeUrl(SPA_REDIRECT_URI)
                + "&response_type=code&scope=" + encodeUrl("openid profile email dept")
                + "&state=st-narrow&code_challenge=" + challenge + "&code_challenge_method=S256";
        HttpResponse<String> consentRedirect2 = sendGet(approveAuthorizeUrl, session.tokenName(), session.tokenValue());
        assertThat(consentRedirect2.statusCode()).isEqualTo(302);
        String authReqIdApprove = parseQuery(consentRedirect2.headers().firstValue(HttpHeaders.LOCATION).orElseThrow())
                .get("auth_req_id");

        JsonNode approveRes = postJsonWithAuth("/sample/oauth2-server/consent/approve",
                Map.of("authReqId", authReqIdApprove, "approvedScopes", List.of("openid", "dept")),
                session.tokenName(), session.tokenValue());
        String spaCode = parseQuery(approveRes.at("/data/redirectUri").asText()).get("code");

        HttpResponse<String> spaTokenResp = sendFormPost(
                baseUrl + "/oauth2/token",
                Map.of(
                        "grant_type", "authorization_code",
                        "client_id", SPA_CLIENT_ID,
                        "code", spaCode,
                        "redirect_uri", SPA_REDIRECT_URI,
                        "code_verifier", verifier
                ),
                null
        );
        assertThat(spaTokenResp.statusCode()).isEqualTo(200);
        JsonNode spaTokenJson = JsonUtil.readTree(spaTokenResp.body());
        assertThat(spaTokenJson.get("expires_in").isNumber()).isTrue();
        String spaAccessToken = spaTokenJson.get("access_token").asText();

        // 验证 UserInfo 严格按已批准 Scope 裁剪：保留 sub 与 custom dept 声明，剥离 email 与 name
        HttpResponse<String> userInfoResp = sendGet(
                baseUrl + "/oauth2/userinfo", HttpHeaders.AUTHORIZATION, "Bearer " + spaAccessToken);
        assertThat(userInfoResp.statusCode()).isEqualTo(200);
        JsonNode userInfoJson = JsonUtil.readTree(userInfoResp.body());
        assertThat(userInfoJson.get("sub").asText()).isEqualTo("emp-10086");
        assertThat(userInfoJson.get("department").asText()).isEqualTo("平台架构部");
        assertThat(userInfoJson.get("employee_no").asText()).isEqualTo("AT-10086");
        assertThat(userInfoJson.has("email")).isFalse();
        assertThat(userInfoJson.has("name")).isFalse();

        // 撤销 SPA 同意记忆后再次访问 /oauth2/authorize，必须重新弹出同意页
        mockMvc.perform(delete("/sample/oauth2-server/audit/consents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonUtil.toJsonString(Map.of(
                                "subjectId", "emp-10086",
                                "tenantId", "tenant-corp",
                                "clientId", SPA_CLIENT_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));

        HttpResponse<String> reConsent = sendGet(approveAuthorizeUrl, session.tokenName(), session.tokenValue());
        assertThat(reConsent.statusCode()).isEqualTo(302);
        assertThat(reConsent.headers().firstValue(HttpHeaders.LOCATION).orElse(""))
                .startsWith("http://localhost:3000/consent?auth_req_id=");

        // 3. 动态客户端注册（PBKDF2 慢哈希存储）+ client_credentials + UserInfo 403 拒绝 + 注销清理
        mockMvc.perform(get("/sample/oauth2-server/governance/clients"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(org.hamcrest.Matchers.greaterThanOrEqualTo(3)));

        String dynamicClientId = "hr-sync-service";
        String dynamicSecret = "HR_SYNC_SECRET_2026";
        mockMvc.perform(post("/sample/oauth2-server/governance/clients")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonUtil.toJsonString(Map.of(
                                "clientId", dynamicClientId,
                                "clientName", "人事组织同步服务",
                                "clientType", "CONFIDENTIAL",
                                "rawClientSecret", dynamicSecret,
                                "authorizedGrantTypes", List.of("CLIENT_CREDENTIALS"),
                                "allowedScopes", List.of("hr:read")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clientId").value(dynamicClientId));

        try {
            String basicAuth = "Basic " + Base64.getEncoder().encodeToString(
                    (dynamicClientId + ":" + dynamicSecret).getBytes(StandardCharsets.UTF_8));
            HttpResponse<String> m2mResp = sendFormPost(
                    baseUrl + "/oauth2/token",
                    Map.of("grant_type", "client_credentials", "scope", "hr:read"),
                    basicAuth
            );
            assertThat(m2mResp.statusCode()).isEqualTo(200);
            JsonNode m2mJson = JsonUtil.readTree(m2mResp.body());
            assertThat(m2mJson.has("refresh_token")).isFalse();
            assertThat(m2mJson.has("id_token")).isFalse();
            String m2mToken = m2mJson.get("access_token").asText();
            assertTokenValid(m2mToken, true);

            HttpResponse<String> m2mUserInfo = sendGet(
                    baseUrl + "/oauth2/userinfo", HttpHeaders.AUTHORIZATION, "Bearer " + m2mToken);
            assertThat(m2mUserInfo.statusCode()).isEqualTo(403);
            assertThat(m2mUserInfo.headers().firstValue(HttpHeaders.WWW_AUTHENTICATE).orElse(""))
                    .contains("insufficient_scope");
            assertThat(JsonUtil.readTree(m2mUserInfo.body()).get("error").asText()).isEqualTo("insufficient_scope");
        } finally {
            mockMvc.perform(delete("/sample/oauth2-server/governance/clients/{id}", dynamicClientId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data").value(true));
        }

        // 4. 密钥查询、轮换、手动退役与移除非活跃公钥闭环
        JsonNode initialJwks = JsonUtil.readTree(mockMvc.perform(get("/sample/oauth2-server/governance/jwks"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        String oldKid = initialJwks.at("/data/activeKeyId").asText();

        JsonNode rotatedJwks = postJson("/sample/oauth2-server/governance/keys/rotate",
                Map.of("keepPreviousAsRetired", true));
        String newKid = rotatedJwks.at("/data/activeKeyId").asText();
        assertThat(newKid).isNotEqualTo(oldKid);

        mockMvc.perform(post("/sample/oauth2-server/governance/keys/{kid}/retire", oldKid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));
        mockMvc.perform(delete("/sample/oauth2-server/governance/keys/{kid}", oldKid))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(true));
    }

    @Test
    void shouldRevokeCrossTenantSharedClientTokenFamilyViaAnonymousIdTokenHintLogout() throws Exception {
        String baseUrl = "http://localhost:" + port;
        auditEventRecorder.clear();

        // 1. 同一员工在母公司与子公司两个业务租户下，分别为共享 SPA 客户端 erp-spa-portal（tenantId=null）签发令牌
        PortalSession corpSession = portalLogin("emp-10086", "林知秋", "tenant-corp");
        String atCorp = authorizeApproveAndExchangeSpa(baseUrl, corpSession, "pkce-corp-cross-tenant-001-abcdefghijklmnopqrstuvwxyz", "st-corp");

        PortalSession subSession = portalLogin("emp-10086", "林知秋", "tenant-subsidiary");
        String atSubsidiary = authorizeApproveAndExchangeSpa(baseUrl, subSession, "pkce-sub-cross-tenant-002-abcdefghijklmnopqrstuvwxyz", "st-sub");

        assertTokenValid(atCorp, true);
        assertTokenValid(atSubsidiary, true);

        // 2. 使用真实激活签名私钥签发携带 tenant_id=tenant-corp 的 RS256 id_token_hint，模拟浏览器匿名顶层登出请求
        long nowSec = java.time.Instant.now().getEpochSecond();
        Map<String, Object> hintClaims = new LinkedHashMap<>();
        hintClaims.put("iss", baseUrl);
        hintClaims.put("sub", "emp-10086");
        hintClaims.put("aud", SPA_CLIENT_ID);
        hintClaims.put("azp", SPA_CLIENT_ID);
        hintClaims.put("iat", nowSec);
        hintClaims.put("exp", nowSec + 3600);
        hintClaims.put("tenant_id", "tenant-corp");
        String idTokenHint = serverTemplate.signJwt(null, hintClaims);

        String logoutUrl = baseUrl + "/oauth2/logout?id_token_hint=" + encodeUrl(idTokenHint)
                + "&post_logout_redirect_uri=" + encodeUrl("http://localhost:3000/logout-complete")
                + "&state=cross-tenant-bye";
        HttpResponse<String> logoutResp = sendGet(logoutUrl, null, null);
        assertThat(logoutResp.statusCode()).isEqualTo(302);
        assertThat(logoutResp.headers().firstValue(HttpHeaders.LOCATION).orElse(""))
                .isEqualTo("http://localhost:3000/logout-complete?state=cross-tenant-bye");

        // 3. 仅 tenant-corp 令牌家族被精确吊销，tenant-subsidiary 令牌依然有效，且审计事件记录 tenant-corp
        assertTokenValid(atCorp, false);
        assertTokenValid(atSubsidiary, true);

        MvcResult eventsRes = mockMvc.perform(get("/sample/oauth2-server/audit/events"))
                .andExpect(status().isOk())
                .andReturn();
        boolean foundCorpLogout = false;
        for (JsonNode item : JsonUtil.readTree(eventsRes.getResponse().getContentAsString()).get("data")) {
            if ("LOGOUT".equals(item.get("eventType").asText())
                    && "tenant-corp".equals(item.path("tenantId").asText())) {
                foundCorpLogout = true;
                break;
            }
        }
        assertThat(foundCorpLogout).isTrue();
    }

    private String authorizeApproveAndExchangeSpa(String baseUrl,
                                                  PortalSession session,
                                                  String verifier,
                                                  String state) throws Exception {
        String challenge = computeS256Challenge(verifier);
        String authorizeUrl = baseUrl + "/oauth2/authorize?client_id=" + SPA_CLIENT_ID
                + "&redirect_uri=" + encodeUrl(SPA_REDIRECT_URI)
                + "&response_type=code&scope=" + encodeUrl("openid")
                + "&state=" + encodeUrl(state)
                + "&code_challenge=" + challenge + "&code_challenge_method=S256";
        HttpResponse<String> consentRedirect = sendGet(authorizeUrl, session.tokenName(), session.tokenValue());
        assertThat(consentRedirect.statusCode()).isEqualTo(302);
        String authReqId = parseQuery(consentRedirect.headers().firstValue(HttpHeaders.LOCATION).orElseThrow())
                .get("auth_req_id");

        JsonNode approveRes = postJsonWithAuth("/sample/oauth2-server/consent/approve",
                Map.of("authReqId", authReqId, "approvedScopes", List.of("openid")),
                session.tokenName(), session.tokenValue());
        String code = parseQuery(approveRes.at("/data/redirectUri").asText()).get("code");

        HttpResponse<String> tokenResp = sendFormPost(
                baseUrl + "/oauth2/token",
                Map.of(
                        "grant_type", "authorization_code",
                        "client_id", SPA_CLIENT_ID,
                        "code", code,
                        "redirect_uri", SPA_REDIRECT_URI,
                        "code_verifier", verifier
                ),
                null
        );
        assertThat(tokenResp.statusCode()).isEqualTo(200);
        return JsonUtil.readTree(tokenResp.body()).get("access_token").asText();
    }

    private PortalSession portalLogin(String employeeId, String displayName, String tenantId) throws Exception {
        JsonNode json = postJson("/sample/oauth2-server/consent/login", Map.of(
                "employeeId", employeeId,
                "displayName", displayName,
                "tenantId", tenantId
        ));
        assertThat(json.get("code").asInt()).isEqualTo(200);
        return new PortalSession(
                json.at("/data/tokenName").asText(),
                json.at("/data/tokenValue").asText()
        );
    }

    private String silentAuthorizeOverHttp(OidcOAuthProvider oidcProvider,
                                           SocialAppConfig appConfig,
                                           PortalSession session,
                                           String codeVerifier,
                                           String state,
                                           String nonce) throws Exception {
        String authorizeUrl = oidcProvider.buildAuthorizeUrl(appConfig, SocialAuthorizeContext.builder()
                .appKey(appConfig.getAppKey())
                .state(state)
                .nonce(nonce)
                .codeVerifier(codeVerifier)
                .codeChallenge(computeS256Challenge(codeVerifier))
                .build());
        HttpResponse<String> resp = sendGet(authorizeUrl, session.tokenName(), session.tokenValue());
        assertThat(resp.statusCode()).isEqualTo(302);
        String location = resp.headers().firstValue(HttpHeaders.LOCATION).orElseThrow();
        assertThat(location).startsWith(SOCIAL_REDIRECT_URI);
        return parseQuery(location).get("code");
    }

    private void assertTokenValid(String accessToken, boolean expectedValid) throws Exception {
        JsonNode res = postJson("/sample/oauth2-server/audit/validate-token", Map.of("accessToken", accessToken));
        assertThat(res.get("code").asInt()).isEqualTo(200);
        assertThat(res.at("/data/valid").asBoolean()).isEqualTo(expectedValid);
    }

    private JsonNode postJson(String path, Object body) throws Exception {
        MvcResult res = mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonUtil.toJsonString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JsonUtil.readTree(res.getResponse().getContentAsString());
    }

    private JsonNode postJsonWithAuth(String path, Object body, String tokenName, String tokenValue) throws Exception {
        MvcResult res = mockMvc.perform(post(path)
                        .header(tokenName, tokenValue)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonUtil.toJsonString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return JsonUtil.readTree(res.getResponse().getContentAsString());
    }

    private HttpResponse<String> sendGet(String url, String headerName, String headerValue) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .GET();
        if (headerName != null && headerValue != null) {
            builder.header(headerName, headerValue);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> sendFormPost(String url,
                                              Map<String, String> params,
                                              String authorizationHeader) throws Exception {
        StringBuilder form = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (form.length() > 0) {
                form.append('&');
            }
            form.append(encodeUrl(entry.getKey())).append('=').append(encodeUrl(entry.getValue()));
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(10))
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_FORM_URLENCODED_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(form.toString(), StandardCharsets.UTF_8));
        if (authorizationHeader != null) {
            builder.header(HttpHeaders.AUTHORIZATION, authorizationHeader);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String computeS256Challenge(String verifier) {
        return CryptoUtil.encodeBase64Url(DigestUtil.sha256(verifier.getBytes(StandardCharsets.US_ASCII)));
    }

    private static JsonNode decodeJwtPart(String jwt, int partIndex) {
        String[] parts = jwt.split("\\.");
        byte[] decoded = CryptoUtil.decodeBase64Url(parts[partIndex]);
        return JsonUtil.readTree(decoded);
    }

    private static String encodeUrl(String raw) {
        return URLEncoder.encode(raw, StandardCharsets.UTF_8);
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

    private record PortalSession(String tokenName, String tokenValue) {
    }
}
