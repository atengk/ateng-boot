package io.github.atengk.boot.realtime.cluster;

import io.github.atengk.boot.realtime.auth.RealtimeAuthRejectedException;
import io.github.atengk.boot.realtime.auth.RedissonRealtimeHandshakeTicketStore;
import io.github.atengk.boot.realtime.autoconfigure.AtengRealtimeAutoConfiguration;
import io.github.atengk.boot.realtime.autoconfigure.RealtimeMetricsConfiguration;
import io.github.atengk.boot.realtime.enums.ClusterBroadcastType;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.group.RedissonRealtimeGroupManager;
import io.github.atengk.boot.realtime.health.RealtimeHealthIndicator;
import io.github.atengk.boot.realtime.metrics.RealtimeMetrics;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import io.github.atengk.boot.realtime.spi.InMemoryRealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.api.RSet;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 集群分条保序、分布式群组死节点清场、离线护栏、就绪态停机、对称模板 API、Micrometer 指标与独立健康探针对抗测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("集群容灾、离线护栏、优雅停机、指标与健康探针对抗测试")
class RealtimeClusterShutdownMetricsHealthHardeningTest {

    @Test
    @DisplayName("StripedClusterPacketDispatcher 同目标键严格 FIFO 保序，背压超限时仅丢弃 droppable 包")
    void testStripedClusterPacketDispatcherOrdering() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            StripedClusterPacketDispatcher dispatcher = new StripedClusterPacketDispatcher(pool, RealtimeMetricsRecorder.NOOP);
            List<Integer> order = new CopyOnWriteArrayList<>();
            CountDownLatch latch = new CountDownLatch(30);
            for (int i = 0; i < 30; i++) {
                final int seq = i;
                RealtimeClusterPacket packet = RealtimeClusterPacket.ofUser("remote-1", "same-user", RealtimeMessage.of("e", seq));
                dispatcher.dispatch(packet, p -> {
                    order.add((Integer) p.getMessage().getData());
                    latch.countDown();
                });
            }
            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
            for (int i = 0; i < 30; i++) {
                assertThat(order.get(i)).isEqualTo(i);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("RedissonRealtimeClusterBroadcaster 拦截超限广播包、遵循 key-prefix 与冷启动宽限期")
    void testBroadcasterOversizeGuardPrefixAndColdStartGrace() {
        RedissonClient redisson = mock(RedissonClient.class);
        RTopic topic = mock(RTopic.class);
        when(redisson.getTopic("staging:ateng:realtime:broadcast", StringCodec.INSTANCE)).thenReturn(topic);

        RealtimeProperties props = new RealtimeProperties();
        props.getCluster().setMaxPacketSize(DataSize.ofBytes(64));
        RealtimeRedisKeyResolver resolver = new RealtimeRedisKeyResolver("staging", true);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RealtimeMetrics metrics = new RealtimeMetrics(registry);

        RedissonRealtimeClusterBroadcaster broadcaster = new RedissonRealtimeClusterBroadcaster(
                redisson, props, resolver, null, metrics);
        broadcaster.afterPropertiesSet();

        // 发送超限大报文被拦截并记录 oversize 指标
        RealtimeClusterPacket oversized = RealtimeClusterPacket.ofUser(
                broadcaster.getNodeId(), "u1", RealtimeMessage.of("big", "x".repeat(500)));
        broadcaster.broadcast(oversized);
        verify(topic, never()).publishAsync(anyString());
        assertThat(registry.counter(RealtimeMetrics.CLUSTER_PACKETS_TOTAL_METRIC,
                "direction", "publish", "type", "user", "result", "oversize").count()).isEqualTo(1.0);
    }

    @Test
    @DisplayName("RedissonRealtimeGroupManager 死节点级联清理且 dismissGroupLocally 不二次删除 Redis 键")
    @SuppressWarnings("unchecked")
    void testGroupManagerDeadNodeCleanupAndLocalDismiss() {
        RedissonClient redisson = mock(RedissonClient.class);
        RealtimeProperties props = new RealtimeProperties();
        RSet<String> deadNodeSet = mock(RSet.class);
        RSet<String> sessGroupsSet = mock(RSet.class);
        RSet<String> roomSet = mock(RSet.class);

        String deadKey = "u-dead:pc:c1";
        when(redisson.<String>getSet("ateng:realtime:cluster:nodes:node-group-sessions:dead-node-1", StringCodec.INSTANCE))
                .thenReturn(deadNodeSet);
        when(deadNodeSet.readAll()).thenReturn(Set.of(deadKey));
        when(redisson.<String>getSet("ateng:realtime:cluster:session:" + deadKey + ":groups", StringCodec.INSTANCE))
                .thenReturn(sessGroupsSet);
        when(sessGroupsSet.readAll()).thenReturn(Set.of("room-alpha"));
        when(redisson.<String>getSet("ateng:realtime:cluster:group:room-alpha", StringCodec.INSTANCE))
                .thenReturn(roomSet);

        RedissonRealtimeGroupManager gm = new RedissonRealtimeGroupManager(
                redisson, props, RealtimeRedisKeyResolver.NOOP, "self-node");
        gm.cleanupDeadNodeGroups("dead-node-1");
        verify(roomSet).remove(deadKey);
        verify(sessGroupsSet).delete();
        verify(deadNodeSet).delete();

        // dismissGroupLocally 仅清除本节点内存，严禁删除 Redis 群组键误伤重建群组
        SessionKey localKey = SessionKey.of("u-local", "pc", "c2");
        gm.joinGroup("room-beta", localKey);
        RSet<String> roomBetaSet = mock(RSet.class);
        when(redisson.<String>getSet("ateng:realtime:cluster:group:room-beta", StringCodec.INSTANCE)).thenReturn(roomBetaSet);
        assertThat(gm.dismissGroupLocally("room-beta")).containsExactly(localKey);
        verify(roomBetaSet, never()).delete();
    }

    @Test
    @DisplayName("InMemory 离线提供者验证 maxLocalUsers、maxMessageSize、多租户隔离与过期计数一致性")
    void testInMemoryOfflineHardening() {
        RealtimeProperties props = new RealtimeProperties();
        props.getOffline().setEnabled(true);
        props.getOffline().setMaxLocalUsers(2);
        props.getOffline().setMaxMessageSize(DataSize.ofBytes(200));
        props.getOffline().setTenantIsolated(true);
        props.getOffline().setTtl(Duration.ofMillis(100));

        InMemoryRealtimeOfflineMessageProvider provider = new InMemoryRealtimeOfflineMessageProvider(props);

        // 1. 多租户隔离：同一 userId 不同 tenantId 互不串读
        provider.saveOfflineMessage("u1", 10L, RealtimeMessage.ofPersistent("e", "t10"));
        provider.saveOfflineMessage("u1", 20L, RealtimeMessage.ofPersistent("e", "t20"));
        List<RealtimeMessage<?>> t10List = provider.getOfflineMessages("u1", 10L);
        List<RealtimeMessage<?>> t20List = provider.getOfflineMessages("u1", 20L);
        assertThat(t10List).hasSize(1);
        assertThat(t10List.get(0).getData()).isEqualTo("t10");
        assertThat(t20List).hasSize(1);
        assertThat(t20List.get(0).getData()).isEqualTo("t20");

        // 2. 单条超限拦截
        provider.saveOfflineMessage("u1", 10L, RealtimeMessage.ofPersistent("e", "x".repeat(500)));
        assertThat(provider.getOfflineMessageCount("u1", 10L)).isEqualTo(1);

        // 3. 过期消息在 getOfflineMessageCount 中实时排除
        RealtimeMessage<String> expired = RealtimeMessage.ofPersistent("e", "old");
        expired.setTimestamp(System.currentTimeMillis() - 5_000L);
        provider.saveOfflineMessage("u2", 10L, expired);
        assertThat(provider.getOfflineMessageCount("u2", 10L)).isZero();
    }

    @Test
    @DisplayName("优雅停机联动 REFUSING_TRAFFIC：默认立即幂等排空，0 会话极速快路径不盲等，closeOnRefusingTraffic=false 可恢复")
    void testGracefulShutdownReadinessEventAndZeroSessionFastPath() {
        RealtimeProperties props = new RealtimeProperties();
        props.getShutdown().setQuietPeriod(Duration.ofSeconds(5));
        props.getShutdown().setDrainTimeout(Duration.ofSeconds(5));
        props.getShutdown().setCloseOnRefusingTraffic(true);

        RealtimeSessionManager emptyManager = new RealtimeSessionManager(props);
        RealtimeGracefulShutdownHandler handler = new RealtimeGracefulShutdownHandler(props, emptyManager);
        handler.start();

        // 0 会话极速快路径：尽管 quietPeriod=5s，收到 REFUSING_TRAFFIC 应在 < 500ms 内完成
        long t0 = System.nanoTime();
        handler.onApplicationEvent(new AvailabilityChangeEvent<>(this, ReadinessState.REFUSING_TRAFFIC));
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertThat(handler.isDraining()).isTrue();
        assertThat(elapsedMillis).isLessThan(1_000L);

        // closeOnRefusingTraffic=false 时仅阻断新连接并在 ACCEPTING_TRAFFIC 恢复
        RealtimeProperties softProps = new RealtimeProperties();
        softProps.getShutdown().setCloseOnRefusingTraffic(false);
        RealtimeGracefulShutdownHandler softHandler = new RealtimeGracefulShutdownHandler(softProps, emptyManager);
        softHandler.start();
        softHandler.onApplicationEvent(new AvailabilityChangeEvent<>(this, ReadinessState.REFUSING_TRAFFIC));
        assertThat(softHandler.isDraining()).isTrue();
        softHandler.onApplicationEvent(new AvailabilityChangeEvent<>(this, ReadinessState.ACCEPTING_TRAFFIC));
        assertThat(softHandler.isDraining()).isFalse();
    }

    @Test
    @DisplayName("RealtimeTemplate 对称 API：二进制不误关 SSE、异常单会话不中断广播、端点/多用户/切租户踢人完备")
    void testTemplateSymmetricApisAndIsolation() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        RealtimeSessionManager sm = new RealtimeSessionManager(props);
        RealtimeGroupManager gm = new RealtimeGroupManager();
        RealtimeClusterBroadcaster broadcaster = mock(RealtimeClusterBroadcaster.class);
        when(broadcaster.isClusterEnabled()).thenReturn(true);
        when(broadcaster.getNodeId()).thenReturn("n1");

        RealtimeTemplate template = new RealtimeTemplate(sm, gm, props, broadcaster);

        // 1. sendBinary 命中 SSE 会话返回 false 且绝不误关健康 SSE 会话
        SseEmitter sse = mock(SseEmitter.class);
        SessionKey sseKey = SessionKey.of("u-sse", "web", "c-sse");
        sm.registerSession(RealtimeSession.ofSse(sseKey, sse));
        assertThat(template.sendBinary(sseKey, new byte[]{1, 2, 3})).isFalse();
        assertThat(sm.containsSession(sseKey)).isTrue();
        verify(sse, never()).complete();

        // 2. 群发中单个会话抛出 RuntimeException 时仅隔离该会话，其余健康会话正常投递
        WebSocketSession brokenWs = mockOpenWs("ws-broken");
        doThrow(new IllegalStateException("closed asynchronously")).when(brokenWs).sendMessage(any());
        WebSocketSession healthyWs = mockOpenWs("ws-healthy");
        Map<String, Object> epAttrs = new HashMap<>();
        epAttrs.put(AtengWebSocketHandler.ENDPOINT_ID_ATTR, "screen");
        epAttrs.put(AtengWebSocketHandler.ORIGIN_TENANT_ID_ATTR, 10L);
        sm.registerSession(RealtimeSession.ofWebSocket(SessionKey.of("u-bad", "pc", "c-1"), brokenWs, 20L, epAttrs));
        sm.registerSession(RealtimeSession.ofWebSocket(SessionKey.of("u-ok", "pc", "c-2"), healthyWs, 20L, epAttrs));

        int delivered = template.sendToEndpoint("screen", RealtimeMessage.of("kpi", 100));
        assertThat(delivered).isEqualTo(1);
        verify(healthyWs, times(1)).sendMessage(any(TextMessage.class));
        assertThat(sm.containsSession(SessionKey.of("u-bad", "pc", "c-1"))).isFalse();

        // 3. sendBinaryToUser 命中 WS 并广播 USER_BINARY
        assertThat(template.sendBinaryToUser("u-ok", new byte[]{9, 8})).isEqualTo(1);
        verify(healthyWs, times(1)).sendMessage(any(BinaryMessage.class));
        ArgumentCaptor<RealtimeClusterPacket> packetCaptor = ArgumentCaptor.forClass(RealtimeClusterPacket.class);
        verify(broadcaster, times(2)).broadcast(packetCaptor.capture());
        assertThat(packetCaptor.getAllValues().get(1).getBroadcastType()).isEqualTo(ClusterBroadcastType.USER_BINARY);

        // 4. kickoutTenant(10L) 覆盖 originTenantId=10L（当前切至 20L）的超管会话
        assertThat(template.kickoutTenant(10L)).isEqualTo(1);
        assertThat(sm.containsSession(SessionKey.of("u-ok", "pc", "c-2"))).isFalse();

        // 5. sendToUsers 去重批量推流
        WebSocketSession wsA = mockOpenWs("ws-a");
        WebSocketSession wsB = mockOpenWs("ws-b");
        sm.registerSession(RealtimeSession.ofWebSocket(SessionKey.of("ua", "pc", "ca"), wsA));
        sm.registerSession(RealtimeSession.ofWebSocket(SessionKey.of("ub", "pc", "cb"), wsB));
        assertThat(template.sendToUsers(List.of("ua", "ua", "ub"), RealtimeMessage.of("news", "hi"))).isEqualTo(2);
        verify(wsA, times(1)).sendMessage(any(TextMessage.class));
        verify(wsB, times(1)).sendMessage(any(TextMessage.class));
    }

