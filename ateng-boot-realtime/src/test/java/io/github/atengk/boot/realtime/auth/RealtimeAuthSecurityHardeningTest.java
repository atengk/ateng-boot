package io.github.atengk.boot.realtime.auth;

import cn.dev33.satoken.listener.SaTokenEventCenter;
import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.satoken.RealtimeClusterSecuritySyncListener;
import io.github.atengk.boot.realtime.satoken.RealtimeSaTokenListener;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import io.github.atengk.boot.satoken.cluster.enums.SaTokenClusterEventType;
import io.github.atengk.boot.satoken.constant.SaTokenConstant;
import io.github.atengk.boot.satoken.event.SaClusterSecuritySyncEvent;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.util.LoginHelper;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 鉴权安全防线对抗测试：Token 提取、短票据撤销/通道绑定/503、Sa-Token 封禁/单端精准强退/跨主体 Cookie 防越权
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("鉴权与 Sa-Token 安全加固对抗测试")
class RealtimeAuthSecurityHardeningTest {

    @Test
    @DisplayName("Token 提取跳过子协议白名单、阻断 Basic 异构方案、支持关闭 Cookie 与 query-ticket-only 强约束")
    void testTokenExtractorHardeningRules() {
        RealtimeProperties props = new RealtimeProperties();
        props.getAuth().setAllowCookieAuth(false);
        props.getAuth().setQueryTicketOnly(true);
        props.getWebsocket().getSubprotocol().setAllowedProtocols(List.of("realtime.v1", "json.v2"));

        RealtimeTokenExtractor extractor = new RealtimeTokenExtractor(props, loginType ->
                "admin".equals(loginType) ? "X-Admin-Tok" : "satoken");

        // 1. 忽略 Basic 认证方案与 Cookie，跳过白名单子协议名 realtime.v1，提取真正的后续令牌
        MockHttpServletRequest req1 = new MockHttpServletRequest("GET", "/ws/realtime");
        req1.addHeader("Authorization", "Basic dXNlcjpwYXNz");
        req1.setCookies(new Cookie("satoken", "cookie-should-be-ignored"));
        req1.addHeader("Sec-WebSocket-Protocol", "realtime.v1, real-ws-token-999");
        String extracted = extractor.extract(new ServletServerHttpRequest(req1), Map.of(), null, null, "login", null);
        assertThat(extracted).isEqualTo("real-ws-token-999");

        // 2. query-ticket-only=true 时拦截普通长效 Query Token，放行 rtkt_ 一次性短票据
        MockHttpServletRequest reqLong = new MockHttpServletRequest("GET", "/ws/realtime");
        assertThat(extractor.extract(new ServletServerHttpRequest(reqLong), Map.of("token", "long-lived-jwt"))).isNull();
        assertThat(extractor.extract(new ServletServerHttpRequest(reqLong), Map.of("token", "rtkt_valid123")))
                .isEqualTo("rtkt_valid123");

        // 3. 多端点动态 loginType 令牌名精确隔离
        MockHttpServletRequest reqAdmin = new MockHttpServletRequest("GET", "/ws/admin");
        reqAdmin.addHeader("X-Admin-Tok", "admin-tok-xyz");
        assertThat(extractor.extract(new ServletServerHttpRequest(reqAdmin), Map.of(), null, null, "admin", null))
                .isEqualTo("admin-tok-xyz");
    }

    @Test
    @DisplayName("握手拦截器剥离伪造系统属性键、遵循首参 HPP 一致性，并校验匿名 allowedAuthTypes")
    void testHandshakeInterceptorStripsSpoofedSystemAttrsAndEnforcesAnonymousPolicy() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        props.getAuth().setAllowAnonymous(true);
        RealtimeProperties.WebSocketEndpointProperties screenEp = new RealtimeProperties.WebSocketEndpointProperties();
        screenEp.setPath("/ws/screen");
        screenEp.setAllowAnonymous(true);
        screenEp.setAllowedAuthTypes(Set.of("share_ticket"));
        props.getWebsocket().getEndpoints().put("screen", screenEp);

