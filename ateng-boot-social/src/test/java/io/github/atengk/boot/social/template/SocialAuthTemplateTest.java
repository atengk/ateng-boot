package io.github.atengk.boot.social.template;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.satoken.util.LoginHelper;
import io.github.atengk.boot.social.code.SocialResultCode;
import io.github.atengk.boot.social.config.SocialAppConfig;
import io.github.atengk.boot.social.event.SocialAuthenticatedEvent;
import io.github.atengk.boot.social.event.SocialBoundEvent;
import io.github.atengk.boot.social.exception.SocialAlreadyBoundException;
import io.github.atengk.boot.social.exception.SocialRedirectUriInvalidException;
import io.github.atengk.boot.social.exception.SocialSnapshotUserException;
import io.github.atengk.boot.social.exception.SocialStateExpiredException;
import io.github.atengk.boot.social.exception.SocialUnbindRejectedException;
import io.github.atengk.boot.social.factory.SocialAppFactory;
import io.github.atengk.boot.social.http.RestClientSocialHttpClient;
import io.github.atengk.boot.social.model.SocialAuthResult;
import io.github.atengk.boot.social.model.SocialAuthState;
import io.github.atengk.boot.social.model.SocialCallback;
import io.github.atengk.boot.social.model.SocialExchangeResult;
import io.github.atengk.boot.social.model.SocialLoginOptions;
import io.github.atengk.boot.social.model.SocialUser;
import io.github.atengk.boot.social.model.StateContext;
import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.properties.SocialAppItemProperties;
import io.github.atengk.boot.social.provider.GiteeOAuthProvider;
import io.github.atengk.boot.social.provider.GithubOAuthProvider;
import io.github.atengk.boot.social.provider.SocialAuthorizeContext;
import io.github.atengk.boot.social.provider.SocialExchangeContext;
import io.github.atengk.boot.social.provider.SocialOAuthProvider;
import io.github.atengk.boot.social.provider.SocialProviderRegistry;
import io.github.atengk.boot.social.session.NoopSocialSessionManager;
import io.github.atengk.boot.social.session.SaTokenSocialSessionManager;
import io.github.atengk.boot.social.session.SocialSessionManager;
import io.github.atengk.boot.social.spi.SocialUserDetailsService;
import io.github.atengk.boot.social.state.InMemorySocialStateStore;
import io.github.atengk.boot.social.state.SocialStateStore;
import io.github.atengk.boot.social.test.MockSaTokenTestHelper;
import io.github.atengk.boot.social.ticket.BindTicketStore;
import io.github.atengk.boot.social.ticket.InMemoryBindTicketStore;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SocialAuthTemplate 双层门面、原子 State 防重放与非直签多 loginType 单元测试
 *
 * @author Ateng
 * @since 2026-11-03
 */
class SocialAuthTemplateTest {

    private MockWebServer mockWebServer;
    private RestClientSocialHttpClient httpClient;
    private SocialStateStore stateStore;
    private BindTicketStore bindTicketStore;
    private SocialUserDetailsService userDetailsService;
    private SocialProviderRegistry providerRegistry;
    private ApplicationEventPublisher eventPublisher;
    private AtengSocialProperties properties;

    @BeforeEach
    void setUp() throws IOException {
        MockSaTokenTestHelper.setUp();
        mockWebServer = new MockWebServer();
        mockWebServer.start();

        httpClient = new RestClientSocialHttpClient(Duration.ofSeconds(3), Duration.ofSeconds(3), null);
        httpClient.setUrlRewriter(url -> {
            URI uri = URI.create(url);
            String pathAndQuery = (uri.getRawPath() != null ? uri.getRawPath() : "")
                    + (uri.getRawQuery() != null ? "?" + uri.getRawQuery() : "");
            return mockWebServer.url(pathAndQuery).toString();
        });

        properties = new AtengSocialProperties();
        properties.setAllowedRedirectDomains(List.of("example.com", "*.example.com"));

        SocialAppItemProperties githubProps = new SocialAppItemProperties();
        githubProps.setProvider("GITHUB");
        githubProps.setClientId("gh_cid");
        githubProps.setClientSecret("gh_csec");
        githubProps.setRedirectUri("https://example.com/cb/github");
        properties.getApps().put("github_app", githubProps);

        SocialAppItemProperties giteeProps = new SocialAppItemProperties();
        giteeProps.setProvider("GITEE");
        giteeProps.setClientId("ge_cid");
        giteeProps.setClientSecret("ge_csec");
        giteeProps.setRedirectUri("https://example.com/cb/gitee");
        giteeProps.setLoginType("member");
        properties.getApps().put("gitee_app", giteeProps);

        stateStore = new InMemorySocialStateStore();
        bindTicketStore = new InMemoryBindTicketStore();
        userDetailsService = mock(SocialUserDetailsService.class);
        eventPublisher = mock(ApplicationEventPublisher.class);

        providerRegistry = new SocialProviderRegistry(List.of(
                new GithubOAuthProvider(httpClient),
                new GiteeOAuthProvider(httpClient)
        ));
    }

