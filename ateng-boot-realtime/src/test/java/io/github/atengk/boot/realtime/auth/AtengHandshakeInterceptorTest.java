package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.enums.SubprotocolEchoMode;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.socket.WebSocketHandler;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * WebSocket 原生握手拦截器单元测试
 *
 * @author Ateng
 * @since 2026-10-21
 */
@DisplayName("AtengHandshakeInterceptor 握手安全拦截器测试")
class AtengHandshakeInterceptorTest {

    private final WebSocketHandler wsHandler = mock(WebSocketHandler.class);

    private RealtimeAuthHandshakeProvider mockAuthProvider() {
        RealtimeAuthHandshakeProvider provider = mock(RealtimeAuthHandshakeProvider.class);
        when(provider.supports(any(RealtimeHandshakeContext.class), any())).thenReturn(true);
        when(provider.authenticate(any(RealtimeHandshakeContext.class), any())).thenCallRealMethod();
        return provider;
    }

    @Test
    @DisplayName("Query 参数 Token 提取与鉴权成功")
    void testQueryTokenSuccess() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate(eq("token-query"), any())).thenReturn(RealtimeAuthPayload.of("user-query", "pc", 100L));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(properties, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime?token=token-query&clientId=c-001&deviceType=pc"));
        when(request.getHeaders()).thenReturn(new HttpHeaders());

        ServerHttpResponse response = mock(ServerHttpResponse.class);
        when(response.getHeaders()).thenReturn(new HttpHeaders());

        Map<String, Object> attributes = new HashMap<>();
        boolean pass = interceptor.beforeHandshake(request, response, wsHandler, attributes);

        assertThat(pass).isTrue();
        SessionKey key = (SessionKey) attributes.get(AtengWebSocketHandler.SESSION_KEY_ATTR);
        assertThat(key).isNotNull();
        assertThat(key.getUserId()).isEqualTo("user-query");
        assertThat(key.getClientId()).isEqualTo("c-001");
        assertThat(key.getDeviceType()).isEqualTo("pc");
        assertThat(attributes.get(AtengWebSocketHandler.TENANT_ID_ATTR)).isEqualTo(100L);
    }

    @Test
    @DisplayName("Header 请求头 (Authorization: Bearer xxx) Token 提取")
    void testHeaderTokenSuccess() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate(eq("token-bearer-xyz"), any())).thenReturn(RealtimeAuthPayload.of("user-bearer", "mobile", 200L));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(properties, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer token-bearer-xyz");

        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime"));
        when(request.getHeaders()).thenReturn(headers);

        ServerHttpResponse response = mock(ServerHttpResponse.class);
        when(response.getHeaders()).thenReturn(new HttpHeaders());

        Map<String, Object> attributes = new HashMap<>();
        boolean pass = interceptor.beforeHandshake(request, response, wsHandler, attributes);

        assertThat(pass).isTrue();
        SessionKey key = (SessionKey) attributes.get(AtengWebSocketHandler.SESSION_KEY_ATTR);
        assertThat(key).isNotNull();
        assertThat(key.getUserId()).isEqualTo("user-bearer");
    }

    @Test
    @DisplayName("Cookie (satoken) 凭据提取")
    void testCookieTokenSuccess() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate(eq("token-cookie-123"), any())).thenReturn(RealtimeAuthPayload.of("user-cookie", "web", 300L));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(properties, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpServletRequest servletRequest = mock(HttpServletRequest.class);
        when(servletRequest.getCookies()).thenReturn(new Cookie[]{new Cookie("satoken", "token-cookie-123")});

        ServletServerHttpRequest request = mock(ServletServerHttpRequest.class);
        when(request.getServletRequest()).thenReturn(servletRequest);
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime"));
        when(request.getHeaders()).thenReturn(new HttpHeaders());

        ServerHttpResponse response = mock(ServerHttpResponse.class);
        when(response.getHeaders()).thenReturn(new HttpHeaders());

        Map<String, Object> attributes = new HashMap<>();
        boolean pass = interceptor.beforeHandshake(request, response, wsHandler, attributes);

        assertThat(pass).isTrue();
        SessionKey key = (SessionKey) attributes.get(AtengWebSocketHandler.SESSION_KEY_ATTR);
        assertThat(key).isNotNull();
        assertThat(key.getUserId()).isEqualTo("user-cookie");
    }

    @Test
    @DisplayName("优先级验证：Query 优先于 Header，Header 优先于 Cookie")
    void testExtractionPrecedence() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate(eq("token-from-query"), any())).thenReturn(RealtimeAuthPayload.of("winner-query"));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(properties, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpServletRequest servletRequest = mock(HttpServletRequest.class);
        when(servletRequest.getCookies()).thenReturn(new Cookie[]{new Cookie("satoken", "token-from-cookie")});

        ServletServerHttpRequest request = mock(ServletServerHttpRequest.class);
        when(request.getServletRequest()).thenReturn(servletRequest);
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime?token=token-from-query"));
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer token-from-header");
        when(request.getHeaders()).thenReturn(headers);

        ServerHttpResponse response = mock(ServerHttpResponse.class);
        when(response.getHeaders()).thenReturn(new HttpHeaders());

        Map<String, Object> attributes = new HashMap<>();
        boolean pass = interceptor.beforeHandshake(request, response, wsHandler, attributes);

        assertThat(pass).isTrue();
        verify(authProvider, times(1)).authenticate(eq("token-from-query"), any());
        verify(authProvider, never()).authenticate(eq("token-from-header"), any());
        verify(authProvider, never()).authenticate(eq("token-from-cookie"), any());
    }

    @Test
    @DisplayName("Sec-WebSocket-Protocol 默认 WHITELIST 清洗回执与 LEGACY 显式回退模式")
    void testSecWebSocketProtocolEcho() throws Exception {
        // 1. 默认 WHITELIST 模式：不在白名单 [bearer, realtime.v1] 内的子协议不回写
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setAllowAnonymous(true);
        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(
                properties, new StaticListableBeanFactory().getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpHeaders reqHeaders = new HttpHeaders();
        reqHeaders.put("Sec-WebSocket-Protocol", List.of("custom-proto-v1, auth-token-xxx"));

        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime"));
        when(request.getHeaders()).thenReturn(reqHeaders);

        HttpHeaders respHeaders = new HttpHeaders();
        ServerHttpResponse response = mock(ServerHttpResponse.class);
        when(response.getHeaders()).thenReturn(respHeaders);

        boolean pass = interceptor.beforeHandshake(request, response, wsHandler, new HashMap<>());

        assertThat(pass).isTrue();
        assertThat(respHeaders.getFirst("Sec-WebSocket-Protocol")).isNull();

        // 2. WHITELIST 命中 realtime.v1 时回写白名单子协议
        HttpHeaders allowedReqHeaders = new HttpHeaders();
        allowedReqHeaders.put("Sec-WebSocket-Protocol", List.of("custom-proto-v1, realtime.v1"));
        ServerHttpRequest allowedRequest = mock(ServerHttpRequest.class);
        when(allowedRequest.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime"));
        when(allowedRequest.getHeaders()).thenReturn(allowedReqHeaders);
        HttpHeaders allowedRespHeaders = new HttpHeaders();
        ServerHttpResponse allowedResp = mock(ServerHttpResponse.class);
        when(allowedResp.getHeaders()).thenReturn(allowedRespHeaders);

        assertThat(interceptor.beforeHandshake(allowedRequest, allowedResp, wsHandler, new HashMap<>())).isTrue();
        assertThat(allowedRespHeaders.getFirst("Sec-WebSocket-Protocol")).isEqualTo("realtime.v1");

        // 3. 显式配置 LEGACY 模式：鉴权通过后兼容回写首个子协议
        RealtimeProperties legacyProps = new RealtimeProperties();
        legacyProps.getAuth().setAllowAnonymous(true);
        legacyProps.getWebsocket().getSubprotocol().setEchoMode(SubprotocolEchoMode.LEGACY);
        AtengHandshakeInterceptor legacyInterceptor = new AtengHandshakeInterceptor(
                legacyProps, new StaticListableBeanFactory().getBeanProvider(RealtimeAuthHandshakeProvider.class));
        HttpHeaders legacyRespHeaders = new HttpHeaders();
        ServerHttpResponse legacyResp = mock(ServerHttpResponse.class);
        when(legacyResp.getHeaders()).thenReturn(legacyRespHeaders);

        assertThat(legacyInterceptor.beforeHandshake(request, legacyResp, wsHandler, new HashMap<>())).isTrue();
        assertThat(legacyRespHeaders.getFirst("Sec-WebSocket-Protocol")).isEqualTo("custom-proto-v1");
    }

    @Test
    @DisplayName("Sec-WebSocket-Protocol 绝不反射原始 Token、鉴权失败绝不回写，且支持 NONE 与端点级覆盖")
    void testSecWebSocketProtocolSanitizationModesAndEndpointOverride() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        props.getWebsocket().getSubprotocol().setAllowedProtocols(List.of("bearer", "realtime.v1", "secret-tok-123"));

        RealtimeProperties.WebSocketEndpointProperties noneEndpoint = new RealtimeProperties.WebSocketEndpointProperties();
        noneEndpoint.setPath("/ws/none");
        RealtimeProperties.SubprotocolProperties noneSub = new RealtimeProperties.SubprotocolProperties();
        noneSub.setEchoMode(SubprotocolEchoMode.NONE);
        noneEndpoint.setSubprotocol(noneSub);
        props.getWebsocket().getEndpoints().put("none", noneEndpoint);

        RealtimeAuthHandshakeProvider provider = mock(RealtimeAuthHandshakeProvider.class);
        when(provider.supports(any(RealtimeHandshakeContext.class), any())).thenReturn(true);
        when(provider.supports(any(ServerHttpRequest.class), any())).thenCallRealMethod();
        when(provider.authenticate(any(RealtimeHandshakeContext.class), eq("secret-tok-123")))
                .thenReturn(RealtimeAuthPayload.of("u-sub", "pc", 1L));
        when(provider.authenticate(any(RealtimeHandshakeContext.class), eq("bad-tok"))).thenReturn(null);
        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("provider", provider);

        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(
                props, bf.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        // 1. Token 本身即使误入白名单也不回显，自动跳过 Token 选用安全白名单项 realtime.v1
        HttpHeaders tokHeaders = new HttpHeaders();
        tokHeaders.put("Sec-WebSocket-Protocol", List.of("secret-tok-123, realtime.v1"));
        ServerHttpRequest tokReq = mock(ServerHttpRequest.class);
        when(tokReq.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime?token=secret-tok-123"));
        when(tokReq.getHeaders()).thenReturn(tokHeaders);
        HttpHeaders tokRespHeaders = new HttpHeaders();
        ServerHttpResponse tokResp = mock(ServerHttpResponse.class);
        when(tokResp.getHeaders()).thenReturn(tokRespHeaders);

        assertThat(interceptor.beforeHandshake(tokReq, tokResp, wsHandler, new HashMap<>())).isTrue();
        assertThat(tokRespHeaders.getFirst("Sec-WebSocket-Protocol")).isEqualTo("realtime.v1");

        // 2. 鉴权失败绝不回写 Sec-WebSocket-Protocol
        HttpHeaders badHeaders = new HttpHeaders();
        badHeaders.put("Sec-WebSocket-Protocol", List.of("bearer, realtime.v1"));
        ServerHttpRequest badReq = mock(ServerHttpRequest.class);
        when(badReq.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime?token=bad-tok"));
        when(badReq.getHeaders()).thenReturn(badHeaders);
        HttpHeaders badRespHeaders = new HttpHeaders();
        ServerHttpResponse badResp = mock(ServerHttpResponse.class);
        when(badResp.getHeaders()).thenReturn(badRespHeaders);

        assertThat(interceptor.beforeHandshake(badReq, badResp, wsHandler, new HashMap<>())).isFalse();
        assertThat(badRespHeaders.getFirst("Sec-WebSocket-Protocol")).isNull();

        // 3. 端点覆盖 EchoMode=NONE 时禁止回写
        HttpHeaders noneHeaders = new HttpHeaders();
        noneHeaders.put("Sec-WebSocket-Protocol", List.of("bearer, realtime.v1"));
        ServerHttpRequest noneReq = mock(ServerHttpRequest.class);
        when(noneReq.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/none?token=secret-tok-123"));
        when(noneReq.getHeaders()).thenReturn(noneHeaders);
        HttpHeaders noneRespHeaders = new HttpHeaders();
        ServerHttpResponse noneResp = mock(ServerHttpResponse.class);
        when(noneResp.getHeaders()).thenReturn(noneRespHeaders);

        assertThat(interceptor.beforeHandshake(noneReq, noneResp, wsHandler, new HashMap<>())).isTrue();
        assertThat(noneRespHeaders.getFirst("Sec-WebSocket-Protocol")).isNull();
    }

    @Test
    @DisplayName("Token 无效鉴权失败返回 401 拒绝握手")
    void testAuthFailedRejection() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate(eq("bad-token"), any())).thenReturn(null);

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(properties, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime?token=bad-token"));
        when(request.getHeaders()).thenReturn(new HttpHeaders());

        ServerHttpResponse response = mock(ServerHttpResponse.class);
        when(response.getHeaders()).thenReturn(new HttpHeaders());

        boolean pass = interceptor.beforeHandshake(request, response, wsHandler, new HashMap<>());

        assertThat(pass).isFalse();
        verify(response, times(1)).setStatusCode(HttpStatus.UNAUTHORIZED);
    }

    @Test
    @DisplayName("未传 Token 时匿名配置开闭分支判定")
    void testAnonymousSwitch() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(properties, new StaticListableBeanFactory().getBeanProvider(RealtimeAuthHandshakeProvider.class));

        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime"));
        when(request.getHeaders()).thenReturn(new HttpHeaders());

        ServerHttpResponse response = mock(ServerHttpResponse.class);
        when(response.getHeaders()).thenReturn(new HttpHeaders());

        // 默认 allowAnonymous = false -> 拒绝 401
        boolean passRejected = interceptor.beforeHandshake(request, response, wsHandler, new HashMap<>());
        assertThat(passRejected).isFalse();
        verify(response, times(1)).setStatusCode(HttpStatus.UNAUTHORIZED);

        // 设置 allowAnonymous = true -> 放行并注入匿名 SessionKey
        properties.getAuth().setAllowAnonymous(true);
        Map<String, Object> attributes = new HashMap<>();
        boolean passAllowed = interceptor.beforeHandshake(request, response, wsHandler, attributes);
        assertThat(passAllowed).isTrue();
        SessionKey key = (SessionKey) attributes.get(AtengWebSocketHandler.SESSION_KEY_ATTR);
        assertThat(key).isNotNull();
        assertThat(key.isAnonymous()).isTrue();
    }

    @Test
    @DisplayName("自定义 HeaderName 与 TokenPrefix 凭据提取成功")
    void testCustomHeaderAndPrefixWebSocketHandshake() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setHeaderName("X-Api-Key");
        properties.getAuth().setTokenPrefix("Token ");

        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate(eq("custom-api-token"), any())).thenReturn(RealtimeAuthPayload.of("user-custom", "pc", 333L));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(properties, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpHeaders headers = new HttpHeaders();
        headers.set("X-Api-Key", "Token custom-api-token");

        ServerHttpRequest request = mock(ServerHttpRequest.class);
        when(request.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime"));
        when(request.getHeaders()).thenReturn(headers);

        ServerHttpResponse response = mock(ServerHttpResponse.class);
        when(response.getHeaders()).thenReturn(new HttpHeaders());

        Map<String, Object> attributes = new HashMap<>();
        boolean pass = interceptor.beforeHandshake(request, response, wsHandler, attributes);

        assertThat(pass).isTrue();
        SessionKey key = (SessionKey) attributes.get(AtengWebSocketHandler.SESSION_KEY_ATTR);
        assertThat(key).isNotNull();
        assertThat(key.getUserId()).isEqualTo("user-custom");
    }

    @Test
    @DisplayName("配置 auth.token-name 时三阶优先提取且 Cookie 不串读默认 satoken")
    void testCustomTokenNameInWebSocketHandshake() throws Exception {
        RealtimeProperties properties = new RealtimeProperties();
        properties.getAuth().setTokenName("X-Admin-Token");

        RealtimeAuthHandshakeProvider authProvider = mockAuthProvider();
        when(authProvider.authenticate(eq("admin-ws-token"), any())).thenReturn(RealtimeAuthPayload.of("admin-1", "pc", 10L));

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("authProvider", authProvider);

        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(
                properties,
                beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class),
                null,
                beanFactory.getBeanProvider(RealtimeTokenExtractor.class));

        // Cookie 中仅携带旧 satoken，不应串读，应返回 401
        HttpServletRequest cookieOnlyServletReq = mock(HttpServletRequest.class);
        when(cookieOnlyServletReq.getCookies()).thenReturn(new Cookie[]{new Cookie("satoken", "other-token")});
        ServletServerHttpRequest cookieOnlyReq = mock(ServletServerHttpRequest.class);
        when(cookieOnlyReq.getServletRequest()).thenReturn(cookieOnlyServletReq);
        when(cookieOnlyReq.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime"));
        when(cookieOnlyReq.getHeaders()).thenReturn(new HttpHeaders());

        ServerHttpResponse rejectResponse = mock(ServerHttpResponse.class);
        when(rejectResponse.getHeaders()).thenReturn(new HttpHeaders());
        assertThat(interceptor.beforeHandshake(cookieOnlyReq, rejectResponse, wsHandler, new HashMap<>())).isFalse();
        verify(rejectResponse).setStatusCode(HttpStatus.UNAUTHORIZED);

        // Header 携带 X-Admin-Token 优先于 Authorization 命中并鉴权通过
        HttpHeaders headers = new HttpHeaders();
        headers.set("Authorization", "Bearer fallback-token");
        headers.set("X-Admin-Token", "admin-ws-token");
        ServerHttpRequest validReq = mock(ServerHttpRequest.class);
        when(validReq.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime"));
        when(validReq.getHeaders()).thenReturn(headers);

        ServerHttpResponse okResponse = mock(ServerHttpResponse.class);
        when(okResponse.getHeaders()).thenReturn(new HttpHeaders());
        Map<String, Object> attrs = new HashMap<>();
        assertThat(interceptor.beforeHandshake(validReq, okResponse, wsHandler, attrs)).isTrue();
        SessionKey key = (SessionKey) attrs.get(AtengWebSocketHandler.SESSION_KEY_ATTR);
        assertThat(key.getUserId()).isEqualTo("admin-1");
    }
}
