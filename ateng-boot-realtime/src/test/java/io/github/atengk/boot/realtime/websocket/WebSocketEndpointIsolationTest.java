package io.github.atengk.boot.realtime.websocket;

import io.github.atengk.boot.realtime.auth.AtengHandshakeInterceptor;
import io.github.atengk.boot.realtime.auth.RealtimeAuthHandshakeProvider;
import io.github.atengk.boot.realtime.auth.RealtimeAuthPayload;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeContext;
import io.github.atengk.boot.realtime.auth.RealtimeTokenExtractor;
import io.github.atengk.boot.realtime.autoconfigure.AtengRealtimeAutoConfiguration;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 多 WebSocket 端点隔离策略与配额覆盖测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("多 WebSocket 端点注册与安全策略隔离测试")
class WebSocketEndpointIsolationTest {

    private final WebSocketHandler wsHandler = mock(WebSocketHandler.class);

    @Test
    @DisplayName("配置多个 WebSocket 端点路径时正确注册，重复路径启动期 Fail-Fast")
    void testMultiEndpointRegistrationAndDuplicatePathFailFast() {
        RealtimeProperties properties = new RealtimeProperties();
        RealtimeProperties.WebSocketEndpointProperties screen = new RealtimeProperties.WebSocketEndpointProperties();
        screen.setPath("/ws/screen");
        screen.setReadOnly(true);
        screen.setAllowedAuthTypes(Set.of("share_ticket"));
        properties.getWebsocket().getEndpoints().put("screen", screen);

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        AtengHandshakeInterceptor mainInterceptor = new AtengHandshakeInterceptor(
                properties, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));
        beanFactory.addBean("atengHandshakeInterceptor", mainInterceptor);

        AtengWebSocketConfigurer configurer = new AtengWebSocketConfigurer(
                properties, new AtengWebSocketHandler(), beanFactory.getBeanProvider(HandshakeInterceptor.class));

        WebSocketHandlerRegistry registry = mock(WebSocketHandlerRegistry.class);
        WebSocketHandlerRegistration defaultReg = mock(WebSocketHandlerRegistration.class);
        WebSocketHandlerRegistration screenReg = mock(WebSocketHandlerRegistration.class);
        when(registry.addHandler(any(), eq("/ws/realtime"))).thenReturn(defaultReg);
        when(registry.addHandler(any(), eq("/ws/screen"))).thenReturn(screenReg);

        configurer.registerWebSocketHandlers(registry);

        verify(registry, times(1)).addHandler(any(ConcurrentWebSocketHandlerDecorator.class), eq("/ws/realtime"));
        verify(registry, times(1)).addHandler(any(ConcurrentWebSocketHandlerDecorator.class), eq("/ws/screen"));

        // 校验拦截器链路包含端点标识注入
        ArgumentCaptor<HandshakeInterceptor[]> screenInterceptors = ArgumentCaptor.forClass(HandshakeInterceptor[].class);
        verify(screenReg).addInterceptors(screenInterceptors.capture());
        assertThat(screenInterceptors.getValue()).isNotEmpty();