    @AfterEach
    void tearDown() throws IOException {
        mockWebServer.shutdown();
        TenantContextHolder.clear();
        MockSaTokenTestHelper.tearDown("member", "admin");
    }

    private SocialAuthTemplate buildTemplate(SocialSessionManager sessionManager) {
        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("userDetailsService", userDetailsService);
        return new SocialAuthTemplate(
                new SocialAppFactory(properties, bf.getBeanProvider(io.github.atengk.boot.social.spi.SocialAppConfigProvider.class), httpClient),
                providerRegistry,
                stateStore,
                bindTicketStore,
                bf.getBeanProvider(SocialUserDetailsService.class),
                sessionManager,
                properties,
                eventPublisher
        );
    }

    @Test
    @DisplayName("默认非直签纯换码 exchangeUser 完整保留 StateContext 且零持久化依赖")
    void testPureExchangeUserDefaultNonAutoIssue() {
        StaticListableBeanFactory emptyBf = new StaticListableBeanFactory();
        SocialAuthTemplate pureTemplate = new SocialAuthTemplate(
                new SocialAppFactory(properties, emptyBf.getBeanProvider(io.github.atengk.boot.social.spi.SocialAppConfigProvider.class), httpClient),
                providerRegistry,
                stateStore,
                bindTicketStore,
                emptyBf.getBeanProvider(SocialUserDetailsService.class),
                new NoopSocialSessionManager(),
                properties,
                eventPublisher
        );

        String authUrl = pureTemplate.getAuthorizeUrl("github_app",
                StateContext.builder().tenantId("t_pure").redirectUrl("https://sub.example.com/ok").build());
        String state = extractQueryParam(authUrl, "state");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"tok_1\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"id\":101,\"login\":\"u101\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("[{\"email\":\"u101@example.com\",\"primary\":true,\"verified\":true}]"));

        SocialExchangeResult result = pureTemplate.exchangeUser("github_app",
                SocialCallback.builder().code("c_101").state(state).build());

        assertThat(result.getAppKey()).isEqualTo("github_app");
        assertThat(result.getSocialUser().getProviderUserId()).isEqualTo("101");
        assertThat(result.getSocialUser().getEmailVerified()).isTrue();
        assertThat(result.getStateContext().getTenantId()).isEqualTo("t_pure");
        assertThat(result.getStateContext().getRedirectUrl()).isEqualTo("https://sub.example.com/ok");
        assertThat(stateStore.contains(state)).isFalse();
    }

    @Test
    @DisplayName("原子 State 消费防重放与防跨 appKey 串用")
    void testAtomicConsumeAndCrossAppRejection() {
        SocialAuthTemplate template = buildTemplate(new NoopSocialSessionManager());
        String githubAuthUrl = template.getAuthorizeUrl("github_app");
        String githubState = extractQueryParam(githubAuthUrl, "state");

        // 拿着 github_app 的 state 去换 gitee_app 必须立即被消费并拒绝（且不发起任何上游 HTTP 请求）
        assertThatThrownBy(() -> template.exchangeUser("gitee_app",
                SocialCallback.builder().code("c1").state(githubState).build()))
                .isInstanceOf(SocialStateExpiredException.class);
        assertThat(mockWebServer.getRequestCount()).isZero();
        assertThat(stateStore.contains(githubState)).isFalse();

        // 重复使用已被销毁的 state 同样被拦截
        assertThatThrownBy(() -> template.exchangeUser("github_app",
                SocialCallback.builder().code("c1").state(githubState).build()))
                .isInstanceOf(SocialStateExpiredException.class);
    }

