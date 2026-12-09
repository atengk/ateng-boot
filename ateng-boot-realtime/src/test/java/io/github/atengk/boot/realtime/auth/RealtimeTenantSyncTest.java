package io.github.atengk.boot.realtime.auth;

import cn.dev33.satoken.session.SaSession;
import cn.dev33.satoken.stp.StpLogic;
import io.github.atengk.boot.realtime.autoconfigure.AtengRealtimeAutoConfiguration;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.sse.AtengSseController;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import io.github.atengk.boot.satoken.constant.SaTokenConstant;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.spi.TenantHeaderSwitchValidator;
import io.github.atengk.boot.satoken.util.LoginHelper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 受控租户同步与双租户踢人下线测试（Slice 4）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("受控租户同步与双租户踢人下线测试")
class RealtimeTenantSyncTest {

    @Test
    @DisplayName("平台超管可通过 X-Tenant-Id 与 TenantHeaderSwitchValidator 同步目标租户并保留原始 originTenantId")
    void testSuperAdminHeaderSwitchSuccessWithValidator() {
        GenericApplicationContext appCtx = new GenericApplicationContext();
        SaTokenProperties saProps = new SaTokenProperties();
        saProps.getTenant().setAllowSuperAdminSwitch(true);
        saProps.getTenant().setPlatformTenantIds(List.of("0"));
        appCtx.registerBean(SaTokenProperties.class, () -> saProps);
        TenantHeaderSwitchValidator validator = (target, current, loginType, anonymous) ->
                "200".equals(target) && "0".equals(current) && !anonymous;
        appCtx.registerBean(TenantHeaderSwitchValidator.class, () -> validator);
        appCtx.refresh();

        try (MockedStatic<LoginHelper> loginHelper = org.mockito.Mockito.mockStatic(LoginHelper.class)) {
            loginHelper.when(() -> LoginHelper.isSuperAdmin("login")).thenReturn(true);

            StpLogic stpLogic = mockTokenSessionStpLogic("tok-super", "10001", 0L);
            RealtimeProperties props = new RealtimeProperties();
            DefaultRealtimeTenantResolver tenantResolver = new DefaultRealtimeTenantResolver(props, appCtx);
            SaTokenRealtimeAuthProvider provider = new SaTokenRealtimeAuthProvider(
                    props, lt -> stpLogic, new DefaultRealtimeUserIdResolver(), tenantResolver);

            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ws/realtime");
            request.addHeader("X-Tenant-Id", "200");
            RealtimeHandshakeContext ctx = RealtimeHandshakeContext.ofWebSocket(
                    new org.springframework.http.server.ServletServerHttpRequest(request),
                    "default", "/ws/realtime", Collections.emptyMap(), false, Collections.emptySet(), new HashMap<>());

            RealtimeAuthPayload payload = provider.authenticate(ctx, "tok-super");
            assertThat(payload).isNotNull();
            assertThat(payload.getTenantId()).isEqualTo(200L);
            assertThat(payload.getOriginTenantId()).isEqualTo(0L);
        } finally {
            appCtx.close();
        }
    }

