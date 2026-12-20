package io.github.atengk.boot.realtime.websocket;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterPacket;
import io.github.atengk.boot.realtime.enums.BufferOverflowPolicy;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketExtension;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.SessionLimitExceededException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ReentrantLock 并发安全装饰器与慢消费者分级背压丢帧测试（Slice 10）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("并发安全装饰器与慢消费者分级丢帧测试")
class AtengWebSocketSessionDecoratorTest {

    @Test
    @DisplayName("基于 ReentrantLock 的并发写出彻底杜绝 TEXT_PARTIAL_WRITING")
    void testConcurrencyEliminatesPartialWritingWithReentrantLock() throws Exception {
        ThreadSafeCheckSession delegate = new ThreadSafeCheckSession("ws-conc", null);
        AtengWebSocketSessionDecorator decorator = new AtengWebSocketSessionDecorator(
                delegate, 10_000, 1024 * 1024, BufferOverflowPolicy.CLOSE);

        int threads = 12;
        int perThread = 50;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger failures = new AtomicInteger(0);

        for (int t = 0; t < threads; t++) {
            final int tid = t;
            pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                    for (int i = 0; i < perThread; i++) {
                        decorator.sendMessage(new TextMessage("t-" + tid + "-" + i), i % 2 == 0);
                    }
                } catch (Throwable ex) {
                    failures.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        go.countDown();
        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        pool.shutdownNow();

        assertThat(failures.get()).isZero();
        assertThat(delegate.concurrencyCollisions.get()).isZero();
        assertThat(delegate.deliveredPayloads).hasSize(threads * perThread);
    }

    @Test
    @DisplayName("默认 CLOSE 策略下超出缓冲区上限触发 SessionLimitExceededException 并关闭物理连接")
    void testClosePolicyBackwardCompatibleOnBufferOverflow() throws Exception {
        CountDownLatch sendEntered = new CountDownLatch(1);
        CountDownLatch releaseSend = new CountDownLatch(1);
        ThreadSafeCheckSession delegate = new ThreadSafeCheckSession("ws-close-cap", () -> {
            sendEntered.countDown();
            try {
                releaseSend.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        });
        AtengWebSocketSessionDecorator decorator = new AtengWebSocketSessionDecorator(
                delegate, 10_000, 60, BufferOverflowPolicy.CLOSE);

        AtomicReference<Throwable> firstErr = new AtomicReference<>();
        Thread sender1 = new Thread(() -> {
            try {
                decorator.sendMessage(fixedSizeText("INIT-", 40), false);
            } catch (Throwable t) {
                firstErr.set(t);
            }
        });
        sender1.start();
        assertThat(sendEntered.await(5, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> decorator.sendMessage(fixedSizeText("OVFL-", 40), false))
                .isInstanceOf(SessionLimitExceededException.class);
        assertThat(delegate.closedStatus.get()).isEqualTo(CloseStatus.SESSION_NOT_RELIABLE);
        assertThat(decorator.isOpen()).isFalse();

        releaseSend.countDown();
        sender1.join(3000);
        assertThat(firstErr.get()).isNull();
    }

    @Test
    @DisplayName("DROP_OLDEST_DROPPABLE 仅从队头驱逐可丢弃旧帧，完整保活关键业务帧并维持连接")
    void testDropOldestDroppableEvictsOldestDroppableWhileKeepingCriticalFramesAndConnectionOpen() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        ThreadSafeCheckSession delegate = new ThreadSafeCheckSession("ws-drop", new Runnable() {
            final AtomicBoolean blockedOnce = new AtomicBoolean(false);

            @Override
            public void run() {
                if (blockedOnce.compareAndSet(false, true)) {
                    firstStarted.countDown();
                    try {
                        releaseFirst.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
        });
        // 缓冲硬上限 100B
        AtengWebSocketSessionDecorator decorator = new AtengWebSocketSessionDecorator(
                delegate, 10_000, 100, BufferOverflowPolicy.DROP_OLDEST_DROPPABLE);

        Thread initThread = new Thread(() -> {
            try {
                decorator.sendMessage(fixedSizeText("INFLIGHT", 10), false);
            } catch (Exception ignored) {
            }
        });
        initThread.start();
        assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();

        // 当前在途 10B；继续入队 d1(35B)、crit1(25B)、d2(25B)，累计 95B <= 100B
        decorator.sendMessage(fixedSizeText("D1", 35), true);
        decorator.sendMessage(fixedSizeText("CRIT1", 25), false);
        decorator.sendMessage(fixedSizeText("D2", 25), true);
        assertThat(decorator.getDroppedFramesCount()).isZero();

        // 入队 crit2(35B): 95 + 35 = 130 > 100 -> 自动驱逐队头 D1(35B) -> 剩余 60 + 35 = 95 <= 100，CRIT1 与 D2 均保留
        decorator.sendMessage(fixedSizeText("CRIT2", 35), false);
        assertThat(decorator.getDroppedFramesCount()).isEqualTo(1);
        assertThat(decorator.isOpen()).isTrue();

        // 入队 crit3(20B): 95 + 20 = 115 > 100 -> 跳过 CRIT1 驱逐 D2(25B) -> 剩余 70 + 20 = 90 <= 100
        decorator.sendMessage(fixedSizeText("CRIT3", 20), false);
        assertThat(decorator.getDroppedFramesCount()).isEqualTo(2);
        assertThat(decorator.isOpen()).isTrue();

        // 入队 d3(30B, droppable=true): 队列全为不可丢弃关键帧(90B)，且 90+30 > 100 -> 静默丢弃 d3 自身保活关键帧与连接
        decorator.sendMessage(fixedSizeText("D3", 30), true);
        assertThat(decorator.getDroppedFramesCount()).isEqualTo(3);
        assertThat(decorator.isOpen()).isTrue();
        assertThat(delegate.closedStatus.get()).isNull();

        releaseFirst.countDown();
        initThread.join(3000);
        // 等待冲刷结束
        long deadline = System.currentTimeMillis() + 2000;
        while (delegate.deliveredPayloads.size() < 4 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }

        assertThat(delegate.deliveredPayloads)
                .extracting(s -> s.split("_")[0])
                .containsExactly("INFLIGHT", "CRIT1", "CRIT2", "CRIT3");
    }

    @Test
    @DisplayName("DROP_OLDEST_DROPPABLE 模式下若不可丢弃关键帧自身击穿硬上限仍执行关闭防 OOM")
    void testDropOldestDroppableClosesOnlyWhenCriticalFramesOverflowHardCap() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        ThreadSafeCheckSession delegate = new ThreadSafeCheckSession("ws-crit-ovfl", () -> {
            firstStarted.countDown();
            try {
                releaseFirst.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        });
        AtengWebSocketSessionDecorator decorator = new AtengWebSocketSessionDecorator(
                delegate, 10_000, 80, BufferOverflowPolicy.DROP_OLDEST_DROPPABLE);

        Thread initThread = new Thread(() -> {
            try {
                decorator.sendMessage(fixedSizeText("C0", 45), false);
            } catch (Exception ignored) {
            }
        });
        initThread.start();
        assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> decorator.sendMessage(fixedSizeText("C1", 45), false))
                .isInstanceOf(SessionLimitExceededException.class);
        assertThat(delegate.closedStatus.get()).isEqualTo(CloseStatus.SESSION_NOT_RELIABLE);
        assertThat(decorator.isOpen()).isFalse();

        releaseFirst.countDown();
        initThread.join(3000);
    }

    @Test
    @DisplayName("RealtimeMessage.ofDroppable @JsonIgnore 不污染协议 JSON，且慢会话溢出隔离不影响健康群组成员")
    void testDroppableJsonIgnoreDecoratorAndGroupIsolation() throws Exception {
        RealtimeMessage<String> droppableMsg = RealtimeMessage.ofDroppable("quote:tick", "99.5");
        assertThat(droppableMsg.isDroppableFlag()).isTrue();
        String wireJson = JsonUtil.toJsonString(droppableMsg);
        assertThat(wireJson).doesNotContain("droppable");

        RealtimeProperties props = new RealtimeProperties();
        props.getWebsocket().setOverflowPolicy(BufferOverflowPolicy.DROP_OLDEST_DROPPABLE);
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(props);
        RealtimeGroupManager groupManager = new RealtimeGroupManager();
        RealtimeTemplate template = new RealtimeTemplate(sessionManager, groupManager, props);

        WebSocketSession rawDead = mock(WebSocketSession.class);
        when(rawDead.getId()).thenReturn("raw-dead");
        when(rawDead.isOpen()).thenReturn(true);
        org.mockito.Mockito.doThrow(new SessionLimitExceededException("full", CloseStatus.SESSION_NOT_RELIABLE))
                .when(rawDead).sendMessage(org.mockito.ArgumentMatchers.any());
        SessionKey badKey = SessionKey.of("bad-u", "pc", "c-bad");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(badKey, rawDead, 1L, new HashMap<>()));
        groupManager.joinGroup("g-iso", badKey);

        WebSocketSession rawHealthy = mock(WebSocketSession.class);
        when(rawHealthy.getId()).thenReturn("raw-healthy");
        when(rawHealthy.isOpen()).thenReturn(true);
        SessionKey okKey = SessionKey.of("ok-u", "pc", "c-ok");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(okKey, rawHealthy, 1L, new HashMap<>()));
        groupManager.joinGroup("g-iso", okKey);

        // 坏/满会话不应拖垮整组推流
        int delivered = template.sendToGroup("g-iso", droppableMsg);
        assertThat(delivered).isEqualTo(1);
        assertThat(sessionManager.getSession(badKey)).isNull();
        verify(rawHealthy).sendMessage(org.mockito.ArgumentMatchers.any(TextMessage.class));
    }

    @Test
    @DisplayName("集群广播反序列化后保留 droppable 标记，远端慢消费者仍触发可丢弃帧降级而非断连")
    void testClusterPacketPreservesDroppableFlagForRemoteDelivery() throws Exception {
        RealtimeMessage<String> droppable = RealtimeMessage.ofDroppable("quote:tick", "105.8");
        int droppableBytes = JsonUtil.toJsonString(droppable).getBytes(StandardCharsets.UTF_8).length;
        RealtimeClusterPacket outbound = RealtimeClusterPacket.ofGroup("node-a", "g-cluster", droppable);
        assertThat(outbound.getDroppable()).isTrue();
        String serializedPacket = JsonUtil.toJsonString(outbound);
        RealtimeClusterPacket inbound = JsonUtil.parseObject(serializedPacket, RealtimeClusterPacket.class);
        assertThat(inbound.getDroppable()).isTrue();

        CountDownLatch inflightStarted = new CountDownLatch(1);
        CountDownLatch releaseInflight = new CountDownLatch(1);
        ThreadSafeCheckSession delegate = new ThreadSafeCheckSession("ws-cluster-slow", () -> {
            if (inflightStarted.getCount() > 0) {
                inflightStarted.countDown();
                try {
                    releaseInflight.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            }
        });
        int limitBytes = 100 + droppableBytes + 10;
        AtengWebSocketSessionDecorator decorator = new AtengWebSocketSessionDecorator(
                delegate, 10_000, limitBytes, BufferOverflowPolicy.DROP_OLDEST_DROPPABLE);

        AtomicReference<Consumer<RealtimeClusterPacket>> registeredConsumer = new AtomicReference<>();
        RealtimeClusterBroadcaster stubBroadcaster = new RealtimeClusterBroadcaster() {
            @Override
            public void broadcast(RealtimeClusterPacket packet) {
            }

            @Override
            public void addConsumer(Consumer<RealtimeClusterPacket> consumer) {
                registeredConsumer.set(consumer);
            }

            @Override
            public void removeConsumer(Consumer<RealtimeClusterPacket> consumer) {
                registeredConsumer.compareAndSet(consumer, null);
            }

            @Override
            public String getNodeId() {
                return "node-b";
            }

            @Override
            public boolean isClusterEnabled() {
                return true;
            }
        };

        RealtimeProperties props = new RealtimeProperties();
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(props);
        RealtimeGroupManager groupManager = new RealtimeGroupManager();
        RealtimeTemplate template = new RealtimeTemplate(sessionManager, groupManager, props, stubBroadcaster);

        SessionKey remoteTargetKey = SessionKey.of("u-remote", "pc", "c-r");
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(ConcurrentWebSocketHandlerDecorator.CONCURRENT_SESSION_ATTR, decorator);
        sessionManager.registerSession(RealtimeSession.ofWebSocket(remoteTargetKey, decorator, 1L, attrs));
        groupManager.joinGroup("g-cluster", remoteTargetKey);

        Thread inflightThread = new Thread(() -> {
            try {
                decorator.sendMessage(fixedSizeText("INFLIGHT", 100), false);
            } catch (Exception ignored) {
            }
        });
        inflightThread.start();
        assertThat(inflightStarted.await(5, TimeUnit.SECONDS)).isTrue();

        // 从远端节点收到第 1 条可丢弃脉冲（占位缓冲）以及第 2 条关键脉冲 -> 触发驱逐第 1 条可丢弃帧并保活不断连
        registeredConsumer.get().accept(inbound);
        RealtimeClusterPacket criticalRemote = RealtimeClusterPacket.ofGroup(
                "node-a", "g-cluster", RealtimeMessage.of("k", "1"));
        registeredConsumer.get().accept(JsonUtil.parseObject(JsonUtil.toJsonString(criticalRemote), RealtimeClusterPacket.class));

        assertThat(decorator.getDroppedFramesCount()).isGreaterThanOrEqualTo(1);
        assertThat(decorator.isOpen()).isTrue();
        assertThat(delegate.closedStatus.get()).isNull();

        releaseInflight.countDown();
        inflightThread.join(3000);
    }

    private static TextMessage fixedSizeText(String prefix, int totalBytes) {
        StringBuilder sb = new StringBuilder(prefix).append("_");
        while (sb.length() < totalBytes) {
            sb.append('x');
        }
        return new TextMessage(sb.substring(0, totalBytes).getBytes(StandardCharsets.UTF_8));
    }

    static class ThreadSafeCheckSession implements WebSocketSession {
        private final String id;
        private final Runnable onSendHook;
        private final Map<String, Object> attrs = new HashMap<>();
        private final AtomicBoolean writing = new AtomicBoolean(false);
        final AtomicBoolean open = new AtomicBoolean(true);
        final AtomicInteger concurrencyCollisions = new AtomicInteger(0);
        final AtomicReference<CloseStatus> closedStatus = new AtomicReference<>();
        final List<String> deliveredPayloads = new CopyOnWriteArrayList<>();

        ThreadSafeCheckSession(String id, Runnable onSendHook) {
            this.id = id;
            this.onSendHook = onSendHook;
        }

        @Override
        public String getId() {
            return id;
        }

        @Override
        public URI getUri() {
            return URI.create("ws://localhost/ws/realtime");
        }

        @Override
        public HttpHeaders getHandshakeHeaders() {
            return new HttpHeaders();
        }

        @Override
        public Map<String, Object> getAttributes() {
            return attrs;
        }

        @Override
        public Principal getPrincipal() {
            return null;
        }

        @Override
        public InetSocketAddress getLocalAddress() {
            return null;
        }

        @Override
        public InetSocketAddress getRemoteAddress() {
            return null;
        }

        @Override
        public String getAcceptedProtocol() {
            return null;
        }

        @Override
        public void setTextMessageSizeLimit(int messageSizeLimit) {
        }

        @Override
        public int getTextMessageSizeLimit() {
            return 65536;
        }

        @Override
        public void setBinaryMessageSizeLimit(int messageSizeLimit) {
        }

        @Override
        public int getBinaryMessageSizeLimit() {
            return 65536;
        }

        @Override
        public List<WebSocketExtension> getExtensions() {
            return Collections.emptyList();
        }

        @Override
        public void sendMessage(WebSocketMessage<?> message) throws IOException {
            if (!writing.compareAndSet(false, true)) {
                concurrencyCollisions.incrementAndGet();
                throw new IllegalStateException("TEXT_PARTIAL_WRITING");
            }
            try {
                if (onSendHook != null) {
                    onSendHook.run();
                }
                if (message instanceof TextMessage tm) {
                    deliveredPayloads.add(tm.getPayload());
                }
            } finally {
                writing.set(false);
            }
        }

        @Override
        public boolean isOpen() {
            return open.get();
        }

        @Override
        public void close() throws IOException {
            close(CloseStatus.NORMAL);
        }

        @Override
        public void close(CloseStatus status) throws IOException {
            open.set(false);
            closedStatus.compareAndSet(null, status);
        }
    }
}
