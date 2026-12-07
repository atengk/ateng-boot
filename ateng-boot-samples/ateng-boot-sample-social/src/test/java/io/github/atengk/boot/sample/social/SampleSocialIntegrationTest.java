package io.github.atengk.boot.sample.social;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.sample.social.listener.SampleSocialEventListener;
import io.github.atengk.boot.sample.social.service.SampleSocialUserDetailsService;
import io.github.atengk.boot.social.code.SocialResultCode;
import io.github.atengk.boot.social.http.SocialHttpClient;
import io.github.atengk.boot.social.model.SocialBindRequest;
import io.github.atengk.boot.social.model.SocialDirectBindRequest;
import io.github.atengk.boot.social.model.SocialDirectLoginRequest;
import io.github.atengk.boot.social.model.SocialTokenRefreshRequest;
import io.github.atengk.boot.social.model.SocialTokenRevokeRequest;
import io.github.atengk.boot.social.model.SocialUnbindRequest;
import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.io.IOException;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 社交登录自验样例工程端到端集成测试
 *
 * @author Ateng
 * @since 2026-11-03
 */
@SpringBootTest
@AutoConfigureMockMvc
class SampleSocialIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private SocialHttpClient socialHttpClient;

    @Autowired
    private SocialAuthTemplate socialAuthTemplate;

    @Autowired
    private SampleSocialEventListener eventListener;

    @Autowired
    private SampleSocialUserDetailsService userDetailsService;

    private MockWebServer mockWebServer;

    @BeforeEach
    void setUp() throws IOException {
        mockWebServer = new MockWebServer();
        mockWebServer.start();

        socialHttpClient.setUrlRewriter(originalUrl -> {
            try {
                URI uri = URI.create(originalUrl);
                String pathAndQuery = (uri.getRawPath() != null ? uri.getRawPath() : "")
                        + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
                return mockWebServer.url(pathAndQuery).toString();
            } catch (Exception ex) {
                return originalUrl;
            }
        });
    }

    @AfterEach
    void tearDown() throws IOException {
        socialHttpClient.setUrlRewriter(null);
        mockWebServer.shutdown();
        eventListener.reset();
        userDetailsService.reset();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("1. [内置端点] /auth/social/render/{appKey}: 生成 GitHub 授权地址（含 S256 PKCE）")
    void test1_BuiltIn_RenderAuthorizeUrl() throws Exception {
        MvcResult mvcResult = mockMvc.perform(get("/auth/social/render/github_app")
                        .param("redirectUrl", "https://ateng.example.com/dashboard")
                        .param("tenantId", "tenant_001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();

        String authorizeUrl = objectMapper.readTree(mvcResult.getResponse().getContentAsString()).get("data").asText();
        assertThat(authorizeUrl)
                .contains("github.com/login/oauth/authorize")
                .contains("client_id=sample_github_client_id")
                .contains("code_challenge_method=S256")
                .contains("state=");
    }

    @Test
    @DisplayName("2. [内置端点] /auth/social/exchange/{appKey}: 纯换码返回画像与 StateContext")
    void test2_BuiltIn_PureExchangeUser() throws Exception {
        StateContext ctx = StateContext.builder()
                .tenantId("tenant_exchange")
                .redirectUrl("https://ateng.example.com/home")
                .build();
        String authorizeUrl = socialAuthTemplate.getAuthorizeUrl("github_app", ctx);
        String state = extractQueryParam(authorizeUrl, "state");

        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"access_token\":\"gh_token_ex\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"id\":1001,\"login\":\"ateng_normal\",\"name\":\"阿腾测试用户\"}"));
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("[{\"email\":\"ateng@example.com\",\"primary\":true,\"verified\":true}]"));

        mockMvc.perform(get("/auth/social/exchange/github_app")
                        .param("code", "mock_ex_code")
                        .param("state", state))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.appKey").value("github_app"))
                .andExpect(jsonPath("$.data.socialUser.provider").value("GITHUB"))
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("1001"))
                .andExpect(jsonPath("$.data.socialUser.email").value("ateng@example.com"))
                .andExpect(jsonPath("$.data.socialUser.emailVerified").value(true))
                .andExpect(jsonPath("$.data.stateContext.tenantId").value("tenant_exchange"));
    }

    @Test
    @DisplayName("3. [内置端点] /auth/social/callback/{appKey}: Web 回调换码认证并签发登录会话")
    void test3_BuiltIn_WebOAuth2LoginBoundUser() throws Exception {
        String authorizeUrl = socialAuthTemplate.getAuthorizeUrl("github_app");
        String state = extractQueryParam(authorizeUrl, "state");

        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"access_token\":\"gh_token_1001\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"id\":1001,\"login\":\"ateng_normal\",\"name\":\"阿腾测试用户\"}"));
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("[]"));

        mockMvc.perform(get("/auth/social/callback/github_app")
                        .param("code", "mock_oauth_code_1001")
                        .param("state", state))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.state").value("LOGGED_IN"))
                .andExpect(jsonPath("$.data.userId").value("user_bound_1001"))
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("1001"))
                .andExpect(jsonPath("$.data.tokenInfo").isNotEmpty());
    }

    @Test
    @DisplayName("4. [内置端点] /auth/social/bind/{appKey}: 两阶段绑定与阅后即焚防重放")
    void test4_BuiltIn_TwoPhaseBindFlowAndReplayDefense() throws Exception {
        String authorizeUrl = socialAuthTemplate.getAuthorizeUrl("github_app");
        String state = extractQueryParam(authorizeUrl, "state");

        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"access_token\":\"gh_token_3003\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"id\":3003,\"login\":\"new_registered_user\",\"name\":\"新注册用户\"}"));
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("[]"));

        MvcResult callbackResult = mockMvc.perform(get("/auth/social/callback/github_app")
                        .param("code", "mock_code_3003")
                        .param("state", state))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.state").value("REQUIRE_BIND"))
                .andExpect(jsonPath("$.data.bindTicket").isNotEmpty())
                .andReturn();

        String bindTicket = objectMapper.readTree(callbackResult.getResponse().getContentAsString())
                .get("data").get("bindTicket").asText();

        SocialBindRequest bindRequest = SocialBindRequest.builder()
                .bindTicket(bindTicket)
                .userId("user_brand_new_555")
                .deviceType("PC")
                .build();

        mockMvc.perform(post("/auth/social/bind/github_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bindRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.state").value("LOGGED_IN"))
                .andExpect(jsonPath("$.data.userId").value("user_brand_new_555"));

        mockMvc.perform(post("/auth/social/bind/github_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bindRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_BIND_TICKET_INVALID.getCode()));
    }

    @Test
    @DisplayName("5. [内置端点] /auth/social/direct-login/{appKey}: 自定义 SPI 微信小程序凭据直传换码")
    void test5_BuiltIn_MiniProgramDirectLogin() throws Exception {
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"openid\":\"wx_open_mini_888\",\"session_key\":\"sess_888\"}"));

        SocialDirectLoginRequest request = SocialDirectLoginRequest.builder()
                .code("mock_js_code_888")
                .deviceType("MINI_PROGRAM")
                .build();

        mockMvc.perform(post("/auth/social/direct-login/wechat_mp_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.state").value("REQUIRE_BIND"))
                .andExpect(jsonPath("$.data.bindTicket").isNotEmpty())
                .andExpect(jsonPath("$.data.socialUser.openId").value("wx_open_mini_888"));
    }

    @Test
    @DisplayName("6. [WebOAuth] /sample/social/oauth/refresh-token/gitee_app: Gitee 令牌续期与不支持吊销 7011 拦截")
    void test6_WebOAuth_GiteeRefreshToken() throws Exception {
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"access_token\":\"gitee_new_access\",\"refresh_token\":\"gitee_new_refresh\",\"expires_in\":86400}"));

        SocialTokenRefreshRequest refreshRequest = SocialTokenRefreshRequest.builder()
                .refreshToken("gitee_old_refresh")
                .build();

        mockMvc.perform(post("/sample/social/oauth/refresh-token/gitee_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(refreshRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.accessToken").value("gitee_new_access"))
                .andExpect(jsonPath("$.data.refreshToken").value("gitee_new_refresh"));

        SocialTokenRevokeRequest revokeRequest = SocialTokenRevokeRequest.builder()
                .accessToken("gitee_new_access")
                .build();

        mockMvc.perform(post("/sample/social/oauth/revoke-token/gitee_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(revokeRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_OPERATION_UNSUPPORTED.getCode()));
    }

    @Test
    @DisplayName("7. [MultiTenant] 自定义企业 SSO 平台 (ENTERPRISE_SSO) 动态接入与登录闭环")
    void test7_MultiTenant_CustomEnterpriseSsoFlow() throws Exception {
        MvcResult renderResult = mockMvc.perform(get("/sample/social/tenant/custom-source-render")
                        .param("redirectUrl", "https://ateng.example.com/sso-home")
                        .param("tenantId", "tenant_enterprise_01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();

        String authorizeUrl = objectMapper.readTree(renderResult.getResponse().getContentAsString()).get("data").asText();
        String state = extractQueryParam(authorizeUrl, "state");

        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"access_token\":\"esso_tok_001\",\"refresh_token\":\"esso_ref_001\",\"expires_in\":3600,\"id_token\":\"esso_jwt_id_token_001\",\"sub\":\"esso_emp_001\"}"));
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"sub\":\"esso_emp_001\",\"username\":\"zhangsan_corp\",\"nickname\":\"张三(企业内网)\",\"email\":\"zhangsan@ateng.example.com\"}"));

        mockMvc.perform(get("/sample/social/tenant/custom-source-callback")
                        .param("code", "esso_code_001")
                        .param("state", state))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.state").value("LOGGED_IN"))
                .andExpect(jsonPath("$.data.socialUser.provider").value("ENTERPRISE_SSO"))
                .andExpect(jsonPath("$.data.socialUser.token.idToken").value("esso_jwt_id_token_001"))
                .andExpect(jsonPath("$.data.stateContext.tenantId").value("tenant_enterprise_01"));
    }

    @Test
    @DisplayName("8. [AccountBind] 孤儿防卫解绑与已绑定列表查询")
    void test8_AccountBind_UnbindAndListBindings() throws Exception {
        SocialUnbindRequest unbindOrphan = SocialUnbindRequest.builder().userId("user_orphan_2002").build();
        mockMvc.perform(post("/sample/social/bind/unbind/github_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(unbindOrphan)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_UNBIND_REJECTED.getCode()));

        mockMvc.perform(get("/sample/social/bind/bindings")
                        .param("userId", "user_bound_1001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data", hasSize(2)));
    }

    @Test
    @DisplayName("9. [MiniApp] /sample/social/miniapp/snapshot-guard-login: 微信快照页虚拟账号 7009 刚性阻断")
    void test9_MiniApp_WeChatSnapshotUserRejection() throws Exception {
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
                .setBody("{\"openid\":\"wx_fake_snapshot_001\",\"session_key\":\"sess_snap\",\"is_snapshotuser\":1}"));

        SocialDirectLoginRequest request = SocialDirectLoginRequest.builder()
                .code("wx_snapshot_code_001")
                .deviceType("MINI_PROGRAM")
                .build();

        mockMvc.perform(post("/sample/social/miniapp/snapshot-guard-login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_SNAPSHOT_USER_REJECTED.getCode()))
                .andExpect(jsonPath("$.msg").value(containsString("快照虚拟账号")));
    }

    private String extractQueryParam(String url, String paramName) {
        int queryIdx = url.indexOf('?');
        if (queryIdx < 0) {
            return null;
        }
        String query = url.substring(queryIdx + 1);
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=");
            if (kv.length >= 2 && kv[0].equals(paramName)) {
                return kv[1];
            }
        }
        return null;
    }
}
