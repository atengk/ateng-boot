package io.github.atengk.boot.realtime.cluster;

import io.github.atengk.boot.core.autoconfigure.AsyncExecutorFactory;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.BatchOptions;
import org.redisson.api.RBatch;
import org.redisson.api.RMap;
import org.redisson.api.RScript;
import org.redisson.api.RSet;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 基于 Redisson 分布式 Hash 的集群节点在线度量上报与聚合统计器
 * <p>
 * 1. 严格遵循 CQS 原则：{@link #getClusterOnlineCount()} 为 100% 纯只读查询，绝不附带任何写删副作用；<br/>
 * 2. 彻底切除全库 {@code SCAN}（{@code getKeysByPattern}），杜绝 0 连接死节点引发集群多米诺雪崩；<br/>
 * 3. 心跳写入与失联死节点摘除统一基于 Redis 服务端 {@code TIME}（Lua）与 CAS 条件摘除（仅当 Hash 值未续期时 {@code HDEL}），
 *    免疫跨节点 JVM 时钟偏移并防止多节点并发惊群；<br/>
 * 4. 死节点清理采用 {@link RBatch} 分片并联动回调清理分布式群组残留；调度器收敛至 Spring {@link TaskScheduler} 或 Core 受管池，
 *    且 {@link #start()} 异步首报不阻塞应用启动主线程。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class RedissonClusterMetricsReporter implements RealtimeClusterMetricsProvider, SmartLifecycle {

    private static final int BATCH_CHUNK_SIZE = 200;

    /**
     * 使用 Redis 服务端统一时钟原子写入节点心跳并返回当前服务端毫秒时间戳
     */
    private static final String REPORT_HEARTBEAT_LUA =
            "local t = redis.call('TIME') " +
            "local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000) " +
            "redis.call('HSET', KEYS[1], ARGV[1], ARGV[2] .. ':' .. tostring(now)) " +
            "return now";

    /**
     * 获取 Redis 服务端统一毫秒时间戳（纯只读）
     */
    private static final String SERVER_TIME_LUA =
            "local t = redis.call('TIME') " +
            "return tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)";

    /**
     * CAS 条件摘除失联死节点（仅当字段值与巡检快照严格一致时才 HDEL，防并发惊群与误杀刚续期节点）
     */
    private static final String CAS_EVICT_NODE_LUA =
            "local cur = redis.call('HGET', KEYS[1], ARGV[1]) " +
            "if cur and cur == ARGV[2] then " +
            "    return redis.call('HDEL', KEYS[1], ARGV[1]) " +
            "end " +
            "return 0";

    private final RedissonClient redissonClient;
    private final RealtimeProperties properties;
    private final RealtimeSessionManager sessionManager;
    private final RealtimeClusterBroadcaster clusterBroadcaster;
    private final RealtimeRedisKeyResolver keyResolver;
    private final ObjectProvider<TaskScheduler> taskSchedulerProvider;
    private volatile Consumer<String> deadNodeCleanupCallback;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean deregistered = new AtomicBoolean(false);
    private volatile ScheduledFuture<?> externalScheduledFuture;
    private volatile ThreadPoolTaskScheduler ownedScheduler;

    public RedissonClusterMetricsReporter(RedissonClient redissonClient,
                                          RealtimeProperties properties,
                                          RealtimeSessionManager sessionManager,
                                          RealtimeClusterBroadcaster clusterBroadcaster) {
        this(redissonClient, properties, sessionManager, clusterBroadcaster, RealtimeRedisKeyResolver.NOOP, null, null);
    }

    public RedissonClusterMetricsReporter(RedissonClient redissonClient,
                                          RealtimeProperties properties,
                                          RealtimeSessionManager sessionManager,
                                          RealtimeClusterBroadcaster clusterBroadcaster,
                                          RealtimeRedisKeyResolver keyResolver,
                                          ObjectProvider<TaskScheduler> taskSchedulerProvider,
                                          Consumer<String> deadNodeCleanupCallback) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.sessionManager = Objects.requireNonNull(sessionManager, "sessionManager must not be null");
        this.clusterBroadcaster = Objects.requireNonNull(clusterBroadcaster, "clusterBroadcaster must not be null");
        this.keyResolver = keyResolver != null ? keyResolver : RealtimeRedisKeyResolver.NOOP;
        this.taskSchedulerProvider = taskSchedulerProvider;
        this.deadNodeCleanupCallback = deadNodeCleanupCallback;
    }

    public void setDeadNodeCleanupCallback(Consumer<String> deadNodeCleanupCallback) {
        this.deadNodeCleanupCallback = deadNodeCleanupCallback;
    }

    /**
     * 纯只读查询全集群当前在线连接总数（严守 CQS，零写删副作用）
     */
    @Override
    public int getClusterOnlineCount() {
        if (!clusterBroadcaster.isClusterEnabled()) {
            return sessionManager.getOnlineCount();
        }
        try {
            String hashKey = getNodesHashKey();
            RMap<String, String> nodeMap = redissonClient.getMap(hashKey, StringCodec.INSTANCE);
            if (nodeMap == null) {
                return sessionManager.getOnlineCount();
            }
            Map<String, String> entries = nodeMap.readAllMap();
            if (entries == null || entries.isEmpty()) {
                return sessionManager.getOnlineCount();
            }
            long nowMillis = resolveServerTimeMillis();
            long expireMillis = ClusterNodeHeartbeatSupport.resolveExpirationMillis(properties);
            int total = 0;
            for (String rawValue : entries.values()) {
                ClusterNodeHeartbeatSupport.HeartbeatEntry parsed =
                        ClusterNodeHeartbeatSupport.parseHeartbeatValue(rawValue);
                if (parsed != null && !ClusterNodeHeartbeatSupport.isExpired(parsed, nowMillis, expireMillis)) {
                    total += parsed.count();
                }
            }
            return Math.max(total, sessionManager.getOnlineCount());
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] 获取集群在线总数异常，回退本地统计: error={}", t.getMessage());
            return sessionManager.getOnlineCount();
        }
    }

    /**
     * 执行单次节点在线度量上报写入，并 CAS 惰性剔除超时未续期的失联死节点
     */
    public void reportMetrics() {
        if (!clusterBroadcaster.isClusterEnabled() || deregistered.get()) {
            return;
        }
        try {
            String hashKey = getNodesHashKey();
            String nodeId = clusterBroadcaster.getNodeId();
            int localCount = sessionManager.getOnlineCount();
            long nowMillis = writeHeartbeatWithServerTime(hashKey, nodeId, localCount);
            RMap<String, String> nodeMap = redissonClient.getMap(hashKey, StringCodec.INSTANCE);
            if (nodeMap != null) {
                try {
                    pruneExpiredNodes(hashKey, nodeMap, nodeId, nowMillis);
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError err) {
                        throw err;
                    }
                    log.debug("[Realtime-Cluster] 上报周期内巡检清理失联节点失败: error={}", t.getMessage());
                }
            }
            log.trace("[Realtime-Cluster] 节点度量上报成功: nodeId={}, localCount={}", nodeId, localCount);
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.warn("[Realtime-Cluster] 节点在线度量上报失败: nodeId={}, error={}",
                    clusterBroadcaster.getNodeId(), t.getMessage());
        }
    }

    private long writeHeartbeatWithServerTime(String hashKey, String nodeId, int localCount) {
        try {
            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            if (script != null) {
                Object result = script.eval(
                        RScript.Mode.READ_WRITE,
                        REPORT_HEARTBEAT_LUA,
                        RScript.ReturnType.INTEGER,
                        Collections.singletonList(hashKey),
                        nodeId,
                        String.valueOf(Math.max(0, localCount))
                );
                if (result instanceof Number num && num.longValue() > 0L) {
                    return num.longValue();
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime-Cluster] Lua Redis TIME 心跳上报降级为直接写入: error={}", t.getMessage());
        }
        long fallbackNow = System.currentTimeMillis();
        RMap<String, String> nodeMap = redissonClient.getMap(hashKey, StringCodec.INSTANCE);
        if (nodeMap != null) {
            nodeMap.put(nodeId, ClusterNodeHeartbeatSupport.formatHeartbeatValue(localCount, fallbackNow));
        }
        return fallbackNow;
    }

    private long resolveServerTimeMillis() {
        try {
            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            if (script != null) {
                Object result = script.eval(
                        RScript.Mode.READ_ONLY,
                        SERVER_TIME_LUA,
                        RScript.ReturnType.INTEGER,
                        Collections.emptyList()
                );
                if (result instanceof Number num && num.longValue() > 0L) {
                    return num.longValue();
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
        }
        return System.currentTimeMillis();
    }

    private void pruneExpiredNodes(String hashKey, RMap<String, String> nodeMap, String skipNodeId, long nowMillis) {
        Map<String, String> entries = nodeMap.readAllMap();
        if (entries == null || entries.isEmpty()) {
            return;
        }
        long expireMillis = ClusterNodeHeartbeatSupport.resolveExpirationMillis(properties);
        List<Map.Entry<String, String>> deadEntries = new ArrayList<>();
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            String key = entry.getKey();
            if (key == null || Objects.equals(skipNodeId, key)) {
                continue;
            }
            ClusterNodeHeartbeatSupport.HeartbeatEntry parsed =
                    ClusterNodeHeartbeatSupport.parseHeartbeatValue(entry.getValue());
            if (parsed != null && ClusterNodeHeartbeatSupport.isExpired(parsed, nowMillis, expireMillis)) {
                deadEntries.add(entry);
            }
        }
        for (Map.Entry<String, String> dead : deadEntries) {
            String deadNodeId = dead.getKey();
            String expectedValue = dead.getValue();
            try {
                if (casEvictNode(hashKey, nodeMap, deadNodeId, expectedValue)) {
                    cleanupDeadNodeUserPresence(deadNodeId);
                    Consumer<String> groupCleanup = this.deadNodeCleanupCallback;
                    if (groupCleanup != null) {
                        groupCleanup.accept(deadNodeId);
                    }
                    log.info("[Realtime-Cluster] CAS 成功剔除失联死节点并完成在线态与群组残留清理: deadNodeId={}", deadNodeId);
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.debug("[Realtime-Cluster] 移除死节点度量记录失败: deadNodeId={}, error={}", deadNodeId, t.getMessage());
            }
        }
    }

    private boolean casEvictNode(String hashKey, RMap<String, String> nodeMap, String deadNodeId, String expectedValue) {
        try {
            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            if (script != null && expectedValue != null) {
                Object deleted = script.eval(
                        RScript.Mode.READ_WRITE,
                        CAS_EVICT_NODE_LUA,
                        RScript.ReturnType.INTEGER,
                        Collections.singletonList(hashKey),
                        deadNodeId,
                        expectedValue
                );
                if (deleted instanceof Number num) {
                    return num.longValue() > 0L;
                }
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime-Cluster] Lua CAS 死节点摘除降级为普通 remove: deadNodeId={}, error={}", deadNodeId, t.getMessage());
        }
        nodeMap.remove(deadNodeId);
        return true;
    }

    /**
     * 仅基于 node-users 反向索引与 RBatch 分片清理失联节点用户在线残留，严禁全库 SCAN
     */
    private void cleanupDeadNodeUserPresence(String deadNodeId) {
        String nodeUsersSetKey = ClusterNodeHeartbeatSupport.resolveNodeUsersSetKey(properties, deadNodeId, keyResolver);
        RSet<String> nodeUsersSet = redissonClient.getSet(nodeUsersSetKey, StringCodec.INSTANCE);
        if (nodeUsersSet == null) {
            return;
        }
        Set<String> affectedUsers = nodeUsersSet.readAll();
        if (affectedUsers == null || affectedUsers.isEmpty()) {
            nodeUsersSet.delete();
            return;
        }
        try {
            RBatch batch = redissonClient.createBatch(BatchOptions.defaults());
            if (batch != null) {
                int pending = 0;
                for (String member : affectedUsers) {
                    if (member == null || member.isBlank()) {
                        continue;
                    }
                    String presenceKey = resolvePresenceKeyFromIndexMember(member);
                    batch.getMap(presenceKey, StringCodec.INSTANCE).removeAsync(deadNodeId);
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
            log.debug("[Realtime-Cluster] 死节点在线态 RBatch 清理降级为逐键清理: deadNodeId={}, error={}",
                    deadNodeId, ex.getMessage());
        }
        for (String member : affectedUsers) {
            if (member == null || member.isBlank()) {
                continue;
            }
            removeDeadNodeFromUserPresenceMap(resolvePresenceKeyFromIndexMember(member), deadNodeId);
        }
        nodeUsersSet.delete();
    }

    private String resolvePresenceKeyFromIndexMember(String member) {
        if (member.startsWith("t:")) {
            int secondColon = member.indexOf(':', 2);
            if (secondColon > 2 && secondColon < member.length() - 1) {
                try {
                    Long tenantId = Long.parseLong(member.substring(2, secondColon));
                    String userId = member.substring(secondColon + 1);
                    return ClusterNodeHeartbeatSupport.resolveTenantUserPresenceHashKey(properties, userId, tenantId, keyResolver);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return ClusterNodeHeartbeatSupport.resolveUserPresenceHashKey(properties, member, keyResolver);
    }

    private void removeDeadNodeFromUserPresenceMap(String userPresenceKey, String deadNodeId) {
        try {
            RMap<String, String> userNodeMap = redissonClient.getMap(userPresenceKey, StringCodec.INSTANCE);
            if (userNodeMap != null) {
                userNodeMap.remove(deadNodeId);
            }
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            log.debug("[Realtime-Cluster] 清理死节点用户在线残留失败: key={}, deadNodeId={}, error={}",
                    userPresenceKey, deadNodeId, t.getMessage());
        }
    }

    /**
     * 节点下线或优雅停机时幂等清理本节点在 Redis Hash 中的记录
     */
    public void cleanup() {
        stop();
        deregisterFromCluster();
    }

    private void deregisterFromCluster() {
        if (!deregistered.compareAndSet(false, true)) {
            return;
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            try {
                String hashKey = getNodesHashKey();
                String nodeId = clusterBroadcaster.getNodeId();
                RMap<String, String> nodeMap = redissonClient.getMap(hashKey, StringCodec.INSTANCE);
                if (nodeMap != null) {
                    nodeMap.remove(nodeId);
                    log.info("[Realtime-Cluster] 节点已从集群在线度量 Hash 中注销: nodeId={}", nodeId);
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("[Realtime-Cluster] 清理集群在线节点度量失败: nodeId={}, error={}",
                        clusterBroadcaster.getNodeId(), t.getMessage());
            }
        }
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        deregistered.set(false);
        Duration interval = properties.getCluster().getMetricsInterval();
        long intervalMillis = (interval != null && !interval.isZero() && !interval.isNegative())
                ? interval.toMillis()
                : 5_000L;
        Duration effectiveInterval = Duration.ofMillis(intervalMillis);

        TaskScheduler external = resolveExternalScheduler();
        if (external != null) {
            // initialDelay=0 异步首报，绝不在 Spring 启动主线程同步访问 Redis
            this.externalScheduledFuture = external.scheduleAtFixedRate(this::reportMetrics, Instant.now(), effectiveInterval);
            log.info("[Realtime-Cluster] 集群在线度量上报器已启动（复用 Spring TaskScheduler）: interval={}ms, hashKey={}",
                    intervalMillis, getNodesHashKey());
            return;
        }

        ThreadPoolTaskScheduler scheduler = AsyncExecutorFactory.createScheduledExecutor(
                "realtime-metrics-reporter", 1, Duration.ofSeconds(3));
        scheduler.initialize();
        this.ownedScheduler = scheduler;
        scheduler.scheduleAtFixedRate(this::reportMetrics, Instant.now(), effectiveInterval);
        log.info("[Realtime-Cluster] 集群在线度量上报器已启动（Core 受管调度器）: interval={}ms, hashKey={}",
                intervalMillis, getNodesHashKey());
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        ScheduledFuture<?> future = this.externalScheduledFuture;
        this.externalScheduledFuture = null;
        if (future != null) {
            future.cancel(false);
        }
        ThreadPoolTaskScheduler scheduler = this.ownedScheduler;
        this.ownedScheduler = null;
        if (scheduler != null) {
            scheduler.shutdown();
        }
        deregisterFromCluster();
        log.info("[Realtime-Cluster] 集群在线度量上报器已停止");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 1200;
    }

    @Override
    public boolean isAutoStartup() {
        return clusterBroadcaster.isClusterEnabled();
    }

    private TaskScheduler resolveExternalScheduler() {
        if (taskSchedulerProvider != null) {
            return taskSchedulerProvider.orderedStream().findFirst().orElse(null);
        }
        return null;
    }

    public String getNodesHashKey() {
        return ClusterNodeHeartbeatSupport.resolveNodesHashKey(properties, keyResolver);
    }
}
