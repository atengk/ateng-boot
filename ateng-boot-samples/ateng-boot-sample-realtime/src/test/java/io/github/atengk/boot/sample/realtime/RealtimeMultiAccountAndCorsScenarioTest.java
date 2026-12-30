package io.github.atengk.boot.sample.realtime;

import cn.dev33.satoken.SaManager;
import cn.dev33.satoken.listener.SaTokenEventCenter;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.satoken.RealtimeSaTokenListener;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 场景 8：多账号 loginType / 自定义 tokenName 鉴权、复合 loginId 租户强退及统一 CORS 防呆实测
 *
 * @author Ateng
 * @since 2026-12-02
 */
@SpringBootTest(
        classes = {SampleRealtimeApplication.class, RealtimeMultiAccountAndCorsScenarioTest.MultiAccountConfig.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "ateng.boot.realtime.auth.allow-anonymous=false",
                "ateng.boot.realtime.auth.login-type=admin",
                "ateng.boot.realtime.auth.token-name=X-Admin-Token",
                "ateng.boot.realtime.cors.allowed-origins[0]=https://*.example.com",
                "ateng.boot.realtime.cors.allow-credentials=true",
                "ateng.boot.redis.enabled=false",
                "ateng.boot.realtime.cluster-mode=standalone"
        }
)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@DisplayName("场景 8: 多账号 loginType / 自定义 tokenName / 复合 loginId 强退与统一 CORS 端到端实测")
class RealtimeMultiAccountAndCorsScenarioTest {

    @LocalServerPort
    private int port;

    @Autowired
    private RealtimeTemplate realtimeTemplate;

    @Autowired
    private RealtimeSessionManager sessionManager;

    @Autowired
    private RealtimeSaTokenListener realtimeSaTokenListener;

    @Autowired
    private ObjectMapper objectMapper;

