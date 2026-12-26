package io.github.atengk.boot.sample.realtime;

import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.enums.CoalesceMode;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.sample.realtime.dto.IssueScreenShareTicketRequest;
import io.github.atengk.boot.sample.realtime.dto.IssueWsTicketRequest;
import io.github.atengk.boot.sample.realtime.dto.PushGroupCoalescedRequest;
import io.github.atengk.boot.sample.realtime.dto.PushGroupMessageRequest;
import io.github.atengk.boot.sample.realtime.vo.TicketIssueVo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 场景 9：多端点隔离、一次性票据、子协议清洗、群组订阅鉴权、只读防护与高频推流端到端实测
 *
 * @author Ateng
 * @since 2026-12-09
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@DisplayName("场景 9: 多端点隔离、短票据、自订阅与合流推流端到端实测")
class RealtimeMultiEndpointAndCoalesceScenarioTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private RealtimeSessionManager sessionManager;

    @AfterEach
    void cleanupTestTokens() {
        try {
            StpUtil.logout("500_u-ticket-e2e");
            StpUtil.logout("600_screen-owner");
        } catch (Throwable ignored) {
        }
    }

    @Test
    @DisplayName("端到端: 登录换取一次性 rtkt_ 票据建连、重放阻断、子协议白名单协商与 Zero-Servlet 权限检查")
    void testOneTimeTicketSubprotocolAndContextInspection() throws Exception {
        // 1. Sa-Token HTTP 登录拿主令牌
        ResponseEntity<Result<String>> loginResp = restTemplate.exchange(
                "/sample/realtime/auth/login?userId=u-ticket-e2e&tenantId=500",
                HttpMethod.POST,
                null,
                new ParameterizedTypeReference<>() {
                });
        assertThat(loginResp.getBody()).isNotNull();
        String saToken = loginResp.getBody().getData();
        assertThat(saToken).isNotBlank();

        // 2. 携带 satoken 兑换绑定 default 端点且含 scopes 的一次性 rtkt_ 票据
        HttpHeaders authHeaders = new HttpHeaders();
        authHeaders.set("satoken", saToken);
        authHeaders.setContentType(MediaType.APPLICATION_JSON);
        IssueWsTicketRequest ticketReq = IssueWsTicketRequest.builder()
                .endpointId("default")
                .scopes(Set.of("screen:view", "order:inspect"))
                .ttlSeconds(30L)
                .build();
        ResponseEntity<Result<TicketIssueVo>> ticketResp = restTemplate.exchange(
                "/sample/realtime/ticket/ws",
                HttpMethod.POST,
                new HttpEntity<>(ticketReq, authHeaders),
                new ParameterizedTypeReference<>() {
                });
        assertThat(ticketResp.getBody()).isNotNull();
        TicketIssueVo ticketVo = ticketResp.getBody().getData();
        assertThat(ticketVo.getTicket()).startsWith("rtkt_");

        // 3. 携 rtkt_ + 白名单子协议 realtime.v1 建立 WebSocket 连接
        StandardWebSocketClient wsClient = new StandardWebSocketClient();
        CollectingHandler wsHandler = new CollectingHandler();
        WebSocketHttpHeaders wsHeaders = new WebSocketHttpHeaders();
        wsHeaders.put("Sec-WebSocket-Protocol", List.of("realtime.v1"));
        WebSocketSession wsSession = wsClient.execute(
                wsHandler,
                wsHeaders,
                URI.create("ws://127.0.0.1:" + port + "/ws/realtime?token=" + ticketVo.getTicket() + "&clientId=t-c1")
        ).get(5, TimeUnit.SECONDS);

        assertThat(wsSession.isOpen()).isTrue();
        assertThat(wsSession.getAcceptedProtocol()).isEqualTo("realtime.v1");

        // 4. 上行调用 screen:inspect-context 验证 Zero-Servlet scopes 与 authType
        wsSession.sendMessage(new TextMessage(JsonUtil.toJsonString(RealtimeMessage.of("screen:inspect-context", "{}"))));
        String inspectReplyRaw = wsHandler.poll(5, TimeUnit.SECONDS);
        RealtimeMessage<?> inspectReply = JsonUtil.parseObject(inspectReplyRaw, RealtimeMessage.class);
        assertThat(inspectReply.getEvent()).isEqualTo("screen:inspect-context:reply");
        Result<?> inspectResult = JsonUtil.parseObject(JsonUtil.toJsonString(inspectReply.getData()), Result.class);
        assertThat(inspectResult.getCode()).isEqualTo(200);
        String resultJson = JsonUtil.toJsonString(inspectResult.getData());
        assertThat(resultJson).contains("ws_ticket").contains("screen:view").contains("order:inspect");

        // 5. 同一 rtkt_ 票据禁止重放（必须握手失败）
        assertThatThrownBy(() -> wsClient.execute(
                new CollectingHandler(),
                "ws://127.0.0.1:" + port + "/ws/realtime?token=" + ticketVo.getTicket() + "&clientId=t-replay"
        ).get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);

        // 6. 非白名单 Sec-WebSocket-Protocol 不回写 acceptedProtocol，且不会反射 Token
        WebSocketHttpHeaders untrustedHeaders = new WebSocketHttpHeaders();
        untrustedHeaders.put("Sec-WebSocket-Protocol", List.of("custom-untrusted-proto"));
        WebSocketSession untrustedWs = wsClient.execute(
                new CollectingHandler(),
                untrustedHeaders,
                URI.create("ws://127.0.0.1:" + port + "/ws/realtime?token=" + saToken + "&clientId=t-c2")
        ).get(5, TimeUnit.SECONDS);
        assertThat(untrustedWs.getAcceptedProtocol()).isNullOrEmpty();

        wsSession.close();
        untrustedWs.close();
    }

    @Test
    @DisplayName("端到端: /ws/screen 多端点隔离（拒绝 satoken、放行 share_ticket）、只读阻断写入、自订阅群组鉴权与合流推流")
    void testScreenEndpointIsolationReadOnlySubscribeAndCoalescedPush() throws Exception {
        // 1. 登录并签发绑定 /ws/screen 的只读 share_ticket
        ResponseEntity<Result<String>> loginResp = restTemplate.exchange(
                "/sample/realtime/auth/login?userId=screen-owner&tenantId=600",
                HttpMethod.POST,
                null,
                new ParameterizedTypeReference<>() {
                });
        String saToken = loginResp.getBody().getData();

        HttpHeaders authHeaders = new HttpHeaders();
        authHeaders.set("satoken", saToken);
        authHeaders.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<Result<TicketIssueVo>> shareResp = restTemplate.exchange(
                "/sample/realtime/ticket/screen-share",
                HttpMethod.POST,
                new HttpEntity<>(IssueScreenShareTicketRequest.builder().screenId("hall-1").build(), authHeaders),
                new ParameterizedTypeReference<>() {
                });
        String shareTicket = shareResp.getBody().getData().getTicket();
        assertThat(shareTicket).startsWith("rtkt_");

        StandardWebSocketClient wsClient = new StandardWebSocketClient();

        // 2. /ws/screen 拒绝匿名连接，且拒绝非 share_ticket 的普通 Sa-Token (端点策略拦截)
        assertThatThrownBy(() -> wsClient.execute(
                new CollectingHandler(),
                "ws://127.0.0.1:" + port + "/ws/screen?clientId=s-anon"
        ).get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);
        assertThatThrownBy(() -> wsClient.execute(
                new CollectingHandler(),
                "ws://127.0.0.1:" + port + "/ws/screen?shareToken=" + saToken + "&clientId=s-sa"
        ).get(5, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class);

        // 3. 携 shareToken 连接 /ws/screen 成功
        CollectingHandler screenHandler = new CollectingHandler();
        WebSocketSession screenWs = wsClient.execute(
                screenHandler,
                "ws://127.0.0.1:" + port + "/ws/screen?shareToken=" + shareTicket + "&clientId=s-wall-1"
        ).get(5, TimeUnit.SECONDS);
        assertThat(screenWs.isOpen()).isTrue();

        // 3.1 只读端点放行心跳 ping -> pong
        screenWs.sendMessage(new TextMessage("ping"));
        assertThat(screenHandler.poll(5, TimeUnit.SECONDS)).isEqualTo("pong");

        // 3.2 只读端点按 SampleGroupAuthProvider 放行授权大屏群组 screen:hall-1 的 $subscribe
        screenWs.sendMessage(new TextMessage(JsonUtil.toJsonString(
                RealtimeMessage.of(RealtimeMessage.EVENT_SUBSCRIBE, "screen:hall-1"))));
        RealtimeMessage<?> subOk = JsonUtil.parseObject(screenHandler.poll(5, TimeUnit.SECONDS), RealtimeMessage.class);
        assertThat(subOk.getEvent()).isEqualTo("$subscribe:reply");
        Result<?> subOkRes = JsonUtil.parseObject(JsonUtil.toJsonString(subOk.getData()), Result.class);
        assertThat(subOkRes.getCode()).isEqualTo(200);

        // 3.3 高敏群组 admin:secret 被 SampleGroupAuthProvider 拒绝返回 403
        screenWs.sendMessage(new TextMessage(JsonUtil.toJsonString(
                RealtimeMessage.of(RealtimeMessage.EVENT_SUBSCRIBE, "admin:secret"))));
        RealtimeMessage<?> subDeny = JsonUtil.parseObject(screenHandler.poll(5, TimeUnit.SECONDS), RealtimeMessage.class);
        Result<?> subDenyRes = JsonUtil.parseObject(JsonUtil.toJsonString(subDeny.getData()), Result.class);
        assertThat(subDenyRes.getCode()).isEqualTo(403);

        // 3.4 只读端点阻断业务写动作 order:query，回执 403
        screenWs.sendMessage(new TextMessage(JsonUtil.toJsonString(
                RealtimeMessage.of("order:query", Map.of("orderId", "ORD-X")))));
        RealtimeMessage<?> bizDeny = JsonUtil.parseObject(screenHandler.poll(5, TimeUnit.SECONDS), RealtimeMessage.class);
        assertThat(bizDeny.getEvent()).isEqualTo("order:query:reply");
        Result<?> bizDenyRes = JsonUtil.parseObject(JsonUtil.toJsonString(bizDeny.getData()), Result.class);
        assertThat(bizDenyRes.getCode()).isEqualTo(403);

        // 4. 服务端预序列化 / RawText / 可丢弃消息 / 窗口合流推送至 screen:hall-1 均精准触达只读大屏
        PushGroupMessageRequest prepReq = PushGroupMessageRequest.builder()
                .groupId("screen:hall-1").event("kpi:prepared").content("99.9%").build();
        assertThat(restTemplate.postForObject("/sample/realtime/push/group-prepared", prepReq, Result.class).getCode())
                .isEqualTo(200);
        assertThat(screenHandler.poll(5, TimeUnit.SECONDS)).contains("kpi:prepared").contains("99.9%");

        PushGroupMessageRequest rawReq = PushGroupMessageRequest.builder()
                .groupId("screen:hall-1").event("kpi:raw").content("RAW_TEXT_OK").build();
        assertThat(restTemplate.postForObject("/sample/realtime/push/group-raw", rawReq, Result.class).getCode())
                .isEqualTo(200);
        assertThat(screenHandler.poll(5, TimeUnit.SECONDS)).contains("kpi:raw").contains("RAW_TEXT_OK");

        PushGroupMessageRequest dropReq = PushGroupMessageRequest.builder()
                .groupId("screen:hall-1").event("kpi:drop").content("SNAP_1").build();
        assertThat(restTemplate.postForObject("/sample/realtime/push/group-droppable", dropReq, Result.class).getCode())
                .isEqualTo(200);
        assertThat(screenHandler.poll(5, TimeUnit.SECONDS)).contains("kpi:drop").contains("SNAP_1");

        // 高频 5 条 MICRO_BATCH 窗口合流下发（按时间窗合并为批次 List，慢机若跨窗拆为 2 批亦确保 5 条无一丢失）
        for (int i = 1; i <= 5; i++) {
            PushGroupCoalescedRequest coalReq = PushGroupCoalescedRequest.builder()
                    .groupId("screen:hall-1")
                    .coalesceKey("orders")
                    .event("screen:orders-batch")
                    .content("item-" + i)
                    .mode(CoalesceMode.MICRO_BATCH)
                    .build();
            restTemplate.postForObject("/sample/realtime/push/group-coalesced", coalReq, Result.class);
        }
        List<Object> collectedBatchItems = new java.util.ArrayList<>();
        while (collectedBatchItems.size() < 5) {
            String coalescedWire = screenHandler.poll(5, TimeUnit.SECONDS);
            assertThat(coalescedWire).isNotNull();
            RealtimeMessage<?> batchMsg = JsonUtil.parseObject(coalescedWire, RealtimeMessage.class);
            assertThat(batchMsg.getEvent()).isEqualTo("screen:orders-batch");
            assertThat(batchMsg.getData()).isInstanceOf(List.class);
            collectedBatchItems.addAll((List<?>) batchMsg.getData());
        }
        assertThat(collectedBatchItems).hasSize(5);

        screenWs.close();
        Thread.sleep(100);
        assertThat(sessionManager).isNotNull();
    }

    static class CollectingHandler extends TextWebSocketHandler {
        private final BlockingQueue<String> queue = new LinkedBlockingQueue<>();

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            queue.offer(message.getPayload());
        }

        String poll(long timeout, TimeUnit unit) throws InterruptedException {
            return queue.poll(timeout, unit);
        }
    }
}