        // 模拟自定义 Provider 企图在 extraAttributes 中覆盖系统保留键
        RealtimeAuthHandshakeProvider spoofingProvider = new RealtimeAuthHandshakeProvider() {
            @Override
            public RealtimeAuthPayload authenticate(String token) {
                Map<String, Object> extra = new HashMap<>();
                extra.put(AtengWebSocketHandler.TENANT_ID_ATTR, 9999L);
                extra.put(AtengWebSocketHandler.READ_ONLY_ATTR, false);
                extra.put("bizTag", "vip");
                return RealtimeAuthPayload.builder()
                        .userId("u-1")
                        .tenantId(100L)
                        .extraAttributes(extra)
                        .build();
            }
        };
        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("spoofingProvider", spoofingProvider);

        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(
                props, bf.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/ws/realtime?token=first-tok&token=second-tok");
        req.setQueryString("token=first-tok&token=second-tok");
        MockHttpServletResponse resp = new MockHttpServletResponse();
        Map<String, Object> attrs = new HashMap<>();
        boolean ok = interceptor.beforeHandshake(
                new ServletServerHttpRequest(req), new ServletServerHttpResponse(resp), mock(WebSocketHandler.class), attrs);
        assertThat(ok).isTrue();
        // 系统属性以认证载体为准，伪造的 extraAttributes 不可污染系统命名空间
        assertThat(attrs.get(AtengWebSocketHandler.TENANT_ID_ATTR)).isEqualTo(100L);
        assertThat(attrs.get("bizTag")).isEqualTo("vip");

        // screen 端点配置 allowedAuthTypes=[share_ticket] 时，匿名请求不得绕过白名单
        MockHttpServletRequest anonScreenReq = new MockHttpServletRequest("GET", "/ws/screen");
        MockHttpServletResponse anonScreenResp = new MockHttpServletResponse();
        Map<String, Object> screenAttrs = new HashMap<>();
        screenAttrs.put(AtengWebSocketHandler.ENDPOINT_ID_ATTR, "screen");
        boolean allowed = interceptor.beforeHandshake(
                new ServletServerHttpRequest(anonScreenReq), new ServletServerHttpResponse(anonScreenResp),
                mock(WebSocketHandler.class), screenAttrs);
        assertThat(allowed).isFalse();
        assertThat(anonScreenResp.getStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
    }

    @Test
    @DisplayName("短票据主动撤销、用户/令牌撤销水位阻断、通道/loginType 失配 403 与 Redis 故障 503")
    void testHandshakeTicketRevocationChannelBindingAnd503() {
        RealtimeProperties props = new RealtimeProperties();
        InMemoryRealtimeHandshakeTicketStore store = new InMemoryRealtimeHandshakeTicketStore(100);
        RealtimeHandshakeTicketService service = new RealtimeHandshakeTicketService(store, props);
        RealtimeHandshakeTicketAuthProvider provider = new RealtimeHandshakeTicketAuthProvider(service, props);

        // 1. 签发后立即 revokeTicket -> 核销失败
        String t1 = service.issueTicket(RealtimeHandshakeTicket.builder().userId("u-rev").build());
        assertThat(service.revokeTicket(t1)).isTrue();
        assertThat(service.revokeTicket(t1)).isFalse();
        assertThat(service.consumeTicket(t1)).isNull();

        // 2. 通道绑定：WEBSOCKET 票据在 SSE 通道核销抛出 403
        String wsTicket = service.issueTicket(RealtimeHandshakeTicket.builder()
                .userId("u-chan")
                .channelType(ChannelType.WEBSOCKET)
                .build());
        MockHttpServletRequest sseReq = new MockHttpServletRequest("GET", "/sse/realtime");
        RealtimeHandshakeContext sseCtx = RealtimeHandshakeContext.ofSse(
                sseReq, "/sse/realtime", Map.of(), Collections.emptySet(), new HashMap<>());
        assertThatThrownBy(() -> provider.authenticate(sseCtx, wsTicket))
                .isInstanceOf(RealtimeAuthRejectedException.class)
                .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // 3. 绑定了 endpointId 的票据在 null context 下执行 Fail-Closed 抛出 403
        String tBound = service.issueTicket(RealtimeHandshakeTicket.builder()
                .userId("u-bound")
                .endpointId("screen")
                .build());
        assertThatThrownBy(() -> provider.authenticate((RealtimeHandshakeContext) null, tBound))
                .isInstanceOf(RealtimeAuthRejectedException.class)
                .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

        // 4. 令牌撤销水位阻断强退前预签发的存量票据
        String fp = RealtimeTokenFingerprintUtil.fingerprint("tok-source-A");
        String preIssued = service.issueTicket(RealtimeHandshakeTicket.builder()
                .userId("u-water")
                .loginType("login")
                .sourceTokenFingerprint(fp)
                .issuedAt(System.currentTimeMillis() - 1000L)
                .build());
        service.revokeTokenTickets("login", fp);
        MockHttpServletRequest wsReq = new MockHttpServletRequest("GET", "/ws/realtime");
        RealtimeHandshakeContext wsCtx = RealtimeHandshakeContext.ofWebSocket(
                new ServletServerHttpRequest(wsReq), "default", "/ws/realtime", Map.of(), false, Set.of(), new HashMap<>());
        assertThatThrownBy(() -> provider.authenticate(wsCtx, preIssued))
                .isInstanceOf(RealtimeAuthRejectedException.class)
                .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));

