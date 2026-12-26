package io.github.atengk.boot.sample.realtime;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.task.SimpleAsyncTaskExecutor;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 单向 SSE 长连接跨越 heartbeat.idle-timeout 保活防误杀与断连回收实测
 *
 * @author Ateng
 * @since 2026-12-05
 */
@Slf4j
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "ateng.boot.realtime.heartbeat.interval=200ms",
                "ateng.boot.realtime.heartbeat.idle-timeout=400ms"
        }
)
@DisplayName("场景 9: SSE 单向长连接越过 idle-timeout 保活防误杀与断连清理实测")
class SseKeepaliveSurvivalScenarioTest {

    @LocalServerPort
    private int port;

    @Autowired
    private RealtimeTemplate realtimeTemplate;

    @Autowired
    private RealtimeSessionManager sessionManager;

    @Autowired
    private ObjectMapper objectMapper;

    @AfterEach
    void tearDown() {
        if (sessionManager != null) {
            for (RealtimeSession s : sessionManager.getAllSessions()) {
                sessionManager.removeAndClose(s.getSessionKey(), RealtimeCloseStatus.NORMAL);
            }
        }
        try {
            StpUtil.logout("sse-keepalive-user");
        } catch (Throwable ignored) {
        }
    }

    @Test
    @DisplayName("端到端验证: 实名健康 SSE 越过 idle-timeout (400ms) 持续接收 keepalive 与业务推送，断开后被探针清理")
    void testSseSurvivesBeyondIdleTimeoutAndCleansUpAfterClose() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest loginReq = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sample/realtime/auth/login?userId=sse-keepalive-user"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> loginResp = client.send(loginReq, HttpResponse.BodyHandlers.ofString());
        assertThat(loginResp.statusCode()).isEqualTo(200);
        JsonNode loginNode = objectMapper.readTree(loginResp.body());
        String token = loginNode.get("data").asText();

        SessionKey sessionKey = SessionKey.of("sse-keepalive-user", "web", "sse-keepalive-01");
        String sseUrl = "http://127.0.0.1:" + port + "/sse/realtime?clientId=sse-keepalive-01&deviceType=web";

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(sseUrl))
                .header("Accept", "text/event-stream")
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();

        HttpResponse<InputStream> response = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                .get(5, TimeUnit.SECONDS);
        assertThat(response.statusCode()).isEqualTo(200);

        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        AtomicBoolean intentionallyClosed = new AtomicBoolean(false);
        SimpleAsyncTaskExecutor readerExecutor = new SimpleAsyncTaskExecutor("sse-test-reader-");

        try (InputStream body = response.body();
             BufferedReader reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            readerExecutor.execute(() -> {
                try {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (!line.isBlank()) {
                            lines.offer(line);
                        }
                    }
                } catch (IOException e) {
                    if (!intentionallyClosed.get()) {
                        log.debug("[Test] SSE 读取流结束或中断: {}", e.getMessage());
                    }
                }
            });

            // 等待超过 idle-timeout (400ms)，确保 GhostConnectionDetector 已多次执行
            Thread.sleep(750);

            // 会话仍在线且可正常接收业务消息
            assertThat(realtimeTemplate.isSessionOnline(sessionKey)).isTrue();
            realtimeTemplate.sendToUser("sse-keepalive-user",
                    RealtimeMessage.of("notice:system", "System maintenance window reminder"));

            boolean receivedKeepalive = false;
            boolean receivedBusinessMsg = false;
            long deadline = System.currentTimeMillis() + 5000;
            while (System.currentTimeMillis() < deadline && (!receivedKeepalive || !receivedBusinessMsg)) {
                String line = lines.poll(500, TimeUnit.MILLISECONDS);
                if (line == null) {
                    continue;
                }
                if (line.contains(":keepalive")) {
                    receivedKeepalive = true;
                }
                if (line.contains("System maintenance window reminder") || line.contains("notice:system")) {
                    receivedBusinessMsg = true;
                }
            }
            assertThat(receivedKeepalive).isTrue();
            assertThat(receivedBusinessMsg).isTrue();

            intentionallyClosed.set(true);
        }

        // 客户端流关闭后，等待调度周期验证会话被及时清理
        boolean removed = false;
        long cleanupDeadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < cleanupDeadline) {
            if (!realtimeTemplate.isSessionOnline(sessionKey)) {
                removed = true;
                break;
            }
            Thread.sleep(100);
        }
        assertThat(removed).isTrue();
    }
}
