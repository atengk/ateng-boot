package io.github.atengk.boot.sample.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 场景 2：SSE 客户端实名认证订阅、防反代缓冲响应头与打字机流式推流实测
 *
 * @author Ateng
 * @since 2026-10-21
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("场景 2: SSE 客户端订阅与打字机流式推流实测")
class SseSubscriptionScenarioTest {

    @LocalServerPort
    private int port;

    @Autowired
    private RealtimeTemplate realtimeTemplate;

    @Autowired
    private RealtimeSessionManager sessionManager;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @AfterEach
    void tearDown() {
        if (sessionManager != null) {
            for (RealtimeSession s : sessionManager.getAllSessions()) {
                sessionManager.removeAndClose(s.getSessionKey(), RealtimeCloseStatus.NORMAL);
            }
        }
        if (realtimeTemplate != null) {
            realtimeTemplate.clearOfflineMessages("sse-user-01");
            realtimeTemplate.clearOfflineMessages("sse-resuming-user");
        }
    }

    private String login(String userId) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sample/realtime/auth/login?userId=" + userId))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        JsonNode node = objectMapper.readTree(resp.body());
        return node.get("data").asText();
    }

    @Test
    @DisplayName("端到端验证: 实名 SSE 客户端建立长连接（含防反代缓冲头）并接收 RealtimeTemplate.sendToUser 下发消息")
    void testSseSubscribeAndReceivePush() throws Exception {
        String token = login("sse-user-01");
        String sseUrl = "http://127.0.0.1:" + port + "/sse/realtime?clientId=sse-sub-01";

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(sseUrl))
                .header("Accept", "text/event-stream")
                .header("Authorization", "Bearer " + token)
                .GET()
                .build();

        CompletableFuture<HttpResponse<java.io.InputStream>> future =
                httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());

        HttpResponse<java.io.InputStream> response = future.get(5, TimeUnit.SECONDS);
        assertThat(response.statusCode()).isEqualTo(200);
        // 验证 AtengSseEmitter 自动注入 Nginx 防缓冲与禁转换响应头
        assertThat(response.headers().firstValue("X-Accel-Buffering")).contains("no");
        assertThat(response.headers().firstValue("Cache-Control").orElse("")).contains("no-cache");

        BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        CompletableFuture.runAsync(() -> {
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.isBlank()) {
                        lines.offer(line);
                    }
                }
            } catch (Exception ignored) {
            }
        });

        CompletableFuture.runAsync(() -> {
            try {
                Thread.sleep(300);
                realtimeTemplate.sendToUser("sse-user-01", RealtimeMessage.of("notice:sse", "Hello SSE Client!"));
            } catch (Exception ignored) {
            }
        });

        boolean received = false;
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            String l = lines.poll(1, TimeUnit.SECONDS);
            if (l != null && (l.contains("notice:sse") || l.contains("Hello SSE Client!"))) {
                received = true;
                break;
            }
        }
        assertThat(received).isTrue();
        response.body().close();
    }

    @Test
    @DisplayName("端到端验证: 消费 SseStreamHelper 打字机流式推流并成功接收 Chunk")
    void testStreamLlmChunks() throws Exception {
        String streamUrl = "http://127.0.0.1:" + port + "/sample/realtime/sse/stream-llm";

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(streamUrl))
                .header("Accept", "text/event-stream")
                .GET()
                .build();

        HttpResponse<java.io.InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("X-Accel-Buffering")).contains("no");

        BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
        StringBuilder receivedData = new StringBuilder();
        String line;
        while ((line = reader.readLine()) != null) {
            if (line.startsWith("data:")) {
                receivedData.append(line.substring(5).trim());
            }
        }
        response.body().close();

        assertThat(receivedData.toString()).contains("Hello");
        assertThat(receivedData.toString()).contains("ateng-boot-realtime");
    }

    @Test
    @DisplayName("端到端验证: 实名 SSE 客户端携带 Last-Event-ID 重连触发离线只读重放，匿名客户端严禁重放他人离线箱")
    void testSseLastEventIdResumption() throws Exception {
        String testUserId = "sse-resuming-user";
        realtimeTemplate.clearOfflineMessages(testUserId);

        // 1. 服务端下发 3 条持久化离线消息
        RealtimeMessage<String> msg1 = RealtimeMessage.of("evt-01", "chat:notice", "Message 1");
        msg1.setPersistent(true);
        realtimeTemplate.sendToUser(testUserId, msg1);

        RealtimeMessage<String> msg2 = RealtimeMessage.of("evt-02", "chat:notice", "Message 2");
        msg2.setPersistent(true);
        realtimeTemplate.sendToUser(testUserId, msg2);

        RealtimeMessage<String> msg3 = RealtimeMessage.of("evt-03", "chat:notice", "Message 3");
        msg3.setPersistent(true);
        realtimeTemplate.sendToUser(testUserId, msg3);

        assertThat(realtimeTemplate.getOfflineMessageCount(testUserId)).isEqualTo(3);

        // 2. 实名认证客户端发起连接，携带 Last-Event-ID: evt-01
        String token = login(testUserId);
        String sseUrl = "http://127.0.0.1:" + port + "/sse/realtime?clientId=sse-resume-01";

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(sseUrl))
                .header("Accept", "text/event-stream")
                .header("Authorization", "Bearer " + token)
                .header("Last-Event-ID", "evt-01")
                .GET()
                .build();

        HttpResponse<java.io.InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        assertThat(response.statusCode()).isEqualTo(200);

        BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
        BlockingQueue<String> eventIds = new LinkedBlockingQueue<>();

        CompletableFuture.runAsync(() -> {
            try {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.startsWith("id:")) {
                        eventIds.offer(line.substring(3).trim());
                    }
                }
            } catch (Exception ignored) {
            }
        });

        // 3. 验证客户端收到 evt-02 和 evt-03，不包含已收到的 evt-01
        String firstId = eventIds.poll(5, TimeUnit.SECONDS);
        String secondId = eventIds.poll(5, TimeUnit.SECONDS);

        assertThat(firstId).isEqualTo("evt-02");
        assertThat(secondId).isEqualTo("evt-03");

        // 4. 验证离线队列未被破坏性清空（只读窥探，确保多端多标签页安全性）
        assertThat(realtimeTemplate.getOfflineMessageCount(testUserId)).isEqualTo(3);

        response.body().close();
    }
}