    @Test
    @DisplayName("非直签编排登录返回 AUTHENTICATED，显式开启 auto-issue 按四级 loginType 签发 LOGGED_IN")
    void testAuthenticatedVsLoggedInAndFourTierLoginType() {
        // 1. 默认 auto-issue=false 命中本地用户 -> AUTHENTICATED 且 sessionIssued=false
        SocialAuthTemplate nonIssueTemplate = buildTemplate(new SaTokenSocialSessionManager());
        String state1 = extractQueryParam(nonIssueTemplate.getAuthorizeUrl("gitee_app"), "state");
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"ge_tok_1\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"id\":202,\"login\":\"u202\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("[]"));
        when(userDetailsService.loadUserIdBySocialUser(eq("gitee_app"), any(SocialUser.class))).thenReturn("local_202");

        SocialAuthResult authOnlyResult = nonIssueTemplate.login("gitee_app",
                SocialCallback.builder().code("c_202").state(state1).build());
        assertThat(authOnlyResult.getState()).isEqualTo(SocialAuthState.AUTHENTICATED);
        assertThat(authOnlyResult.isAuthenticated()).isTrue();
        assertThat(authOnlyResult.isLoggedIn()).isFalse();
        assertThat(authOnlyResult.isSessionIssued()).isFalse();
        assertThat(authOnlyResult.getTokenInfo()).isNull();

        ArgumentCaptor<ApplicationEvent> evtCaptor = ArgumentCaptor.forClass(ApplicationEvent.class);
        verify(eventPublisher).publishEvent(evtCaptor.capture());
        assertThat(((SocialAuthenticatedEvent) evtCaptor.getValue()).isSessionIssued()).isFalse();

        // 2. 四级优先级解析验证
        properties.getSession().setAutoIssue(true);
        properties.getSession().setDefaultLoginType("default_custom");
        SocialAuthTemplate autoIssueTemplate = buildTemplate(new SaTokenSocialSessionManager("default_custom"));

        assertThat(autoIssueTemplate.resolveEffectiveLoginType("gitee_app",
                SocialLoginOptions.builder().loginType("admin").build())).isEqualTo("admin");
        assertThat(autoIssueTemplate.resolveEffectiveLoginType("gitee_app", null)).isEqualTo("member");
        assertThat(autoIssueTemplate.resolveEffectiveLoginType("github_app", null)).isEqualTo("default_custom");
        properties.getSession().setDefaultLoginType(null);
        assertThat(autoIssueTemplate.resolveEffectiveLoginType("github_app", null))
                .isEqualTo(LoginHelper.getPrimaryLoginType());

        // 3. 显式开启 auto-issue=true 按 gitee_app.loginType=member 签发会话
        String state2 = extractQueryParam(autoIssueTemplate.getAuthorizeUrl("gitee_app"), "state");
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"ge_tok_2\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"id\":202,\"login\":\"u202\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("[]"));

        SocialAuthResult loggedInResult = autoIssueTemplate.login("gitee_app",
                SocialCallback.builder().code("c_202b").state(state2).build());
        assertThat(loggedInResult.getState()).isEqualTo(SocialAuthState.LOGGED_IN);
        assertThat(loggedInResult.isSessionIssued()).isTrue();
        assertThat(loggedInResult.getTokenInfo()).isNotNull();
        assertThat(LoginHelper.getStpLogic("member").isLogin()).isTrue();
    }

