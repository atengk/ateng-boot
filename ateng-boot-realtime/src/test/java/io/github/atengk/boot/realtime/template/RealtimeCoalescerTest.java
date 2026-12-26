package io.github.atengk.boot.realtime.template;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterPacket;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.enums.ClusterBroadcastType;
import io.github.atengk.boot.realtime.enums.CoalesceMode;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 有界推流合流器（LATEST_ONLY / MICRO_BATCH）与优雅停机排空测试（Slice 9）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("有界推流合流器与微批合并测试")
class RealtimeCoalescerTest {

    private final List<RealtimeCoalescer> activeCoalescers = new ArrayList<>();

    @AfterEach
    void tearDown() {
        for (RealtimeCoalescer c : activeCoalescers) {
            c.stop();
        }
        activeCoalescers.clear();
    }

    @Test
    @DisplayName("LATEST_ONLY 在窗口期内执行 LWW 覆盖，定时冲刷仅下发最新一帧")
    void testLatestOnlyCoalescesWithinWindowAndUsesLatestValue() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        props.getCoalesce().setWindow(Duration.ofMillis(80));

        List<RealtimeMessage<?>> emitted = new CopyOnWriteArrayList<>();
        CountDownLatch latch = new CountDownLatch(1);
        RealtimeCoalescer coalescer = new RealtimeCoalescer(props, (groupId, msg) -> {
            emitted.add(msg);
            latch.countDown();
        }, null);
        activeCoalescers.add(coalescer);
        coalescer.start();

        for (int i = 1; i <= 50; i++) {
            coalescer.submit("g-quote", "BTC", RealtimeMessage.of("quote:price", i), CoalesceMode.LATEST_ONLY);
        }

        assertThat(latch.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(60);
        assertThat(emitted).hasSize(1);
        assertThat(emitted.get(0).getEvent()).isEqualTo("quote:price");
        assertThat(emitted.get(0).getData()).isEqualTo(50);
    }

    @Test
    @DisplayName("MICRO_BATCH 合并负载列表保留调用方 event，且达到 maxBatchSize 提前触发冲刷")
    void testMicroBatchCombinesPayloadsAndEarlyFlushesAtMaxBatchSize() {
        RealtimeProperties props = new RealtimeProperties();
        props.getCoalesce().setWindow(Duration.ofSeconds(10));
        props.getCoalesce().setMaxBatchSize(3);

        List<RealtimeMessage<?>> emitted = new CopyOnWriteArrayList<>();
        RealtimeCoalescer coalescer = new RealtimeCoalescer(props, (groupId, msg) -> emitted.add(msg), null);
        activeCoalescers.add(coalescer);
        coalescer.start();

        for (int i = 1; i <= 5; i++) {
            RealtimeMessage<String> m = RealtimeMessage.of("tick:batch", "v" + i);
            m.setTenantId("100");
            m.setTraceId("tr-" + i);
            coalescer.submit("g-tick", "orderbook", m, CoalesceMode.MICRO_BATCH);
        }

        // 前 3 条命中 maxBatchSize=3 立即合并冲刷 1 次；剩余 2 条留在 pending 等待 flush
        assertThat(emitted).hasSize(1);
        assertThat(emitted.get(0).getEvent()).isEqualTo("tick:batch");
        assertThat(emitted.get(0).getTenantId()).isEqualTo("100");
        assertThat(emitted.get(0).getTraceId()).isEqualTo("tr-3");
        assertThat((List<Object>) emitted.get(0).getData()).containsExactly("v1", "v2", "v3");

        coalescer.flushAll();
        assertThat(emitted).hasSize(2);
        assertThat((List<Object>) emitted.get(1).getData()).containsExactly("v4", "v5");
    }

    @Test
    @DisplayName("超出 maxPendingKeys 上限时执行最旧待合流键驱逐，防止内存无界膨胀")
    void testMaxPendingKeysBoundedEviction() {
        RealtimeProperties props = new RealtimeProperties();
        props.getCoalesce().setWindow(Duration.ofSeconds(10));
        props.getCoalesce().setMaxPendingKeys(3);

        List<Object> deliveredData = new ArrayList<>();
        RealtimeCoalescer coalescer = new RealtimeCoalescer(props, (groupId, msg) -> deliveredData.add(msg.getData()), null);
        activeCoalescers.add(coalescer);
        coalescer.start();

        coalescer.submit("g1", "k1", RealtimeMessage.of("e", "d1"), CoalesceMode.LATEST_ONLY);
        coalescer.submit("g1", "k2", RealtimeMessage.of("e", "d2"), CoalesceMode.LATEST_ONLY);
        coalescer.submit("g1", "k3", RealtimeMessage.of("e", "d3"), CoalesceMode.LATEST_ONLY);
        coalescer.submit("g1", "k4", RealtimeMessage.of("e", "d4"), CoalesceMode.LATEST_ONLY);
        coalescer.submit("g1", "k5", RealtimeMessage.of("e", "d5"), CoalesceMode.LATEST_ONLY);

        assertThat(coalescer.getPendingKeyCount()).isEqualTo(3);
        coalescer.flushAll();
        assertThat(deliveredData).containsExactly("d3", "d4", "d5");
    }