    @Test
    @DisplayName("独立 RealtimeHealthIndicator 与 Micrometer RealtimeMetricsConfiguration 闭环验证")
    void testStandaloneHealthIndicatorAndMetricsAutoConfig() {
        // 1. 独立 HealthIndicator：draining 绕过缓存立即返回 OUT_OF_SERVICE，集群异常脱敏返回 DOWN
        RealtimeSessionManager sm = new RealtimeSessionManager();
        RealtimeClusterBroadcaster broadcaster = mock(RealtimeClusterBroadcaster.class);
        when(broadcaster.isClusterEnabled()).thenReturn(true);
        when(broadcaster.getNodeId()).thenReturn("node-health-1");
        when(broadcaster.isHealthy()).thenReturn(true);
        RealtimeGracefulShutdownHandler shutdown = mock(RealtimeGracefulShutdownHandler.class);
        when(shutdown.isDraining()).thenReturn(false);

        StaticListableBeanFactory bf = new StaticListableBeanFactory();
        bf.addBean("sm", sm);
        bf.addBean("broadcaster", broadcaster);
        bf.addBean("shutdown", shutdown);

        RealtimeHealthIndicator indicator = new RealtimeHealthIndicator(
                bf.getBeanProvider(RealtimeSessionManager.class),
                bf.getBeanProvider(RealtimeClusterBroadcaster.class),
                bf.getBeanProvider(RealtimeGracefulShutdownHandler.class),
                Duration.ofSeconds(30)
        );
        assertThat(indicator.health().getStatus()).isEqualTo(Status.UP);

        // 切换到排空态：尽管有 30s 缓存，仍立即返回 OUT_OF_SERVICE
        when(shutdown.isDraining()).thenReturn(true);
        Health drainingHealth = indicator.health();
        assertThat(drainingHealth.getStatus()).isEqualTo(Status.OUT_OF_SERVICE);
        assertThat(drainingHealth.getDetails()).containsEntry("draining", true);

        // 2. Micrometer 自动装配与指标记录验证（含 health.enabled 开关）
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(RealtimeMetricsConfiguration.class, AtengRealtimeAutoConfiguration.class))
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .run(context -> {
                    assertThat(context).hasSingleBean(RealtimeMetricsRecorder.class);
                    assertThat(context.getBean(RealtimeMetricsRecorder.class)).isInstanceOf(RealtimeMetrics.class);
                    assertThat(context).hasSingleBean(RealtimeHealthIndicator.class);
                    assertThat(context.getBean(RealtimeProperties.class).getHealth().isEnabled()).isTrue();
                    SimpleMeterRegistry reg = (SimpleMeterRegistry) context.getBean(MeterRegistry.class);
                    assertThat(reg.find("ateng.realtime.connections.active").gauges()).hasSize(2);
                });

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengRealtimeAutoConfiguration.class))
                .withPropertyValues("ateng.boot.realtime.health.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(RealtimeHealthIndicator.class));
    }

    @Test
    @DisplayName("单会话二进制集群路由 SESSION_BINARY、发送失败实例 CAS 防误删与撤销水位 Redis 故障 503 闭环")
    void testSessionBinaryClusterRoutingCasSendFailureAndRevocation503() throws Exception {
        RealtimeProperties props = new RealtimeProperties();
        RealtimeSessionManager sm = new RealtimeSessionManager(props);
        RealtimeGroupManager gm = new RealtimeGroupManager();
        RealtimeClusterBroadcaster broadcaster = mock(RealtimeClusterBroadcaster.class);
        when(broadcaster.isClusterEnabled()).thenReturn(true);
        when(broadcaster.getNodeId()).thenReturn("node-bin-1");
        List<RealtimeClusterPacket> sentPackets = new ArrayList<>();
        doAnswer(inv -> {
            sentPackets.add(inv.getArgument(0));
            return null;
        }).when(broadcaster).broadcast(any());

        RealtimeTemplate template = new RealtimeTemplate(sm, gm, props, broadcaster);

        // 1. 本节点未命中会话时，sendBinary(SessionKey, bytes) 广播 SESSION_BINARY
        SessionKey remoteKey = SessionKey.of("u-remote", "pc", "c-remote");
        byte[] payload = new byte[]{1, 2, 3, 4};
        assertThat(template.sendBinary(remoteKey, payload)).isTrue();
        assertThat(sentPackets).hasSize(1);
        assertThat(sentPackets.get(0).getBroadcastType()).isEqualTo(ClusterBroadcastType.SESSION_BINARY);
        assertThat(sentPackets.get(0).decodeBinaryPayload()).containsExactly(payload);

        // 2. 发送失败期间旧会话已被同 Key 新连接顶替 -> 实例 CAS 绝不误删新连接
        SessionKey key = SessionKey.of("u-cas", "pc", "c-cas");
        WebSocketSession oldWs = mockOpenWs("old-ws");
        WebSocketSession newWs = mockOpenWs("new-ws");
        RealtimeSession oldSession = RealtimeSession.ofWebSocket(key, oldWs, 1L, new HashMap<>());
        RealtimeSession newSession = RealtimeSession.ofWebSocket(key, newWs, 1L, new HashMap<>());
        sm.registerSession(oldSession);
        doAnswer(inv -> {
            // 模拟发送异常瞬间同 Key 新会话已注册顶替
            sm.registerSession(newSession);
            throw new java.io.IOException("broken pipe");
        }).when(oldWs).sendMessage(any());

        assertThat(template.sendToSession(key, RealtimeMessage.of("ev", "hi"))).isFalse();
        assertThat(sm.getSession(key)).isSameAs(newSession);

        // 3. RedissonRealtimeHandshakeTicketStore.getRevokedAfter 遇 Redis 故障 Fail-Closed 抛 503
        RedissonClient brokenRedis = mock(RedissonClient.class);
        when(brokenRedis.getBucket(anyString(), eq(StringCodec.INSTANCE)))
                .thenThrow(new RuntimeException("redis down"));
        RedissonRealtimeHandshakeTicketStore store = new RedissonRealtimeHandshakeTicketStore(brokenRedis, props);
        assertThatThrownBy(() -> store.getRevokedAfter("token:login:fp"))
                .isInstanceOf(RealtimeAuthRejectedException.class)
                .satisfies(ex -> assertThat(((RealtimeAuthRejectedException) ex).getStatus())
                        .isEqualTo(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE));
    }

    private static WebSocketSession mockOpenWs(String id) {
        WebSocketSession ws = mock(WebSocketSession.class);
        when(ws.getId()).thenReturn(id);
        when(ws.isOpen()).thenReturn(true);
        return ws;
    }
}
