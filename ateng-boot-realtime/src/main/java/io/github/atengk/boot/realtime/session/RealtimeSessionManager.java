package io.github.atengk.boot.realtime.session;

import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.enums.EvictionPolicy;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.ratelimit.SessionRateLimiter;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.socket.CloseStatus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 实时通信统一受管会话管理器
 * <p>
 * 基于 {@link ConcurrentHashMap} 桶锁原子维护多维二级索引（userId / channelType / tenantId / originTenantId /
 * endpointId / tokenFingerprint），结合按 {@code userId} 分段 {@link ReentrantLock} 消除单用户配额检查 TOCTOU 竞态；
 * 支持节点级全局连接硬上限（{@code max-total-connections}）、精确 {@code FIFO}（按创建时间）与 {@code LRU}（按最近活跃时间）驱逐策略，
 * 以及实例级 CAS 注销 {@link #removeSession(SessionKey, RealtimeSession, CloseStatus)} 防止同 Key 重连时旧连接回调误删新会话。
 * 所有物理 {@code close()} 与外部监听器回调均在分段锁之外执行，杜绝死锁与虚拟线程 Pinning。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class RealtimeSessionManager {

    private static final int USER_LOCK_STRIPES = 64;

    private final RealtimeProperties properties;
    private final RealtimeMetricsRecorder metricsRecorder;
    private final List<RealtimeSessionListener> listeners = new CopyOnWriteArrayList<>();
    private final ReentrantLock[] userLocks = createUserLocks();

    /**
     * 全量活跃会话主索引: SessionKey -> RealtimeSession
     */
    private final ConcurrentHashMap<SessionKey, RealtimeSession> sessions = new ConcurrentHashMap<>();

    /**
     * 多维二级索引（均经由 ConcurrentHashMap.compute 桶锁原子增删，杜绝孤立空集合蒸发）
     */
    private final ConcurrentHashMap<String, Set<SessionKey>> userSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChannelType, Set<SessionKey>> channelSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Set<SessionKey>> tenantSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Set<SessionKey>> originTenantSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<SessionKey>> endpointSessions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<SessionKey>> tokenFingerprintSessions = new ConcurrentHashMap<>();

    public RealtimeSessionManager() {
        this(null, null, RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeSessionManager(RealtimeProperties properties) {
        this(properties, null, RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeSessionManager(RealtimeProperties properties,
                                  ObjectProvider<RealtimeSessionListener> sessionListeners) {
        this(properties, sessionListeners, RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeSessionManager(RealtimeProperties properties,
                                  ObjectProvider<RealtimeSessionListener> sessionListeners,
                                  RealtimeMetricsRecorder metricsRecorder) {
        this.properties = properties;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
        if (sessionListeners != null) {
            sessionListeners.orderedStream().forEach(this::addListener);
        }
        this.metricsRecorder.bindActiveConnections(
                () -> getOnlineCountByChannel(ChannelType.WEBSOCKET),
                () -> getOnlineCountByChannel(ChannelType.SSE)
        );
    }

    private static ReentrantLock[] createUserLocks() {
        ReentrantLock[] locks = new ReentrantLock[USER_LOCK_STRIPES];
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new ReentrantLock();
        }
        return locks;
    }

    private ReentrantLock lockForUser(String userId) {
        int stripe = (userId.hashCode() & Integer.MAX_VALUE) % userLocks.length;
        return userLocks[stripe];
    }

    /**
     * 编程式注册会话生命周期监听器
     *
     * @param listener 监听器
     */
    public void addListener(RealtimeSessionListener listener) {
        if (listener != null && !this.listeners.contains(listener)) {
            this.listeners.add(listener);
        }
    }

    /**
     * 注册并托管新的统一实时会话
     *
     * @param session 受管会话
     * @return 是否成功注册（若触发全局连接上限或单用户 REJECT 配额超限则返回 false）
     */
    public boolean registerSession(RealtimeSession session) {
        if (session == null) {
            return false;
        }
        SessionKey sessionKey = session.getSessionKey();
        String userId = session.getUserId();

        // 0. 装配会话级限流器（若尚未初始化且配置开启）
        if (session.getChannelType() == ChannelType.WEBSOCKET && session.getRateLimiter() == null) {
            if (properties != null && properties.getWebsocket() != null
                    && properties.getWebsocket().getRateLimit() != null
                    && properties.getWebsocket().getRateLimit().isEnabled()) {
                session.setRateLimiter(new SessionRateLimiter(properties.getWebsocket().getRateLimit()));
            }
        }

        RealtimeSession evictedSession = null;
        RealtimeSession replacedSession = null;
        boolean rejected = false;

        ReentrantLock userLock = lockForUser(userId);
        userLock.lock();
        try {
            boolean isExistingKey = sessions.containsKey(sessionKey);

            // 1. 单节点全局最大连接数硬上限检查（仅对全新 SessionKey 生效，防节点 OOM）
            int maxTotal = (properties != null && properties.getSession() != null)
                    ? properties.getSession().getMaxTotalConnections()
                    : 50_000;
            if (!isExistingKey && maxTotal > 0 && sessions.size() >= maxTotal) {
                log.warn("[Realtime] 单节点全局连接数已达硬上限 [{}]，拒绝新会话: sessionKey={}", maxTotal, sessionKey);
                rejected = true;
            }

            // 2. 单用户连接数配额原子检查与驱逐决策（支持端点级 maxConnectionsPerUser 隔离覆盖）
            if (!rejected && !isExistingKey) {
                Integer endpointMaxOverride = extractMaxConnectionsOverride(session);
                int maxPerUser = endpointMaxOverride != null
                        ? endpointMaxOverride
                        : ((properties != null && properties.getSession() != null)
                                ? properties.getSession().getMaxConnectionsPerUser()
                                : 10);
                if (maxPerUser > 0) {
                    Set<SessionKey> existingKeys = userSessions.get(userId);
                    if (existingKeys != null && !existingKeys.isEmpty()) {
                        List<RealtimeSession> scopeSessions = collectQuotaScopeSessions(
                                existingKeys, endpointMaxOverride != null ? session.getEndpointId() : null);
                        if (scopeSessions.size() >= maxPerUser) {
                            EvictionPolicy evictionPolicy = (properties != null && properties.getSession() != null
                                    && properties.getSession().getEvictionPolicy() != null)
                                    ? properties.getSession().getEvictionPolicy()
                                    : EvictionPolicy.FIFO;
                            if (evictionPolicy == EvictionPolicy.REJECT) {
                                log.warn("[Realtime] 用户 [{}] 会话数已达上限 [{}], 策略为 REJECT, 拒绝新会话: {}",
                                        userId, maxPerUser, sessionKey);
                                rejected = true;
                            } else {
                                RealtimeSession victim = selectEvictionCandidate(scopeSessions, evictionPolicy);
                                if (victim != null) {
                                    log.info("[Realtime] 用户 [{}] 会话数已达上限 [{}], 按 {} 淘汰旧会话: {}",
                                            userId, maxPerUser, evictionPolicy, victim.getSessionKey());
                                    if (sessions.remove(victim.getSessionKey(), victim)) {
                                        removeFromSecondaryIndexes(victim);
                                        evictedSession = victim;
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. 写入主索引并原子同步全部二级索引（顶替同 Key 旧连接时同步清理旧二级索引防残留）
            if (!rejected) {
                RealtimeSession previous = sessions.put(sessionKey, session);
                if (previous != null && previous != session) {
                    removeFromSecondaryIndexes(previous);
                    replacedSession = previous;
                }
                addToSecondaryIndexes(session);
            }
        } finally {
            if (userLock.isHeldByCurrentThread()) {
                userLock.unlock();
            }
        }

        // 4. 锁外执行物理关闭、指标记录与监听器回调，杜绝死锁与虚拟线程 Pinning
        if (rejected) {
            session.close(RealtimeCloseStatus.MAX_CONNECTIONS_EXCEEDED);
            return false;
        }
        if (evictedSession != null) {
            evictedSession.close(RealtimeCloseStatus.MAX_CONNECTIONS_EXCEEDED);
            recordClosedMetric(evictedSession, RealtimeCloseStatus.MAX_CONNECTIONS_EXCEEDED);
            notifySessionClosed(evictedSession, RealtimeCloseStatus.MAX_CONNECTIONS_EXCEEDED);
        }
        if (replacedSession != null) {
            log.debug("[Realtime] 顶替相同 SessionKey 的旧会话: {}", sessionKey);
            replacedSession.close(RealtimeCloseStatus.NORMAL);
            recordClosedMetric(replacedSession, RealtimeCloseStatus.NORMAL);
            notifySessionClosed(replacedSession, RealtimeCloseStatus.NORMAL);
        }
        notifySessionRegistered(session);
        log.debug("[Realtime] 会话注册成功: sessionKey={}, channelType={}, endpointId={}",
                sessionKey, session.getChannelType(), session.getEndpointId());
        return true;
    }

    /**
     * 注销并移除受管会话（不主动调用底层 close）
     */
    public RealtimeSession removeSession(SessionKey sessionKey) {
        return removeSession(sessionKey, (CloseStatus) null);
    }

    /**
     * 注销并移除受管会话（携带关闭状态原因）
     */
    public RealtimeSession removeSession(SessionKey sessionKey, CloseStatus status) {
        if (sessionKey == null) {
            return null;
        }
        RealtimeSession removed;
        ReentrantLock userLock = lockForUser(sessionKey.getUserId());
        userLock.lock();
        try {
            removed = sessions.remove(sessionKey);
            if (removed != null) {
                removeFromSecondaryIndexes(removed);
            }
        } finally {
            if (userLock.isHeldByCurrentThread()) {
                userLock.unlock();
            }
        }
        if (removed != null) {
            recordClosedMetric(removed, status);
            notifySessionClosed(removed, status);
            log.debug("[Realtime] 会话注销成功: sessionKey={}", sessionKey);
        }
        return removed;
    }

    /**
     * 实例级 CAS 注销受管会话：仅当主索引当前映射实例严格等于 {@code expectedSession} 时才执行移除，
     * 防止同 {@code SessionKey} 重连顶替后旧连接的异步关闭回调误删刚刚注册的新会话。
     *
     * @param sessionKey      会话坐标
     * @param expectedSession 预期被移除的旧会话实例
     * @param status          关闭状态原因
     * @return 实际被移除的会话实例；若已被新会话顶替或不存在则返回 {@code null}
     */
    public RealtimeSession removeSession(SessionKey sessionKey, RealtimeSession expectedSession, CloseStatus status) {
        if (sessionKey == null || expectedSession == null) {
            return null;
        }
        boolean removed;
        ReentrantLock userLock = lockForUser(sessionKey.getUserId());
        userLock.lock();
        try {
            removed = sessions.remove(sessionKey, expectedSession);
            if (removed) {
                removeFromSecondaryIndexes(expectedSession);
            }
        } finally {
            if (userLock.isHeldByCurrentThread()) {
                userLock.unlock();
            }
        }
        if (removed) {
            recordClosedMetric(expectedSession, status);
            notifySessionClosed(expectedSession, status);
            log.debug("[Realtime] 实例级 CAS 会话注销成功: sessionKey={}", sessionKey);
            return expectedSession;
        }
        return null;
    }

    /**
     * 注销并强制以指定状态码关闭会话
     */
    public RealtimeSession removeAndClose(SessionKey sessionKey, CloseStatus status) {
        RealtimeSession session = removeSession(sessionKey, status);
        if (session != null) {
            session.close(status != null ? status : RealtimeCloseStatus.NORMAL);
        }
        return session;
    }

    /**
     * 实例级 CAS 注销并关闭指定会话实例（不误杀同 Key 新连接）
     */
    public RealtimeSession removeAndClose(SessionKey sessionKey, RealtimeSession expectedSession, CloseStatus status) {
        RealtimeSession session = removeSession(sessionKey, expectedSession, status);
        if (session != null) {
            session.close(status != null ? status : RealtimeCloseStatus.NORMAL);
        }
        return session;
    }

    /**
     * 优雅停机专用快速批量清空：先以指定关闭码关闭全部本地会话并清空本地索引，
     * 可选跳过逐会话集群监听器（由停机处理器统一通过 Redis RBatch 一次性批量注销，避免万级串行 RTT）。
     *
     * @param closeStatus       发送给客户端的关闭状态码
     * @param notifyListeners   是否逐会话触发 {@link RealtimeSessionListener#onSessionClosed}
     * @return 被关闭的会话数量
     */
    public int closeAllSessions(CloseStatus closeStatus, boolean notifyListeners) {
        CloseStatus effectiveStatus = closeStatus != null ? closeStatus : RealtimeCloseStatus.SERVICE_RESTART;
        List<RealtimeSession> snapshot = new ArrayList<>(sessions.values());
        if (snapshot.isEmpty()) {
            return 0;
        }
        sessions.clear();
        userSessions.clear();
        channelSessions.clear();
        tenantSessions.clear();
        originTenantSessions.clear();
        endpointSessions.clear();
        tokenFingerprintSessions.clear();

        int closedCount = 0;
        for (RealtimeSession session : snapshot) {
            if (session == null) {
                continue;
            }
            try {
                session.close(effectiveStatus);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("[Realtime] 批量关闭会话异常: sessionKey={}, error={}", session.getSessionKey(), t.getMessage());
            }
            recordClosedMetric(session, effectiveStatus);
            if (notifyListeners) {
                notifySessionClosed(session, effectiveStatus);
            }
            closedCount++;
        }
        return closedCount;
    }

    /**
     * 根据 SessionKey 精确查询会话
     */
    public RealtimeSession getSession(SessionKey sessionKey) {
        if (sessionKey == null) {
            return null;
        }
        RealtimeSession session = sessions.get(sessionKey);
        return (session != null && session.isOpen()) ? session : null;
    }

    /**
     * 根据用户标识查询其名下所有活跃会话（多端多设备）
     */
    public List<RealtimeSession> getSessionsByUser(Object userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return collectActiveSessions(userSessions.get(String.valueOf(userId)));
    }

    /**
     * 根据通道协议类型查询全量活跃会话
     */
    public List<RealtimeSession> getSessionsByChannel(ChannelType channelType) {
        if (channelType == null) {
            return Collections.emptyList();
        }
        return collectActiveSessions(channelSessions.get(channelType));
    }

    /**
     * 根据当前工作租户标识查询归属租户的全量活跃会话
     */
    public List<RealtimeSession> getSessionsByTenant(Long tenantId) {
        if (tenantId == null) {
            return Collections.emptyList();
        }
        return collectActiveSessions(tenantSessions.get(tenantId));
    }

    /**
     * 根据原始登录归属租户标识查询活跃会话（含已切换工作租户的超管连接）
     */
    public List<RealtimeSession> getSessionsByOriginTenant(Long originTenantId) {
        if (originTenantId == null) {
            return Collections.emptyList();
        }
        return collectActiveSessions(originTenantSessions.get(originTenantId));
    }

    /**
     * 根据逻辑端点标识查询全量活跃会话（如 default / screen / admin / sse）
     */
    public List<RealtimeSession> getSessionsByEndpoint(String endpointId) {
        if (endpointId == null || endpointId.isBlank()) {
            return Collections.emptyList();
        }
        return collectActiveSessions(endpointSessions.get(endpointId.trim()));
    }

    /**
     * 根据不可逆 SHA-256 令牌指纹查询关联的活跃会话
     */
    public List<RealtimeSession> getSessionsByTokenFingerprint(String tokenFingerprint) {
        if (tokenFingerprint == null || tokenFingerprint.isBlank()) {
            return Collections.emptyList();
        }
        return collectActiveSessions(tokenFingerprintSessions.get(tokenFingerprint.trim()));
    }

    /**
     * 获取全量活跃受管会话快照
     */
    public List<RealtimeSession> getAllSessions() {
        if (sessions.isEmpty()) {
            return Collections.emptyList();
        }
        List<RealtimeSession> result = new ArrayList<>(sessions.size());
        for (RealtimeSession s : sessions.values()) {
            if (s != null && s.isOpen()) {
                result.add(s);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 计算当前节点所有活跃 WebSocket 装饰器的在途待排空总字节数（供优雅停机轮询排空）
     */
    public long getTotalPendingBufferBytes() {
        long total = 0L;
        for (RealtimeSession s : sessions.values()) {
            if (s != null) {
                total += s.getPendingBufferSize();
            }
        }
        return total;
    }

    /**
     * 获取当前节点在线总连接数（O(1)）
     */
    public int getOnlineCount() {
        return sessions.size();
    }

    /**
     * 获取当前节点在线总独立用户数（O(1)）
     */
    public int getOnlineUserCount() {
        return userSessions.size();
    }

    /**
     * 获取指定协议通道的在线连接数（O(1)）
     */
    public int getOnlineCountByChannel(ChannelType channelType) {
        if (channelType == null) {
            return 0;
        }
        Set<SessionKey> keys = channelSessions.get(channelType);
        return keys != null ? keys.size() : 0;
    }

    /**
     * 获取指定多租户维度的在线连接数（O(1)）
     */
    public int getOnlineCountByTenant(Long tenantId) {
        if (tenantId == null) {
            return 0;
        }
        Set<SessionKey> keys = tenantSessions.get(tenantId);
        return keys != null ? keys.size() : 0;
    }

    /**
     * 获取指定逻辑端点维度的在线连接数（O(1)）
     */
    public int getOnlineCountByEndpoint(String endpointId) {
        if (endpointId == null || endpointId.isBlank()) {
            return 0;
        }
        Set<SessionKey> keys = endpointSessions.get(endpointId.trim());
        return keys != null ? keys.size() : 0;
    }

    /**
     * 判断当前会话是否存在且活跃
     */
    public boolean containsSession(SessionKey sessionKey) {
        if (sessionKey == null) {
            return false;
        }
        RealtimeSession s = sessions.get(sessionKey);
        return s != null && s.isOpen();
    }

    /**
     * 清空并关闭当前节点全量活跃会话
     */
    public void clear() {
        Set<SessionKey> allKeys = new HashSet<>(sessions.keySet());
        for (SessionKey key : allKeys) {
            removeAndClose(key, RealtimeCloseStatus.SERVICE_RESTART);
        }
        sessions.clear();
        userSessions.clear();
        channelSessions.clear();
        tenantSessions.clear();
        originTenantSessions.clear();
        endpointSessions.clear();
        tokenFingerprintSessions.clear();
    }

    // ==================== 内部二级索引与驱逐算法 ====================

    private void addToSecondaryIndexes(RealtimeSession session) {
        SessionKey key = session.getSessionKey();
        addIndexEntry(userSessions, session.getUserId(), key);
        addIndexEntry(channelSessions, session.getChannelType(), key);
        if (session.getTenantId() != null) {
            addIndexEntry(tenantSessions, session.getTenantId(), key);
        }
        if (session.getOriginTenantId() != null) {
            addIndexEntry(originTenantSessions, session.getOriginTenantId(), key);
        }
        if (session.getEndpointId() != null && !session.getEndpointId().isBlank()) {
            addIndexEntry(endpointSessions, session.getEndpointId().trim(), key);
        }
        if (session.getTokenFingerprint() != null && !session.getTokenFingerprint().isBlank()) {
            addIndexEntry(tokenFingerprintSessions, session.getTokenFingerprint().trim(), key);
        }
    }

    private void removeFromSecondaryIndexes(RealtimeSession session) {
        SessionKey key = session.getSessionKey();
        removeIndexEntry(userSessions, session.getUserId(), key);
        removeIndexEntry(channelSessions, session.getChannelType(), key);
        if (session.getTenantId() != null) {
            removeIndexEntry(tenantSessions, session.getTenantId(), key);
        }
        if (session.getOriginTenantId() != null) {
            removeIndexEntry(originTenantSessions, session.getOriginTenantId(), key);
        }
        if (session.getEndpointId() != null && !session.getEndpointId().isBlank()) {
            removeIndexEntry(endpointSessions, session.getEndpointId().trim(), key);
        }
        if (session.getTokenFingerprint() != null && !session.getTokenFingerprint().isBlank()) {
            removeIndexEntry(tokenFingerprintSessions, session.getTokenFingerprint().trim(), key);
        }
    }

    private static <K> void addIndexEntry(ConcurrentHashMap<K, Set<SessionKey>> index, K key, SessionKey sessionKey) {
        if (key == null || sessionKey == null) {
            return;
        }
        index.compute(key, (k, existing) -> {
            Set<SessionKey> set = existing != null ? existing : ConcurrentHashMap.newKeySet();
            set.add(sessionKey);
            return set;
        });
    }

    private static <K> void removeIndexEntry(ConcurrentHashMap<K, Set<SessionKey>> index, K key, SessionKey sessionKey) {
        if (key == null || sessionKey == null) {
            return;
        }
        index.computeIfPresent(key, (k, existing) -> {
            existing.remove(sessionKey);
            return existing.isEmpty() ? null : existing;
        });
    }

    private RealtimeSession selectEvictionCandidate(List<RealtimeSession> scopeSessions, EvictionPolicy policy) {
        RealtimeSession candidate = null;
        long oldestMetric = Long.MAX_VALUE;
        for (RealtimeSession s : scopeSessions) {
            long metric = (policy == EvictionPolicy.LRU) ? s.getLastActiveTime() : s.getCreatedTime();
            if (metric < oldestMetric) {
                oldestMetric = metric;
                candidate = s;
            }
        }
        return candidate;
    }

    private List<RealtimeSession> collectActiveSessions(Set<SessionKey> keys) {
        if (keys == null || keys.isEmpty()) {
            return Collections.emptyList();
        }
        List<RealtimeSession> result = new ArrayList<>(keys.size());
        for (SessionKey k : keys) {
            RealtimeSession s = sessions.get(k);
            if (s != null && s.isOpen()) {
                result.add(s);
            }
        }
        return Collections.unmodifiableList(result);
    }

    private Integer extractMaxConnectionsOverride(RealtimeSession session) {
        Object raw = session.getAttribute(AtengWebSocketHandler.MAX_CONNECTIONS_OVERRIDE_ATTR);
        if (raw instanceof Integer i) {
            return i >= 0 ? i : null;
        }
        if (raw instanceof Number n) {
            int val = n.intValue();
            return val >= 0 ? val : null;
        }
        return null;
    }

    private List<RealtimeSession> collectQuotaScopeSessions(Set<SessionKey> existingKeys, String scopedEndpointId) {
        List<RealtimeSession> result = new ArrayList<>(existingKeys.size());
        for (SessionKey k : existingKeys) {
            RealtimeSession s = sessions.get(k);
            if (s == null) {
                continue;
            }
            if (scopedEndpointId != null) {
                if (Objects.equals(scopedEndpointId, s.getEndpointId())) {
                    result.add(s);
                }
            } else if (extractMaxConnectionsOverride(s) == null) {
                result.add(s);
            }
        }
        return result;
    }

    private void recordClosedMetric(RealtimeSession session, CloseStatus status) {
        String channel = session.getChannelType() == ChannelType.SSE ? "sse" : "websocket";
        String reason = mapCloseReason(status);
        metricsRecorder.recordSessionClosed(channel, reason);
    }

    private static String mapCloseReason(CloseStatus status) {
        if (status == null || status.getCode() == CloseStatus.NORMAL.getCode()
                || status.getCode() == CloseStatus.GOING_AWAY.getCode()) {
            return "normal";
        }
        int code = status.getCode();
        if (code == RealtimeCloseStatus.IDLE_TIMEOUT.getCode()) {
            return "idle";
        }
        if (code == RealtimeCloseStatus.RATE_LIMIT_EXCEEDED.getCode()) {
            return "rate_limit";
        }
        if (code == RealtimeCloseStatus.USER_KICKED_OUT.getCode()) {
            return "kickout";
        }
        if (code == RealtimeCloseStatus.MAX_CONNECTIONS_EXCEEDED.getCode()) {
            return "evicted";
        }
        if (code == RealtimeCloseStatus.SERVICE_RESTART.getCode()) {
            return "shutdown";
        }
        return "error";
    }

    private void notifySessionRegistered(RealtimeSession session) {
        for (RealtimeSessionListener listener : listeners) {
            try {
                listener.onSessionRegistered(session);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("[Realtime] 会话注册监听器执行异常: listener={}, error={}", listener.getClass().getName(), t.getMessage());
            }
        }
    }

    private void notifySessionClosed(RealtimeSession session, CloseStatus status) {
        for (RealtimeSessionListener listener : listeners) {
            try {
                listener.onSessionClosed(session, status);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("[Realtime] 会话关闭监听器执行异常: listener={}, error={}", listener.getClass().getName(), t.getMessage());
            }
        }
    }
}