    @Test
    @DisplayName("自定义 tenantHeaderName 生效，且 TenantHeaderSwitchValidator 拒绝时快速抛出 403")
    void testCustomHeaderAndValidatorRejectionThrows403() {
        GenericApplicationContext appCtx = new GenericApplicationContext();
        SaTokenProperties saProps = new SaTokenProperties();
        saProps.getTenant().setAllowSuperAdminSwitch(true);
        saProps.getTenant().setPlatformTenantIds(List.of("0"));
        appCtx.registerBean(SaTokenProperties.class, () -> saProps);
        TenantHeaderSwitchValidator validator = (target, current, loginType, anonymous) -> "200".equals(target);
        appCtx.registerBean(TenantHeaderSwitchValidator.class, () -> validator);
        appCtx.refresh();

        try (MockedStatic<LoginHelper> loginHelper = org.mockito.Mockito.mockStatic(LoginHelper.class)) {
            loginHelper.when(() -> LoginHelper.isSuperAdmin("login")).thenReturn(true);

            StpLogic stpLogic = mockTokenSessionStpLogic("tok-super", "10001", 0L);
            RealtimeProperties props = new RealtimeProperties();
            props.getAuth().setTenantHeaderName("X-Workspace-Tenant");
            SaTokenRealtimeAuthProvider provider = new SaTokenRealtimeAuthProvider(
                    props, lt -> stpLogic, new DefaultRealtimeUserIdResolver(), new DefaultRealtimeTenantResolver(props, appCtx));

            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ws/realtime");
            request.addHeader("X-Workspace-Tenant", "300");
            RealtimeHandshakeContext ctx = RealtimeHandshakeContext.ofWebSocket(
                    new org.springframework.http.server.ServletServerHttpRequest(request),
                    "default", "/ws/realtime", Collections.emptyMap(), false, Collections.emptySet(), new HashMap<>());

            assertThatThrownBy(() -> provider.authenticate(ctx, "tok-super"))
                    .isInstanceOf(RealtimeAuthRejectedException.class)
                    .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus())
                            .isEqualTo(HttpStatus.FORBIDDEN));
        } finally {
            appCtx.close();
        }
    }

    @Test
    @DisplayName("非超管发起跨租户请求头切换抛出 403，但携带与登录态一致的同租户请求头允许放行")
    void testNonSuperAdminCrossTenantSwitchThrows403AndSameTenantAllowed() {
        GenericApplicationContext appCtx = new GenericApplicationContext();
        SaTokenProperties saProps = new SaTokenProperties();
        saProps.getTenant().setAllowSuperAdminSwitch(true);
        appCtx.registerBean(SaTokenProperties.class, () -> saProps);
        appCtx.refresh();

        try (MockedStatic<LoginHelper> loginHelper = org.mockito.Mockito.mockStatic(LoginHelper.class)) {
            loginHelper.when(() -> LoginHelper.isSuperAdmin("login")).thenReturn(false);

            StpLogic stpLogic = mockTokenSessionStpLogic("tok-normal", "20002", 100L);
            RealtimeProperties props = new RealtimeProperties();
            SaTokenRealtimeAuthProvider provider = new SaTokenRealtimeAuthProvider(
                    props, lt -> stpLogic, new DefaultRealtimeUserIdResolver(), new DefaultRealtimeTenantResolver(props, appCtx));

            MockHttpServletRequest crossReq = new MockHttpServletRequest("GET", "/ws/realtime");
            crossReq.addHeader("X-Tenant-Id", "200");
            RealtimeHandshakeContext crossCtx = RealtimeHandshakeContext.ofWebSocket(
                    new org.springframework.http.server.ServletServerHttpRequest(crossReq),
                    "default", "/ws/realtime", Collections.emptyMap(), false, Collections.emptySet(), new HashMap<>());
            assertThatThrownBy(() -> provider.authenticate(crossCtx, "tok-normal"))
                    .isInstanceOf(RealtimeAuthRejectedException.class)
                    .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus())
                            .isEqualTo(HttpStatus.FORBIDDEN));

            MockHttpServletRequest sameReq = new MockHttpServletRequest("GET", "/ws/realtime");
            sameReq.addHeader("X-Tenant-Id", "100");
            RealtimeHandshakeContext sameCtx = RealtimeHandshakeContext.ofWebSocket(
                    new org.springframework.http.server.ServletServerHttpRequest(sameReq),
                    "default", "/ws/realtime", Collections.emptyMap(), false, Collections.emptySet(), new HashMap<>());
            RealtimeAuthPayload samePayload = provider.authenticate(sameCtx, "tok-normal");
            assertThat(samePayload).isNotNull();
            assertThat(samePayload.getTenantId()).isEqualTo(100L);
            assertThat(samePayload.getOriginTenantId()).isEqualTo(100L);
        } finally {
            appCtx.close();
        }
    }

    @Test
    @DisplayName("allowQueryTenantSwitch 默认关闭时 SSE ?tenantId 被 403 拦截，显式开启且为超管时允许联动切换")
    void testQueryTenantSwitchDisabledByDefaultAndEnabledWhenConfiguredWithSse() {
        GenericApplicationContext appCtx = new GenericApplicationContext();
        SaTokenProperties saProps = new SaTokenProperties();
        saProps.getTenant().setAllowSuperAdminSwitch(true);
        saProps.getTenant().setPlatformTenantIds(List.of("0"));
        appCtx.registerBean(SaTokenProperties.class, () -> saProps);
        appCtx.refresh();

        try (MockedStatic<LoginHelper> loginHelper = org.mockito.Mockito.mockStatic(LoginHelper.class)) {
            loginHelper.when(() -> LoginHelper.isSuperAdmin("login")).thenReturn(true);

            StpLogic stpLogic = mockTokenSessionStpLogic("tok-sse", "10001", 0L);

            // 1. 默认 allowQueryTenantSwitch = false
            RealtimeProperties defaultProps = new RealtimeProperties();
            SaTokenRealtimeAuthProvider defaultProvider = new SaTokenRealtimeAuthProvider(
                    defaultProps, lt -> stpLogic, new DefaultRealtimeUserIdResolver(), new DefaultRealtimeTenantResolver(defaultProps, appCtx));
            RealtimeSessionManager manager1 = new RealtimeSessionManager(defaultProps);
            StaticListableBeanFactory bf1 = new StaticListableBeanFactory();
            bf1.addBean("saTokenProvider", defaultProvider);
            AtengSseController controller1 = new AtengSseController(
                    defaultProps, manager1, bf1.getBeanProvider(RealtimeAuthHandshakeProvider.class));

            MockHttpServletRequest sseReq1 = new MockHttpServletRequest("GET", "/sse/realtime");
            sseReq1.addParameter("token", "tok-sse");
            sseReq1.addParameter("tenantId", "200");
            assertThatThrownBy(() -> controller1.connect("c1", null, "pc", 200L, sseReq1))
                    .isInstanceOf(ResponseStatusException.class)
                    .satisfies(ex -> assertThat(((ResponseStatusException) ex).getStatusCode())
                            .isEqualTo(HttpStatus.FORBIDDEN));

            // 2. 显式开启 allowQueryTenantSwitch = true
            RealtimeProperties enabledProps = new RealtimeProperties();
            enabledProps.getAuth().setAllowQueryTenantSwitch(true);
            SaTokenRealtimeAuthProvider enabledProvider = new SaTokenRealtimeAuthProvider(
                    enabledProps, lt -> stpLogic, new DefaultRealtimeUserIdResolver(), new DefaultRealtimeTenantResolver(enabledProps, appCtx));
            RealtimeSessionManager manager2 = new RealtimeSessionManager(enabledProps);
            StaticListableBeanFactory bf2 = new StaticListableBeanFactory();
            bf2.addBean("saTokenProvider", enabledProvider);
            AtengSseController controller2 = new AtengSseController(
                    enabledProps, manager2, bf2.getBeanProvider(RealtimeAuthHandshakeProvider.class));

            MockHttpServletRequest sseReq2 = new MockHttpServletRequest("GET", "/sse/realtime");
            sseReq2.addParameter("token", "tok-sse");
            sseReq2.addParameter("tenantId", "200");
            assertThat(controller2.connect("c2", null, "pc", 200L, sseReq2))
                    .isNotNull();

            RealtimeSession session = manager2.getSessionsByUser("10001").get(0);
            assertThat(session.getTenantId()).isEqualTo(200L);
            assertThat(session.getOriginTenantId()).isEqualTo(0L);
        } finally {
            appCtx.close();
        }
    }

    @Test
    @DisplayName("kickoutUserLocally 同时匹配激活 tenantId 与原始 originTenantId")
    void testKickoutUserLocallyMatchesBothActiveAndOriginTenantId() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        RealtimeSessionManager manager = new RealtimeSessionManager(props);
        RealtimeTemplate template = new RealtimeTemplate(manager, new RealtimeGroupManager(), props);

        WebSocketSession ws1 = mockOpenWs("ws-1");
        Map<String, Object> attrs1 = new HashMap<>();
        attrs1.put(AtengWebSocketHandler.ORIGIN_TENANT_ID_ATTR, 0L);
        RealtimeSession s1 = RealtimeSession.ofWebSocket(SessionKey.of("u1", "pc", "c1"), ws1, 200L, attrs1);
        manager.registerSession(s1);

        // 不相关租户不匹配
        assertThat(template.kickoutUserLocally("u1", 999L, CloseStatus.POLICY_VIOLATION)).isZero();
        assertThat(manager.getSession(s1.getSessionKey())).isNotNull();

        // 按原始登录租户 0L 踢人命中并关闭已切换至 200L 的会话
        assertThat(template.kickoutUserLocally("u1", 0L, CloseStatus.POLICY_VIOLATION)).isEqualTo(1);
        assertThat(manager.getSession(s1.getSessionKey())).isNull();
        verify(ws1).close(CloseStatus.POLICY_VIOLATION);

        WebSocketSession ws2 = mockOpenWs("ws-2");
        Map<String, Object> attrs2 = new HashMap<>();
        attrs2.put(AtengWebSocketHandler.ORIGIN_TENANT_ID_ATTR, 0L);
        RealtimeSession s2 = RealtimeSession.ofWebSocket(SessionKey.of("u1", "pc", "c2"), ws2, 200L, attrs2);
        manager.registerSession(s2);

        // 按当前工作租户 200L 踢人同样命中
        assertThat(template.kickoutUserLocally("u1", 200L, CloseStatus.POLICY_VIOLATION)).isEqualTo(1);
        assertThat(manager.getSession(s2.getSessionKey())).isNull();
        verify(ws2).close(CloseStatus.POLICY_VIOLATION);
    }

    @Test
    @DisplayName("容器中注册自定义 RealtimeTenantResolver Bean 可覆盖默认实现")
    void testCustomRealtimeTenantResolverOverridesDefaultBean() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengRealtimeAutoConfiguration.class))
                .withUserConfiguration(CustomTenantResolverConfig.class)
                .run(context -> {
                    assertThat(context).hasSingleBean(RealtimeTenantResolver.class);
                    assertThat(context.getBean(RealtimeTenantResolver.class))
                            .isSameAs(CustomTenantResolverConfig.CUSTOM);
                });
    }

    private static StpLogic mockTokenSessionStpLogic(String token, String userId, Long tenantId) {
        StpLogic stpLogic = mock(StpLogic.class);
        SaSession tokenSession = mock(SaSession.class);
        LoginUser loginUser = new LoginUser();
        loginUser.setUserId(userId);
        loginUser.setTenantId(tenantId != null ? String.valueOf(tenantId) : null);
        when(stpLogic.getLoginType()).thenReturn("login");
        when(stpLogic.getLoginIdByToken(token)).thenReturn(userId);
        when(stpLogic.getLoginDeviceByToken(token)).thenReturn("pc");
        when(stpLogic.getTokenSessionByToken(token, false)).thenReturn(tokenSession);
        when(tokenSession.get(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            if (SaTokenConstant.LOGIN_USER_KEY.equals(key) || "loginUser".equals(key)) {
                return loginUser;
            }
            return null;
        });
        return stpLogic;
    }

    private static WebSocketSession mockOpenWs(String id) {
        WebSocketSession ws = mock(WebSocketSession.class);
        when(ws.getId()).thenReturn(id);
        when(ws.isOpen()).thenReturn(true);
        return ws;
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomTenantResolverConfig {
        static final RealtimeTenantResolver CUSTOM = (context, loginType, loginId, originTenantId, rawLoginUser) -> 888L;

        @Bean
        RealtimeTenantResolver customRealtimeTenantResolver() {
            return CUSTOM;
        }
    }

    @Test
    @DisplayName("非 Web SaStorage 上下文下凭令牌内置超管角色切换租户成功，普通角色尝试切换稳定拒绝 403")
    void testTokenBoundSuperAdminLoginUserSwitchesTenantWithoutSaStorageContext() {
        GenericApplicationContext appCtx = new GenericApplicationContext();
        SaTokenProperties saProps = new SaTokenProperties();
        saProps.getTenant().setAllowSuperAdminSwitch(true);
        saProps.getTenant().setPlatformTenantIds(List.of("0"));
        appCtx.registerBean(SaTokenProperties.class, () -> saProps);
        TenantHeaderSwitchValidator validator = (target, current, loginType, anonymous) -> "200".equals(target);
        appCtx.registerBean(TenantHeaderSwitchValidator.class, () -> validator);
        appCtx.refresh();

        try {
            // 1. 携带 super_admin 角色的令牌在无 Web SaStorage 上下文时不依赖 MockedStatic<LoginHelper> 即可通过切换校验
            StpLogic superStp = mockTokenSessionStpLogic("tok-super-tokenonly", "10001", 0L,
                    Collections.singleton("super_admin"));
            RealtimeProperties props = new RealtimeProperties();
            SaTokenRealtimeAuthProvider provider = new SaTokenRealtimeAuthProvider(
                    props, lt -> superStp, new DefaultRealtimeUserIdResolver(),
                    new DefaultRealtimeTenantResolver(props, appCtx));

            MockHttpServletRequest superReq = new MockHttpServletRequest("GET", "/ws/realtime");
            superReq.addHeader("X-Tenant-Id", "200");
            RealtimeHandshakeContext superCtx = RealtimeHandshakeContext.ofWebSocket(
                    new org.springframework.http.server.ServletServerHttpRequest(superReq),
                    "default", "/ws/realtime", Collections.emptyMap(), false, Collections.emptySet(), new HashMap<>());
            RealtimeAuthPayload payload = provider.authenticate(superCtx, "tok-super-tokenonly");
            assertThat(payload).isNotNull();
            assertThat(payload.getTenantId()).isEqualTo(200L);
            assertThat(payload.getOriginTenantId()).isEqualTo(0L);

            // 2. 普通角色在无 Web SaStorage 上下文下携带 X-Tenant-Id 切换请求不会抛出 SaToken 500，而是稳定拒绝 403
            StpLogic normalStp = mockTokenSessionStpLogic("tok-normal-tokenonly", "10002", 0L,
                    Collections.singleton("operator"));
            SaTokenRealtimeAuthProvider normalProvider = new SaTokenRealtimeAuthProvider(
                    props, lt -> normalStp, new DefaultRealtimeUserIdResolver(),
                    new DefaultRealtimeTenantResolver(props, appCtx));
            MockHttpServletRequest normalReq = new MockHttpServletRequest("GET", "/ws/realtime");
            normalReq.addHeader("X-Tenant-Id", "200");
            RealtimeHandshakeContext normalCtx = RealtimeHandshakeContext.ofWebSocket(
                    new org.springframework.http.server.ServletServerHttpRequest(normalReq),
                    "default", "/ws/realtime", Collections.emptyMap(), false, Collections.emptySet(), new HashMap<>());

            assertThatThrownBy(() -> normalProvider.authenticate(normalCtx, "tok-normal-tokenonly"))
                    .isInstanceOf(RealtimeAuthRejectedException.class)
                    .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus())
                            .isEqualTo(HttpStatus.FORBIDDEN));
        } finally {
            appCtx.close();
        }
    }

    private static StpLogic mockTokenSessionStpLogic(String token, String userId, Long tenantId, java.util.Set<String> roles) {
        StpLogic stpLogic = mockTokenSessionStpLogic(token, userId, tenantId);
        SaSession tokenSession = stpLogic.getTokenSessionByToken(token, false);
        LoginUser loginUser = (LoginUser) tokenSession.get(SaTokenConstant.LOGIN_USER_KEY);
        loginUser.setRoles(roles);
        return stpLogic;
    }
}