    @Test
    @DisplayName("自定义 SPI 直传、快照虚拟号 7009、两阶段绑定防重放、跨号冲突 7007 与孤儿防卫 7002")
    void testCustomProviderDirectAndBindGuards() {
        SocialOAuthProvider miniProvider = new SocialOAuthProvider() {
            @Override
            public String providerType() {
                return "MINI_CUSTOM";
            }

            @Override
            public String buildAuthorizeUrl(SocialAppConfig config, SocialAuthorizeContext context) {
                return "https://mini.example.com/auth";
            }

            @Override
            public SocialUser exchangeUser(SocialAppConfig config, SocialCallback callback, SocialExchangeContext context) {
                return directExchangeUser(config, callback);
            }

            @Override
            public SocialUser directExchangeUser(SocialAppConfig config, SocialCallback callback) {
                boolean snap = "snap_code".equals(callback.resolveEffectiveCode());
                return SocialUser.builder()
                        .provider("MINI_CUSTOM")
                        .providerUserId("mini_u1")
                        .openId("mini_u1")
                        .snapshotUser(snap)
                        .build();
            }
        };
        SocialAppItemProperties miniProps = new SocialAppItemProperties();
        miniProps.setProvider("MINI_CUSTOM");
        miniProps.setRejectSnapshotUser(true);
        properties.getApps().put("mini_app", miniProps);

        SocialAuthTemplate template = buildTemplate(new NoopSocialSessionManager());
        template.registerProvider(miniProvider);
        assertThat(template.getRegisteredProviderTypes()).contains("MINI_CUSTOM");

        assertThatThrownBy(() -> template.directLogin("mini_app", "snap_code"))
                .isInstanceOf(SocialSnapshotUserException.class)
                .satisfies(ex -> assertThat(((SocialSnapshotUserException) ex).getResultCode())
                        .isEqualTo(SocialResultCode.SOCIAL_SNAPSHOT_USER_REJECTED));

        when(userDetailsService.loadUserIdBySocialUser(eq("mini_app"), any(SocialUser.class))).thenReturn(null);
        SocialAuthResult requireBind = template.directLogin("mini_app", "ok_code");
        assertThat(requireBind.isRequireBind()).isTrue();
        String ticket = requireBind.getBindTicket();

        // 跨号冲突拦截 7007
        when(userDetailsService.loadUserIdBySocialUser(eq("mini_app"), any(SocialUser.class))).thenReturn("other_user");
        assertThatThrownBy(() -> template.bindDirect("my_user", "mini_app", "ok_code"))
                .isInstanceOf(SocialAlreadyBoundException.class);

        // 正常两阶段绑定后禁止重放
        when(userDetailsService.loadUserIdBySocialUser(eq("mini_app"), any(SocialUser.class))).thenReturn(null);
        SocialAuthResult bound = template.bind("mini_app", ticket, "my_user");
        assertThat(bound.getState()).isEqualTo(SocialAuthState.AUTHENTICATED);
        verify(eventPublisher, never()).publishEvent(eq(null));
        verify(eventPublisher, org.mockito.Mockito.atLeastOnce()).publishEvent(any(SocialBoundEvent.class));

        // 孤儿防卫拦截 7002
        when(userDetailsService.canUnbind("orphan_user", "mini_app")).thenReturn(false);
        assertThatThrownBy(() -> template.unbind("orphan_user", "mini_app"))
                .isInstanceOf(SocialUnbindRejectedException.class);

        assertThat(template.unregisterProvider("MINI_CUSTOM")).isTrue();
        assertThat(template.getRegisteredProviderTypes()).doesNotContain("MINI_CUSTOM");
    }

    @Test
    @DisplayName("callbackRedirectUri 与相对路径 redirectUrl 共存，并在 exchangeUser 与 bindDirect 中一致回放防回调篡改")
    void testCallbackRedirectUriOverrideExchangeAndBindDirectReplay() throws InterruptedException {
        SocialAuthTemplate template = buildTemplate(new NoopSocialSessionManager());
        String overrideUri = "https://tenant-spa.example.com/oauth/github/cb";

        // 1. 允许相对路径 redirectUrl (/workspace/home) 与带空白绝对 callbackRedirectUri 共存
        String authUrl = template.getAuthorizeUrl("github_app", StateContext.builder()
                .redirectUrl("/workspace/home")
                .callbackRedirectUri("  " + overrideUri + "  ")
                .tenantId("t_multi_origin")
                .build());
        assertThat(authUrl)
                .contains("redirect_uri=" + overrideUri)
                .doesNotContain("example.com/cb/github");

        String state = extractQueryParam(authUrl, "state");
        StateContext stored = stateStore.get(state);
        assertThat(stored).isNotNull();
        assertThat(stored.getRedirectUrl()).isEqualTo("/workspace/home");
        assertThat(stored.getCallbackRedirectUri()).isEqualTo(overrideUri);

        // 2. exchangeUser 阶段：即使回调参数额外注入恶意 redirect_uri，仍严格回放服务端 State 中固化的值
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"gh_tok_ov\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"id\":7001,\"login\":\"ov_user\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("[]"));

        SocialExchangeResult exchangeResult = template.exchangeUser("github_app", SocialCallback.builder()
                .code("gh_ov_code")
                .state(state)
                .extraParams(Map.of("redirect_uri", "https://attacker.evil.com/steal"))
                .build());
        assertThat(exchangeResult.getStateContext().getRedirectUrl()).isEqualTo("/workspace/home");
        assertThat(exchangeResult.getStateContext().getCallbackRedirectUri()).isEqualTo(overrideUri);

        RecordedRequest exchangeTokenReq = mockWebServer.takeRequest();
        assertThat(exchangeTokenReq.getBody().readUtf8())
                .contains("redirect_uri=https%3A%2F%2Ftenant-spa.example.com%2Foauth%2Fgithub%2Fcb")
                .doesNotContain("attacker.evil.com");
        mockWebServer.takeRequest();
        mockWebServer.takeRequest();

        // 3. 个人中心 bindDirect (checkState=true) 同样从 StateContext 回放 callbackRedirectUri，且静态配置为空时也生效
        properties.getApps().get("github_app").setRedirectUri(null);
        String bindAuthUrl = template.getAuthorizeUrl("github_app", StateContext.builder()
                .callbackRedirectUri(overrideUri)
                .build());
        String bindState = extractQueryParam(bindAuthUrl, "state");

        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"access_token\":\"gh_tok_bind\",\"token_type\":\"bearer\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("{\"id\":7002,\"login\":\"bind_ov_user\"}"));
        mockWebServer.enqueue(new MockResponse().setResponseCode(200)
                .setHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .setBody("[]"));
        when(userDetailsService.loadUserIdBySocialUser(eq("github_app"), any(SocialUser.class))).thenReturn(null);

