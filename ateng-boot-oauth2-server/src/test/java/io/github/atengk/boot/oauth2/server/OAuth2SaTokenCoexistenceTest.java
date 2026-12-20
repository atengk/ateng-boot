package io.github.atengk.boot.oauth2.server;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.context.SaTokenContextForThreadLocal;
import cn.dev33.satoken.dao.SaTokenDaoDefaultImpl;
import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.spring.SaBeanInject;
import cn.dev33.satoken.spring.SaBeanRegister;
import cn.dev33.satoken.spring.SaTokenContextRegister;
import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.DigestUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.oauth2.server.autoconfigure.AtengOAuth2ServerAutoConfiguration;
import io.github.atengk.boot.oauth2.server.client.InMemoryOAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.endpoint.OAuth2ProtocolEndpoint;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.satoken.OAuth2SaTokenExceptionExclusionMatcher;
import io.github.atengk.boot.oauth2.server.satoken.OAuth2SaTokenWhitelistProvider;
import io.github.atengk.boot.oauth2.server.satoken.SaTokenOAuth2SubjectResolver;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ClientLoader;
import io.github.atengk.boot.oauth2.server.spi.OAuth2SubjectResolver;
import io.github.atengk.boot.satoken.annotation.Anonymous;
import io.github.atengk.boot.satoken.autoconfigure.AtengSaTokenAutoConfiguration;
import io.github.atengk.boot.satoken.context.SaTokenRouteContextHolder;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.strategy.SaTokenAnnotationAutoRouteRegistrar;
import io.github.atengk.boot.satoken.util.LoginHelper;
import io.github.atengk.boot.web.autoconfigure.AtengWebAutoConfiguration;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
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
 * {@code ateng-boot-web}、{@code ateng-boot-satoken} 与 {@code ateng-boot-oauth2-server} 全栈共存集成测试
 * <p>
 * 验证三项默认桥接组件装配与独立开关控制、协议路径免拦截放行与 Sa-Token 异常豁免透传、
 * 常规业务接口与协议端点响应契约隔离，以及指定 {@code loginType} 的主会话读取与登出联动。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
class OAuth2SaTokenCoexistenceTest {

    private static final String CODE_VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk";
    private static final String CODE_CHALLENGE = CryptoUtil.encodeBase64Url(
            DigestUtil.sha256(CODE_VERIFIER.getBytes(StandardCharsets.US_ASCII)));

