package io.github.atengk.boot.sample.realtime;

import cn.dev33.satoken.stp.StpUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicket;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicketService;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicketStore;
import io.github.atengk.boot.realtime.auth.RealtimeTokenFingerprintUtil;
import io.github.atengk.boot.realtime.auth.RedissonRealtimeHandshakeTicketStore;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterMetricsProvider;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterPacket;
import io.github.atengk.boot.realtime.cluster.RealtimeRedisKeyResolver;
import io.github.atengk.boot.realtime.cluster.RedissonClusterMetricsReporter;
import io.github.atengk.boot.realtime.cluster.RedissonRealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.enums.ClusterBroadcastType;
import io.github.atengk.boot.realtime.enums.CoalesceMode;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.group.RedissonRealtimeGroupManager;
import io.github.atengk.boot.realtime.health.RealtimeHealthIndicator;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.spi.RedissonRealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.template.RealtimeCoalescer;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.redisson.api.RMap;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RSet;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;
import org.springframework.web.socket.WebSocketSession;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 场景 8：全 7 大真实 Redis 分布式协同与单机离线双模自适应联调实测
 * <p>
 * 遵循 ADR-0028 与 ADR-0061 规范，一套断言覆盖双模运行：
 * <ul>
 *     <li>CI 离线模式（{@code !local}）：依托单机内存保底组件 100% 离线秒级通过；</li>
 *     <li>Local 真实模式（{@code -Dspring.profiles.active=local}）：直连物理 Redis 服务，
 *         全真端到端实测 Pub/Sub 跨节点广播与防反射、短票据 Lua 并发防双花与撤销水位、心跳 Lua TIME + CAS 死节点清场、
 *         分布式群组死节点级联清理、离线消息 Lua 原子拉删与同毫秒单调保序、微批合流与 Sa-Token 单端精准强退，
 *         并在 {@code @AfterEach} 中零残留清空所有测试键。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-29
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Slf4j
@DisplayName("场景 8: 全 7 大分布式集群协同与离线消息双模自适应实测")
class RealtimeClusterDualModeScenarioTest {

    private static final String TEST_GROUP_ID = "local-test-group-001";
    private static final String TEST_DEAD_GROUP_ID = "local-test-dead-group-001";
    private static final String TEST_DEAD_NODE_ID = "local-test-dead-node-001";
    private static final String TEST_USER_ID = "local-test-user-001";
    private static final String TEST_OFFLINE_ATOMIC_USER = "local-test-atomic-user-001";
    private static final String TEST_SATOKEN_USER = "local-test-satoken-user-001";

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private Environment environment;

    @Autowired
    private RealtimeProperties realtimeProperties;

    @Autowired
    private RealtimeTemplate realtimeTemplate;

    @Autowired
    private RealtimeSessionManager sessionManager;

    @Autowired
    private RealtimeGroupManager groupManager;

    @Autowired
    private RealtimeClusterBroadcaster clusterBroadcaster;

    @Autowired
    private RealtimeClusterMetricsProvider clusterMetricsProvider;

    @Autowired
    private RealtimeHandshakeTicketService ticketService;

    @Autowired
    private RealtimeHandshakeTicketStore ticketStore;

    @Autowired
    private RealtimeRedisKeyResolver keyResolver;

    @Autowired(required = false)
    private RealtimeOfflineMessageProvider offlineMessageProvider;

    @Autowired(required = false)
    private RealtimeHealthIndicator realtimeHealthIndicator;

    @Autowired(required = false)
    private RedissonClient redissonClient;

    private boolean isLocalProfile() {
        return Arrays.asList(environment.getActiveProfiles()).contains("local");
    }

