package io.github.atengk.boot.realtime.sse;

import io.github.atengk.boot.realtime.auth.RealtimeAuthHandshakeProvider;
import io.github.atengk.boot.realtime.auth.RealtimeAuthPayload;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.assertj.core.api.ThrowableAssert;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 原生 SSE 端点控制器单元测试
 *
 * @author Ateng
 * @since 2026-10-21
 */
@DisplayName("AtengSseController 端点控制器测试")
class AtengSseControllerTest {

    private RealtimeAuthHandshakeProvider mockAuthProvider() {
        RealtimeAuthHandshakeProvider provider = mock(RealtimeAuthHandshakeProvider.class);
        when(provider.supports(org.mockito.ArgumentMatchers.any(io.github.atengk.boot.realtime.auth.RealtimeHandshakeContext.class), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        when(provider.authenticate(org.mockito.ArgumentMatchers.any(io.github.atengk.boot.realtime.auth.RealtimeHandshakeContext.class), org.mockito.ArgumentMatchers.any())).thenCallRealMethod();
        when(provider.authenticate(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyMap())).thenCallRealMethod();
        return provider;
    }

    @Test
    @DisplayName("已认证用户通过 Token 建立 SSE 连接并自动托管会话")
    void testAuthorizedUserConnect() {
        RealtimeProperties properties = new RealtimeProperties();
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate("tok-u-001")).thenReturn(RealtimeAuthPayload.of("u-001", "web", 100L));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);
        AtengSseController controller = new AtengSseController(
                properties, sessionManager, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("Authorization")).thenReturn("Bearer tok-u-001");
        SseEmitter emitter = controller.connect("c-001", null, "web", null, request);

        assertThat(emitter).isNotNull();
        SessionKey key = SessionKey.of("u-001", "web", "c-001");
        RealtimeSession session = sessionManager.getSession(key);
        assertThat(session).isNotNull();
        assertThat(session.getTenantId()).isEqualTo(100L);
        assertThat(session.isOpen()).isTrue();
    }

    @Test
    @DisplayName("匿名配置开启时允许未登录访客连接")
    void testAnonymousAllowed() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(true);
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        AtengSseController controller = new AtengSseController(properties, sessionManager);

        HttpServletRequest request = mock(HttpServletRequest.class);
        SseEmitter emitter = controller.connect("anon-client-1", null, null, null, request);