        // 重复路径立即 Fail-Fast
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengRealtimeAutoConfiguration.class))
                .withPropertyValues(
                        "ateng.boot.realtime.websocket.path=/ws/realtime",
                        "ateng.boot.realtime.websocket.endpoints.dup.path=/ws/realtime"
                )
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasRootCauseInstanceOf(IllegalStateException.class);
                });
    }

    @Test
    @DisplayName("附加端点独立约束 allowedAuthTypes、tokenName、allowAnonymous 与 readOnly，防止跨端越权")
    void testEndpointPolicyIsolationBlocksDisallowedAuthType() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(false);

        RealtimeProperties.WebSocketEndpointProperties screen = new RealtimeProperties.WebSocketEndpointProperties();
        screen.setPath("/ws/screen");
        screen.setAllowedAuthTypes(Set.of("share_ticket"));
        screen.setAllowAnonymous(false);
        screen.setTokenName("ticket");
        screen.setTokenQueryParamNames(List.of("ticket"));
        screen.setReadOnly(true);
        properties.getWebsocket().getEndpoints().put("screen", screen);

        RealtimeAuthHandshakeProvider shareProvider = new RealtimeAuthHandshakeProvider() {
            @Override
            public boolean supports(RealtimeHandshakeContext context, String token) {
                return token != null && token.startsWith("share_");
            }

            @Override
            public RealtimeAuthPayload authenticate(String token) {
                return RealtimeAuthPayload.builder()
                        .userId("screen:lobby")
                        .authType("share_ticket")
                        .scopes(Set.of("screen:view"))
                        .build();
            }
        };
        RealtimeAuthHandshakeProvider adminProvider = new RealtimeAuthHandshakeProvider() {
            @Override
            public int getOrder() {
                return 100;
            }

            @Override
            public RealtimeAuthPayload authenticate(String token) {
                if ("admin-tok".equals(token)) {
                    return RealtimeAuthPayload.builder()
                            .userId("admin-1")
                            .authType("satoken")
                            .build();
                }
                return null;
            }
        };

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("shareProvider", shareProvider);
        beanFactory.addBean("adminProvider", adminProvider);

        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(
                properties,
                beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class),
                null,
                beanFactory.getBeanProvider(RealtimeTokenExtractor.class)
        );

        // 1. 投屏票据连接管理端 /ws/realtime（若管理端限定 satoken），或 /ws/screen 拒绝 satoken -> 403
        ServerHttpRequest satokenToScreen = mock(ServerHttpRequest.class);
        when(satokenToScreen.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/screen?ticket=admin-tok"));
        when(satokenToScreen.getHeaders()).thenReturn(new HttpHeaders());
        ServerHttpResponse resp403 = mock(ServerHttpResponse.class);
        when(resp403.getHeaders()).thenReturn(new HttpHeaders());

        boolean allowedSatokenOnScreen = interceptor.beforeHandshake(satokenToScreen, resp403, wsHandler, new HashMap<>());
        assertThat(allowedSatokenOnScreen).isFalse();
        verify(resp403).setStatusCode(HttpStatus.FORBIDDEN);

        // 2. 投屏票据通过 ?ticket=share_001 连入 /ws/screen -> 放行且继承端点 readOnly=true 与 endpointId=screen
        ServerHttpRequest shareToScreen = mock(ServerHttpRequest.class);
        when(shareToScreen.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/screen?ticket=share_001&clientId=tv-1"));
        when(shareToScreen.getHeaders()).thenReturn(new HttpHeaders());
        ServerHttpResponse respOk = mock(ServerHttpResponse.class);
        when(respOk.getHeaders()).thenReturn(new HttpHeaders());
        Map<String, Object> attrs = new HashMap<>();

        boolean allowedShare = interceptor.beforeHandshake(shareToScreen, respOk, wsHandler, attrs);
        assertThat(allowedShare).isTrue();
        assertThat(attrs.get(AtengWebSocketHandler.ENDPOINT_ID_ATTR)).isEqualTo("screen");
        assertThat(attrs.get(AtengWebSocketHandler.READ_ONLY_ATTR)).isEqualTo(Boolean.TRUE);
        assertThat(attrs.get(AtengWebSocketHandler.AUTH_TYPE_ATTR)).isEqualTo("share_ticket");
    }

    @Test
    @DisplayName("附加端点 maxConnectionsPerUser=0 覆盖全局配额限制，多屏共享同一主体不互踢")
    void testEndpointMaxConnectionsOverridePreventsEviction() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getSession().setMaxConnectionsPerUser(2);

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        for (int i = 1; i <= 5; i++) {
            WebSocketSession ws = mock(WebSocketSession.class);
            when(ws.isOpen()).thenReturn(true);
            Map<String, Object> attrs = new HashMap<>();
            attrs.put(AtengWebSocketHandler.ENDPOINT_ID_ATTR, "screen");
            attrs.put(AtengWebSocketHandler.MAX_CONNECTIONS_OVERRIDE_ATTR, 0);
            RealtimeSession session = RealtimeSession.ofWebSocket(
                    SessionKey.of("screen:lobby", "tv", "tv-" + i), ws, null, attrs);
            assertThat(sessionManager.registerSession(session)).isTrue();
        }
        assertThat(sessionManager.getSessionsByUser("screen:lobby")).hasSize(5);
    }

    @Test
    @DisplayName("独立配额覆写端点会话不计入默认端点配额窗口，反之默认端点超出配额也不误踢覆写端点会话")
    void testDefaultQuotaUnaffectedByOverriddenEndpointSessions() {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getSession().setMaxConnectionsPerUser(1);
        RealtimeProperties.WebSocketEndpointProperties screenProps = new RealtimeProperties.WebSocketEndpointProperties();
        screenProps.setPath("/ws/screen");
        screenProps.setMaxConnectionsPerUser(0);
        properties.getWebsocket().getEndpoints().put("screen", screenProps);

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);

        // 1. 为同一用户注册 2 个免配额约束的 /ws/screen 会话
        for (int i = 0; i < 2; i++) {
            WebSocketSession wsScreen = mock(WebSocketSession.class);
            when(wsScreen.getId()).thenReturn("ws-screen-" + i);
            when(wsScreen.isOpen()).thenReturn(true);
            Map<String, Object> screenAttrs = new HashMap<>();
            screenAttrs.put(AtengWebSocketHandler.ENDPOINT_ID_ATTR, "screen");
            screenAttrs.put(AtengWebSocketHandler.MAX_CONNECTIONS_OVERRIDE_ATTR, 0);
            RealtimeSession s = RealtimeSession.ofWebSocket(SessionKey.of("u-mix", "screen", "s-" + i), wsScreen, null, screenAttrs);
            assertThat(sessionManager.registerSession(s)).isTrue();
        }

        // 2. 注册第 1 个默认端点会话，不应因已存在 2 个 screen 会话而被限额淘汰
        WebSocketSession wsDef1 = mock(WebSocketSession.class);
        when(wsDef1.getId()).thenReturn("ws-def-1");
        when(wsDef1.isOpen()).thenReturn(true);
        Map<String, Object> defAttrs1 = new HashMap<>();
        defAttrs1.put(AtengWebSocketHandler.ENDPOINT_ID_ATTR, "default");
        SessionKey defKey1 = SessionKey.of("u-mix", "pc", "d-1");
        assertThat(sessionManager.registerSession(RealtimeSession.ofWebSocket(defKey1, wsDef1, null, defAttrs1))).isTrue();
        assertThat(sessionManager.getSessionsByUser("u-mix")).hasSize(3);

        // 3. 注册第 2 个默认端点会话时，仅淘汰第 1 个默认端点会话，两个 screen 会话完整保留
        WebSocketSession wsDef2 = mock(WebSocketSession.class);
        when(wsDef2.getId()).thenReturn("ws-def-2");
        when(wsDef2.isOpen()).thenReturn(true);
        Map<String, Object> defAttrs2 = new HashMap<>();
        defAttrs2.put(AtengWebSocketHandler.ENDPOINT_ID_ATTR, "default");
        SessionKey defKey2 = SessionKey.of("u-mix", "pc", "d-2");
        assertThat(sessionManager.registerSession(RealtimeSession.ofWebSocket(defKey2, wsDef2, null, defAttrs2))).isTrue();

        assertThat(sessionManager.getSession(defKey1)).isNull();
        assertThat(sessionManager.getSession(defKey2)).isNotNull();
        assertThat(sessionManager.getSessionsByUser("u-mix")).hasSize(3);
    }
}