    private static volatile RealtimeSaTokenListener contextListener;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeEach
    void captureContextListener() {
        contextListener = realtimeSaTokenListener;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class MultiAccountConfig {

        @Bean
        @Primary
        public StpLogic defaultLoginStpLogic() {
            return StpUtil.getStpLogic();
        }

        @Bean
        public StpLogic adminStpLogic() {
            return new StpLogic("admin") {
                @Override
                public String splicingKeyTokenName() {
                    return "X-Admin-Token";
                }
            };
        }
    }

    @AfterEach
    void tearDown() {
        if (sessionManager != null) {
            for (RealtimeSession s : sessionManager.getAllSessions()) {
                sessionManager.removeAndClose(s.getSessionKey(), RealtimeCloseStatus.NORMAL);
            }
        }
        try {
            StpUtil.logout("100_admin01");
            StpLogic adminLogic = SaManager.getStpLogic("admin", false);
            if (adminLogic != null) {
                adminLogic.logout("100_admin01");
                adminLogic.logout("200_admin01");
            }
        } catch (Throwable ignored) {
        }
    }

    @AfterAll
    static void afterAllCleanup() {
        if (SaManager.stpLogicMap != null) {
            SaManager.stpLogicMap.remove("admin");
        }
        if (contextListener != null) {
            SaTokenEventCenter.removeListener(contextListener);
            contextListener = null;
        }
    }

    private String login(String userId, Long tenantId, String loginType) throws Exception {
        StringBuilder url = new StringBuilder("http://127.0.0.1:")
                .append(port)
                .append("/sample/realtime/auth/login?userId=")
                .append(userId);
        if (tenantId != null) {
            url.append("&tenantId=").append(tenantId);
        }
        if (loginType != null) {
            url.append("&loginType=").append(loginType);
        }
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url.toString()))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        JsonNode node = objectMapper.readTree(resp.body());
        return node.get("data").asText();
    }

    @Test
    @DisplayName("自定义 loginType=admin 与 token-name=X-Admin-Token 精准鉴权并拒绝其他 loginType 令牌")
    void testMultiAccountTokenExtractionAndCrossDomainRejection() throws Exception {
        String adminToken = login("admin01", 100L, "admin");
        String defaultUserToken = login("admin01", 100L, "login");
        assertThat(adminToken).isNotBlank();
        assertThat(defaultUserToken).isNotBlank();
        assertThat(realtimeSaTokenListener).isNotNull();

        // 1. WebSocket 使用 Header: X-Admin-Token 握手成功
        StandardWebSocketClient wsClient = new StandardWebSocketClient();
        ScenarioWsHandler wsHandler = new ScenarioWsHandler();
        WebSocketHttpHeaders adminHeaders = new WebSocketHttpHeaders();
        adminHeaders.set("X-Admin-Token", adminToken);
        wsClient.execute(wsHandler, adminHeaders,
                URI.create("ws://127.0.0.1:" + port + "/ws/realtime?clientId=ws-admin-h&deviceType=WEB"));

        WebSocketSession adminWs = wsHandler.awaitConnect(5, TimeUnit.SECONDS);
        assertThat(adminWs.isOpen()).isTrue();
        RealtimeSession wsSession = awaitSession(SessionKey.of("admin01", "WEB", "ws-admin-h"));
        assertThat(wsSession).isNotNull();
        assertThat(wsSession.getTenantId()).isEqualTo(100L);

        // 2. SSE 使用 Cookie: X-Admin-Token 建连成功
        HttpRequest sseOkReq = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sse/realtime?clientId=sse-admin-c"))
                .header("Accept", "text/event-stream")
                .header("Cookie", "X-Admin-Token=" + adminToken)
                .GET()
                .build();
        CompletableFuture<HttpResponse<InputStream>> sseFuture =
                httpClient.sendAsync(sseOkReq, HttpResponse.BodyHandlers.ofInputStream());
        HttpResponse<InputStream> sseResp = sseFuture.get(5, TimeUnit.SECONDS);
        assertThat(sseResp.statusCode()).isEqualTo(200);
        sseResp.body().close();

        // 3. 默认体系 ("login") 令牌通过 Header: X-Admin-Token 或 Cookie: satoken 均被 401 拒绝
        HttpURLConnection wsRejectConn = openWsHandshake(port, "X-Admin-Token", defaultUserToken);
        assertThat(wsRejectConn.getResponseCode()).isEqualTo(401);

        HttpRequest sseRejectByHeader = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sse/realtime?clientId=sse-bad-h"))
                .header("Accept", "text/event-stream")
                .header("X-Admin-Token", defaultUserToken)
                .GET()
                .build();
        assertThat(httpClient.send(sseRejectByHeader, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);

        HttpRequest sseRejectByCookie = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sse/realtime?clientId=sse-bad-c"))
                .header("Accept", "text/event-stream")
                .header("Cookie", "satoken=" + defaultUserToken)
                .GET()
                .build();
        assertThat(httpClient.send(sseRejectByCookie, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);

        adminWs.close();
    }

    @Test
    @DisplayName("非匿名模式下 SSE 禁止 ?userId= 跳过鉴权且拒绝冲突 ?userId=/?tenantId= 越权绑定")
    void testSseNonAnonymousRejectsQueryBypassAndSpoofing() throws Exception {
        String adminToken = login("admin01", 100L, "admin");

        // 1. 无 Token 仅传 ?userId=admin01&tenantId=100 -> 401
        HttpRequest noTokenReq = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sse/realtime?userId=admin01&tenantId=100&clientId=sse-bypass"))
                .header("Accept", "text/event-stream")
                .GET()
                .build();
        assertThat(httpClient.send(noTokenReq, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(401);

        // 2. 携带有效 Token 但拼接冲突 ?userId=victim -> 403
        HttpRequest spoofUserReq = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sse/realtime?userId=victim&clientId=sse-spoof-u"))
                .header("Accept", "text/event-stream")
                .header("X-Admin-Token", adminToken)
                .GET()
                .build();
        assertThat(httpClient.send(spoofUserReq, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);

        // 3. 携带有效 Token 但拼接冲突 ?tenantId=999 -> 403
        HttpRequest spoofTenantReq = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sse/realtime?tenantId=999&clientId=sse-spoof-t"))
                .header("Accept", "text/event-stream")
                .header("X-Admin-Token", adminToken)
                .GET()
                .build();
        assertThat(httpClient.send(spoofTenantReq, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(403);

        // 4. 携带有效 Token 且传入一致的 ?userId=admin01&tenantId=100 -> 200 且会话绑定到 Token 身份
        HttpRequest matchReq = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sse/realtime?userId=admin01&tenantId=100&clientId=sse-match-ok"))
                .header("Accept", "text/event-stream")
                .header("X-Admin-Token", adminToken)
                .GET()
                .build();
        CompletableFuture<HttpResponse<InputStream>> okFuture =
                httpClient.sendAsync(matchReq, HttpResponse.BodyHandlers.ofInputStream());
        HttpResponse<InputStream> okResp = okFuture.get(5, TimeUnit.SECONDS);
        try (InputStream sseBody = okResp.body()) {
            assertThat(okResp.statusCode()).isEqualTo(200);
            RealtimeSession sseSession = awaitSession(SessionKey.of("admin01", "DEF", "sse-match-ok"));
            assertThat(sseSession).isNotNull();
            assertThat(sseSession.getTenantId()).isEqualTo(100L);
        }
    }

    @Test
    @DisplayName("非目标 loginType 注销不误伤，目标体系复合 loginId 强退仅切断对应租户连接")
    void testCrossLoginTypeNonInterferenceAndTenantScopedKickout() throws Exception {
        String tokenAdmin100 = login("admin01", 100L, "admin");
        String tokenAdmin200 = login("admin01", 200L, "admin");
        login("admin01", 100L, "login");

        StandardWebSocketClient wsClient = new StandardWebSocketClient();
        ScenarioWsHandler handler100 = new ScenarioWsHandler();
        ScenarioWsHandler handler200 = new ScenarioWsHandler();

        WebSocketHttpHeaders h100 = new WebSocketHttpHeaders();
        h100.set("X-Admin-Token", tokenAdmin100);
        wsClient.execute(handler100, h100,
                URI.create("ws://127.0.0.1:" + port + "/ws/realtime?clientId=c-100&deviceType=WEB"));

        WebSocketHttpHeaders h200 = new WebSocketHttpHeaders();
        h200.set("X-Admin-Token", tokenAdmin200);
        wsClient.execute(handler200, h200,
                URI.create("ws://127.0.0.1:" + port + "/ws/realtime?clientId=c-200&deviceType=WEB"));

        WebSocketSession ws100 = handler100.awaitConnect(5, TimeUnit.SECONDS);
        WebSocketSession ws200 = handler200.awaitConnect(5, TimeUnit.SECONDS);
        SessionKey key100 = SessionKey.of("admin01", "WEB", "c-100");
        SessionKey key200 = SessionKey.of("admin01", "WEB", "c-200");
        assertThat(awaitSession(key100)).isNotNull();
        assertThat(awaitSession(key200)).isNotNull();

        // 1. 默认 "login" 体系的 100_admin01 注销 -> 不误伤 admin 域的长连接
        StpUtil.logout("100_admin01");
        assertThat(realtimeTemplate.getSession(key100)).isNotNull();
        assertThat(ws100.isOpen()).isTrue();

        // 2. admin 体系的 100_admin01 被踢 -> 仅关闭租户 100 连接 (4002)，保留租户 200 同 userId 连接
        HttpRequest kickAdmin100 = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sample/realtime/auth/kickout?userId=admin01&tenantId=100&loginType=admin"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        assertThat(httpClient.send(kickAdmin100, HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(200);

        CloseStatus closeStatus = handler100.awaitClose(5, TimeUnit.SECONDS);
        assertThat(closeStatus.getCode()).isEqualTo(RealtimeCloseStatus.USER_KICKED_OUT.getCode());
        assertThat(realtimeTemplate.getSession(key100)).isNull();
        assertThat(realtimeTemplate.getSession(key200)).isNotNull();
        assertThat(ws200.isOpen()).isTrue();

        ws200.close();
    }

    @Test
    @DisplayName("SSE CORS 预检统一遵循 allowed-origins 与 allow-credentials=true 配置")
    void testSseCorsPreflight() throws Exception {
        // 1. 受限子域 https://ops.example.com 预检放行并允许携带凭证
        HttpRequest allowedPreflight = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sse/realtime"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "https://ops.example.com")
                .header("Access-Control-Request-Method", "GET")
                .build();
        HttpResponse<Void> okResp = httpClient.send(allowedPreflight, HttpResponse.BodyHandlers.discarding());
        assertThat(okResp.statusCode()).isEqualTo(200);
        assertThat(okResp.headers().firstValue("Access-Control-Allow-Origin")).contains("https://ops.example.com");
        assertThat(okResp.headers().firstValue("Access-Control-Allow-Credentials")).contains("true");

        // 2. 非白名单域 https://evil.com 预检被拒
        HttpRequest deniedPreflight = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sse/realtime"))
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .header("Origin", "https://evil.com")
                .header("Access-Control-Request-Method", "GET")
                .build();
        HttpResponse<Void> deniedResp = httpClient.send(deniedPreflight, HttpResponse.BodyHandlers.discarding());
        assertThat(deniedResp.statusCode()).isEqualTo(403);
        assertThat(deniedResp.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }

    private HttpURLConnection openWsHandshake(int targetPort, String headerName, String headerVal) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URI("http://127.0.0.1:" + targetPort + "/ws/realtime").toURL().openConnection();
        conn.setRequestMethod("GET");
        conn.setRequestProperty("Upgrade", "websocket");
        conn.setRequestProperty("Connection", "Upgrade");
        conn.setRequestProperty("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==");
        conn.setRequestProperty("Sec-WebSocket-Version", "13");
        conn.setRequestProperty(headerName, headerVal);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        return conn;
    }

    private RealtimeSession awaitSession(SessionKey key) throws InterruptedException {
        for (int i = 0; i < 20; i++) {
            RealtimeSession session = realtimeTemplate.getSession(key);
            if (session != null) {
                return session;
            }
            Thread.sleep(50);
        }
        return null;
    }

    static class ScenarioWsHandler extends TextWebSocketHandler {
        private final CompletableFuture<WebSocketSession> connectFuture = new CompletableFuture<>();
        private final CompletableFuture<CloseStatus> closeFuture = new CompletableFuture<>();

        @Override
        public void afterConnectionEstablished(WebSocketSession session) {
            connectFuture.complete(session);
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closeFuture.complete(status);
        }

        @Override
        public void handleTransportError(WebSocketSession session, Throwable exception) {
            connectFuture.completeExceptionally(exception);
        }

        public WebSocketSession awaitConnect(long timeout, TimeUnit unit) throws Exception {
            return connectFuture.get(timeout, unit);
        }

        public CloseStatus awaitClose(long timeout, TimeUnit unit) throws Exception {
            return closeFuture.get(timeout, unit);
        }
    }
}