    @BeforeEach
    @AfterEach
    void cleanUp() {
        if (sessionManager != null) {
            for (RealtimeSession s : sessionManager.getAllSessions()) {
                sessionManager.removeAndClose(s.getSessionKey(), RealtimeCloseStatus.NORMAL);
            }
        }
        if (realtimeTemplate != null) {
            for (String g : List.of(TEST_GROUP_ID, TEST_DEAD_GROUP_ID)) {
                try {
                    realtimeTemplate.dismissGroup(g);
                } catch (Throwable ignored) {
                }
            }
            for (String u : List.of(TEST_USER_ID, TEST_OFFLINE_ATOMIC_USER, TEST_SATOKEN_USER)) {
                try {
                    realtimeTemplate.clearOfflineMessages(u);
                } catch (Throwable ignored) {
                }
            }
        }
        try {
            StpUtil.logout(TEST_SATOKEN_USER);
        } catch (Throwable ignored) {
        }
        if (isLocalProfile() && redissonClient != null) {
            try {
                // 清理所有以 local-test 命名的测试键（兼容任意全局 ateng.boot.redis.key-prefix）
                redissonClient.getKeys().deleteByPattern("*local-test*");
                // 移除注入的模拟死节点 Hash 字段
                String nodesHashKey = keyResolver.resolveKey(realtimeProperties.getCluster().getNodesHashKey());
                redissonClient.getMap(nodesHashKey, StringCodec.INSTANCE).remove(TEST_DEAD_NODE_ID);
            } catch (Throwable ignored) {
            }
        }
    }

    @Test
    @DisplayName("场景 8.1：双模驱动自动装配、独立健康探针与集群通道探活断言")
    void testDriverAssemblyModeAndHealth() {
        assertThat(realtimeHealthIndicator).isNotNull();
        assertThat(realtimeHealthIndicator.health().getStatus()).isEqualTo(Status.UP);
        assertThat(clusterBroadcaster.isHealthy()).isTrue();

        if (isLocalProfile()) {
            log.info("[Local-Real-Test] 当前处于 local 模式，验证全套 Redisson 分布式驱动与真实 Redis 连通性");
            assertThat(redissonClient).isNotNull();
            assertThat(clusterBroadcaster).isInstanceOf(RedissonRealtimeClusterBroadcaster.class);
            assertThat(clusterMetricsProvider).isInstanceOf(RedissonClusterMetricsReporter.class);
            assertThat(groupManager).isInstanceOf(RedissonRealtimeGroupManager.class);
            assertThat(offlineMessageProvider).isInstanceOf(RedissonRealtimeOfflineMessageProvider.class);
            assertThat(ticketStore).isInstanceOf(RedissonRealtimeHandshakeTicketStore.class);
        } else {
            log.info("[CI-Standalone-Test] 当前处于非 local 模式，验证单机保底组件平稳运行");
            assertThat(groupManager).isNotNull();
            assertThat(offlineMessageProvider).isNotNull();
        }
    }