        // 5. Redis 故障核销返回 503 并保留原始 cause
        RedissonClient brokenRedisson = mock(RedissonClient.class);
        RScript brokenScript = mock(RScript.class);
        when(brokenRedisson.getScript(StringCodec.INSTANCE)).thenReturn(brokenScript);
        RuntimeException redisDown = new RuntimeException("Redis master unreachable");
        when(brokenScript.eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.VALUE), anyList()))
                .thenThrow(redisDown);
        RedissonRealtimeHandshakeTicketStore redisStore = new RedissonRealtimeHandshakeTicketStore(brokenRedisson, props);
        assertThatThrownBy(() -> redisStore.consume("rtkt_abc"))
                .isInstanceOf(RealtimeAuthRejectedException.class)
                .satisfies(ex -> {
                    assertThat(((RealtimeAuthRejectedException) ex).getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(ex.getCause()).isSameAs(redisDown);
                });
    }

    @Test
    @DisplayName("Sa-Token 封禁账号 403 拦截、Account-Session 兜底与防跨主体 Cookie 越权切租户")
    void testSaTokenDisabledCheckAccountFallbackAndNoCookieEscalation() {
        GenericApplicationContext appCtx = new GenericApplicationContext();
        SaTokenProperties saProps = new SaTokenProperties();
        saProps.getTenant().setAllowSuperAdminSwitch(true);
        saProps.getTenant().setPlatformTenantIds(List.of("0"));
        appCtx.registerBean(SaTokenProperties.class, () -> saProps);
        appCtx.refresh();

        try (MockedStatic<LoginHelper> loginHelper = org.mockito.Mockito.mockStatic(LoginHelper.class)) {
            // 故意让外部线程 Cookie 的 LoginHelper.isSuperAdmin 返回 true，模拟高危跨主体 Cookie 场景
            loginHelper.when(() -> LoginHelper.isSuperAdmin("login")).thenReturn(true);
            loginHelper.when(LoginHelper::getSuperAdminRoles).thenReturn(Set.of("super_admin"));
            loginHelper.when(LoginHelper::getSuperAdminPermissions).thenReturn(Set.of("*:*:*"));

            StpLogic stpLogic = mock(StpLogic.class);
            when(stpLogic.getLoginType()).thenReturn("login");
            when(stpLogic.getLoginIdByToken("tok-normal")).thenReturn("u-normal");
            when(stpLogic.getLoginDeviceTypeByToken("tok-normal")).thenReturn("pc");
            when(stpLogic.isDisable("u-normal")).thenReturn(false);
            // Token-Session 无 LoginUser，验证只读 Account-Session 兜底命中
            when(stpLogic.getTokenSessionByToken("tok-normal", false)).thenReturn(null);
            SaSession accountSession = mock(SaSession.class);
            LoginUser normalUser = new LoginUser();
            normalUser.setUserId("u-normal");
            normalUser.setTenantId("0");
            normalUser.setRoles(Set.of("viewer"));
            when(accountSession.get(SaTokenConstant.LOGIN_USER_KEY)).thenReturn(normalUser);
            when(stpLogic.getSessionByLoginId("u-normal", false)).thenReturn(accountSession);

            RealtimeProperties props = new RealtimeProperties();
            SaTokenRealtimeAuthProvider provider = new SaTokenRealtimeAuthProvider(
                    props, lt -> stpLogic, new DefaultRealtimeUserIdResolver(), new DefaultRealtimeTenantResolver(props, appCtx));

            // 1. 携带 X-Tenant-Id=200 时即使 Cookie 为超管，普通令牌也必须被 403 阻断
            MockHttpServletRequest switchReq = new MockHttpServletRequest("GET", "/ws/realtime");
            switchReq.addHeader("X-Tenant-Id", "200");
            RealtimeHandshakeContext switchCtx = RealtimeHandshakeContext.ofWebSocket(
                    new ServletServerHttpRequest(switchReq), "default", "/ws/realtime", Map.of(), false, Set.of(), new HashMap<>());
            assertThatThrownBy(() -> provider.authenticate(switchCtx, "tok-normal"))
                    .isInstanceOf(RealtimeAuthRejectedException.class)
                    .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));

            // 2. 不切租户时 Account-Session 兜底认证成功并记录不可逆 tokenFingerprint
            MockHttpServletRequest normalReq = new MockHttpServletRequest("GET", "/ws/realtime");
            RealtimeHandshakeContext normalCtx = RealtimeHandshakeContext.ofWebSocket(
                    new ServletServerHttpRequest(normalReq), "default", "/ws/realtime", Map.of(), false, Set.of(), new HashMap<>());
            RealtimeAuthPayload payload = provider.authenticate(normalCtx, "tok-normal");
            assertThat(payload).isNotNull();
            assertThat(payload.getUserId()).isEqualTo("u-normal");
            assertThat(payload.getTokenFingerprint()).isEqualTo(RealtimeTokenFingerprintUtil.fingerprint("tok-normal"));

            // 3. 账号被封禁时直接返回 403 Forbidden
            when(stpLogic.isDisable("u-normal")).thenReturn(true);
            assertThatThrownBy(() -> provider.authenticate(normalCtx, "tok-normal"))
                    .isInstanceOf(RealtimeAuthRejectedException.class)
                    .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
        } finally {
            appCtx.close();
        }
    }

    @Test
    @DisplayName("单端登出精准按 tokenFingerprint 切断目标设备且不误伤同账号另一设备；destroy 对称摘除监听器")
    void testSingleTokenLogoutPrecisionAndDisposableRemoval() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(props);
        RealtimeTemplate template = new RealtimeTemplate(sessionManager, new RealtimeGroupManager(), props);
        RealtimeSaTokenListener listener = new RealtimeSaTokenListener(template, props, new DefaultRealtimeUserIdResolver());

        WebSocketSession wsDeviceA = mock(WebSocketSession.class);
        WebSocketSession wsDeviceB = mock(WebSocketSession.class);
        when(wsDeviceA.isOpen()).thenReturn(true);
        when(wsDeviceB.isOpen()).thenReturn(true);

        Map<String, Object> attrsA = new HashMap<>();
        attrsA.put(AtengWebSocketHandler.LOGIN_TYPE_ATTR, "login");
        attrsA.put(AtengWebSocketHandler.TOKEN_FINGERPRINT_ATTR, RealtimeTokenFingerprintUtil.fingerprint("tok-A"));
        Map<String, Object> attrsB = new HashMap<>();
        attrsB.put(AtengWebSocketHandler.LOGIN_TYPE_ATTR, "login");
        attrsB.put(AtengWebSocketHandler.TOKEN_FINGERPRINT_ATTR, RealtimeTokenFingerprintUtil.fingerprint("tok-B"));

        SessionKey keyA = SessionKey.of("u-multi", "pc", "c-a");
        SessionKey keyB = SessionKey.of("u-multi", "app", "c-b");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(keyA, wsDeviceA, 1L, attrsA));
        sessionManager.registerSession(RealtimeSession.ofWebSocket(keyB, wsDeviceB, 1L, attrsB));

        // 仅登出 tok-A -> 仅关闭 deviceA，deviceB 保持存活
        listener.doBeforeLogout("login", "u-multi", "tok-A", null);
        listener.doLogout("login", "u-multi", "tok-A");
        assertThat(sessionManager.containsSession(keyA)).isFalse();
        assertThat(sessionManager.containsSession(keyB)).isTrue();
        verify(wsDeviceA).close(any());
        verify(wsDeviceB, never()).close(any());

        // 验证 DisposableBean.destroy() 对称注销 SaTokenEventCenter 监听器
        SaTokenEventCenter.registerListener(listener);
        assertThat(SaTokenEventCenter.getListenerList()).contains(listener);
        listener.destroy();
        assertThat(SaTokenEventCenter.getListenerList()).doesNotContain(listener);
    }

    @Test
    @DisplayName("跨节点安全同步带显式 tenantId 时不误拆 2026_alice 用户名")
    void testClusterSecuritySyncDoesNotMisSplitNumericPrefixUsername() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(props);
        RealtimeTemplate template = new RealtimeTemplate(sessionManager, new RealtimeGroupManager(), props);
        RealtimeClusterSecuritySyncListener syncListener = new RealtimeClusterSecuritySyncListener(
                template, props, new DefaultRealtimeUserIdResolver());

        WebSocketSession ws = mock(WebSocketSession.class);
        when(ws.isOpen()).thenReturn(true);
        SessionKey key = SessionKey.of("2026_alice", "pc", "c-1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, ws, 100L, null));

        syncListener.onClusterSecuritySync(new SaClusterSecuritySyncEvent(
                this, SaTokenClusterEventType.KICKOUT, "login", "100", "2026_alice"));

        assertThat(sessionManager.containsSession(key)).isFalse();
        verify(ws).close(any());
    }
}
