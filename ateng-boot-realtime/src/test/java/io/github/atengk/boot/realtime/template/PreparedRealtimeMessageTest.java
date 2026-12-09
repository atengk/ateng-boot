package io.github.atengk.boot.realtime.template;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterPacket;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.model.PreparedRealtimeMessage;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 高频推流单次预序列化（PreparedRealtimeMessage）与零反序列化透传测试（Slice 8）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("预序列化消息与零序列化 RawText 推流测试")
class PreparedRealtimeMessageTest {

    @Test
    @DisplayName("群组广播 N 个 WebSocket 会话自动单次预序列化（仅序列化 1 次而非 N 次）")
    void testSendToGroupAutoSingleSerializationAcrossManySessions() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(props);
        RealtimeGroupManager groupManager = new RealtimeGroupManager();
        RealtimeTemplate template = new RealtimeTemplate(sessionManager, groupManager, props);

        List<WebSocketSession> wsList = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            WebSocketSession ws = mockOpenWs("ws-group-" + i);
            wsList.add(ws);
            SessionKey key = SessionKey.of("user-" + i, "pc", "c-" + i);
            sessionManager.registerSession(RealtimeSession.ofWebSocket(key, ws, 100L, new HashMap<>()));
            groupManager.joinGroup("market:btc", key);
        }

        CountingTickPayload payload = new CountingTickPayload("BTCUSDT", "98000.50");
        RealtimeMessage<CountingTickPayload> msg = RealtimeMessage.of("market:tick", payload);

        int sent = template.sendToGroup("market:btc", msg);
        assertThat(sent).isEqualTo(20);
        // 20 个 WebSocket 会话仅触发 1 次 Jackson 序列化（lazy WS 分支）
        assertThat(payload.serializeCount.get()).isEqualTo(1);

        ArgumentCaptor<TextMessage> firstCaptor = ArgumentCaptor.forClass(TextMessage.class);
        verify(wsList.get(0)).sendMessage(firstCaptor.capture());
        String expectedJson = firstCaptor.getValue().getPayload();
        assertThat(expectedJson).contains("\"event\":\"market:tick\"").contains("\"symbol\":\"BTCUSDT\"");

        ArgumentCaptor<TextMessage> lastCaptor = ArgumentCaptor.forClass(TextMessage.class);
        verify(wsList.get(19)).sendMessage(lastCaptor.capture());
        assertThat(lastCaptor.getValue().getPayload()).isEqualTo(expectedJson);
    }

    @Test
    @DisplayName("PreparedRealtimeMessage 可在多种推流 API 间跨会话复用且仅序列化一次")
    void testPreparedMessageReuseAcrossApisAndSse() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(props);
        RealtimeGroupManager groupManager = new RealtimeGroupManager();
        RealtimeTemplate template = new RealtimeTemplate(sessionManager, groupManager, props);

        WebSocketSession ws1 = mockOpenWs("ws-p-1");
        SessionKey k1 = SessionKey.of("u-p1", "pc", "c1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(k1, ws1, 10L, new HashMap<>()));
        groupManager.joinGroup("g-prep", k1);

        SseEmitter sse = mock(SseEmitter.class);
        SessionKey k2 = SessionKey.of("u-p2", "web", "c2");
        sessionManager.registerSession(RealtimeSession.ofSse(k2, sse, 10L, new HashMap<>()));
        groupManager.joinGroup("g-prep", k2);

        CountingTickPayload payload = new CountingTickPayload("ETHUSDT", "4200.00");
        PreparedRealtimeMessage prepared = template.prepareMessage(RealtimeMessage.of("quote:update", payload));

        assertThat(template.sendToSession(k1, prepared)).isTrue();
        assertThat(template.sendToUser("u-p1", prepared)).isEqualTo(1);
        assertThat(template.sendToGroup("g-prep", prepared)).isEqualTo(2);
        assertThat(template.sendToTenant(10L, prepared)).isEqualTo(2);
        assertThat(template.sendToAll(prepared)).isEqualTo(2);

        // 覆盖 1 个 WS 通道 + 1 个 SSE 通道（跨 5 次调用、8 帧投递），序列化总数严格上限为 <= 2 次（WS 1 次 + SSE data 1 次）
        assertThat(payload.serializeCount.get()).isLessThanOrEqualTo(2);
        verify(ws1, times(5)).sendMessage(any(TextMessage.class));
        verify(sse, times(3)).send(any(SseEmitter.SseEventBuilder.class));
    }

    @Test
    @DisplayName("sendRawText* 直接投递原始 JSON 字符串并支持多节点集群广播与接收节点单次预序列化")
    void testSendRawTextAndClusterBroadcast() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(props);
        RealtimeGroupManager groupManager = new RealtimeGroupManager();
        List<RealtimeClusterPacket> broadcastPackets = new ArrayList<>();
        RealtimeClusterBroadcaster mockBroadcaster = new RealtimeClusterBroadcaster() {
            private Consumer<RealtimeClusterPacket> listener;

            @Override
            public void broadcast(RealtimeClusterPacket packet) {
                broadcastPackets.add(packet);
            }

            @Override
            public void addConsumer(Consumer<RealtimeClusterPacket> listener) {
                this.listener = listener;
            }

            @Override
            public void removeConsumer(Consumer<RealtimeClusterPacket> listener) {
                if (this.listener == listener) {
                    this.listener = null;
                }
            }

            @Override
            public String getNodeId() {
                return "node-sender";
            }

            @Override
            public boolean isClusterEnabled() {
                return true;
            }

            @Override
            public boolean isUserOnline(Object userId) {
                return false;
            }
        };

        RealtimeTemplate template = new RealtimeTemplate(
                sessionManager, groupManager, props, mockBroadcaster);

        WebSocketSession ws1 = mockOpenWs("ws-raw-1");
        SessionKey k1 = SessionKey.of("u-raw", "pc", "c1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(k1, ws1, 88L, new HashMap<>()));
        groupManager.joinGroup("raw-room", k1);

        String rawJson = "{\"id\":\"99\",\"event\":\"raw:push\",\"data\":{\"x\":1}}";
        assertThat(template.sendRawTextToSession(k1, rawJson)).isTrue();
        assertThat(template.sendRawTextToUser("u-raw", rawJson)).isEqualTo(1);
        assertThat(template.sendRawTextToGroup("raw-room", rawJson)).isEqualTo(1);
        assertThat(template.sendRawTextToTenant(88L, rawJson)).isEqualTo(1);
        assertThat(template.sendRawTextToAll(rawJson)).isEqualTo(1);

        ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(ws1, times(5)).sendMessage(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(m -> assertThat(m.getPayload()).isEqualTo(rawJson));
        assertThat(broadcastPackets).hasSize(4);

        // 验证 PreparedRealtimeMessage 集群广播不膨胀 Redis 包（rawText 为 null），远端节点收包也单次序列化
        RealtimeProperties props2 = new RealtimeProperties();
        RealtimeSessionManager remoteManager = new RealtimeSessionManager(props2);
        RealtimeGroupManager remoteGroupManager = new RealtimeGroupManager();
        // 对齐接收端 dispatchRemotePacket，模拟远端消费（通过独立广播桥）
        WebSocketSession wsRemote1 = mockOpenWs("ws-remote-1");
        WebSocketSession wsRemote2 = mockOpenWs("ws-remote-2");
        remoteManager.registerSession(RealtimeSession.ofWebSocket(SessionKey.of("ur1", "pc", "c1"), wsRemote1, 88L, new HashMap<>()));
        remoteManager.registerSession(RealtimeSession.ofWebSocket(SessionKey.of("ur2", "pc", "c2"), wsRemote2, 88L, new HashMap<>()));

        CountingTickPayload remotePayload = new CountingTickPayload("SOL", "210");
        PreparedRealtimeMessage prep = template.prepareMessage(RealtimeMessage.of("remote:tick", remotePayload));
        template.sendToTenant(88L, prep);
        RealtimeClusterPacket lastPacket = broadcastPackets.get(broadcastPackets.size() - 1);
        assertThat(lastPacket.getMessage()).isNotNull();
        assertThat(lastPacket.getRawText()).isNull();

        RealtimeClusterBroadcaster remoteBus = mock(RealtimeClusterBroadcaster.class);
        ArgumentCaptor<Consumer<RealtimeClusterPacket>> consumerCaptor = ArgumentCaptor.forClass(Consumer.class);
        when(remoteBus.isClusterEnabled()).thenReturn(true);
        when(remoteBus.getNodeId()).thenReturn("node-receiver");
        doAnswer(inv -> null).when(remoteBus).addConsumer(consumerCaptor.capture());
        new RealtimeTemplate(remoteManager, remoteGroupManager, props2, remoteBus);
        remotePayload.serializeCount.set(0);
        consumerCaptor.getValue().accept(lastPacket);
        verify(wsRemote1).sendMessage(any(TextMessage.class));
        verify(wsRemote2).sendMessage(any(TextMessage.class));
        assertThat(remotePayload.serializeCount.get()).isEqualTo(1);
    }

    private static WebSocketSession mockOpenWs(String id) {
        WebSocketSession ws = mock(WebSocketSession.class);
        when(ws.getId()).thenReturn(id);
        when(ws.isOpen()).thenReturn(true);
        return ws;
    }

    static class CountingTickPayload {
        private final String symbol;
        private final String price;
        final transient AtomicInteger serializeCount = new AtomicInteger(0);

        CountingTickPayload(String symbol, String price) {
            this.symbol = symbol;
            this.price = price;
        }

        public String getSymbol() {
            serializeCount.incrementAndGet();
            return symbol;
        }

        public String getPrice() {
            return price;
        }
    }
}