        SocialUser boundUser = template.bindDirect("user_100", "github_app",
                SocialCallback.builder().code("gh_bind_code").state(bindState).build());
        assertThat(boundUser.getProviderUserId()).isEqualTo("7002");

        RecordedRequest bindTokenReq = mockWebServer.takeRequest();
        assertThat(bindTokenReq.getBody().readUtf8())
                .contains("redirect_uri=https%3A%2F%2Ftenant-spa.example.com%2Foauth%2Fgithub%2Fcb");
    }

    @Test
    @DisplayName("非法 callbackRedirectUri 在生成 State 前即抛出 7008（不受 ignoreCheckRedirectUri 豁免），空白名单时模板编程层放行")
    void testInvalidCallbackRedirectUriBeforeStateAndDynamicWhitelistPolicy() {
        SocialStateStore spyStateStore = spy(new InMemorySocialStateStore());
        properties.getApps().get("github_app").setIgnoreCheckRedirectUri(true);

        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("userDetailsService", userDetailsService);
        SocialAuthTemplate template = new SocialAuthTemplate(
                new SocialAppFactory(properties, bf.getBeanProvider(io.github.atengk.boot.social.spi.SocialAppConfigProvider.class), httpClient),
                providerRegistry,
                spyStateStore,
                bindTicketStore,
                bf.getBeanProvider(SocialUserDetailsService.class),
                new NoopSocialSessionManager(),
                properties,
                eventPublisher
        );

        for (String invalidUri : List.of(
                "/relative/callback",
                "https://sub.example.com/cb#frag",
                "https://trusted.example.com@evil.com/cb",
                "https://evil.org/cb",
                "https://example.com/cb\r\nHeader:1"
        )) {
            assertThatThrownBy(() -> template.getAuthorizeUrl("github_app",
                    StateContext.builder().callbackRedirectUri(invalidUri).build()))
                    .isInstanceOf(SocialRedirectUriInvalidException.class)
                    .satisfies(ex -> assertThat(((SocialRedirectUriInvalidException) ex).getResultCode())
                            .isEqualTo(SocialResultCode.SOCIAL_REDIRECT_URI_INVALID));
        }
        verify(spyStateStore, never()).generateState(any(), any());

        // 空白名单下，编程直调 SocialAuthTemplate 允许动态多租户合法绝对 callbackRedirectUri
        properties.setAllowedRedirectDomains(List.of());
        String dynamicSaasUrl = template.getAuthorizeUrl("github_app", StateContext.builder()
                .callbackRedirectUri("https://custom-tenant.saas-cloud.io/oauth/cb")
                .build());
        assertThat(dynamicSaasUrl).contains("redirect_uri=https://custom-tenant.saas-cloud.io/oauth/cb");
    }

    private static String extractQueryParam(String url, String name) {
        String query = URI.create(url).getRawQuery();
        if (query == null) {
            return null;
        }
        for (String pair : query.split("&")) {
            String[] kv = pair.split("=");
            if (kv.length == 2 && kv[0].equals(name)) {
                return kv[1];
            }
        }
        return null;
    }
}
