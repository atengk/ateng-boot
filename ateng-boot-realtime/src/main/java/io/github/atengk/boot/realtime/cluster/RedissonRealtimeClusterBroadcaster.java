package io.github.atengk.boot.realtime.cluster;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionListener;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.BatchOptions;
import org.redisson.api.RBatch;
import org.redisson.api.RFuture;
import org.redisson.api.RMap;
import org.redisson.api.RSet;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.web.socket.CloseStatus;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * 基于 Redisson 的分布式集群广播器实现
 * <p>
 * 1. 显式采用 {@link StringCodec#INSTANCE} 收发 Redis Pub/Sub JSON，彻底杜绝双重 JSON 编码与异构编解码丢包；<br/>
 * 2. 统一通过 {@link RealtimeRedisKeyResolver} 对齐 {@code ateng.boot.redis.key-prefix}，隔离同 Redis 多环境；<br/>
 * 3. 经由 {@link StripedClusterPacketDispatcher} 将远端消费卸载至 Core 受管执行器并按 {@code targetKey} 保序排空，
 *    释放 Redisson I/O 回调线程；<br/>
 * 4. 在线态 Presence 编码写入时间以提供新节点冷启动宽限期、以本节点 {@code localUserSessions} 为绝对事实源并彻底移除非原子
 *    {@code userNodeMap.delete()} 误删竞态，支持租户作用域 {@link #isUserOnline(Object, Long)} 与停机幂等 {@code RBatch} 批量清理。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class RedissonRealtimeClusterBroadcaster implements RealtimeClusterBroadcaster, RealtimeSessionListener, InitializingBean, DisposableBean {

    private static final int PRESENCE_LOCK_STRIPES = 64;
    private static final int BATCH_CHUNK_SIZE = 200;

    private final RedissonClient redissonClient;
    private final RealtimeProperties properties;
    private final RealtimeRedisKeyResolver keyResolver;
    private final RealtimeMetricsRecorder metricsRecorder;
    private final StripedClusterPacketDispatcher packetDispatcher;

    @Getter
    private final String nodeId;
    private final List<Consumer<RealtimeClusterPacket>> consumers = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<String, Set<String>> localUserSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<String>> localTenantUserSessions = new ConcurrentHashMap<>();
    private final ReentrantLock[] userSyncLocks = createLockStripes();
    private final AtomicBoolean destroyed = new AtomicBoolean(false);

    private volatile RTopic topic;
    private volatile Integer listenerId;

    private static ReentrantLock[] createLockStripes() {
        ReentrantLock[] locks = new ReentrantLock[PRESENCE_LOCK_STRIPES];
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new ReentrantLock();
        }
        return locks;
    }

    public RedissonRealtimeClusterBroadcaster(RedissonClient redissonClient, RealtimeProperties properties) {
        this(redissonClient, properties, RealtimeRedisKeyResolver.NOOP, null, RealtimeMetricsRecorder.NOOP);
    }

    public RedissonRealtimeClusterBroadcaster(RedissonClient redissonClient,
                                              RealtimeProperties properties,
                                              RealtimeRedisKeyResolver keyResolver,
                                              Executor asyncDispatchExecutor,
                                              RealtimeMetricsRecorder metricsRecorder) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.keyResolver = keyResolver != null ? keyResolver : RealtimeRedisKeyResolver.NOOP;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
        this.packetDispatcher = new StripedClusterPacketDispatcher(asyncDispatchExecutor, this.metricsRecorder);
        this.nodeId = IdUtil.fastSimpleUUID();
    }

    @Override
    public void afterPropertiesSet() {
        String topicName = resolveTopicName();
        this.topic = redissonClient.getTopic(topicName, StringCodec.INSTANCE);
        if (this.topic != null) {
            this.listenerId = this.topic.addListener(String.class, (channel, msg) -> handleIncomingMessage(msg));
        }
        log.info("[Realtime] Redisson 集群广播器已激活 (Cluster Mode, StringCodec), nodeId={}, topic={}", this.nodeId, topicName);
    }

    public String resolveTopicName() {
        String raw = (properties.getCluster() != null && properties.getCluster().getTopic() != null
                && !properties.getCluster().getTopic().isBlank())
                ? properties.getCluster().getTopic().trim()
                : "ateng:realtime:broadcast";
        return keyResolver.resolveKey(raw);
    }

    @Override
    public void broadcast(RealtimeClusterPacket packet) {
        if (packet == null || topic == null || destroyed.get()) {
            return;
        }
        if (packet.getSourceNodeId() == null || packet.getSourceNodeId().isBlank()) {
            packet.setSourceNodeId(this.nodeId);
        }
        String typeCode = packet.getBroadcastType() != null ? packet.getBroadcastType().getCode() : "unknown";
        try {
            String json = JsonUtil.toJsonString(packet);
            long maxBytes = resolveMaxPacketSizeBytes();
            if (maxBytes > 0L && json.getBytes(StandardCharsets.UTF_8).length > maxBytes) {
                metricsRecorder.recordClusterPacket("publish", typeCode, "oversize");
                log.warn("[Realtime-Cluster] 广播报文体积超出上限 maxPacketSize={}B，已拦截发送: type={}, target={}",
                        maxBytes, typeCode, packet.getTargetKey());
                return;
            }
            RFuture<Long> future = topic.publishAsync(json);
            if (future != null) {
                future.whenComplete((count, ex) -> {
                    if (ex != null) {
                        metricsRecorder.recordClusterPacket("publish", typeCode, "error");
                        log.warn("[Realtime-Cluster] 广播消息异步发布失败: type={}, target={}, error={}",
                                packet.getBroadcastType(), packet.getTargetKey(), ex.getMessage());
                    } else {
                        metricsRecorder.recordClusterPacket("publish", typeCode, "ok");
                        if (log.isTraceEnabled()) {
                            log.trace("[Realtime-Cluster] 成功向集群异步发布广播: type={}, target={}, subscribers={}",
                                    packet.getBroadcastType(), packet.getTargetKey(), count);
                        }
                    }
                });
            } else {
                metricsRecorder.recordClusterPacket("publish", typeCode, "ok");
            }
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            metricsRecorder.recordClusterPacket("publish", typeCode, "error");
            log.warn("[Realtime-Cluster] 广播消息发布失败: type={}, target={}, error={}",
                    packet.getBroadcastType(), packet.getTargetKey(), e.getMessage());
        }
    }

    @Override
    public boolean isClusterEnabled() {
        return true;
    }

    @Override
    public boolean isHealthy() {
        if (destroyed.get()) {
            return false;
        }
        try {
            if (redissonClient.isShutdown() || redissonClient.isShuttingDown()) {
                return false;
            }
            RMap<String, String> nodesMap = redissonClient.getMap(
                    ClusterNodeHeartbeatSupport.resolveNodesHashKey(properties, keyResolver), StringCodec.INSTANCE);
            if (nodesMap != null) {
                nodesMap.isExists();
            }
            return true;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            return false;
        }
    }

    @Override
    public boolean isUserOnline(Object userId) {
        return isUserOnline(userId, null);
    }

    @Override
    public boolean isUserOnline(Object userId, Long tenantId) {
        if (userId == null) {
            return false;
        }
        String userKey = String.valueOf(userId);
        // 1. 先检查本节点权威内存事实源，O(1) 快速命中
        if (hasLocalPresence(userKey, tenantId)) {
            return true;
        }
        try {
            String presenceKey = tenantId == null
                    ? getUserPresenceHashKey(userKey)
                    : getTenantUserPresenceHashKey(userKey, tenantId);
            RMap<String, String> userNodeMap = redissonClient.getMap(presenceKey, StringCodec.INSTANCE);
            Map<String, String> nodeEntries = userNodeMap != null ? userNodeMap.readAllMap() : null;
            if (nodeEntries == null || nodeEntries.isEmpty()) {
                return false;
            }
            long now = ClusterNodeHeartbeatSupport.resolveRedisTimeMillis(redissonClient);
            long expireMillis = ClusterNodeHeartbeatSupport.resolveExpirationMillis(properties);
            Map<String, String> clusterNodesSnapshot = null;
            boolean clusterNodesLoaded = false;

            boolean online = false;
            List<String> staleNodeIds = new ArrayList<>();
            for (Map.Entry<String, String> entry : nodeEntries.entrySet()) {
                String remoteNodeId = entry.getKey();
                ClusterNodeHeartbeatSupport.HeartbeatEntry presenceEntry =
                        ClusterNodeHeartbeatSupport.parseHeartbeatValue(entry.getValue());
                if (remoteNodeId == null || presenceEntry == null || presenceEntry.count() <= 0) {
                    if (remoteNodeId != null) {
                        staleNodeIds.add(remoteNodeId);
                    }
                    continue;
                }
                if (Objects.equals(this.nodeId, remoteNodeId)) {
                    // 本节点已在前序确认无本地活跃连接，说明 Redis 存在残留记录，惰性自愈清除
                    staleNodeIds.add(remoteNodeId);
                    continue;
                }
                if (!clusterNodesLoaded) {
                    RMap<String, String> clusterNodesMap = redissonClient.getMap(
                            ClusterNodeHeartbeatSupport.resolveNodesHashKey(properties, keyResolver), StringCodec.INSTANCE);
                    clusterNodesSnapshot = clusterNodesMap != null ? clusterNodesMap.readAllMap() : null;
                    clusterNodesLoaded = true;
                }
                if (isClusterNodeAlive(clusterNodesSnapshot, remoteNodeId, presenceEntry, now, expireMillis)) {
                    online = true;
                } else {
                    staleNodeIds.add(remoteNodeId);
                }
            }
            // 仅执行按字段 HDEL 清理死节点，严禁整键 userNodeMap.delete() 误杀并发刚上线活跃节点（Redis HDEL 末字段自动删键）
            cleanupStaleUserNodes(userNodeMap, staleNodeIds);
            return online;
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] 查询集群用户在线状态异常: userId={}, tenantId={}, error={}",
                    userId, tenantId, e.getMessage());
            return false;
        }
    }

    @Override
    public void onSessionRegistered(RealtimeSession session) {
        if (session == null || session.getUserId() == null || session.getSessionKey() == null || destroyed.get()) {
            return;
        }
        String userKey = String.valueOf(session.getUserId());
        String sessionKey = session.getSessionKey().format();
        Long tenantId = session.getTenantId();
        ReentrantLock lock = lockForUser(userKey);
        lock.lock();
        try {
            Set<String> sessions = localUserSessions.computeIfAbsent(userKey, k -> ConcurrentHashMap.newKeySet());
            sessions.add(sessionKey);
            syncUserPresence(userKey, null, sessions.size());
            if (tenantId != null) {
                String tenantUserKey = formatTenantUserIndexKey(userKey, tenantId);
                Set<String> tenantSessions = localTenantUserSessions.computeIfAbsent(tenantUserKey, k -> ConcurrentHashMap.newKeySet());
                tenantSessions.add(sessionKey);
                syncUserPresence(userKey, tenantId, tenantSessions.size());
            }
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] 同步集群用户上线状态异常: userId={}, error={}", userKey, e.getMessage());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    public void onSessionClosed(RealtimeSession session, CloseStatus closeStatus) {
        if (session == null || session.getUserId() == null || session.getSessionKey() == null || destroyed.get()) {
            return;
        }
        String userKey = String.valueOf(session.getUserId());
        String sessionKey = session.getSessionKey().format();
        Long tenantId = session.getTenantId();
        ReentrantLock lock = lockForUser(userKey);
        lock.lock();
        try {
            Set<String> sessions = localUserSessions.get(userKey);
            int remaining = 0;
            if (sessions != null) {
                sessions.remove(sessionKey);
                remaining = sessions.size();
                if (remaining == 0) {
                    localUserSessions.remove(userKey, sessions);
                }
            }
            syncUserPresence(userKey, null, remaining);
            if (tenantId != null) {
                String tenantUserKey = formatTenantUserIndexKey(userKey, tenantId);
                Set<String> tenantSessions = localTenantUserSessions.get(tenantUserKey);
                int tenantRemaining = 0;
                if (tenantSessions != null) {
                    tenantSessions.remove(sessionKey);
                    tenantRemaining = tenantSessions.size();
                    if (tenantRemaining == 0) {
                        localTenantUserSessions.remove(tenantUserKey, tenantSessions);
                    }
                }
                syncUserPresence(userKey, tenantId, tenantRemaining);
            }
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] 同步集群用户下线状态异常: userId={}, error={}", userKey, e.getMessage());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private boolean hasLocalPresence(String userKey, Long tenantId) {
        if (tenantId == null) {
            Set<String> sessions = localUserSessions.get(userKey);
            return sessions != null && !sessions.isEmpty();
        }
        Set<String> tenantSessions = localTenantUserSessions.get(formatTenantUserIndexKey(userKey, tenantId));
        return tenantSessions != null && !tenantSessions.isEmpty();
    }

    private void syncUserPresence(String userKey, Long tenantId, int sessionCount) {
        String presenceHashKey = tenantId == null
                ? getUserPresenceHashKey(userKey)
                : getTenantUserPresenceHashKey(userKey, tenantId);
        RMap<String, String> map = redissonClient.getMap(presenceHashKey, StringCodec.INSTANCE);
        if (map != null) {
            if (sessionCount > 0) {
                long serverNow = ClusterNodeHeartbeatSupport.resolveRedisTimeMillis(redissonClient);
                map.put(this.nodeId, ClusterNodeHeartbeatSupport.formatHeartbeatValue(sessionCount, serverNow));
            } else {
                map.remove(this.nodeId);
            }
        }
        if (tenantId == null) {
            RSet<String> nodeUsersSet = redissonClient.getSet(
                    ClusterNodeHeartbeatSupport.resolveNodeUsersSetKey(properties, this.nodeId, keyResolver),
                    StringCodec.INSTANCE);
            if (nodeUsersSet != null) {
                if (sessionCount > 0) {
                    nodeUsersSet.add(userKey);
                } else {
                    nodeUsersSet.remove(userKey);
                }
            }
        } else {
            RSet<String> nodeUsersSet = redissonClient.getSet(
                    ClusterNodeHeartbeatSupport.resolveNodeUsersSetKey(properties, this.nodeId, keyResolver),
                    StringCodec.INSTANCE);
            if (nodeUsersSet != null) {
                String member = "t:" + tenantId + ":" + userKey;
                if (sessionCount > 0) {
                    nodeUsersSet.add(member);
                } else {
                    nodeUsersSet.remove(member);
                }
            }
        }
    }

    private boolean isClusterNodeAlive(Map<String, String> clusterNodesSnapshot,
                                       String targetNodeId,
                                       ClusterNodeHeartbeatSupport.HeartbeatEntry presenceEntry,
                                       long nowMillis,
                                       long expireMillis) {
        if (targetNodeId == null) {
            return false;
        }
        String rawHeartbeat = clusterNodesSnapshot != null ? clusterNodesSnapshot.get(targetNodeId) : null;
        if (rawHeartbeat != null && !rawHeartbeat.isBlank()) {
            ClusterNodeHeartbeatSupport.HeartbeatEntry heartbeat =
                    ClusterNodeHeartbeatSupport.parseHeartbeatValue(rawHeartbeat);
            return heartbeat != null && !ClusterNodeHeartbeatSupport.isExpired(heartbeat, nowMillis, expireMillis);
        }
        // 新节点冷启动宽限期：节点首报心跳前已注册会话时，若 Presence 自身写入时间仍在有效窗口内则放行，避免冷启动误杀
        return presenceEntry != null
                && presenceEntry.timestampMillis() != null
                && !ClusterNodeHeartbeatSupport.isExpired(presenceEntry, nowMillis, expireMillis);
    }

    private void cleanupStaleUserNodes(RMap<String, String> userNodeMap, List<String> staleNodeIds) {
        if (userNodeMap == null || staleNodeIds == null || staleNodeIds.isEmpty()) {
            return;
        }
        for (String staleNodeId : staleNodeIds) {
            try {
                userNodeMap.remove(staleNodeId);
            } catch (Exception ex) {
                log.debug("[Realtime-Cluster] 清理死节点用户在线残留异常: staleNodeId={}, error={}",
                        staleNodeId, ex.getMessage());
            }
        }
    }

    private ReentrantLock lockForUser(String userKey) {
        int stripe = (userKey.hashCode() & Integer.MAX_VALUE) % userSyncLocks.length;
        return userSyncLocks[stripe];
    }

    private String getUserPresenceHashKey(String userId) {
        return ClusterNodeHeartbeatSupport.resolveUserPresenceHashKey(properties, userId, keyResolver);
    }

    private String getTenantUserPresenceHashKey(String userId, Long tenantId) {
        return ClusterNodeHeartbeatSupport.resolveTenantUserPresenceHashKey(properties, userId, tenantId, keyResolver);
    }

    private static String formatTenantUserIndexKey(String userKey, Long tenantId) {
        return tenantId + "|" + userKey;
    }

    private long resolveMaxPacketSizeBytes() {
        if (properties.getCluster() != null && properties.getCluster().getMaxPacketSize() != null) {
            return properties.getCluster().getMaxPacketSize().toBytes();
        }
        return 1024L * 1024L;
    }

    @Override
    public void addConsumer(Consumer<RealtimeClusterPacket> consumer) {
        Objects.requireNonNull(consumer, "consumer must not be null");
        consumers.add(consumer);
    }

    @Override
    public void removeConsumer(Consumer<RealtimeClusterPacket> consumer) {
        Objects.requireNonNull(consumer, "consumer must not be null");
        consumers.remove(consumer);
    }

    @Override
    public void destroy() {
        // 幂等销毁守卫：避免优雅停机处理器与 Spring DisposableBean 生命周期重复注销 Redis
        if (!destroyed.compareAndSet(false, true)) {
            return;
        }
        packetDispatcher.shutdown();
        RTopic currentTopic = this.topic;
        Integer currentListenerId = this.listenerId;
        this.listenerId = null;
        if (currentTopic != null && currentListenerId != null) {
            try {
                currentTopic.removeListener(currentListenerId);
                log.info("[Realtime] Redisson 集群广播器监听已注销: nodeId={}", this.nodeId);
            } catch (Throwable e) {
                if (e instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("[Realtime] 注销 Redisson 监听器异常: {}", e.getMessage());
            }
        }

        List<String> presenceKeysToClean = new ArrayList<>();
        for (String userKey : new ArrayList<>(localUserSessions.keySet())) {
            localUserSessions.remove(userKey);
            presenceKeysToClean.add(getUserPresenceHashKey(userKey));
        }
        for (String tenantUserKey : new ArrayList<>(localTenantUserSessions.keySet())) {
            localTenantUserSessions.remove(tenantUserKey);
            int sep = tenantUserKey.indexOf('|');
            if (sep > 0) {
                try {
                    Long tid = Long.parseLong(tenantUserKey.substring(0, sep));
                    String uid = tenantUserKey.substring(sep + 1);
                    presenceKeysToClean.add(getTenantUserPresenceHashKey(uid, tid));
                } catch (NumberFormatException ignored) {
                }
            }
        }
        batchCleanupPresenceKeys(presenceKeysToClean);
    }

    private void batchCleanupPresenceKeys(List<String> presenceKeys) {
        String nodeUsersSetKey = ClusterNodeHeartbeatSupport.resolveNodeUsersSetKey(properties, this.nodeId, keyResolver);
        try {
            RBatch batch = redissonClient.createBatch(BatchOptions.defaults());
            if (batch != null) {
                int pending = 0;
                for (String presenceKey : presenceKeys) {
                    batch.getMap(presenceKey, StringCodec.INSTANCE).removeAsync(this.nodeId);
                    pending++;
                    if (pending >= BATCH_CHUNK_SIZE) {
                        batch.execute();
                        batch = redissonClient.createBatch(BatchOptions.defaults());
                        pending = 0;
                    }
                }
                batch.getSet(nodeUsersSetKey, StringCodec.INSTANCE).deleteAsync();
                batch.execute();
                return;
            }
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime-Cluster] 停机 RBatch 批量清理用户在线态降级为逐键清理: error={}", ex.getMessage());
        }
        // 降级路径（含未 stub createBatch 的轻量单测 Mock）
        for (String presenceKey : presenceKeys) {
            try {
                RMap<String, String> map = redissonClient.getMap(presenceKey, StringCodec.INSTANCE);
                if (map != null) {
                    map.remove(this.nodeId);
                }
            } catch (Exception ex) {
                log.debug("[Realtime-Cluster] 停机注销用户在线态异常: key={}, error={}", presenceKey, ex.getMessage());
            }
        }
        try {
            RSet<String> nodeUsersSet = redissonClient.getSet(nodeUsersSetKey, StringCodec.INSTANCE);
            if (nodeUsersSet != null) {
                nodeUsersSet.delete();
            }
        } catch (Exception ex) {
            log.debug("[Realtime-Cluster] 停机删除节点用户反向索引失败: nodeId={}, error={}", this.nodeId, ex.getMessage());
        }
    }

    /**
     * 接收并解析远端广播报文，防反射过滤后卸载至分片有序异步派发器，绝不阻塞 Redisson 回调线程
     */
    private void handleIncomingMessage(String json) {
        if (json == null || json.isBlank() || destroyed.get()) {
            return;
        }
        try {
            RealtimeClusterPacket packet = JsonUtil.parseObject(json, RealtimeClusterPacket.class);
            if (packet == null) {
                return;
            }
            if (Objects.equals(packet.getSourceNodeId(), this.nodeId)) {
                if (log.isTraceEnabled()) {
                    log.trace("[Realtime-Cluster] 忽略源自本节点的广播反射包: type={}, target={}",
                            packet.getBroadcastType(), packet.getTargetKey());
                }
                return;
            }
            String typeCode = packet.getBroadcastType() != null ? packet.getBroadcastType().getCode() : "unknown";
            packetDispatcher.dispatch(packet, pkt -> {
                metricsRecorder.recordClusterPacket("consume", typeCode, "ok");
                for (Consumer<RealtimeClusterPacket> consumer : consumers) {
                    try {
                        consumer.accept(pkt);
                    } catch (Throwable ex) {
                        if (ex instanceof VirtualMachineError err) {
                            throw err;
                        }
                        metricsRecorder.recordClusterPacket("consume", typeCode, "error");
                        log.error("[Realtime-Cluster] 消费远端集群广播报文异常: type={}, target={}, error={}",
                                pkt.getBroadcastType(), pkt.getTargetKey(), ex.getMessage(), ex);
                    }
                }
            });
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError err) {
                throw err;
            }
            metricsRecorder.recordClusterPacket("consume", "unknown", "error");
            log.warn("[Realtime-Cluster] 解析远端集群广播报文失败: error={}", e.getMessage());
        }
    }
}
