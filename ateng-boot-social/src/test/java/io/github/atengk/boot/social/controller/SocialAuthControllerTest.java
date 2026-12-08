package io.github.atengk.boot.social.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.util.LoginHelper;
import io.github.atengk.boot.social.code.SocialResultCode;
import io.github.atengk.boot.social.exception.SocialRedirectUriInvalidException;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialBindRequest;
import io.github.atengk.boot.social.model.SocialBoundAccount;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialDirectBindRequest;
import io.github.atengk.boot.social.model.SocialDirectLoginRequest;
import io.github.atengk.boot.social.model.SocialExchangeResult;
import io.github.atengk.boot.social.model.SocialLoginOptions;
import io.github.atengk.boot.social.model.SocialToken;
import io.github.atengk.boot.social.model.SocialTokenRefreshRequest;
import io.github.atengk.boot.social.model.SocialTokenRevokeRequest;
import io.github.atengk.boot.social.model.SocialUnbindRequest;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.template.SocialAuthTemplate;
import io.github.atengk.boot.social.test.MockSaTokenTestHelper;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * SocialAuthController REST 端点与多 loginType 路由单元测试
 *
 * @author Ateng
 * @since 2026-11-03
 */
class SocialAuthControllerTest {

    private MockMvc mockMvc;
    private SocialAuthTemplate authTemplate;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        MockSaTokenTestHelper.setUp();
        authTemplate = mock(SocialAuthTemplate.class);
        SocialAuthController controller = new SocialAuthController(authTemplate);
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.setMessageInterpolator(new ParameterMessageInterpolator());
        validator.afterPropertiesSet();
        mockMvc = MockMvcBuilders.standaloneSetup(controller).setValidator(validator).build();
        objectMapper = new ObjectMapper();
    }

    @AfterEach
    void tearDown() {
        UserContextHolder.clear();
        MockSaTokenTestHelper.tearDown("admin", "member");
    }

    @Test
    @DisplayName("1. render 与 exchange 纯协议换码端点")
    void testRenderAndExchange() throws Exception {
        when(authTemplate.getAuthorizeUrl(eq("github_app"), any(StateContext.class)))
                .thenReturn("https://github.com/login/oauth/authorize?state=st_01");

        mockMvc.perform(get("/auth/social/render/github_app")
                        .param("redirectUrl", "https://example.com/home"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("https://github.com/login/oauth/authorize?state=st_01"));

        SocialUser user = SocialUser.builder()
                .appKey("github_app")
                .provider("GITHUB")
                .providerUserId("1001")
                .build();
        SocialExchangeResult exchangeResult = SocialExchangeResult.builder()
                .appKey("github_app")
                .socialUser(user)
                .stateContext(StateContext.builder().appKey("github_app").tenantId("t1").build())
                .build();
        when(authTemplate.exchangeUser(eq("github_app"), any(SocialCallback.class))).thenReturn(exchangeResult);

        mockMvc.perform(get("/auth/social/exchange/github_app")
                        .param("code", "code_01")
                        .param("state", "st_01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.socialUser.providerUserId").value("1001"))
                .andExpect(jsonPath("$.data.stateContext.tenantId").value("t1"));
    }

    @Test
    @DisplayName("2. callback 支持透传 loginType 与 deviceType 并返回三态结果")
    void testCallbackWithLoginType() throws Exception {
        SocialUser user = SocialUser.builder().appKey("github_app").provider("GITHUB").providerUserId("88").build();
        when(authTemplate.login(eq("github_app"), any(SocialCallback.class), any(SocialLoginOptions.class)))
                .thenReturn(SocialAuthResult.authenticated("user_88", user, null));

        mockMvc.perform(get("/auth/social/callback/github_app")
                        .param("code", "c_88")
                        .param("state", "s_88")
                        .param("loginType", "member")
                        .param("deviceType", "PC"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.state").value("AUTHENTICATED"));

        ArgumentCaptor<SocialLoginOptions> optCaptor = ArgumentCaptor.forClass(SocialLoginOptions.class);
        verify(authTemplate).login(eq("github_app"), any(SocialCallback.class), optCaptor.capture());
        assertThat(optCaptor.getValue().getLoginType()).isEqualTo("member");
        assertThat(optCaptor.getValue().getDeviceType()).isEqualTo("PC");
    }

    @Test
    @DisplayName("3. bindings 通过 LoginHelper.getStpLogic 支持多 loginType 登录态解析")
    void testBindingsWithMultiLoginType() throws Exception {
        LoginHelper.login("admin", LoginUser.builder().userId("admin_999").userName("admin").build());
        when(authTemplate.resolveEffectiveLoginType(isNull(), any(SocialLoginOptions.class))).thenReturn("admin");
        when(authTemplate.listBoundAccounts("admin_999")).thenReturn(List.of(
                SocialBoundAccount.builder().appKey("github_app").provider("GITHUB").providerUserId("1001").build()
        ));

        mockMvc.perform(get("/auth/social/bindings").param("loginType", "admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].appKey").value("github_app"))
                .andExpect(jsonPath("$.data[0].providerUserId").value("1001"));
    }

    @Test
    @DisplayName("4. directLogin / bind / unbind / refresh-token / revoke-token / bind-direct 全路径契约")
    void testRemainingEndpoints() throws Exception {
        when(authTemplate.directLogin(eq("wx_mp"), eq("js_1"), any(SocialLoginOptions.class)))
                .thenReturn(SocialAuthResult.requireBind("t_1", SocialUser.builder().openId("o1").build(), null));

        mockMvc.perform(post("/auth/social/direct-login/wx_mp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialDirectLoginRequest.builder().code("js_1").loginType("member").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bindTicket").value("t_1"));

        when(authTemplate.bind(eq("github_app"), eq("bt_1"), eq("u1"), any(SocialLoginOptions.class)))
                .thenReturn(SocialAuthResult.authenticated("u1", null, null));
        mockMvc.perform(post("/auth/social/bind/github_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialBindRequest.builder().bindTicket("bt_1").userId("u1").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("AUTHENTICATED"));

        mockMvc.perform(post("/auth/social/unbind/github_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(SocialUnbindRequest.builder().userId("u1").build())))
                .andExpect(status().isOk());
        verify(authTemplate).unbind("u1", "github_app");

        when(authTemplate.refreshToken("gitee_app", "rt_1"))
                .thenReturn(SocialToken.builder().accessToken("at_2").build());
        mockMvc.perform(post("/auth/social/refresh-token/gitee_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialTokenRefreshRequest.builder().refreshToken("rt_1").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").value("at_2"));

        mockMvc.perform(post("/auth/social/revoke-token/gitee_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialTokenRevokeRequest.builder().accessToken("at_2").build())))
                .andExpect(status().isOk());
        verify(authTemplate).revokeToken("gitee_app", "at_2");

        when(authTemplate.bindDirect("u1", "github_app", "c_direct"))
                .thenReturn(SocialUser.builder().provider("GITHUB").providerUserId("77").build());
        mockMvc.perform(post("/auth/social/bind-direct/github_app")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                SocialDirectBindRequest.builder().userId("u1").code("c_direct").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.providerUserId").value("77"));
    }

    @Test
    @DisplayName("5. render 传入 callbackRedirectUri 时在控制器层强制校验非空白名单并透传 StateContext")
    void testRenderCallbackRedirectUriFailClosedAndPassthrough() throws Exception {
        // 1. 白名单为空或仅含空白串时，Fail-Closed 直接抛出 7008 且不调用模板生成 State
        AtengSocialProperties emptyWhitelistProps = new AtengSocialProperties();
        emptyWhitelistProps.setAllowedRedirectDomains(List.of("  "));
        when(authTemplate.getProperties()).thenReturn(emptyWhitelistProps);

        assertThatThrownBy(() -> mockMvc.perform(get("/auth/social/render/github_app")
                .param("callbackRedirectUri", "https://evil.com/cb")))
                .hasCauseInstanceOf(SocialRedirectUriInvalidException.class)
                .satisfies(ex -> {
                    SocialRedirectUriInvalidException invalidEx =
                            (SocialRedirectUriInvalidException) ex.getCause();
                    assertThat(invalidEx.getResultCode())
                            .isEqualTo(SocialResultCode.SOCIAL_REDIRECT_URI_INVALID);
                });
        verify(authTemplate, never()).getAuthorizeUrl(any(), any(StateContext.class));

        // 2. 配置非空白名单后，允许透传 callbackRedirectUri 与相对路径 redirectUrl
        AtengSocialProperties whitelistProps = new AtengSocialProperties();
        whitelistProps.setAllowedRedirectDomains(List.of("*.example.com"));
        when(authTemplate.getProperties()).thenReturn(whitelistProps);
        when(authTemplate.getAuthorizeUrl(eq("github_app"), any(StateContext.class)))
                .thenReturn("https://github.com/login/oauth/authorize?state=st_ov");

        mockMvc.perform(get("/auth/social/render/github_app")
                        .param("redirectUrl", "/workspace/home")
                        .param("tenantId", "t_spa")
                        .param("callbackRedirectUri", "https://spa.example.com/oauth/cb"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").value("https://github.com/login/oauth/authorize?state=st_ov"));

        ArgumentCaptor<StateContext> contextCaptor = ArgumentCaptor.forClass(StateContext.class);
        verify(authTemplate).getAuthorizeUrl(eq("github_app"), contextCaptor.capture());
        assertThat(contextCaptor.getValue().getRedirectUrl()).isEqualTo("/workspace/home");
        assertThat(contextCaptor.getValue().getTenantId()).isEqualTo("t_spa");
        assertThat(contextCaptor.getValue().getCallbackRedirectUri()).isEqualTo("https://spa.example.com/oauth/cb");
    }
}
