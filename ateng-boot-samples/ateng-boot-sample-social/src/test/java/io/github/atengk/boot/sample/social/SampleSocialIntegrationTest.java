package io.github.atengk.boot.sample.social;

import cn.dev33.satoken.SaManager;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.sample.social.listener.SampleSocialEventListener;
import io.github.atengk.boot.sample.social.provider.SampleSocialAppConfigProvider;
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
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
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
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 社交登录四领域控制器双模离线 MockWebServer 端到端集成测试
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

    @Autowired
    private SampleSocialAppConfigProvider configProvider;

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
        configProvider.reset();
        TenantContextHolder.clear();
        clearSaTokenLogin("USER");
        clearSaTokenLogin("ADMIN");
        clearSaTokenLogin("VIP");
    }

    @Test
    @DisplayName("1. [Exchange] 纯协议换码打通 GitHub / Gitee / 企微 / 钉钉 / 飞书 / 微信开放平台与 /providers")
    void test1_Exchange_MainstreamSixPlatformsAndProviders() throws Exception {
        mockMvc.perform(get("/sample/social/exchange/providers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data", hasItem("OIDC")))
                .andExpect(jsonPath("$.data", hasItem("WECOM")))
                .andExpect(jsonPath("$.data", hasItem("FEISHU")));

        // 1.1 GitHub 纯换码 + StateContext 保留
        MvcResult ghRender = mockMvc.perform(get("/sample/social/exchange/render/github_app")
                        .param("redirectUrl", "https://ateng.example.com/home")
                        .param("tenantId", "t_github"))
                .andExpect(status().isOk())
                .andReturn();
        String ghState = extractQueryParam(extractDataText(ghRender), "state");
        mockWebServer.enqueue(jsonOk("{\"access_token\":\"gh_tok\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(jsonOk("{\"id\":1001,\"login\":\"ateng_normal\",\"name\":\"阿腾测试用户\"}"));
        mockWebServer.enqueue(jsonOk("[{\"email\":\"ateng@example.com\",\"primary\":true,\"verified\":true}]"));

        mockMvc.perform(get("/sample/social/exchange/callback/github_app")
                        .param("code", "gh_code_01")
                        .param("state", ghState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.socialUser.provider").value("GITHUB"))
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("1001"))
                .andExpect(jsonPath("$.data.socialUser.emailVerified").value(true))
                .andExpect(jsonPath("$.data.stateContext.tenantId").value("t_github"));

        // 1.2 企业微信 WECOM（令牌缓存 + user_ticket 敏感详情）
        MvcResult wecomRender = mockMvc.perform(get("/sample/social/exchange/render/wecom_app")
                        .param("tenantId", "t_wecom"))
                .andExpect(status().isOk())
                .andReturn();
        String wecomState = extractQueryParam(extractDataText(wecomRender), "state");
        mockWebServer.enqueue(jsonOk("{\"errcode\":0,\"access_token\":\"wc_corp_tok\",\"expires_in\":7200}"));
        mockWebServer.enqueue(jsonOk("{\"errcode\":0,\"userid\":\"wc_emp_01\",\"user_ticket\":\"wc_ticket_01\"}"));
        mockWebServer.enqueue(jsonOk("{\"errcode\":0,\"name\":\"企微员工\",\"mobile\":\"13800138001\",\"email\":\"wc@corp.example.com\"}"));

        mockMvc.perform(get("/sample/social/exchange/callback/wecom_app")
                        .param("code", "wc_code_01")
                        .param("state", wecomState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.socialUser.provider").value("WECOM"))
                .andExpect(jsonPath("$.data.socialUser.tenantScopeId").value("sample_wecom_corpid"))
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("wc_emp_01"))
                .andExpect(jsonPath("$.data.socialUser.scopedUserId").value("sample_wecom_corpid#wc_emp_01"))
                .andExpect(jsonPath("$.data.socialUser.phone").value("13800138001"));

        // 1.3 飞书 FEISHU（S256 PKCE + tenant_key）
        MvcResult fsRender = mockMvc.perform(get("/sample/social/exchange/render/feishu_app")
                        .param("tenantId", "t_feishu"))
                .andExpect(status().isOk())
                .andReturn();
        String fsAuthUrl = extractDataText(fsRender);
        assertThat(fsAuthUrl).contains("code_challenge_method=S256");
        String fsState = extractQueryParam(fsAuthUrl, "state");
        mockWebServer.enqueue(jsonOk("{\"code\":0,\"access_token\":\"fs_tok\",\"expires_in\":7200}"));
        mockWebServer.enqueue(jsonOk("{\"code\":0,\"data\":{\"union_id\":\"fs_u_1\",\"open_id\":\"fs_o_1\",\"tenant_key\":\"fs_tk_01\",\"name\":\"飞书员工\"}}"));

        mockMvc.perform(get("/sample/social/exchange/callback/feishu_app")
                        .param("code", "fs_code_01")
                        .param("state", fsState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.socialUser.provider").value("FEISHU"))
                .andExpect(jsonPath("$.data.socialUser.tenantScopeId").value("fs_tk_01"))
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("fs_u_1"));

        // 1.4 微信开放平台 WECHAT_OPEN & Gitee
        MvcResult wxOpenRender = mockMvc.perform(get("/sample/social/exchange/render/wechat_open_app")).andReturn();
        String wxOpenState = extractQueryParam(extractDataText(wxOpenRender), "state");
        mockWebServer.enqueue(jsonOk("{\"access_token\":\"wx_tok\",\"openid\":\"wx_o_1\",\"unionid\":\"wx_u_1\"}"));
        mockWebServer.enqueue(jsonOk("{\"openid\":\"wx_o_1\",\"unionid\":\"wx_u_1\",\"nickname\":\"开放平台用户\"}"));

        mockMvc.perform(get("/sample/social/exchange/callback/wechat_open_app")
                        .param("code", "wx_open_code")
                        .param("state", wxOpenState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.socialUser.provider").value("WECHAT_OPEN"))
                .andExpect(jsonPath("$.data.socialUser.unionId").value("wx_u_1"));

        MvcResult geRender = mockMvc.perform(get("/sample/social/exchange/render/gitee_app")).andReturn();
        String geState = extractQueryParam(extractDataText(geRender), "state");
        mockWebServer.enqueue(jsonOk("{\"access_token\":\"ge_tok\",\"refresh_token\":\"ge_ref\",\"expires_in\":86400}"));
        mockWebServer.enqueue(jsonOk("{\"id\":8866,\"login\":\"ateng_gitee\",\"name\":\"阿腾Gitee\"}"));
        mockWebServer.enqueue(jsonOk("[{\"email\":\"gitee@example.com\",\"state\":\"confirmed\",\"scope\":[\"primary\"]}]"));

        mockMvc.perform(get("/sample/social/exchange/callback/gitee_app")
                        .param("code", "ge_code")
                        .param("state", geState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.socialUser.provider").value("GITEE"))
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("8866"));
    }

    @Test
    @DisplayName("2. [Exchange] OIDC Discovery、真实 RSA 验签与未知 kid 轮换全流程")
    void test2_Exchange_OidcWithRsaAndJwksRotation() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        KeyPair k1 = gen.generateKeyPair();
        KeyPair k2 = gen.generateKeyPair();

        String iss = "https://idp.ateng.example.com/realms/enterprise";
        AtomicBoolean rotated = new AtomicBoolean(false);
        Map<String, String> nonceHolder = new LinkedHashMap<>();

        mockWebServer.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if ("/realms/enterprise/.well-known/openid-configuration".equals(path)) {
                    return jsonOk("{\"issuer\":\"" + iss + "\","
                            + "\"authorization_endpoint\":\"" + iss + "/protocol/openid-connect/auth\","
                            + "\"token_endpoint\":\"" + iss + "/protocol/openid-connect/token\","
                            + "\"userinfo_endpoint\":\"" + iss + "/protocol/openid-connect/userinfo\","
                            + "\"jwks_uri\":\"" + iss + "/protocol/openid-connect/certs\","
                            + "\"revocation_endpoint\":\"" + iss + "/protocol/openid-connect/revoke\"}");
                }
                if ("/realms/enterprise/protocol/openid-connect/token".equals(path)) {
                    String activeKid = rotated.get() ? "oidc_rot_k2" : "oidc_k1";
                    PrivateKey signKey = rotated.get() ? k2.getPrivate() : k1.getPrivate();
                    long exp = Instant.now().getEpochSecond() + 600L;
                    String idToken = signRs256Jwt(activeKid, Map.of(
                            "iss", iss,
                            "sub", "oidc_emp_9001",
                            "aud", "sample_oidc_client_id",
                            "exp", exp,
                            "nonce", nonceHolder.get("nonce")
                    ), signKey);
                    return jsonOk("{\"access_token\":\"oidc_acc_01\",\"refresh_token\":\"oidc_ref_01\","
                            + "\"expires_in\":3600,\"id_token\":\"" + idToken + "\"}");
                }
                if ("/realms/enterprise/protocol/openid-connect/certs".equals(path)) {
                    RSAPublicKey pub = (RSAPublicKey) (rotated.get() ? k2.getPublic() : k1.getPublic());
                    String kid = rotated.get() ? "oidc_rot_k2" : "oidc_k1";
                    return jsonOk(toRsaJwksJson(kid, pub));
                }
                if ("/realms/enterprise/protocol/openid-connect/userinfo".equals(path)) {
                    return jsonOk("{\"sub\":\"oidc_emp_9001\",\"preferred_username\":\"ateng_sso\","
                            + "\"email\":\"sso@ateng.example.com\",\"email_verified\":true}");
                }
                return new MockResponse().setResponseCode(404);
            }
        });

        MvcResult render1 = mockMvc.perform(get("/sample/social/exchange/render/oidc_keycloak_app")
                        .param("tenantId", "ent_01"))
                .andExpect(status().isOk())
                .andReturn();
        String authUrl1 = extractDataText(render1);
        nonceHolder.put("nonce", extractQueryParam(authUrl1, "nonce"));
        String state1 = extractQueryParam(authUrl1, "state");

        mockMvc.perform(get("/sample/social/exchange/callback/oidc_keycloak_app")
                        .param("code", "oidc_code_1")
                        .param("state", state1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.socialUser.provider").value("OIDC"))
                .andExpect(jsonPath("$.data.socialUser.tenantScopeId").value(iss))
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("oidc_emp_9001"))
                .andExpect(jsonPath("$.data.socialUser.emailVerified").value(true));

        // 上游轮换至未知 kid=oidc_rot_k2，触发一次强制刷新后成功完成换码
        rotated.set(true);
        MvcResult render2 = mockMvc.perform(get("/sample/social/exchange/render/oidc_keycloak_app")).andReturn();
        String authUrl2 = extractDataText(render2);
        nonceHolder.put("nonce", extractQueryParam(authUrl2, "nonce"));
        String state2 = extractQueryParam(authUrl2, "state");

        mockMvc.perform(get("/sample/social/exchange/callback/oidc_keycloak_app")
                        .param("code", "oidc_code_2")
                        .param("state", state2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("oidc_emp_9001"));
    }

    @Test
    @DisplayName("3. [OAuthLogin] 多 loginType 四级优先级隔离、白名单拦截 7008 与令牌续期/吊销")
    void test3_OAuthLogin_MultiLoginTypeWhitelistAndLifecycle() throws Exception {
        // 开放重定向白名单拦截 7008
        mockMvc.perform(get("/sample/social/login/render/github_app")
                        .param("redirectUrl", "https://evil.phishing.com/steal"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_REDIRECT_URI_INVALID.getCode()));

        // 四级 loginType 优先级探测
        mockMvc.perform(get("/sample/social/login/effective-login-type/github_app"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value("USER"));
        mockMvc.perform(get("/sample/social/login/effective-login-type/dingtalk_app"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value("ADMIN"));
        mockMvc.perform(get("/sample/social/login/effective-login-type/dingtalk_app").param("loginType", "VIP"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value("VIP"));

        // 钉钉应用级 ADMIN 签发与参数覆盖 VIP 签发
        String dtState1 = extractQueryParam(
                extractDataText(mockMvc.perform(get("/sample/social/login/render/dingtalk_app")).andReturn()), "state");
        mockWebServer.enqueue(jsonOk("{\"accessToken\":\"dt_t1\",\"refreshToken\":\"dt_r1\",\"expireIn\":7200}"));
        mockWebServer.enqueue(jsonOk("{\"unionId\":\"dt_union_1001\",\"openId\":\"dt_open_1001\",\"nick\":\"阿腾钉钉\"}"));

        mockMvc.perform(get("/sample/social/login/callback/dingtalk_app")
                        .param("authCode", "dt_ac_1")
                        .param("state", dtState1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("LOGGED_IN"))
                .andExpect(jsonPath("$.data.userId").value("user_bound_1001"))
                .andExpect(jsonPath("$.data.tokenInfo.loginType").value("ADMIN"));

        String dtState2 = extractQueryParam(
                extractDataText(mockMvc.perform(get("/sample/social/login/render/dingtalk_app")).andReturn()), "state");
        mockWebServer.enqueue(jsonOk("{\"accessToken\":\"dt_t2\",\"refreshToken\":\"dt_r2\",\"expireIn\":7200}"));
        mockWebServer.enqueue(jsonOk("{\"unionId\":\"dt_union_1001\",\"openId\":\"dt_open_1001\",\"nick\":\"阿腾钉钉\"}"));

        mockMvc.perform(get("/sample/social/login/callback/dingtalk_app")
                        .param("authCode", "dt_ac_2")
                        .param("state", dtState2)
                        .param("loginType", "VIP"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.tokenInfo.loginType").value("VIP"));

        // Gitee refreshToken 与 GitHub 7011 不支持吊销拦截
        mockWebServer.enqueue(jsonOk("{\"access_token\":\"ge_new_t\",\"refresh_token\":\"ge_new_r\",\"expires_in\":86400}"));
        mockMvc.perform(post("/sample/social/login/refresh-token/gitee_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialTokenRefreshRequest.builder().refreshToken("ge_old_r").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").value("ge_new_t"));

        mockMvc.perform(post("/sample/social/login/revoke-token/github_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialTokenRevokeRequest.builder().accessToken("gh_tok").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_OPERATION_UNSUPPORTED.getCode()));
    }

    @Test
    @DisplayName("4. [AccountBind] 两阶段防重放 (7005)、直绑跨号冲突 (7007)、孤儿防卫 (7002) 与多 loginType 绑定列表")
    void test4_AccountBind_FullLifecycleAndDefenses() throws Exception {
        String authorizeUrl = socialAuthTemplate.getAuthorizeUrl("github_app");
        String state = extractQueryParam(authorizeUrl, "state");

        mockWebServer.enqueue(jsonOk("{\"access_token\":\"gh_3003\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(jsonOk("{\"id\":3003,\"login\":\"new_bind_user\",\"name\":\"新绑定用户\"}"));
        mockWebServer.enqueue(jsonOk("[]"));

        MvcResult loginResult = mockMvc.perform(get("/sample/social/login/callback/github_app")
                        .param("code", "gh_c_3003")
                        .param("state", state))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("REQUIRE_BIND"))
                .andReturn();

        String bindTicket = objectMapper.readTree(loginResult.getResponse().getContentAsString())
                .get("data").get("bindTicket").asText();

        SocialBindRequest bindReq = SocialBindRequest.builder()
                .bindTicket(bindTicket)
                .userId("user_brand_new_555")
                .loginType("USER")
                .deviceType("PC")
                .build();

        mockMvc.perform(post("/sample/social/bind/two-phase/github_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bindReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("LOGGED_IN"))
                .andExpect(jsonPath("$.data.userId").value("user_brand_new_555"));

        // 二次重放拦截 7005
        mockMvc.perform(post("/sample/social/bind/two-phase/github_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(bindReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_BIND_TICKET_INVALID.getCode()));

        // 跨号抢占冲突 7007（wx_open_bound_1001 已被 user_bound_1001 绑定，user_attacker 直绑被拒）
        mockWebServer.enqueue(jsonOk("{\"openid\":\"wx_open_bound_1001\",\"session_key\":\"sess_ok\"}"));
        mockMvc.perform(post("/sample/social/bind/direct/wechat_mp_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialDirectBindRequest.builder().userId("user_attacker").code("wx_c_conflict").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_ALREADY_BOUND.getCode()));

        // 孤儿账号解绑拦截 7002
        mockMvc.perform(post("/sample/social/bind/unbind/github_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialUnbindRequest.builder().userId("user_orphan_2002").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_UNBIND_REJECTED.getCode()));

        // 已绑定账号列表查询
        mockMvc.perform(get("/sample/social/bind/bindings").param("userId", "user_bound_1001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(3)));
    }

    @Test
    @DisplayName("5. [CustomProvider] 小程序直传与 7009 防卫、动态切源脱敏与代理热更新、企业 SSO 及领域事件")
    void test5_CustomProvider_MiniAppTenantHotReloadAndSso() throws Exception {
        // 小程序直传纯换码与自动开户
        mockWebServer.enqueue(jsonOk("{\"openid\":\"wx_mp_ex_01\",\"session_key\":\"s1\"}"));
        mockMvc.perform(post("/sample/social/custom/miniapp/direct-exchange/wechat_mp_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialDirectLoginRequest.builder().code("wx_code_ex").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("wx_mp_ex_01"));

        mockWebServer.enqueue(jsonOk("{\"openid\":\"wx_mp_auto_01\",\"session_key\":\"s2\"}"));
        mockMvc.perform(post("/sample/social/custom/miniapp/direct-login/wechat_auto_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialDirectLoginRequest.builder().code("wx_code_auto").deviceType("MINI_PROGRAM").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("LOGGED_IN"));

        // 快照虚拟账号 7009 拦截
        mockWebServer.enqueue(jsonOk("{\"openid\":\"wx_snap_01\",\"session_key\":\"s3\",\"is_snapshotuser\":1}"));
        mockMvc.perform(post("/sample/social/custom/miniapp/direct-login/wechat_snapshot_guard_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialDirectLoginRequest.builder().code("wx_snap_code").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_SNAPSHOT_USER_REJECTED.getCode()));

        // 多租户动态切源视图（严禁泄露 clientSecret）与代理超时指纹热更新
        MvcResult viewResult = mockMvc.perform(get("/sample/social/custom/tenant/app-config")
                        .param("appKey", "saas_github")
                        .param("tenantId", "tenant_saas_01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.clientId").value("tenant_01_client_id"))
                .andExpect(jsonPath("$.data.clientSecret").doesNotExist())
                .andReturn();
        assertThat(viewResult.getResponse().getContentAsString()).doesNotContain("tenant_01_client_secret");

        mockMvc.perform(post("/sample/social/custom/tenant/update-network")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"appKey\":\"saas_github\",\"tenantId\":\"tenant_saas_01\","
                                + "\"connectTimeoutSeconds\":12,\"readTimeoutSeconds\":20,"
                                + "\"proxyHost\":\"127.0.0.1\",\"proxyPort\":18080}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.proxyHost").value("127.0.0.1"))
                .andExpect(jsonPath("$.data.proxyPort").value(18080))
                .andExpect(jsonPath("$.data.clientSecret").doesNotExist());

        // 自定义企业 SSO 与审计事件 sessionIssued 标记
        String ssoAuthUrl = extractDataText(mockMvc.perform(get("/sample/social/custom/sso/render")
                        .param("redirectUrl", "https://ateng.example.com/sso")
                        .param("tenantId", "tenant_sso"))
                .andExpect(status().isOk())
                .andReturn());
        String ssoState = extractQueryParam(ssoAuthUrl, "state");

        mockWebServer.enqueue(jsonOk("{\"access_token\":\"sso_t\",\"expires_in\":3600,\"sub\":\"esso_u1\"}"));
        mockWebServer.enqueue(jsonOk("{\"sub\":\"esso_u1\",\"username\":\"zhangsan_corp\",\"nickname\":\"张三\"}"));
        mockMvc.perform(get("/sample/social/custom/sso/callback")
                        .param("code", "sso_code")
                        .param("state", ssoState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("LOGGED_IN"));

        mockMvc.perform(get("/sample/social/custom/audit-events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.eventType=='AUTHENTICATED')].details",
                        hasItem(containsString("sessionIssued=true"))));
    }

    @Test
    @DisplayName("6. [BuiltIn] 内置 SocialAuthController /exchange/{appKey} 与 /callback/{appKey} 验证")
    void test6_BuiltIn_ControllerExchangeAndCallback() throws Exception {
        String state = extractQueryParam(extractDataText(
                mockMvc.perform(get("/auth/social/render/github_app").param("tenantId", "t_builtin")).andReturn()), "state");
        mockWebServer.enqueue(jsonOk("{\"access_token\":\"bi_t1\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(jsonOk("{\"id\":1001,\"login\":\"ateng_normal\",\"name\":\"阿腾测试用户\"}"));
        mockWebServer.enqueue(jsonOk("[]"));

        mockMvc.perform(get("/auth/social/exchange/github_app")
                        .param("code", "bi_code")
                        .param("state", state))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("1001"))
                .andExpect(jsonPath("$.data.stateContext.tenantId").value("t_builtin"));
    }

    @Test
    @DisplayName("7. [CallbackRedirectUri] 多域名按次覆写 callbackRedirectUri、换码一致回放、内置控制器与自定义 SSO 闭环")
    void test7_CallbackRedirectUriOverrideEndToEnd() throws Exception {
        // 7.1 多域名 SPA：站内相对深链 redirectUrl + 绝对 callbackRedirectUri 共存并在换码阶段一致回放
        String spaCallbackUri = "https://tenant-a.example.com/oauth/callback";
        MvcResult spaRender = mockMvc.perform(get("/sample/social/exchange/render/github_app")
                        .param("redirectUrl", "/workspace/home")
                        .param("tenantId", "t_spa")
                        .param("callbackRedirectUri", spaCallbackUri))
                .andExpect(status().isOk())
                .andReturn();
        String spaAuthUrl = extractDataText(spaRender);
        assertThat(spaAuthUrl)
                .contains("redirect_uri=" + spaCallbackUri)
                .doesNotContain("localhost:8080");
        String spaState = extractQueryParam(spaAuthUrl, "state");

        mockWebServer.enqueue(jsonOk("{\"access_token\":\"spa_tok\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(jsonOk("{\"id\":1001,\"login\":\"ateng_normal\",\"name\":\"阿腾测试用户\"}"));
        mockWebServer.enqueue(jsonOk("[]"));

        mockMvc.perform(get("/sample/social/exchange/callback/github_app")
                        .param("code", "spa_code_01")
                        .param("state", spaState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stateContext.redirectUrl").value("/workspace/home"))
                .andExpect(jsonPath("$.data.stateContext.callbackRedirectUri").value(spaCallbackUri))
                .andExpect(jsonPath("$.data.stateContext.tenantId").value("t_spa"));

        RecordedRequest ghTokenReq = mockWebServer.takeRequest();
        assertThat(ghTokenReq.getBody().readUtf8())
                .contains("redirect_uri=https%3A%2F%2Ftenant-a.example.com%2Foauth%2Fcallback");
        mockWebServer.takeRequest();
        mockWebServer.takeRequest();

        // 7.2 内置控制器与 OAuthLogin 端点白名单校验与 7008 拦截
        String builtInCallbackUri = "https://tenant-b.example.com/auth/cb";
        String builtInAuthUrl = extractDataText(mockMvc.perform(get("/auth/social/render/github_app")
                        .param("callbackRedirectUri", builtInCallbackUri))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(builtInAuthUrl).contains("redirect_uri=" + builtInCallbackUri);

        mockMvc.perform(get("/auth/social/render/github_app")
                        .param("callbackRedirectUri", "/relative/callback"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_REDIRECT_URI_INVALID.getCode()));

        mockMvc.perform(get("/auth/social/render/github_app")
                        .param("callbackRedirectUri", "https://evil.phishing.com/cb"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(SocialResultCode.SOCIAL_REDIRECT_URI_INVALID.getCode()));

        String loginRenderUrl = extractDataText(mockMvc.perform(get("/sample/social/login/render/github_app")
                        .param("callbackRedirectUri", "https://tenant-c.example.com/login/cb"))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(loginRenderUrl).contains("redirect_uri=https://tenant-c.example.com/login/cb");

        // 7.3 自定义企业 SSO SPI 继承 AbstractOAuth2Provider 实现 callbackRedirectUri 覆写与换码回放
        String ssoCallbackUri = "https://sso-portal.example.com/sso/cb";
        String ssoAuthUrl = extractDataText(mockMvc.perform(get("/sample/social/custom/sso/render")
                        .param("redirectUrl", "/portal/home")
                        .param("tenantId", "tenant_sso")
                        .param("callbackRedirectUri", ssoCallbackUri))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(ssoAuthUrl).contains("redirect_uri=" + ssoCallbackUri);
        String ssoState = extractQueryParam(ssoAuthUrl, "state");

        mockWebServer.enqueue(jsonOk("{\"access_token\":\"sso_ov_t\",\"expires_in\":3600,\"sub\":\"esso_ov_u1\"}"));
        mockWebServer.enqueue(jsonOk("{\"sub\":\"esso_ov_u1\",\"username\":\"lisi_corp\",\"nickname\":\"李四\"}"));
        mockMvc.perform(get("/sample/social/custom/sso/callback")
                        .param("code", "sso_ov_code")
                        .param("state", ssoState))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("LOGGED_IN"))
                .andExpect(jsonPath("$.data.stateContext.redirectUrl").value("/portal/home"))
                .andExpect(jsonPath("$.data.stateContext.callbackRedirectUri").value(ssoCallbackUri));

        RecordedRequest ssoTokenReq = mockWebServer.takeRequest();
        assertThat(ssoTokenReq.getBody().readUtf8())
                .contains("redirect_uri=https%3A%2F%2Fsso-portal.example.com%2Fsso%2Fcb");
        mockWebServer.takeRequest();
    }

    private String extractDataText(MvcResult result) throws Exception {
        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        return root.get("data").asText();
    }

    private static MockResponse jsonOk(String json) {
        return new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json;charset=UTF-8")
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

    private static String signRs256Jwt(String kid, Map<String, Object> claims, PrivateKey privateKey) {
        try {
            Map<String, Object> header = Map.of("typ", "JWT", "alg", "RS256", "kid", kid);
            String hEnc = CryptoUtil.encodeBase64Url(JsonUtil.toJsonString(header).getBytes(StandardCharsets.UTF_8));
            String pEnc = CryptoUtil.encodeBase64Url(JsonUtil.toJsonString(claims).getBytes(StandardCharsets.UTF_8));
            byte[] signingInput = (hEnc + "." + pEnc).getBytes(StandardCharsets.US_ASCII);
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initSign(privateKey);
            sig.update(signingInput);
            return hEnc + "." + pEnc + "." + CryptoUtil.encodeBase64Url(sig.sign());
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static String toRsaJwksJson(String kid, RSAPublicKey publicKey) {
        byte[] nRaw = publicKey.getModulus().toByteArray();
        byte[] n = (nRaw.length > 1 && nRaw[0] == 0) ? Arrays.copyOfRange(nRaw, 1, nRaw.length) : nRaw;
        byte[] eRaw = publicKey.getPublicExponent().toByteArray();
        byte[] e = (eRaw.length > 1 && eRaw[0] == 0) ? Arrays.copyOfRange(eRaw, 1, eRaw.length) : eRaw;
        Map<String, Object> jwk = Map.of(
                "kty", "RSA",
                "kid", kid,
                "alg", "RS256",
                "use", "sig",
                "n", CryptoUtil.encodeBase64Url(n),
                "e", CryptoUtil.encodeBase64Url(e)
        );
        return JsonUtil.toJsonString(Map.of("keys", List.of(jwk)));
    }

    private static void clearSaTokenLogin(String loginType) {
        try {
            SaManager.getSaTokenDao().delete("satoken:" + loginType + ":session:user_bound_1001");
            SaManager.getSaTokenDao().delete("satoken:" + loginType + ":session:user_brand_new_555");
        } catch (Throwable ignored) {
        }
    }
}