        assertThat(emitter).isNotNull();
        SessionKey key = SessionKey.anonymous("anon-client-1");
        RealtimeSession session = sessionManager.getSession(key);
        assertThat(session).isNotNull();
        assertThat(session.getSessionKey().isAnonymous()).isTrue();
    }

    @Test
    @DisplayName("匿名配置关闭时拒绝未登录连接请求 (401 Unauthorized)")
    void testAnonymousRejected() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(false);
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        AtengSseController controller = new AtengSseController(properties, sessionManager);

        HttpServletRequest request = mock(HttpServletRequest.class);

        assertThatThrownBy(() -> controller.connect("anon-client-2", null, null, null, request))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(ex -> {
                    ResponseStatusException rse = (ResponseStatusException) ex;
                    assertThat(rse.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
                });
    }

    @Test
    @DisplayName("从 Request Attribute 中提取已鉴权用户身份")
    void testUserExtractedFromRequestAttribute() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(false);
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        AtengSseController controller = new AtengSseController(properties, sessionManager);

        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("userId")).thenReturn("u-attr-888");

        SseEmitter emitter = controller.connect("c-888", null, "mobile", null, request);

        assertThat(emitter).isNotNull();
        SessionKey key = SessionKey.of("u-attr-888", "mobile", "c-888");
        RealtimeSession session = sessionManager.getSession(key);
        assertThat(session).isNotNull();
    }

    @Test
    @DisplayName("MockMvc HTTP GET /sse/realtime 端点调用（匿名模式 Fail-Closed 忽略 URL ?userId 冒充）")
    void testMockMvcGetSseEndpoint() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(true);
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        AtengSseController controller = new AtengSseController(properties, sessionManager);

        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        mockMvc.perform(get("/sse/realtime")
                        .param("userId", "u-mvc")
                        .param("clientId", "c-mvc"))
                .andExpect(status().isOk());

        // 匿名模式严禁采信 URL ?userId=u-mvc 冒充他人，强制分配匿名身份 anonymous:c-mvc
        assertThat(sessionManager.getSession(SessionKey.of("u-mvc", "c-mvc"))).isNull();
        SessionKey anonKey = SessionKey.anonymous("c-mvc");
        assertThat(sessionManager.getSession(anonKey)).isNotNull();
    }

    @Test
    @DisplayName("自定义 HeaderName 与 TokenPrefix 凭据提取与鉴权成功")
    void testCustomHeaderAndPrefixAuth() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setHeaderName("X-Custom-Auth");
        properties.getAuth().setTokenPrefix("CustomToken ");
        properties.getAuth().setAllowAnonymous(false);

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate("secret-123456")).thenReturn(RealtimeAuthPayload.of("u-custom-header", "browser", 999L));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengSseController controller = new AtengSseController(properties, sessionManager, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getHeader("X-Custom-Auth")).thenReturn("CustomToken secret-123456");

        SseEmitter emitter = controller.connect("c-custom", null, null, null, request);
        assertThat(emitter).isNotNull();

        SessionKey key = SessionKey.of("u-custom-header", "browser", "c-custom");
        RealtimeSession session = sessionManager.getSession(key);
        assertThat(session).isNotNull();
        assertThat(session.getTenantId()).isEqualTo(999L);
    }

    @Test
    @DisplayName("自定义 CookieName 凭据提取与鉴权成功")
    void testCustomCookieAuth() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setCookieName("my_session_token");
        properties.getAuth().setAllowAnonymous(false);

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate("cookie-token-val")).thenReturn(RealtimeAuthPayload.of("u-cookie-user", "desktop", 777L));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengSseController controller = new AtengSseController(properties, sessionManager, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpServletRequest request = mock(HttpServletRequest.class);
        Cookie[] cookies = new Cookie[]{new Cookie("my_session_token", "cookie-token-val")};
        when(request.getCookies()).thenReturn(cookies);

        SseEmitter emitter = controller.connect("c-cookie", null, null, null, request);
        assertThat(emitter).isNotNull();

        SessionKey key = SessionKey.of("u-cookie-user", "desktop", "c-cookie");
        RealtimeSession session = sessionManager.getSession(key);
        assertThat(session).isNotNull();
        assertThat(session.getTenantId()).isEqualTo(777L);
    }

    @Test
    @DisplayName("已认证用户重连携带 Last-Event-ID 触发只读重放，匿名连接严格跳过离线重放")
    void testLastEventIdReplay() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(true);
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate("tok-replay")).thenReturn(RealtimeAuthPayload.of("u-replay", "web", 100L));

        io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider mockOfflineProvider =
                mock(io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider.class);

        io.github.atengk.boot.realtime.model.RealtimeMessage<String> missedMsg =
                io.github.atengk.boot.realtime.model.RealtimeMessage.of("news", "missed update");
        when(mockOfflineProvider.getOfflineMessagesSince("u-replay", "1700000000000"))
                .thenReturn(java.util.List.of(missedMsg));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);
        beanFactory.addBean("offlineProvider", mockOfflineProvider);

        AtengSseController controller = new AtengSseController(
                properties,
                sessionManager,
                beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class),
                null,
                beanFactory.getBeanProvider(io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider.class)
        );

        // 1. 匿名用户伪造 ?userId=u-replay + Last-Event-ID 严禁触发离线重放
        HttpServletRequest anonReq = mock(HttpServletRequest.class);
        when(anonReq.getHeader("Last-Event-ID")).thenReturn("1700000000000");
        controller.connect("c-anon-replay", "u-replay", "web", null, anonReq);
        org.mockito.Mockito.verify(mockOfflineProvider, org.mockito.Mockito.never())
                .getOfflineMessagesSince(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString());

        // 2. 携带合法 Token 的实名用户正常触发只读重放
        HttpServletRequest authReq = mock(HttpServletRequest.class);
        when(authReq.getHeader("Authorization")).thenReturn("Bearer tok-replay");
        when(authReq.getHeader("Last-Event-ID")).thenReturn("1700000000000");

        SseEmitter emitter = controller.connect("c-replay", null, "web", null, authReq);
        assertThat(emitter).isNotNull();

        verify(mockOfflineProvider).getOfflineMessagesSince("u-replay", "1700000000000");
    }

    @Test
    @DisplayName("配置 auth.token-name 时 SSE 端到端优先提取并拒绝旧 satoken Cookie 串读")
    void testCustomTokenNameSseExtraction() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setTokenName("X-Admin-Token");
        properties.getAuth().setAllowAnonymous(false);

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate("admin-sse-token")).thenReturn(RealtimeAuthPayload.of("u-admin", "web", 500L));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengSseController controller = new AtengSseController(
                properties,
                sessionManager,
                beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class),
                null,
                null,
                beanFactory.getBeanProvider(io.github.atengk.boot.realtime.auth.RealtimeTokenExtractor.class)
        );

        HttpServletRequest badCookieReq = mock(HttpServletRequest.class);
        when(badCookieReq.getCookies()).thenReturn(new Cookie[]{new Cookie("satoken", "other-token")});
        assertThatThrownBy(() -> controller.connect("c-sse-bad", null, null, null, badCookieReq))
                .isInstanceOf(ResponseStatusException.class);

        HttpServletRequest validReq = mock(HttpServletRequest.class);
        when(validReq.getHeader("X-Admin-Token")).thenReturn("admin-sse-token");
        SseEmitter emitter = controller.connect("c-sse-ok", null, null, null, validReq);
        assertThat(emitter).isNotNull();
        RealtimeSession session = sessionManager.getSession(SessionKey.of("u-admin", "web", "c-sse-ok"));
        assertThat(session).isNotNull();
        assertThat(session.getTenantId()).isEqualTo(500L);
    }

    @Test
    @DisplayName("非匿名且存在 authProvider 时禁止通过 URL ?userId= 或 RequestAttribute 绕过 Token 鉴权 (401)")
    void testRejectQueryParamBypassWhenAuthProviderConfigured() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(false);

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengSseController controller = new AtengSseController(
                properties, sessionManager, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getAttribute("userId")).thenReturn("forged-attr-user");

        assertThatThrownBy(() -> controller.connect("c-bypass", "victim-user", "web", 999L, request))
                .satisfies(ex -> assertResponseStatus(ex, HttpStatus.UNAUTHORIZED));

        assertThat(sessionManager.getOnlineCount()).isZero();
    }

    @Test
    @DisplayName("非匿名且存在 authProvider 时携带冲突 ?userId= 或 ?tenantId= 返回 403，匹配或省略则以 Token 载荷为准")
    void testRejectConflictingQueryUserIdOrTenantIdWith403() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(false);

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate("valid-tok")).thenReturn(RealtimeAuthPayload.of("alice", "web", 100L));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengSseController controller = new AtengSseController(
                properties, sessionManager, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpServletRequest reqWithToken = mock(HttpServletRequest.class);
        when(reqWithToken.getHeader("Authorization")).thenReturn("Bearer valid-tok");

        // 1. 冲突 userId -> 403
        assertResponseStatus(HttpStatus.FORBIDDEN, () -> controller.connect("c-1", "bob", null, null, reqWithToken));

        // 2. 冲突 tenantId -> 403
        assertResponseStatus(HttpStatus.FORBIDDEN, () -> controller.connect("c-2", null, null, 200L, reqWithToken));

        // 3. 匹配 userId & tenantId 且覆盖 deviceType -> 200
        SseEmitter emitter = controller.connect("c-3", "alice", "APP", 100L, reqWithToken);
        assertThat(emitter).isNotNull();
        RealtimeSession session = sessionManager.getSession(SessionKey.of("alice", "APP", "c-3"));
        assertThat(session).isNotNull();
        assertThat(session.getTenantId()).isEqualTo(100L);
    }

    @Test
    @DisplayName("非匿名且无 authProvider 时拒绝 URL ?userId=，仅采纳服务端 RequestAttribute 的 userId 与 tenantId")
    void testNonAnonymousWithoutAuthProviderIgnoresQueryParamsAndAcceptsAttributeOnly() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(false);

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        AtengSseController controller = new AtengSseController(properties, sessionManager);

        // 1. 仅传 URL ?userId= -> 401
        HttpServletRequest noAttrReq = mock(HttpServletRequest.class);
        assertResponseStatus(HttpStatus.UNAUTHORIZED, () -> controller.connect("c-no-attr", "attacker", "web", 999L, noAttrReq));

        // 2. 有 RequestAttribute("userId") 但 URL 企图注入 ?userId=attacker&tenantId=999 -> 忽略 URL 参数
        HttpServletRequest attrReq = mock(HttpServletRequest.class);
        when(attrReq.getAttribute("userId")).thenReturn("u-attr-safe");
        when(attrReq.getAttribute("tenantId")).thenReturn(888L);

        SseEmitter emitter = controller.connect("c-attr-ok", "attacker", "mobile", 999L, attrReq);
        assertThat(emitter).isNotNull();
        assertThat(sessionManager.getSession(SessionKey.of("attacker", "mobile", "c-attr-ok"))).isNull();
        RealtimeSession safeSession = sessionManager.getSession(SessionKey.of("u-attr-safe", "mobile", "c-attr-ok"));
        assertThat(safeSession).isNotNull();
        assertThat(safeSession.getTenantId()).isEqualTo(888L);
    }

    @Test
    @DisplayName("匿名模式携带 Token 时强制走 authProvider 校验并拦截冲突参数，无 Token 时兼容 ?userId= 与匿名回退")
    void testAnonymousModeWithTokenStillEnforcesAuthAndRejectsConflict() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(true);

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate("valid-tok")).thenReturn(RealtimeAuthPayload.of("alice", "web", 100L));
        when(authProvider.authenticate("bad-tok")).thenReturn(null);

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengSseController controller = new AtengSseController(
                properties, sessionManager, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        // 1. 匿名模式下携带无效 Token -> 仍返回 401
        HttpServletRequest badTokenReq = mock(HttpServletRequest.class);
        when(badTokenReq.getHeader("Authorization")).thenReturn("Bearer bad-tok");
        assertResponseStatus(HttpStatus.UNAUTHORIZED, () -> controller.connect("c-anon-bad", "guest", null, null, badTokenReq));

        // 2. 匿名模式下携带有效 Token 但传入冲突 ?userId= -> 返回 403
        HttpServletRequest goodTokenReq = mock(HttpServletRequest.class);
        when(goodTokenReq.getHeader("Authorization")).thenReturn("Bearer valid-tok");
        assertResponseStatus(HttpStatus.FORBIDDEN, () -> controller.connect("c-anon-conflict", "bob", null, null, goodTokenReq));

        // 3. 匿名模式下不带 Token 严禁信任 ?userId= 与 ?tenantId=，强制 Fail-Closed 分配匿名会话
        HttpServletRequest noTokenReq = mock(HttpServletRequest.class);
        controller.connect("c-anon-guest", "guest-user", "web", 50L, noTokenReq);
        assertThat(sessionManager.getSession(SessionKey.of("guest-user", "web", "c-anon-guest"))).isNull();
        RealtimeSession guestSession = sessionManager.getSession(SessionKey.of(SessionKey.ANONYMOUS_USER_PREFIX + "c-anon-guest", "web", "c-anon-guest"));
        assertThat(guestSession).isNotNull();
        assertThat(guestSession.getTenantId()).isNull();
        assertThat(guestSession.getSessionKey().isAnonymous()).isTrue();

        // 4. 匿名模式下不带 Token 且无 ?userId= -> 回退 anon:<clientId>
        controller.connect("c-anon-id", null, null, null, noTokenReq);
        RealtimeSession anonSession = sessionManager.getSession(SessionKey.anonymous("c-anon-id"));
        assertThat(anonSession).isNotNull();
        assertThat(anonSession.getSessionKey().isAnonymous()).isTrue();
    }

    private void assertResponseStatus(HttpStatus expected, ThrowableAssert.ThrowingCallable callable) {
        assertThatThrownBy(callable)
                .satisfies(ex -> assertResponseStatus(ex, expected));
    }

    private void assertResponseStatus(Throwable ex, HttpStatus expected) {
        assertThat(ex).isInstanceOf(ResponseStatusException.class);
        assertThat(((ResponseStatusException) ex).getStatusCode()).isEqualTo(expected);
    }
}
