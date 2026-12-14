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
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ServerResultCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AccessToken;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthenticatedSubject;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.model.OAuth2TokenFamily;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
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
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code authorization_code + PKCE S256} 令牌交换、授权码一次重放家族自毁、
 * {@code RS256 id_token} 验签与 {@code /oauth2/userinfo} Scope 裁剪离线端到端测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class OAuth2AuthorizationCodePkceAndUserInfoTest {

    private static final String CODE_VERIFIER_1 = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CODE_CHALLENGE_1 = CryptoUtil.encodeBase64Url(
            DigestUtil.sha256(CODE_VERIFIER_1.getBytes(StandardCharsets.US_ASCII)));
    private static final String WRONG_VERIFIER = "wrong-verifier-value-that-is-at-least-43-characters-long-000";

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
    void shouldEnforcePkceS256ForPublicAndConfidentialClientsAndSelfDestructOnCodeReplay() {
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true",
                        "ateng.boot.web.jackson.long-to-string=true"
                )
                .withUserConfiguration(CodeAndUserInfoTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2TokenStore tokenStore = context.getBean(OAuth2TokenStore.class);
                    OAuth2ServerTemplate template = context.getBean(OAuth2ServerTemplate.class);

                    // 1. 公开客户端缺失 PKCE 或使用 plain 降级 -> 302 invalid_request
                    MvcResult missingPkce = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "public-spa")
                                    .param("redirect_uri", "https://spa.example.com/cb")
                                    .param("response_type", "code")
                                    .param("scope", "openid")
                                    .param("state", "s-missing"))
                            .andExpect(status().isFound())
                            .andReturn();
                    assertThat(parseQuery(missingPkce.getResponse().getHeader(HttpHeaders.LOCATION)).get("error"))
                            .isEqualTo("invalid_request");

                    MvcResult plainPkce = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "public-spa")
                                    .param("redirect_uri", "https://spa.example.com/cb")
                                    .param("response_type", "code")
                                    .param("scope", "openid")
                                    .param("state", "s-plain")
                                    .param("code_challenge", CODE_CHALLENGE_1)
                                    .param("code_challenge_method", "plain"))
                            .andExpect(status().isFound())
                            .andReturn();
                    assertThat(parseQuery(plainPkce.getResponse().getHeader(HttpHeaders.LOCATION)).get("error"))
                            .isEqualTo("invalid_request");

                    // 2. 强制要求 PKCE 的机密客户端缺失 challenge 时被拒绝
                    MvcResult confRequired = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "conf-pkce-required")
                                    .param("redirect_uri", "https://conf.example.com/cb")
                                    .param("response_type", "code")
                                    .param("scope", "openid")
                                    .param("state", "s-conf"))
                            .andExpect(status().isFound())
                            .andReturn();
                    assertThat(parseQuery(confRequired.getResponse().getHeader(HttpHeaders.LOCATION)).get("error"))
                            .isEqualTo("invalid_request");

                    // 3. 错误 code_verifier 换令牌失败（且消耗一次授权码）
                    String codeForWrongVerifier = issueCodeViaAuthorize(
                            mockMvc, "public-spa", "https://spa.example.com/cb", "openid", "nc-bad", CODE_CHALLENGE_1);
                    mockMvc.perform(post("/oauth2/token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "authorization_code")
                                    .param("client_id", "public-spa")
                                    .param("code", codeForWrongVerifier)
                                    .param("redirect_uri", "https://spa.example.com/cb")
                                    .param("code_verifier", WRONG_VERIFIER))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.error").value("invalid_grant"))
                            .andExpect(jsonPath("$.code").value(OAuth2ServerResultCode.PKCE_VERIFICATION_FAILED.getCode()));

                    // 4. 机密客户端虽未开启强制 requirePkce，但一旦携带 code_challenge，换码时必须验证 code_verifier
                    String confOptionalCode = issueCodeViaAuthorize(
                            mockMvc, "conf-pkce-optional", "https://opt.example.com/cb", "openid", "nc-opt", CODE_CHALLENGE_1);
                    mockMvc.perform(post("/oauth2/token")
                                    .header(HttpHeaders.AUTHORIZATION, basicAuth("conf-pkce-optional", "secret-opt"))
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "authorization_code")
                                    .param("code", confOptionalCode)
                                    .param("redirect_uri", "https://opt.example.com/cb"))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.code").value(OAuth2ServerResultCode.PKCE_VERIFICATION_FAILED.getCode()));

                    // 5. 完整公开客户端 authorization_code + PKCE S256 换码，验证 AT/RT/id_token 与数值保真
                    String validCode = issueCodeViaAuthorize(
                            mockMvc, "public-spa", "https://spa.example.com/cb",
                            "openid profile email", "nonce-xyz-999", CODE_CHALLENGE_1);

                    MvcResult tokenResult = mockMvc.perform(post("/oauth2/token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "authorization_code")
                                    .param("client_id", "public-spa")
                                    .param("code", validCode)
                                    .param("redirect_uri", "https://spa.example.com/cb")
                                    .param("code_verifier", CODE_VERIFIER_1))
                            .andExpect(status().isOk())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE))
                            .andReturn();

                    JsonNode tokenJson = JsonUtil.readTree(tokenResult.getResponse().getContentAsString());
                    String rawAccessToken = tokenJson.get("access_token").asText();
                    String rawRefreshToken = tokenJson.get("refresh_token").asText();
                    String idToken = tokenJson.get("id_token").asText();

                    assertThat(tokenJson.get("token_type").asText()).isEqualTo("Bearer");
                    assertThat(tokenJson.get("expires_in").isNumber()).isTrue();
                    assertThat(rawAccessToken).doesNotContain(".");
                    assertThat(rawRefreshToken).doesNotContain(".");

                    // 验证持久层仅保存 SHA-256 摘要且检索时已建立 Family
                    OAuth2AccessToken storedAt = tokenStore.findAccessTokenByHash(OAuth2TokenGenerator.hashToken(rawAccessToken));
                    assertThat(storedAt).isNotNull();
                    String familyId = storedAt.getFamilyId();
                    assertThat(familyId).isNotBlank();
                    assertThat(tokenStore.findRefreshTokenByHash(OAuth2TokenGenerator.hashToken(rawRefreshToken))).isNotNull();

                    // 6. 使用 JWKS 公钥严格验签 id_token RS256 并断言标准 Claims 与 at_hash
                    RSAPublicKey publicKey = RsaUtil.parsePublicKeyFromJwk(template.getJwkSet().getKeys().get(0));
                    String expectedKid = RsaUtil.computeJwkThumbprint(publicKey);
                    String[] jwtParts = idToken.split("\\.");
                    assertThat(jwtParts).hasSize(3);

                    assertThat(RsaUtil.verifySha256(
                            (jwtParts[0] + "." + jwtParts[1]).getBytes(StandardCharsets.US_ASCII),
                            Base64.getUrlDecoder().decode(jwtParts[2]),
                            publicKey
                    )).isTrue();

                    JsonNode headerNode = JsonUtil.readTree(new String(Base64.getUrlDecoder().decode(jwtParts[0]), StandardCharsets.UTF_8));
                    assertThat(headerNode.get("alg").asText()).isEqualTo("RS256");
                    assertThat(headerNode.get("typ").asText()).isEqualTo("JWT");
                    assertThat(headerNode.get("kid").asText()).isEqualTo(expectedKid);

                    JsonNode claimsNode = JsonUtil.readTree(new String(Base64.getUrlDecoder().decode(jwtParts[1]), StandardCharsets.UTF_8));
                    assertThat(claimsNode.get("iss").asText()).isEqualTo("https://auth.example.com");
                    assertThat(claimsNode.get("sub").asText()).isEqualTo("user-1001");
                    assertThat(claimsNode.get("aud").asText()).isEqualTo("public-spa");
                    assertThat(claimsNode.get("azp").asText()).isEqualTo("public-spa");
                    assertThat(claimsNode.get("nonce").asText()).isEqualTo("nonce-xyz-999");
                    assertThat(claimsNode.get("exp").isNumber()).isTrue();
                    assertThat(claimsNode.get("iat").isNumber()).isTrue();
                    assertThat(claimsNode.get("auth_time").isNumber()).isTrue();
                    assertThat(claimsNode.get("at_hash").asText())
                            .isEqualTo(OAuth2IdTokenBuilder.computeAtHash(rawAccessToken, "RS256"));
                    // 默认 includeUserClaimsInIdToken=false，不应将 email/name 泄露到 id_token
                    assertThat(claimsNode.has("email")).isFalse();

                    // 7. 重放同一 authorization_code -> 立即触发关联 TokenFamily 全族自毁吊销
                    mockMvc.perform(post("/oauth2/token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "authorization_code")
                                    .param("client_id", "public-spa")
                                    .param("code", validCode)
                                    .param("redirect_uri", "https://spa.example.com/cb")
                                    .param("code_verifier", CODE_VERIFIER_1))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.error").value("invalid_grant"))
                            .andExpect(jsonPath("$.code").value(OAuth2ServerResultCode.INVALID_AUTHORIZATION_CODE.getCode()));

                    OAuth2TokenFamily revokedFamily = tokenStore.findTokenFamily(familyId);
                    assertThat(revokedFamily).isNotNull();
                    assertThat(revokedFamily.isRevoked()).isTrue();
                    assertThat(tokenStore.findAccessTokenByHash(OAuth2TokenGenerator.hashToken(rawAccessToken))).isNull();
                    assertThat(tokenStore.findRefreshTokenByHash(OAuth2TokenGenerator.hashToken(rawRefreshToken))).isNull();

                    // 已签发的 AT 即刻失效，请求 UserInfo 返回 401
                    mockMvc.perform(get("/oauth2/userinfo")
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + rawAccessToken))
                            .andExpect(status().isUnauthorized())
                            .andExpect(jsonPath("$.error").value("invalid_token"));
                });
    }

    @Test
    void shouldEnforceUserInfoBearerAuthScopeWhitelistSubImmutabilityAndOptionalIdTokenClaims() {
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true",
                        "ateng.boot.oauth2.server.include-user-claims-in-id-token=true",
                        "ateng.boot.oauth2.server.custom-scope-claims.tenant-profile[0]=tenant_role",
                        "ateng.boot.oauth2.server.custom-scope-claims.tenant-profile[1]=dept_id",
                        "ateng.boot.web.jackson.long-to-string=true"
                )
                .withUserConfiguration(CodeAndUserInfoTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();

                    // 1. 缺 Bearer 认证 -> 401；同时 Header + Form 双传 -> 400
                    mockMvc.perform(get("/oauth2/userinfo"))
                            .andExpect(status().isUnauthorized())
                            .andExpect(header().exists(HttpHeaders.WWW_AUTHENTICATE));

                    mockMvc.perform(post("/oauth2/userinfo")
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer some-token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("access_token", "some-token"))
                            .andExpect(status().isBadRequest())
                            .andExpect(jsonPath("$.error").value("invalid_request"));

                    // 2. client_credentials 访问 /oauth2/userinfo -> 403 insufficient_scope
                    MvcResult m2mResult = mockMvc.perform(post("/oauth2/token")
                                    .header(HttpHeaders.AUTHORIZATION, basicAuth("m2m-client", "m2m-secret"))
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "client_credentials")
                                    .param("scope", "api:read"))
                            .andExpect(status().isOk())
                            .andReturn();
                    String m2mToken = JsonUtil.readTree(m2mResult.getResponse().getContentAsString())
                            .get("access_token").asText();

                    mockMvc.perform(get("/oauth2/userinfo")
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + m2mToken))
                            .andExpect(status().isForbidden())
                            .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"insufficient_scope\""))
                            .andExpect(jsonPath("$.error").value("insufficient_scope"));

                    // 3. 仅持 openid Scope -> 仅返回权威 sub，完全屏蔽 email / name / 恶意覆盖 sub
                    String openidOnlyCode = issueCodeViaAuthorize(
                            mockMvc, "public-spa", "https://spa.example.com/cb", "openid", "nc-only", CODE_CHALLENGE_1);
                    String openidOnlyToken = exchangeForTokenJson(mockMvc, openidOnlyCode).get("access_token").asText();

                    MvcResult minUserInfo = mockMvc.perform(get("/oauth2/userinfo")
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + openidOnlyToken))
                            .andExpect(status().isOk())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE))
                            .andReturn();
                    JsonNode minJson = JsonUtil.readTree(minUserInfo.getResponse().getContentAsString());
                    assertThat(minJson.get("sub").asText()).isEqualTo("user-1001");
                    assertThat(minJson.size()).isEqualTo(1);

                    // 4. 持 openid + profile + email + tenant-profile -> 精确放行并保留 JSON Number，禁止 phone_number
                    String richCode = issueCodeViaAuthorize(
                            mockMvc, "public-spa", "https://spa.example.com/cb",
                            "openid profile email tenant-profile", "nc-rich", CODE_CHALLENGE_1);
                    JsonNode richTokenJson = exchangeForTokenJson(mockMvc, richCode);
                    String richAccessToken = richTokenJson.get("access_token").asText();
                    String richIdToken = richTokenJson.get("id_token").asText();

                    // POST 表单传 access_token 查询 UserInfo
                    MvcResult richUserInfo = mockMvc.perform(post("/oauth2/userinfo")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("access_token", richAccessToken))
                            .andExpect(status().isOk())
                            .andReturn();
                    JsonNode richJson = JsonUtil.readTree(richUserInfo.getResponse().getContentAsString());
                    assertThat(richJson.get("sub").asText()).isEqualTo("user-1001");
                    assertThat(richJson.get("name").asText()).isEqualTo("Ateng");
                    assertThat(richJson.get("email").asText()).isEqualTo("ateng@example.com");
                    assertThat(richJson.get("email_verified").asBoolean()).isTrue();
                    assertThat(richJson.get("tenant_role").asText()).isEqualTo("ADMIN");
                    assertThat(richJson.get("dept_id").isNumber()).isTrue();
                    assertThat(richJson.get("updated_at").isNumber()).isTrue();
                    assertThat(richJson.has("phone_number")).isFalse();
                    assertThat(richJson.has("secret_internal_flag")).isFalse();

                    // includeUserClaimsInIdToken=true 时 id_token 亦安全携带裁剪后用户声明且协议字段不被覆盖
                    String[] parts = richIdToken.split("\\.");
                    JsonNode idClaims = JsonUtil.readTree(new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8));
                    assertThat(idClaims.get("sub").asText()).isEqualTo("user-1001");
                    assertThat(idClaims.get("email").asText()).isEqualTo("ateng@example.com");
                    assertThat(idClaims.get("tenant_role").asText()).isEqualTo("ADMIN");
                    assertThat(idClaims.has("phone_number")).isFalse();
                });
    }

    private static String issueCodeViaAuthorize(MockMvc mockMvc,
                                                String clientId,
                                                String redirectUri,
                                                String scope,
                                                String nonce,
                                                String codeChallenge) throws Exception {
        MvcResult result = mockMvc.perform(get("/oauth2/authorize")
                        .param("client_id", clientId)
                        .param("redirect_uri", redirectUri)
                        .param("response_type", "code")
                        .param("scope", scope)
                        .param("state", "st-e2e")
                        .param("nonce", nonce)
                        .param("code_challenge", codeChallenge)
                        .param("code_challenge_method", "S256"))
                .andExpect(status().isFound())
                .andReturn();
        Map<String, String> query = parseQuery(result.getResponse().getHeader(HttpHeaders.LOCATION));
        assertThat(query.get("error")).isNull();
        return query.get("code");
    }

    private static JsonNode exchangeForTokenJson(MockMvc mockMvc, String code) throws Exception {
        MvcResult result = mockMvc.perform(post("/oauth2/token")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "authorization_code")
                        .param("client_id", "public-spa")
                        .param("code", code)
                        .param("redirect_uri", "https://spa.example.com/cb")
                        .param("code_verifier", CODE_VERIFIER_1))
                .andExpect(status().isOk())
                .andReturn();
        return JsonUtil.readTree(result.getResponse().getContentAsString());
    }

    private static Map<String, String> parseQuery(String url) {
        URI uri = URI.create(url);
        String rawQuery = uri.getRawQuery();
        Map<String, String> map = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }

    private static String basicAuth(String clientId, String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    @Configuration(proxyBeanMethods = false)
    static class CodeAndUserInfoTestConfig {

        static final Instant FIXED_NOW = Instant.parse("2026-12-14T12:00:00Z");

        @Bean
        Clock clock() {
            return Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        }

        @Bean
        OAuth2SubjectResolver oauth2SubjectResolver() {
            return request -> OAuth2AuthenticatedSubject.builder()
                    .subjectId("user-1001")
                    .tenantId("tenant-01")
                    .authenticatedAt(FIXED_NOW.minusSeconds(30))
                    .build();
        }

        @Bean
        OAuth2UserClaimsProvider oauth2UserClaimsProvider() {
            return (subjectId, tenantId, grantedScopes, clientId) -> OAuth2UserClaims.builder()
                    .subjectId(subjectId)
                    .name("Ateng")
                    .email("ateng@example.com")
                    .emailVerified(true)
                    .phoneNumber("+8613800000000")
                    .phoneNumberVerified(true)
                    .updatedAt(FIXED_NOW.minusSeconds(60))
                    .additionalClaims(Map.of(
                            "sub", "spoofed-sub", // 验证会被引擎强制覆盖为权威 sub
                            "tenant_role", "ADMIN",
                            "dept_id", 9007199254740993L,
                            "secret_internal_flag", "should-be-filtered"
                    ))
                    .build();
        }

        @Bean
        OAuth2ClientLoader oauth2ClientLoader() {
            InMemoryOAuth2ClientLoader loader = new InMemoryOAuth2ClientLoader();
            loader.registerPublic(OAuth2Client.builder()
                    .clientId("public-spa")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    .redirectUris(Set.of("https://spa.example.com/cb"))
                    .allowedScopes(Set.of("openid", "profile", "email", "phone", "tenant-profile"))
                    .autoApprove(true)
                    .build());

            loader.register(OAuth2Client.builder()
                    .clientId("conf-pkce-required")
                    .clientType(OAuth2ClientType.CONFIDENTIAL)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.CLIENT_SECRET_BASIC))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE))
                    .redirectUris(Set.of("https://conf.example.com/cb"))
                    .allowedScopes(Set.of("openid"))
                    .requirePkce(true)
                    .autoApprove(true)
                    .build(), "{noop}secret-req");

            loader.register(OAuth2Client.builder()
                    .clientId("conf-pkce-optional")
                    .clientType(OAuth2ClientType.CONFIDENTIAL)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.CLIENT_SECRET_BASIC))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE))
                    .redirectUris(Set.of("https://opt.example.com/cb"))
                    .allowedScopes(Set.of("openid"))
                    .requirePkce(false)
                    .autoApprove(true)
                    .build(), "{noop}secret-opt");

            loader.register(OAuth2Client.builder()
                    .clientId("m2m-client")
                    .clientType(OAuth2ClientType.CONFIDENTIAL)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.CLIENT_SECRET_BASIC))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.CLIENT_CREDENTIALS))
                    .allowedScopes(Set.of("api:read"))
                    .build(), "{noop}m2m-secret");

            return loader;
        }
    }
}