    @Test
    @DisplayName("场景 8.2：跨节点 Pub/Sub 广播、防反射自过滤、StringCodec 与二进制跨节点推送实测")
    void testCrossNodePubSubAntiReflectionAndBinaryBroadcast() throws Exception {
        if (!isLocalProfile() || redissonClient == null) {
            assertThat(clusterBroadcaster.isClusterEnabled()).isFalse();
            return;
        }
        // 启动真实对端节点 B，共享同一物理 Redis 与前缀解析器
        RedissonRealtimeClusterBroadcaster peerNodeB = new RedissonRealtimeClusterBroadcaster(
                redissonClient, realtimeProperties, keyResolver, null, RealtimeMetricsRecorder.NOOP);
        peerNodeB.afterPropertiesSet();
        try {
            CountDownLatch textLatch = new CountDownLatch(1);
            CountDownLatch binaryLatch = new CountDownLatch(1);
            AtomicReference<RealtimeClusterPacket> receivedText = new AtomicReference<>();
            AtomicReference<RealtimeClusterPacket> receivedBinary = new AtomicReference<>();
            AtomicInteger selfReflectionCount = new AtomicInteger(0);

            clusterBroadcaster.addConsumer(p -> {
                if (clusterBroadcaster.getNodeId().equals(p.getSourceNodeId())) {
                    selfReflectionCount.incrementAndGet();
                }
            });
            peerNodeB.addConsumer(packet -> {
                if (packet.getBroadcastType() == ClusterBroadcastType.USER
                        && TEST_USER_ID.equals(packet.getTargetKey())) {
                    receivedText.set(packet);
                    textLatch.countDown();
                } else if (packet.getBroadcastType() == ClusterBroadcastType.USER_BINARY
                        && TEST_USER_ID.equals(packet.getTargetKey())) {
                    receivedBinary.set(packet);
                    binaryLatch.countDown();
                }
            });

            // 1. 节点 A 发出文本广播 -> 节点 B 精准接收，节点 A 零自反射
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofUser(
                    clusterBroadcaster.getNodeId(), TEST_USER_ID, RealtimeMessage.of("cluster:ping", "hello-peer")));
            assertThat(textLatch.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(receivedText.get().getMessage().getData()).isEqualTo("hello-peer");
            assertThat(selfReflectionCount.get()).isZero();

            // 2. 节点 A 发出二进制帧广播 -> 节点 B 精准解码还原字节数组
            byte[] payload = "binary-over-redis-pubsub".getBytes(StandardCharsets.UTF_8);
            realtimeTemplate.sendBinaryToUser(TEST_USER_ID, payload);
            assertThat(binaryLatch.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(receivedBinary.get().decodeBinaryPayload()).containsExactly(payload);
        } finally {
            peerNodeB.destroy();
        }
    }

    @Test
    @DisplayName("场景 8.3：一次性短票据 Lua 并发防双花、主动撤销与令牌撤销水位阻断实测")
    void testShortTicketLuaConcurrentAntiDoubleSpendRevokeAndWatermark() throws Exception {
        // 1. 签发一次性票据，8 线程同时并发核销 -> 严格仅 1 线程成功（防双花）
        String token = ticketService.issueTicket(RealtimeHandshakeTicket.builder()
                .userId(TEST_USER_ID)
                .loginType("login")
                .build());
        assertThat(token).startsWith("rtkt_");

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<RealtimeHandshakeTicket>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return ticketService.consumeTicket(token);
                }));
            }
            start.countDown();
            int winnerCount = 0;
            for (Future<RealtimeHandshakeTicket> f : futures) {
                if (f.get(5, TimeUnit.SECONDS) != null) {
                    winnerCount++;
                }
            }
            assertThat(winnerCount).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        // 2. 主动撤销尚未消费的短票据
        String revocable = ticketService.issueTicket(RealtimeHandshakeTicket.builder().userId(TEST_USER_ID).build());
        assertThat(ticketService.revokeTicket(revocable)).isTrue();
        assertThat(ticketService.revokeTicket(revocable)).isFalse();
        assertThat(ticketService.consumeTicket(revocable)).isNull();

        // 3. 令牌撤销水位（Redis Lua MARK_REVOKED_LUA）：强退前签发的票据被即时判定为作废
        String fp = RealtimeTokenFingerprintUtil.fingerprint("local-test-source-token");
        RealtimeHandshakeTicket preIssued = RealtimeHandshakeTicket.builder()
                .userId(TEST_USER_ID)
                .loginType("login")
                .sourceTokenFingerprint(fp)
                .issuedAt(System.currentTimeMillis() - 500L)
                .build();
        ticketService.revokeTokenTickets("login", fp);
        assertThat(ticketService.isTicketRevoked(preIssued)).isTrue();
    }

    @Test
    @DisplayName("场景 8.4：集群心跳 Lua TIME 上报、纯只读 CQS 聚合与 CAS 死节点及群组级联清场实测")
    void testClusterHeartbeatServerTimeCasEvictionAndReadOnlyCqs() {
        if (!isLocalProfile() || redissonClient == null
                || !(clusterMetricsProvider instanceof RedissonClusterMetricsReporter reporter)
                || !(groupManager instanceof RedissonRealtimeGroupManager)) {
            assertThat(realtimeTemplate.getClusterOnlineCount()).isGreaterThanOrEqualTo(0);
            return;
        }

        // 使用独立测试 Hash 键空间构建非调度态 Reporter + GroupManager，避免与 Spring 容器后台 5s 定时心跳产生时间窗竞态
        RealtimeProperties isolatedProps = new RealtimeProperties();
        isolatedProps.getCluster().setNodesHashKey("ateng:realtime:cluster:local-test-nodes");
        isolatedProps.getCluster().setGroupKeyPrefix("ateng:realtime:cluster:local-test-group:");
        isolatedProps.getCluster().setSessionGroupsKeyPrefix("ateng:realtime:cluster:local-test-session:");
        RedissonRealtimeGroupManager isolatedGm = new RedissonRealtimeGroupManager(
                redissonClient, isolatedProps, keyResolver, clusterBroadcaster.getNodeId());
        RedissonClusterMetricsReporter isolatedReporter = new RedissonClusterMetricsReporter(
                redissonClient, isolatedProps, sessionManager, clusterBroadcaster, keyResolver, null,
                isolatedGm::cleanupDeadNodeGroups);

        String isolatedNodesHashKey = isolatedReporter.getNodesHashKey();
        RMap<String, String> isolatedNodesMap = redissonClient.getMap(isolatedNodesHashKey, StringCodec.INSTANCE);
        try {
            // 1. 写入模拟已超时失联死节点（心跳滞后 5 分钟）及其残留群组三向索引
            String deadSessionFmt = "local-test-dead-u:pc:dead-c1";
            RSet<String> deadRoom = redissonClient.getSet(
                    isolatedGm.getGroupKey(TEST_DEAD_GROUP_ID), StringCodec.INSTANCE);
            deadRoom.add(deadSessionFmt);
            RSet<String> deadSessionGroups = redissonClient.getSet(
                    isolatedGm.getSessionGroupsKey(SessionKey.parse(deadSessionFmt)), StringCodec.INSTANCE);
            deadSessionGroups.add(TEST_DEAD_GROUP_ID);
            RSet<String> deadNodeGroupSet = redissonClient.getSet(
                    isolatedGm.getNodeGroupSessionsKey(TEST_DEAD_NODE_ID), StringCodec.INSTANCE);
            deadNodeGroupSet.add(deadSessionFmt);

            long expiredTs = System.currentTimeMillis() - 300_000L;
            isolatedNodesMap.put(TEST_DEAD_NODE_ID, "99:" + expiredTs);

            // 2. CQS 纯只读验证：getClusterOnlineCount 忽略死节点的 99，且绝不删除死节点条目
            int totalBefore = isolatedReporter.getClusterOnlineCount();
            assertThat(totalBefore).isLessThan(99);
            assertThat(isolatedNodesMap.containsKey(TEST_DEAD_NODE_ID)).isTrue();

            // 3. reportMetrics 通过 Redis 服务端 TIME 上报本节点并 CAS 摘除死节点 + 级联清场分布式群组
            isolatedReporter.reportMetrics();
            String selfVal = isolatedNodesMap.get(clusterBroadcaster.getNodeId());
            assertThat(selfVal).isNotNull().contains(":");
            assertThat(isolatedNodesMap.containsKey(TEST_DEAD_NODE_ID)).isFalse();
            assertThat(deadRoom.contains(deadSessionFmt)).isFalse();
            assertThat(deadNodeGroupSet.isExists()).isFalse();

            // 4. 同时断言 Spring 容器托管的实时 Reporter 正常可用
            assertThat(reporter.getClusterOnlineCount()).isGreaterThanOrEqualTo(0);
        } finally {
            isolatedNodesMap.delete();
        }
    }

    @Test
    @DisplayName("场景 8.5：分布式群组成员加入、远端 dismissGroupLocally 护键与全域解散实测")
    void testClusterGroupLifecycleAndDismissal() {
        SessionKey sessionKey1 = SessionKey.of("local-test-user-A", "device-1", "sess-001");
        SessionKey sessionKey2 = SessionKey.of("local-test-user-B", "device-2", "sess-002");

        assertThat(groupManager.joinGroup(TEST_GROUP_ID, sessionKey1)).isTrue();
        assertThat(groupManager.joinGroup(TEST_GROUP_ID, sessionKey2)).isTrue();
        assertThat(realtimeTemplate.getClusterGroupMemberCount(TEST_GROUP_ID)).isEqualTo(2);
        assertThat(realtimeTemplate.getClusterGroupMembers(TEST_GROUP_ID)).contains(sessionKey1, sessionKey2);

        if (isLocalProfile() && redissonClient != null && groupManager instanceof RedissonRealtimeGroupManager redissonGm) {
            RSet<String> rSet = redissonClient.getSet(redissonGm.getGroupKey(TEST_GROUP_ID), StringCodec.INSTANCE);
            assertThat(rSet.isExists()).isTrue();
            assertThat(rSet.size()).isEqualTo(2);

            // 验证 dismissGroupLocally 仅清除本节点内存，严禁误删 Redis 物理群组键
            assertThat(redissonGm.dismissGroupLocally(TEST_GROUP_ID)).containsExactlyInAnyOrder(sessionKey1, sessionKey2);
            assertThat(rSet.isExists()).isTrue();
            assertThat(rSet.size()).isEqualTo(2);

            // 重新登记后执行完整离开与解散验证
            groupManager.joinGroup(TEST_GROUP_ID, sessionKey1);
            groupManager.joinGroup(TEST_GROUP_ID, sessionKey2);
        }

        assertThat(groupManager.leaveGroup(TEST_GROUP_ID, sessionKey1)).isTrue();
        realtimeTemplate.dismissGroup(TEST_GROUP_ID);
        assertThat(realtimeTemplate.getClusterGroupMemberCount(TEST_GROUP_ID)).isZero();

        if (isLocalProfile() && redissonClient != null && groupManager instanceof RedissonRealtimeGroupManager redissonGm) {
            RSet<String> rSet = redissonClient.getSet(redissonGm.getGroupKey(TEST_GROUP_ID), StringCodec.INSTANCE);
            assertThat(rSet.isExists()).isFalse();
        }
    }

    @Test
    @DisplayName("场景 8.6：离线消息同毫秒单调保序、18 位 Snowflake Last-Event-ID 兜底与 Lua 并发原子拉删实测")
    void testOfflineMessagesMonotonicSameMsSnowflakeAndAtomicLuaPull() throws Exception {
        // 1. 同一毫秒连续写入 10 条持久化消息 -> 严格保留 FIFO 顺序
        long fixedTs = System.currentTimeMillis();
        for (int i = 0; i < 10; i++) {
            RealtimeMessage<Map<String, Object>> msg = RealtimeMessage.<Map<String, Object>>builder()
                    .id("local-test-msg-" + i)
                    .event("chat:msg")
                    .data(Map.of("seq", i))
                    .timestamp(fixedTs)
                    .persistent(true)
                    .build();
            realtimeTemplate.sendToUser(TEST_OFFLINE_ATOMIC_USER, msg);
        }

        List<RealtimeMessage<?>> all = realtimeTemplate.getOfflineMessages(TEST_OFFLINE_ATOMIC_USER);
        assertThat(all).hasSize(10);
        for (int i = 0; i < 10; i++) {
            assertThat(all.get(i).getId()).isEqualTo("local-test-msg-" + i);
        }

        // 2. 精确 ID 游标重放 + 已被淘汰 18 位 Snowflake ID 回退全部未过期消息（不丢增量）
        List<RealtimeMessage<?>> sinceCursor = realtimeTemplate.getOfflineMessagesSince(TEST_OFFLINE_ATOMIC_USER, "local-test-msg-7");
        assertThat(sinceCursor).hasSize(2);
        assertThat(sinceCursor.get(0).getId()).isEqualTo("local-test-msg-8");
        List<RealtimeMessage<?>> sinceEvictedSnowflake = realtimeTemplate.getOfflineMessagesSince(
                TEST_OFFLINE_ATOMIC_USER, "187654321098765432");
        assertThat(sinceEvictedSnowflake).hasSize(10);

        // 3. 6 线程并发 pullAndClearOfflineMessages -> 单键 Lua ZRANGE+DEL 保障严格仅 1 线程拉走全部 10 条，零重复投递
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return realtimeTemplate.pullAndClearOfflineMessages(TEST_OFFLINE_ATOMIC_USER).size();
                }));
            }
            start.countDown();
            int totalPulled = 0;
            int nonEmptyThreads = 0;
            for (Future<Integer> f : futures) {
                int count = f.get(5, TimeUnit.SECONDS);
                totalPulled += count;
                if (count > 0) {
                    nonEmptyThreads++;
                }
            }
            assertThat(totalPulled).isEqualTo(10);
            assertThat(nonEmptyThreads).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        if (isLocalProfile() && redissonClient != null) {
            String offlineKey = keyResolver.resolveKey(realtimeProperties.getOffline().getKeyPrefix() + TEST_OFFLINE_ATOMIC_USER);
            RScoredSortedSet<String> zset = redissonClient.getScoredSortedSet(offlineKey, StringCodec.INSTANCE);
            assertThat(zset.isExists()).isFalse();
        }
    }

    @Test
    @DisplayName("场景 8.7：有界微批合流（含 null 元素防 NPE）与 Sa-Token 单端精准强退不误伤另一设备实测")
    void testCoalescerNullSafeAndSaTokenSingleDeviceLogout() throws Exception {
        // 1. 验证合流器 MICRO_BATCH 容忍 null 负载与 droppable 透传
        List<RealtimeMessage<?>> emitted = new CopyOnWriteArrayList<>();
        RealtimeCoalescer coalescer = new RealtimeCoalescer(realtimeProperties, (g, m) -> emitted.add(m), null);
        coalescer.submit(TEST_GROUP_ID, "k-null", RealtimeMessage.ofDroppable("tick", null), CoalesceMode.MICRO_BATCH);
        coalescer.submit(TEST_GROUP_ID, "k-null", RealtimeMessage.ofDroppable("tick", "ok"), CoalesceMode.MICRO_BATCH);
        coalescer.flushAll();
        assertThat(emitted).hasSize(1);
        assertThat(emitted.get(0).isDroppableFlag()).isTrue();
        @SuppressWarnings("unchecked")
        List<Object> batch = (List<Object>) emitted.get(0).getData();
        assertThat(batch).containsExactly(null, "ok");

        // 2. 通过真实 HTTP 登录接口完成同账号双端（PC/APP）登录，验证仅注销设备 A Token 时精准切断设备 A 且保留设备 B，随后账号级 kickout 切断设备 B
        HttpClient httpClient = HttpClient.newHttpClient();
        String tokA = loginViaHttp(httpClient, TEST_SATOKEN_USER, "PC");
        String tokB = loginViaHttp(httpClient, TEST_SATOKEN_USER, "APP");
        assertThat(tokA).isNotBlank().isNotEqualTo(tokB);

        WebSocketSession wsA = Mockito.mock(WebSocketSession.class);
        WebSocketSession wsB = Mockito.mock(WebSocketSession.class);
        when(wsA.isOpen()).thenReturn(true);
        when(wsB.isOpen()).thenReturn(true);

        Map<String, Object> attrsA = new HashMap<>();
        attrsA.put(AtengWebSocketHandler.LOGIN_TYPE_ATTR, StpUtil.TYPE);
        attrsA.put(AtengWebSocketHandler.TOKEN_FINGERPRINT_ATTR, RealtimeTokenFingerprintUtil.fingerprint(tokA));
        Map<String, Object> attrsB = new HashMap<>();
        attrsB.put(AtengWebSocketHandler.LOGIN_TYPE_ATTR, StpUtil.TYPE);
        attrsB.put(AtengWebSocketHandler.TOKEN_FINGERPRINT_ATTR, RealtimeTokenFingerprintUtil.fingerprint(tokB));

        SessionKey keyA = SessionKey.of(TEST_SATOKEN_USER, "PC", "c-pc");
        SessionKey keyB = SessionKey.of(TEST_SATOKEN_USER, "APP", "c-app");
        sessionManager.registerSession(RealtimeSession.ofWebSocket(keyA, wsA, null, attrsA));
        sessionManager.registerSession(RealtimeSession.ofWebSocket(keyB, wsB, null, attrsB));

        StpUtil.logoutByTokenValue(tokA);
        assertThat(sessionManager.containsSession(keyA)).isFalse();
        assertThat(sessionManager.containsSession(keyB)).isTrue();
        verify(wsA).close(any());
        verify(wsB, never()).close(any());

        StpUtil.kickout(TEST_SATOKEN_USER);
        assertThat(sessionManager.containsSession(keyB)).isFalse();
        verify(wsB).close(any());
    }

    private String loginViaHttp(HttpClient httpClient, String userId, String deviceType) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/sample/realtime/auth/login?userId="
                        + userId + "&deviceType=" + deviceType))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(resp.statusCode()).isEqualTo(200);
        JsonNode node = objectMapper.readTree(resp.body());
        return node.get("data").asText();
    }
}
