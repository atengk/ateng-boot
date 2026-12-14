package io.github.atengk.boot.oauth2.server;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.oauth2.server.autoconfigure.AtengOAuth2ServerAutoConfiguration;
import io.github.atengk.boot.oauth2.server.client.InMemoryOAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.event.OAuth2AuthorizationDeniedEvent;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.exception.OAuth2ServerResultCode;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthenticatedSubject;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizationRequest;
import io.github.atengk.boot.oauth2.server.model.OAuth2AuthorizeResult;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.spi.OAuth2SubjectResolver;
import io.github.atengk.boot.oauth2.server.support.OAuth2ProtocolJsonSupport;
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
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code /oauth2/authorize} 字节级 {@code redirect_uri} 校验、RFC 6749 §4.1.2.1 错误分流、
 * SPA 同意页桥接、OIDC {@code prompt}/{@code max_age} 与多租户同意记忆离线测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class OAuth2AuthorizeAndConsentFlowTest {

    private static final String VALID_CHALLENGE = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM";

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
    void shouldEnforceByteExactRedirectUriSecurityAndRfcErrorBranching() {
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.login-page-url=https://portal.example.com/login",
                        "ateng.boot.oauth2.server.consent-page-url=https://portal.example.com/consent"
                )
                .withUserConfiguration(SecuritySwitchTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();

                    // 未注册的 client_id / 缺失 redirect_uri / 错误参数均直接返回 400 JSON 且无 Location
                    mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "unknown-client")
                                    .param("redirect_uri", "https://app.example.com/cb")
                                    .param("response_type", "code"))
                            .andExpect(status().isBadRequest())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE))
                            .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
                            .andExpect(jsonPath("$.error").value("invalid_client"));

                    List<String> dangerousRedirects = List.of(
                            "https://app.example.com/cb?mode=a&v=1", // Query 顺序不同即拒绝字节精确匹配
                            "https://app.example.com/cb/",
                            "https://app.example.com/*",
                            "https://app.example.com/cb#frag",
                            "https://app.example.com/a/../cb",
                            "https://user:pass@app.example.com/cb",
                            "http://app.example.com/cb",
                            "http://localhost:8080/cb",
                            "myapp://callback"
                    );
                    for (String badUri : dangerousRedirects) {
                        mockMvc.perform(get("/oauth2/authorize")
                                        .param("client_id", "edge-client")
                                        .param("redirect_uri", badUri)
                                        .param("response_type", "code")
                                        .param("code_challenge", VALID_CHALLENGE)
                                        .param("code_challenge_method", "S256"))
                                .andExpect(status().isBadRequest())
                                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE))
                                .andExpect(header().doesNotExist(HttpHeaders.LOCATION))
                                .andExpect(jsonPath("$.error").value("invalid_request"));
                    }

                    // client_id 与 redirect_uri 均校验通过后，response_type=token 等错误必须 302 回跳客户端并回传 state
                    MvcResult unsupportedResp = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "edge-client")
                                    .param("redirect_uri", "https://app.example.com/cb?v=1&mode=a")
                                    .param("response_type", "token")
                                    .param("state", "csrf-xyz-123"))
                            .andExpect(status().isFound())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE))
                            .andReturn();
                    Map<String, String> query = parseQuery(unsupportedResp.getResponse().getHeader(HttpHeaders.LOCATION));
                    assertThat(query.get("error")).isEqualTo("unsupported_response_type");
                    assertThat(query.get("state")).isEqualTo("csrf-xyz-123");

                    // 确认不存在内置 /oauth2/consent 控制器或路由映射
                    RequestMappingHandlerMapping handlerMapping = context.getBean(
                            "requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
                    List<String> registeredPaths = handlerMapping.getHandlerMethods().keySet().stream()
                            .flatMap(info -> info.getPatternValues().stream())
                            .toList();
                    assertThat(registeredPaths).doesNotContain("/oauth2/consent");
                    assertThat(registeredPaths).contains("/oauth2/authorize");
                });
    }

    @Test
    void shouldAllowLoopbackHttpAndCustomSchemeOnlyWhenExplicitlyEnabled() {
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.allow-insecure-http-redirect=true",
                        "ateng.boot.oauth2.server.allow-custom-scheme-redirect=true",
                        "ateng.boot.oauth2.server.login-page-url=/login"
                )
                .withUserConfiguration(SecuritySwitchTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();

                    mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "edge-client")
                                    .param("redirect_uri", "http://localhost:8080/cb")
                                    .param("response_type", "code")
                                    .param("scope", "openid")
                                    .param("code_challenge", VALID_CHALLENGE)
                                    .param("code_challenge_method", "S256"))
                            .andExpect(status().isFound())
                            .andExpect(header().string(HttpHeaders.LOCATION, org.hamcrest.Matchers.startsWith("/login?auth_req_id=")));

                    mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "edge-client")
                                    .param("redirect_uri", "myapp://callback")
                                    .param("response_type", "code")
                                    .param("scope", "openid")
                                    .param("code_challenge", VALID_CHALLENGE)
                                    .param("code_challenge_method", "S256"))
                            .andExpect(status().isFound())
                            .andExpect(header().string(HttpHeaders.LOCATION, org.hamcrest.Matchers.startsWith("/login?auth_req_id=")));
                });
    }

    @Test
    void shouldOrchestrateSpaConsentBridgeScopeNarrowingTenantMemoryAndDeny() {
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.login-page-url=https://spa.example.com/login",
                        "ateng.boot.oauth2.server.consent-page-url=https://spa.example.com/consent?theme=dark"
                )
                .withUserConfiguration(ConsentFlowTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2ServerTemplate template = context.getBean(OAuth2ServerTemplate.class);
                    MutableSubjectHolder subjectHolder = context.getBean(MutableSubjectHolder.class);
                    DeniedEventRecorder deniedRecorder = context.getBean(DeniedEventRecorder.class);

                    // 1. 未登录访问 /oauth2/authorize -> 302 跳转至登录页并附带 auth_req_id
                    MvcResult loginRedirect = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "spa-client")
                                    .param("redirect_uri", "https://spa.example.com/callback?app=portal")
                                    .param("response_type", "code")
                                    .param("scope", "openid profile email")
                                    .param("state", "st-100")
                                    .param("nonce", "nc-100")
                                    .param("code_challenge", VALID_CHALLENGE)
                                    .param("code_challenge_method", "S256"))
                            .andExpect(status().isFound())
                            .andExpect(header().string(HttpHeaders.CACHE_CONTROL, OAuth2ProtocolJsonSupport.CACHE_CONTROL_NO_STORE))
                            .andReturn();
                    String loginLocation = loginRedirect.getResponse().getHeader(HttpHeaders.LOCATION);
                    assertThat(loginLocation).startsWith("https://spa.example.com/login?auth_req_id=");
                    String authReqIdAfterLogin = parseQuery(loginLocation).get("auth_req_id");
                    assertThat(authReqIdAfterLogin).isNotBlank();

                    // 2. 完成登录后调用 resumeAuthorization -> 跳转至 SPA 同意页（保留 consentPageUrl 既有查询参数 theme=dark）
                    subjectHolder.set(OAuth2AuthenticatedSubject.builder()
                            .subjectId("user-1001")
                            .tenantId("tenant-a")
                            .authenticatedAt(ConsentFlowTestConfig.FIXED_NOW)
                            .build());
                    OAuth2AuthorizeResult consentStep = template.resumeAuthorization(authReqIdAfterLogin);
                    assertThat(consentStep.getStatus()).isEqualTo(OAuth2AuthorizeResult.Status.CONSENT_REQUIRED);
                    assertThat(consentStep.getRedirectUri()).startsWith("https://spa.example.com/consent?theme=dark&auth_req_id=");
                    String consentAuthReqId = consentStep.getAuthReqId();

                    // 原登录阶段 auth_req_id 已被一次性消费
                    assertThatThrownBy(() -> template.resumeAuthorization(authReqIdAfterLogin))
                            .isInstanceOf(OAuth2ProtocolException.class);

                    // 3. 同意页只读读取元数据，且严禁跨主体窃取读写
                    OAuth2AuthorizationRequest pending = template.getAuthorizationRequest(consentAuthReqId);
                    assertThat(pending.getRequestedScopes()).containsExactly("openid", "profile", "email");

                    subjectHolder.set(OAuth2AuthenticatedSubject.builder()
                            .subjectId("attacker-user")
                            .tenantId("tenant-a")
                            .authenticatedAt(ConsentFlowTestConfig.FIXED_NOW)
                            .build());
                    assertThatThrownBy(() -> template.getAuthorizationRequest(consentAuthReqId))
                            .isInstanceOf(OAuth2ProtocolException.class)
                            .satisfies(ex -> assertThat(((OAuth2ProtocolException) ex).getCode())
                                    .isEqualTo(OAuth2ServerResultCode.AUTHORIZATION_REQUEST_INVALID.getCode()));
                    assertThatThrownBy(() -> template.approveAuthorization(consentAuthReqId, List.of("openid")))
                            .isInstanceOf(OAuth2ProtocolException.class);

                    // 换回合法主体，验证裁剪 Scope 时严禁剔除 openid
                    subjectHolder.set(OAuth2AuthenticatedSubject.builder()
                            .subjectId("user-1001")
                            .tenantId("tenant-a")
                            .authenticatedAt(ConsentFlowTestConfig.FIXED_NOW)
                            .build());
                    assertThatThrownBy(() -> template.approveAuthorization(consentAuthReqId, List.of("profile")))
                            .isInstanceOf(OAuth2ProtocolException.class)
                            .satisfies(ex -> assertThat(((OAuth2ProtocolException) ex).getCode())
                                    .isEqualTo(OAuth2ServerResultCode.INVALID_SCOPE.getCode()));

                    // 4. 保留 openid 并裁剪掉 email -> 签发授权码并记忆本次已授权范围
                    OAuth2AuthorizeResult approved = template.approveAuthorization(
                            consentAuthReqId, List.of("openid", "profile"));
                    assertThat(approved.getStatus()).isEqualTo(OAuth2AuthorizeResult.Status.AUTHORIZATION_CODE_ISSUED);
                    assertThat(approved.getApprovedScopes()).containsExactlyInAnyOrder("openid", "profile");
                    assertThat(approved.getRedirectUri()).startsWith("https://spa.example.com/callback?app=portal&");
                    Map<String, String> callbackQuery = parseQuery(approved.getRedirectUri());
                    assertThat(callbackQuery.get("code")).isEqualTo(approved.getCode());
                    assertThat(callbackQuery.get("state")).isEqualTo("st-100");

                    // auth_req_id 一次性消费后不可重放
                    assertThatThrownBy(() -> template.approveAuthorization(consentAuthReqId, List.of("openid")))
                            .isInstanceOf(OAuth2ProtocolException.class);

                    // 5. 同主体同租户再次请求相同或子集 scope ("openid profile") 免同意直发码
                    MvcResult repeatSkipped = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "spa-client")
                                    .param("redirect_uri", "https://spa.example.com/callback?app=portal")
                                    .param("response_type", "code")
                                    .param("scope", "openid profile")
                                    .param("state", "st-101")
                                    .param("code_challenge", VALID_CHALLENGE)
                                    .param("code_challenge_method", "S256"))
                            .andExpect(status().isFound())
                            .andReturn();
                    Map<String, String> skippedQuery = parseQuery(repeatSkipped.getResponse().getHeader(HttpHeaders.LOCATION));
                    assertThat(skippedQuery.get("code")).isNotBlank();
                    assertThat(skippedQuery.get("state")).isEqualTo("st-101");

                    // 请求增量未同意 Scope ("openid profile email") 重新触发同意页
                    MvcResult extraScopeResult = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "spa-client")
                                    .param("redirect_uri", "https://spa.example.com/callback?app=portal")
                                    .param("response_type", "code")
                                    .param("scope", "openid profile email")
                                    .param("state", "st-102")
                                    .param("code_challenge", VALID_CHALLENGE)
                                    .param("code_challenge_method", "S256"))
                            .andExpect(status().isFound())
                            .andReturn();
                    String consentLoc2 = extraScopeResult.getResponse().getHeader(HttpHeaders.LOCATION);
                    assertThat(consentLoc2).startsWith("https://spa.example.com/consent?theme=dark&auth_req_id=");
                    String denyReqId = parseQuery(consentLoc2).get("auth_req_id");

                    // 6. 拒绝授权 -> 发布事件、消费 auth_req_id 并生成 access_denied 回调地址
                    OAuth2AuthorizeResult denied = template.denyAuthorization(denyReqId, "user_clicked_cancel");
                    assertThat(denied.getStatus()).isEqualTo(OAuth2AuthorizeResult.Status.AUTHORIZATION_DENIED);
                    Map<String, String> denyQuery = parseQuery(denied.getRedirectUri());
                    assertThat(denyQuery.get("error")).isEqualTo("access_denied");
                    assertThat(denyQuery.get("state")).isEqualTo("st-102");
                    assertThat(deniedRecorder.events).hasSize(1);
                    assertThat(deniedRecorder.events.get(0).getSubjectId()).isEqualTo("user-1001");
                    assertThat(deniedRecorder.events.get(0).getReason()).isEqualTo("user_clicked_cancel");

                    // 7. 跨租户（tenant-b）严格隔离：同一用户在不同租户下不共享 tenant-a 的同意记忆
                    subjectHolder.set(OAuth2AuthenticatedSubject.builder()
                            .subjectId("user-1001")
                            .tenantId("tenant-b")
                            .authenticatedAt(ConsentFlowTestConfig.FIXED_NOW)
                            .build());
                    OAuth2AuthorizeResult tenantBResult = template.handleAuthorizeRequest(
                            null, "spa-client", "https://spa.example.com/callback?app=portal",
                            "code", "openid profile", "st-tenant-b", null,
                            VALID_CHALLENGE, "S256", null, null);
                    assertThat(tenantBResult.getStatus()).isEqualTo(OAuth2AuthorizeResult.Status.CONSENT_REQUIRED);
                });
    }

    @Test
    void shouldEnforceOidcPromptAndMaxAgeInteractionRules() {
        webRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.login-page-url=/login",
                        "ateng.boot.oauth2.server.consent-page-url=/consent"
                )
                .withUserConfiguration(ConsentFlowTestConfig.class)
                .run(context -> {
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
                    OAuth2ServerTemplate template = context.getBean(OAuth2ServerTemplate.class);
                    MutableSubjectHolder subjectHolder = context.getBean(MutableSubjectHolder.class);

                    // 1. 未登录 + prompt=none -> 直接 302 login_required（严禁跳登录页）
                    MvcResult noneUnauth = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "spa-client")
                                    .param("redirect_uri", "https://spa.example.com/callback?app=portal")
                                    .param("response_type", "code")
                                    .param("scope", "openid")
                                    .param("prompt", "none")
                                    .param("state", "st-none-1")
                                    .param("code_challenge", VALID_CHALLENGE)
                                    .param("code_challenge_method", "S256"))
                            .andExpect(status().isFound())
                            .andReturn();
                    Map<String, String> q1 = parseQuery(noneUnauth.getResponse().getHeader(HttpHeaders.LOCATION));
                    assertThat(q1.get("error")).isEqualTo("login_required");
                    assertThat(q1.get("state")).isEqualTo("st-none-1");

                    // 2. prompt=none login 非法组合 -> 302 invalid_request
                    MvcResult invalidCombo = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "spa-client")
                                    .param("redirect_uri", "https://spa.example.com/callback?app=portal")
                                    .param("response_type", "code")
                                    .param("scope", "openid")
                                    .param("prompt", "none login")
                                    .param("state", "st-combo")
                                    .param("code_challenge", VALID_CHALLENGE)
                                    .param("code_challenge_method", "S256"))
                            .andExpect(status().isFound())
                            .andReturn();
                    assertThat(parseQuery(invalidCombo.getResponse().getHeader(HttpHeaders.LOCATION)).get("error"))
                            .isEqualTo("invalid_request");

                    // 3. 已登录但无同意记录 + prompt=none -> 302 consent_required
                    subjectHolder.set(OAuth2AuthenticatedSubject.builder()
                            .subjectId("user-2002")
                            .authenticatedAt(ConsentFlowTestConfig.FIXED_NOW)
                            .build());
                    MvcResult noneNoConsent = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "spa-client")
                                    .param("redirect_uri", "https://spa.example.com/callback?app=portal")
                                    .param("response_type", "code")
                                    .param("scope", "openid profile")
                                    .param("prompt", "none")
                                    .param("state", "st-none-2")
                                    .param("code_challenge", VALID_CHALLENGE)
                                    .param("code_challenge_method", "S256"))
                            .andExpect(status().isFound())
                            .andReturn();
                    assertThat(parseQuery(noneNoConsent.getResponse().getHeader(HttpHeaders.LOCATION)).get("error"))
                            .isEqualTo("consent_required");

                    // 4. 免同意客户端 + prompt=consent 依然强制进入同意流程
                    OAuth2AuthorizeResult forceConsent = template.handleAuthorizeRequest(
                            null, "trusted-auto-client", "https://trusted.example.com/cb",
                            "code", "openid", "st-auto", null,
                            VALID_CHALLENGE, "S256", "consent", null);
                    assertThat(forceConsent.getStatus()).isEqualTo(OAuth2AuthorizeResult.Status.CONSENT_REQUIRED);

                    // 5. max_age 超期触发重登录，未完成新认证前调用 resumeAuthorization 被拒绝
                    Instant staleAuthTime = ConsentFlowTestConfig.FIXED_NOW.minusSeconds(300);
                    subjectHolder.set(OAuth2AuthenticatedSubject.builder()
                            .subjectId("user-2002")
                            .authenticatedAt(staleAuthTime)
                            .build());
                    OAuth2AuthorizeResult maxAgePrompt = template.handleAuthorizeRequest(
                            null, "trusted-auto-client", "https://trusted.example.com/cb",
                            "code", "openid", "st-maxage", null,
                            VALID_CHALLENGE, "S256", null, "60");
                    assertThat(maxAgePrompt.getStatus()).isEqualTo(OAuth2AuthorizeResult.Status.LOGIN_REQUIRED);

                    // 未重新登录仍持旧 authTime -> 阻断恢复
                    assertThatThrownBy(() -> template.resumeAuthorization(maxAgePrompt.getAuthReqId()))
                            .isInstanceOf(OAuth2ProtocolException.class)
                            .satisfies(ex -> assertThat(((OAuth2ProtocolException) ex).getCode())
                                    .isEqualTo(OAuth2ServerResultCode.INTERACTION_REQUIRED.getCode()));

                    // 更新为新鲜 authTime 后顺利恢复并签发授权码
                    subjectHolder.set(OAuth2AuthenticatedSubject.builder()
                            .subjectId("user-2002")
                            .authenticatedAt(ConsentFlowTestConfig.FIXED_NOW)
                            .build());
                    OAuth2AuthorizeResult resumed = template.resumeAuthorization(maxAgePrompt.getAuthReqId());
                    assertThat(resumed.getStatus()).isEqualTo(OAuth2AuthorizeResult.Status.AUTHORIZATION_CODE_ISSUED);
                });
    }

    private static Map<String, String> parseQuery(String url) {
        assertThat(url).isNotBlank();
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

    static final class DeniedEventRecorder implements ApplicationListener<OAuth2AuthorizationDeniedEvent> {
        private final List<OAuth2AuthorizationDeniedEvent> events = new ArrayList<>();

        @Override
        public void onApplicationEvent(OAuth2AuthorizationDeniedEvent event) {
            events.add(event);
        }
    }

    static final class MutableSubjectHolder implements OAuth2SubjectResolver {
        private final AtomicReference<OAuth2AuthenticatedSubject> current = new AtomicReference<>();

        void set(OAuth2AuthenticatedSubject subject) {
            current.set(subject);
        }

        @Override
        public OAuth2AuthenticatedSubject resolveCurrentSubject(jakarta.servlet.http.HttpServletRequest request) {
            return current.get();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class SecuritySwitchTestConfig {

        @Bean
        OAuth2ClientLoader oauth2ClientLoader() {
            InMemoryOAuth2ClientLoader loader = new InMemoryOAuth2ClientLoader();
            loader.registerPublic(OAuth2Client.builder()
                    .clientId("edge-client")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE))
                    .redirectUris(Set.of(
                            "https://app.example.com/cb?v=1&mode=a",
                            "http://localhost:8080/cb",
                            "myapp://callback"
                    ))
                    .allowedScopes(Set.of("openid", "profile"))
                    .autoApprove(false)
                    .build());
            return loader;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ConsentFlowTestConfig {

        static final Instant FIXED_NOW = Instant.parse("2026-12-14T10:00:00Z");

        @Bean
        Clock clock() {
            return Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
        }

        @Bean
        MutableSubjectHolder mutableSubjectHolder() {
            return new MutableSubjectHolder();
        }

        @Bean
        OAuth2SubjectResolver oauth2SubjectResolver(MutableSubjectHolder holder) {
            return holder;
        }

        @Bean
        OAuth2ClientLoader oauth2ClientLoader() {
            InMemoryOAuth2ClientLoader loader = new InMemoryOAuth2ClientLoader();
            loader.registerPublic(OAuth2Client.builder()
                    .clientId("spa-client")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    .redirectUris(Set.of("https://spa.example.com/callback?app=portal"))
                    .allowedScopes(Set.of("openid", "profile", "email"))
                    .autoApprove(false)
                    .build());
            loader.registerPublic(OAuth2Client.builder()
                    .clientId("trusted-auto-client")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE))
                    .redirectUris(Set.of("https://trusted.example.com/cb"))
                    .allowedScopes(Set.of("openid", "profile"))
                    .autoApprove(true)
                    .build());
            return loader;
        }

        @Bean
        DeniedEventRecorder deniedEventRecorder() {
            return new DeniedEventRecorder();
        }
    }
}