    @Test
    @DisplayName("RealtimeTemplate.sendToGroupCoalesced 冲刷后仅广播 1 次集群包")
    void testSendToGroupCoalescedReusesClusterBroadcastOncePerFlush() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        props.getCoalesce().setWindow(Duration.ofSeconds(10));
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(props);
        RealtimeGroupManager groupManager = new RealtimeGroupManager();
        List<RealtimeClusterPacket> clusterPackets = new ArrayList<>();

        RealtimeClusterBroadcaster clusterBroadcaster = new RealtimeClusterBroadcaster() {
            @Override
            public void broadcast(RealtimeClusterPacket packet) {
                clusterPackets.add(packet);
            }

            @Override
            public String getNodeId() {
                return "node-1";
            }

            @Override
            public boolean isClusterEnabled() {
                return true;
            }

            @Override
            public void addConsumer(Consumer<RealtimeClusterPacket> consumer) {
            }

            @Override
            public void removeConsumer(Consumer<RealtimeClusterPacket> consumer) {
            }
        };

        RealtimeTemplate template = new RealtimeTemplate(sessionManager, groupManager, props, clusterBroadcaster);
        RealtimeCoalescer coalescer = new RealtimeCoalescer(props, template::sendToGroup, null);
        activeCoalescers.add(coalescer);
        coalescer.start();
        template.setCoalescer(coalescer);

        WebSocketSession ws = mockOpenWs("ws-coal-1");
        SessionKey key = SessionKey.of("u-c", "pc", "c1");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, ws, 1L, new HashMap<>()));
        groupManager.joinGroup("screen:lobby", key);

        template.sendToGroupCoalesced("screen:lobby", "kpi", RealtimeMessage.of("kpi:sync", 10), CoalesceMode.LATEST_ONLY);
        template.sendToGroupCoalesced("screen:lobby", "kpi", RealtimeMessage.of("kpi:sync", 20), CoalesceMode.LATEST_ONLY);
        template.sendToGroupCoalesced("screen:lobby", "kpi", RealtimeMessage.of("kpi:sync", 30), CoalesceMode.LATEST_ONLY);

        assertThat(clusterPackets).isEmpty();
        coalescer.flushAll();

        assertThat(clusterPackets).hasSize(1);
        assertThat(clusterPackets.get(0).getBroadcastType()).isEqualTo(ClusterBroadcastType.GROUP);
        ArgumentCaptor<TextMessage> sentCaptor = ArgumentCaptor.forClass(TextMessage.class);
        verify(ws).sendMessage(sentCaptor.capture());
        RealtimeMessage<?> wireMsg = JsonUtil.parseObject(sentCaptor.getValue().getPayload(), RealtimeMessage.class);
        assertThat(wireMsg.getData()).isEqualTo(30);
    }

    @Test
    @DisplayName("优先复用 Spring TaskScheduler 且优雅停机先冲刷合流挂起消息再断开会话")
    @SuppressWarnings("unchecked")
    void testReusesSpringTaskSchedulerAndGracefulShutdownFlushesPending() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        props.getCoalesce().setWindow(Duration.ofSeconds(10));
        props.getShutdown().setQuietPeriod(Duration.ZERO);
        props.getShutdown().setDrainTimeout(Duration.ZERO);

        TaskScheduler mockScheduler = mock(TaskScheduler.class);
        ScheduledFuture future = mock(ScheduledFuture.class);
        when(mockScheduler.scheduleAtFixedRate(any(Runnable.class), any(Instant.class), eq(Duration.ofSeconds(10)))).thenReturn(future);

        RealtimeSessionManager sessionManager = new RealtimeSessionManager(props);
        RealtimeGroupManager groupManager = new RealtimeGroupManager();
        RealtimeTemplate template = new RealtimeTemplate(sessionManager, groupManager, props);
        RealtimeCoalescer coalescer = new RealtimeCoalescer(props, template::sendToGroup, mockScheduler);
        activeCoalescers.add(coalescer);
        coalescer.start();
        template.setCoalescer(coalescer);

        verify(mockScheduler).scheduleAtFixedRate(any(Runnable.class), any(Instant.class), eq(Duration.ofSeconds(10)));

        WebSocketSession ws = mockOpenWs("ws-shut");
        SessionKey key = SessionKey.of("u-shut", "pc", "c-shut");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(key, ws, 1L, new HashMap<>()));
        groupManager.joinGroup("shut-group", key);

        template.sendToGroupCoalesced("shut-group", "status", RealtimeMessage.of("status:last", "DRAINING"), CoalesceMode.LATEST_ONLY);

        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("coalescer", coalescer);
        RealtimeGracefulShutdownHandler shutdownHandler = new RealtimeGracefulShutdownHandler(
                props, sessionManager, null, null, null, bf.getBeanProvider(RealtimeCoalescer.class));
        shutdownHandler.start();
        shutdownHandler.stop();

        InOrder order = inOrder(ws);
        order.verify(ws).sendMessage(any(TextMessage.class));
        order.verify(ws).close(RealtimeCloseStatus.SERVICE_RESTART);
        coalescer.stop();
        verify(future).cancel(false);
    }

    private static WebSocketSession mockOpenWs(String id) {
        WebSocketSession ws = mock(WebSocketSession.class);
        when(ws.getId()).thenReturn(id);
        when(ws.isOpen()).thenReturn(true);
        return ws;
    }
}