    private final WebApplicationContextRunner fullStackRunner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    JacksonAutoConfiguration.class,
                    HttpMessageConvertersAutoConfiguration.class,
                    ValidationAutoConfiguration.class,
                    WebMvcAutoConfiguration.class,
                    AtengWebAutoConfiguration.class,
                    SaBeanRegister.class,
                    SaBeanInject.class,
                    SaTokenContextRegister.class,
                    AtengOAuth2ServerAutoConfiguration.class,
                    AtengSaTokenAutoConfiguration.class
            ));

    @AfterEach
    void tearDown() {
        SaManager.setConfig(new SaTokenConfig());
        SaManager.setSaTokenDao(new SaTokenDaoDefaultImpl());
        SaManager.removeStpLogic("member");
        SaManager.setSaTokenContext(new SaTokenContextForThreadLocal());
        LoginHelper.setPrimaryLoginType(StpUtil.TYPE);
        UserContextHolder.setUserProvider(null);
        TenantContextHolder.setTenantProvider(null);
        UserContextHolder.clear();
        TenantContextHolder.clear();
        LoginHelper.resetSuperAdminConfig();
        LoginHelper.resetOnlineSessionConfig();
        SaTokenRouteContextHolder.clear();
        SaTokenAnnotationAutoRouteRegistrar.restoreDefaultsIfManaged();
    }

    @Test
    void shouldCoexistWithoutResultHijackingSupportCustomLoginTypeAndHonorBridgeSwitches() {
        fullStackRunner
                .withPropertyValues(
                        "ateng.boot.web.long-to-string=true",
                        "ateng.boot.satoken.interceptor.enabled=true",
                        "ateng.boot.satoken.interceptor.check-login=true",
                        "ateng.boot.oauth2.server.issuer=https://auth.example.com",
                        "ateng.boot.oauth2.server.login-page-url=https://portal.example.com/login",
                        "ateng.boot.oauth2.server.jwk.auto-generate-dev-key=true",
                        "ateng.boot.oauth2.server.satoken.login-type=member"
                )
                .withUserConfiguration(CoexistenceTestConfig.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(OAuth2SaTokenWhitelistProvider.class);
                    assertThat(context).hasSingleBean(OAuth2SaTokenExceptionExclusionMatcher.class);
                    assertThat(context.getBean(OAuth2SubjectResolver.class)).isInstanceOf(SaTokenOAuth2SubjectResolver.class);

                    Filter saTokenContextFilter = context.getBean("saTokenContextFilterForServlet", FilterRegistrationBean.class).getFilter();
                    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context)
                            .addFilters(saTokenContextFilter)
                            .build();

                    // 1. 常规业务受保护路径未登录被 Sa-Token 拦截并输出 HTTP 200 Result(401)；协议端点 /oauth2/authorize 自动豁免白名单，直达 302 登录页
                    mockMvc.perform(get("/test/admin/me"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.code").value(401));

                    MvcResult unauthAuthorize = mockMvc.perform(get("/oauth2/authorize")
                                    .param("client_id", "coexist-spa")
                                    .param("redirect_uri", "https://spa.example.com/cb")
                                    .param("response_type", "code")
                                    .param("scope", "openid")
                                    .param("code_challenge", CODE_CHALLENGE)
                                    .param("code_challenge_method", "S256"))
                            .andExpect(status().isFound())
                            .andReturn();
                    assertThat(unauthAuthorize.getResponse().getHeader(HttpHeaders.LOCATION))
                            .startsWith("https://portal.example.com/login?auth_req_id=");

                    // 2. 模拟协议端点路径抛出 NotLoginException 时被豁免并交由 OAuth2ProtocolExceptionHandler 处理（绝不改写为 HTTP 200 Result）
                    mockMvc.perform(get("/oauth2/token"))
                            .andExpect(status().isInternalServerError())
                            .andExpect(jsonPath("$.error").value("server_error"))
                            .andExpect(jsonPath("$.code").doesNotExist());

                    // 3. 登录 member 账号体系，验证 SaTokenOAuth2SubjectResolver 识别主会话并签发 AT 与 id_token；同时校验常规接口 longToString 与协议接口数字保真
                    MvcResult loginRes = mockMvc.perform(post("/test/member/login")
                                    .param("userId", "member-888")
                                    .param("tenantId", "tenant-sa"))
                            .andExpect(status().isOk())
                            .andReturn();
                    String memberToken = JsonUtil.readTree(loginRes.getResponse().getContentAsString())
                            .get("data").asText();

                    mockMvc.perform(get("/test/admin/long"))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.data").isString());

                    MvcResult authedAuthorize = mockMvc.perform(get("/oauth2/authorize")
                                    .header(LoginHelper.getStpLogic("member").getTokenName(), memberToken)
                                    .param("client_id", "coexist-spa")
                                    .param("redirect_uri", "https://spa.example.com/cb")
                                    .param("response_type", "code")
                                    .param("scope", "openid")
                                    .param("state", "st-coexist")
                                    .param("code_challenge", CODE_CHALLENGE)
                                    .param("code_challenge_method", "S256"))
                            .andExpect(status().isFound())
                            .andReturn();
                    String code = parseQuery(authedAuthorize.getResponse().getHeader(HttpHeaders.LOCATION)).get("code");
                    assertThat(code).isNotBlank();

                    MvcResult tokenRes = mockMvc.perform(post("/oauth2/token")
                                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                                    .param("grant_type", "authorization_code")
                                    .param("client_id", "coexist-spa")
                                    .param("code", code)
                                    .param("redirect_uri", "https://spa.example.com/cb")
                                    .param("code_verifier", CODE_VERIFIER))
                            .andExpect(status().isOk())
                            .andReturn();
                    JsonNode tokenJson = JsonUtil.readTree(tokenRes.getResponse().getContentAsString());
                    assertThat(tokenJson.get("expires_in").isNumber()).isTrue();
                    String idToken = tokenJson.get("id_token").asText();
                    String accessToken = tokenJson.get("access_token").asText();

                    // 验证 UserInfo 归属精确为 member-888
                    mockMvc.perform(get("/oauth2/userinfo")
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.sub").value("member-888"));

                    // 4. 访问 RP-Initiated Logout，确认联动注销 member 会话并回收 OAuth2 令牌
                    mockMvc.perform(get("/oauth2/logout")
                                    .header(LoginHelper.getStpLogic("member").getTokenName(), memberToken)
                                    .param("id_token_hint", idToken)
                                    .param("post_logout_redirect_uri", "https://spa.example.com/logout-done")
                                    .param("state", "bye-member"))
                            .andExpect(status().isFound())
                            .andExpect(header().string(HttpHeaders.LOCATION, "https://spa.example.com/logout-done?state=bye-member"));

                    mockMvc.perform(get("/test/member/status")
                                    .header(LoginHelper.getStpLogic("member").getTokenName(), memberToken))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.data").value(false));

                    mockMvc.perform(get("/oauth2/userinfo")
                                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                            .andExpect(status().isUnauthorized());
                });
    }

    @Test
    void shouldAllowIndependentDisablingOfEachSaTokenBridgeComponent() {
        fullStackRunner
                .withPropertyValues(
                        "ateng.boot.oauth2.server.satoken.whitelist-enabled=false",
                        "ateng.boot.oauth2.server.satoken.exception-exclusion-enabled=false",
                        "ateng.boot.oauth2.server.satoken.subject-resolver-enabled=false"
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(OAuth2SaTokenWhitelistProvider.class);
                    assertThat(context).doesNotHaveBean(OAuth2SaTokenExceptionExclusionMatcher.class);
                    assertThat(context.getBean(OAuth2SubjectResolver.class))
                            .isNotInstanceOf(SaTokenOAuth2SubjectResolver.class);
                });

        fullStackRunner
                .withPropertyValues("ateng.boot.oauth2.server.satoken.enabled=false")
                .run(context -> {
                    assertThat(context).doesNotHaveBean(OAuth2SaTokenWhitelistProvider.class);
                    assertThat(context).doesNotHaveBean(OAuth2SaTokenExceptionExclusionMatcher.class);
                    assertThat(context.getBean(OAuth2SubjectResolver.class))
                            .isNotInstanceOf(SaTokenOAuth2SubjectResolver.class);
                });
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

    @Configuration(proxyBeanMethods = false)
    static class CoexistenceTestConfig {

        @Bean
        OAuth2ClientLoader oauth2ClientLoader() {
            InMemoryOAuth2ClientLoader loader = new InMemoryOAuth2ClientLoader();
            loader.registerPublic(OAuth2Client.builder()
                    .clientId("coexist-spa")
                    .clientType(OAuth2ClientType.PUBLIC)
                    .tokenEndpointAuthMethods(Set.of(OAuth2ClientAuthMethod.NONE))
                    .authorizedGrantTypes(Set.of(OAuth2GrantType.AUTHORIZATION_CODE, OAuth2GrantType.REFRESH_TOKEN))
                    .redirectUris(Set.of("https://spa.example.com/cb"))
                    .postLogoutRedirectUris(Set.of("https://spa.example.com/logout-done"))
                    .allowedScopes(Set.of("openid"))
                    .autoApprove(true)
                    .build());
            return loader;
        }

        @Bean
        CoexistSampleController coexistSampleController() {
            return new CoexistSampleController();
        }

        @Bean
        SimulatedProtocolController simulatedProtocolController() {
            return new SimulatedProtocolController();
        }
    }

    @RestController
    static class CoexistSampleController {

        @Anonymous
        @PostMapping("/test/member/login")
        public Result<String> loginMember(@RequestParam("userId") String userId,
                                          @RequestParam("tenantId") String tenantId) {
            LoginHelper.login("member", LoginUser.builder()
                    .userId(userId)
                    .userAccount(userId)
                    .tenantId(tenantId)
                    .build());
            return Result.success(LoginHelper.getTokenValue("member"));
        }

        @Anonymous
        @GetMapping("/test/member/status")
        public Result<Boolean> memberStatus() {
            return Result.success(LoginHelper.isLogin("member"));
        }

        @GetMapping("/test/admin/me")
        public Result<String> adminMe() {
            return Result.success("ok");
        }

        @Anonymous
        @GetMapping("/test/admin/long")
        public Result<Long> adminLong() {
            return Result.success(9007199254740993L);
        }
    }

    @RestController
    static class SimulatedProtocolController implements OAuth2ProtocolEndpoint {

        @GetMapping("/oauth2/token")
        public String simulateSaProtocolException() {
            throw NotLoginException.newInstance("member", NotLoginException.NOT_TOKEN, "not login", null);
        }
    }
}
