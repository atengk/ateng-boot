package io.github.atengk.boot.realtime.template;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterMetricsProvider;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterPacket;
import io.github.atengk.boot.realtime.cluster.StandaloneClusterMetricsProvider;
import io.github.atengk.boot.realtime.cluster.StandaloneRealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.enums.ClusterBroadcastType;
import io.github.atengk.boot.realtime.enums.CoalesceMode;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.model.PreparedRealtimeMessage;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.spi.NoOpRealtimeOfflineMessageProvider;
import io.github.atengk.boot.realtime.spi.RealtimeOfflineMessageProvider;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.handler.SessionLimitExceededException;

import java.io.IOException;
import java.util.*;
import java.util.function.Predicate;

/**
 * 实时通信统一消息推送与会话治理门面
 * <p>
 * 提供对等统一的高并发单机与跨节点集群消息推送能力，屏蔽底层 WebSocket 与 SSE 协议异构性，
 * 完备覆盖点对点单播（{@code sendToSession}/{@code sendToUser}/{@code sendToUsers}）、
 * 二进制推流（{@code sendBinary}/{@code sendBinaryToUser}/{@code sendBinaryToGroup}）、
 * 多端协议定向推流（{@code sendViaWebSocket}/{@code sendViaSse}/{@code sendToUserViaWebSocket}/{@code sendToUserViaSse}）、
 * 房间分组组播（{@code sendToGroup}/{@code sendToGroupCoalesced}）、端点定向广播（{@code sendToEndpoint}）、
 * 租户隔离广播（{@code sendToTenant}）、全局广播（{@code sendToAll}）、
 * 事务提交后全谱系投递（{@code *AfterCommit}）、多账号单令牌精准驱逐（{@code kickoutUser}/{@code kickoutUserByToken}/{@code kickoutEndpoint}/{@code kickoutTenant}）
 * 及全维实时在线度量与多租户离线消息管理 API。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class RealtimeTemplate {

    @Getter
    private final RealtimeSessionManager sessionManager;
    @Getter
    private final RealtimeGroupManager groupManager;
    @Getter
    private final RealtimeProperties properties;
    @Getter
    private final RealtimeClusterBroadcaster clusterBroadcaster;
    @Getter
    private final RealtimeOfflineMessageProvider offlineMessageProvider;
    @Getter
    private final RealtimeClusterMetricsProvider clusterMetricsProvider;
    private final RealtimeMetricsRecorder metricsRecorder;
    private volatile RealtimeCoalescer coalescer;

    public RealtimeTemplate(RealtimeSessionManager sessionManager,
                            RealtimeGroupManager groupManager,
                            RealtimeProperties properties) {
        this(sessionManager, groupManager, properties, new StandaloneRealtimeClusterBroadcaster(),
                new NoOpRealtimeOfflineMessageProvider(), new StandaloneClusterMetricsProvider(sessionManager),
                RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeTemplate(RealtimeSessionManager sessionManager,
                            RealtimeGroupManager groupManager,
                            RealtimeProperties properties,
                            RealtimeClusterBroadcaster clusterBroadcaster) {
        this(sessionManager, groupManager, properties, clusterBroadcaster,
                new NoOpRealtimeOfflineMessageProvider(), new StandaloneClusterMetricsProvider(sessionManager),
                RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeTemplate(RealtimeSessionManager sessionManager,
                            RealtimeGroupManager groupManager,
                            RealtimeProperties properties,
                            RealtimeClusterBroadcaster clusterBroadcaster,
                            RealtimeOfflineMessageProvider offlineMessageProvider) {
        this(sessionManager, groupManager, properties, clusterBroadcaster, offlineMessageProvider,
                new StandaloneClusterMetricsProvider(sessionManager), RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeTemplate(RealtimeSessionManager sessionManager,
                            RealtimeGroupManager groupManager,
                            RealtimeProperties properties,
                            RealtimeClusterBroadcaster clusterBroadcaster,
                            RealtimeOfflineMessageProvider offlineMessageProvider,
                            RealtimeClusterMetricsProvider clusterMetricsProvider) {
        this(sessionManager, groupManager, properties, clusterBroadcaster, offlineMessageProvider,
                clusterMetricsProvider, RealtimeMetricsRecorder.NOOP);
    }

    public RealtimeTemplate(RealtimeSessionManager sessionManager,
                            RealtimeGroupManager groupManager,
                            RealtimeProperties properties,
                            RealtimeClusterBroadcaster clusterBroadcaster,
                            RealtimeOfflineMessageProvider offlineMessageProvider,
                            RealtimeClusterMetricsProvider clusterMetricsProvider,
                            RealtimeMetricsRecorder metricsRecorder) {
        this.sessionManager = Objects.requireNonNull(sessionManager, "sessionManager must not be null");
        this.groupManager = Objects.requireNonNull(groupManager, "groupManager must not be null");
        this.properties = properties;
        this.clusterBroadcaster = clusterBroadcaster != null ? clusterBroadcaster : new StandaloneRealtimeClusterBroadcaster();
        this.offlineMessageProvider = offlineMessageProvider != null ? offlineMessageProvider : new NoOpRealtimeOfflineMessageProvider();
        this.clusterMetricsProvider = clusterMetricsProvider != null ? clusterMetricsProvider : new StandaloneClusterMetricsProvider(sessionManager);
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
        // 注册远端集群广播消费回调（仅分发本地会话，严禁二次向外广播）
        this.clusterBroadcaster.addConsumer(this::dispatchRemotePacket);
    }

    /**
     * 调度分发来自远端集群节点的广播数据包（执行本地匹配下发，绝不再次对外广播）
     *
     * @param packet 远端集群广播包
     */
    private void dispatchRemotePacket(RealtimeClusterPacket packet) {
        if (packet == null || packet.getBroadcastType() == null) {
            return;
        }
        Set<String> excludeKeys = packet.getExcludeSessionKeys();
        boolean isRawText = packet.getRawText() != null;
        boolean droppable = Boolean.TRUE.equals(packet.getDroppable());
        PreparedRealtimeMessage rawPrepared = isRawText
                ? PreparedRealtimeMessage.ofRawJson(packet.getRawText(), droppable)
                : null;
        RealtimeMessage<?> remoteMessage = packet.getMessage();
        if (remoteMessage != null && droppable && !remoteMessage.isDroppableFlag()) {
            remoteMessage.setDroppable(true);
        }
        ChannelType channelFilter = packet.getChannelType();
        switch (packet.getBroadcastType()) {
            case USER -> {
                String targetUserId = packet.getTargetKey();
                if (targetUserId != null) {
                    List<RealtimeSession> sessions = sessionManager.getSessionsByUser(targetUserId);
                    Long tenantId = packet.getTenantId();
                    Predicate<RealtimeSession> basePredicate = combinePredicates(
                            tenantId == null ? null : s -> Objects.equals(tenantId, s.getTenantId()),
                            channelFilter == null ? null : s -> s.getChannelType() == channelFilter
                    );
                    Predicate<RealtimeSession> filter = buildExcludePredicate(basePredicate, excludeKeys);
                    if (isRawText) {
                        sendToSessionsPrepared(sessions, filter, rawPrepared);
                    } else {
                        sendToSessions(sessions, filter, remoteMessage);
                    }
                }
            }
            case SESSION -> {
                String targetSessionKey = packet.getTargetKey();
                if (targetSessionKey != null && !targetSessionKey.isBlank()) {
                    try {
                        SessionKey key = SessionKey.parse(targetSessionKey);
                        RealtimeSession session = sessionManager.getSession(key);
                        if (session != null && (channelFilter == null || session.getChannelType() == channelFilter)) {
                            if (isRawText) {
                                doSendPrepared(session, rawPrepared);
                            } else if (remoteMessage != null) {
                                doSend(session, remoteMessage);
                            }
                        }
                    } catch (IllegalArgumentException e) {
                        log.warn("[Realtime-Cluster] 远端单会话投递 SessionKey 格式非法，忽略投递: targetKey={}", targetSessionKey);
                    }
                }
            }
            case GROUP -> {
                String groupId = packet.getTargetKey();
                if (groupId != null) {
                    Set<SessionKey> members = groupManager.getGroupSessions(groupId);
                    List<RealtimeSession> sessions = new ArrayList<>(members.size());
                    for (SessionKey key : members) {
                        RealtimeSession session = sessionManager.getSession(key);
                        if (session != null) {
                            sessions.add(session);
                        }
                    }
                    Predicate<RealtimeSession> filter = buildExcludePredicate(null, excludeKeys);
                    if (isRawText) {
                        sendToSessionsPrepared(sessions, filter, rawPrepared);
                    } else {
                        sendToSessions(sessions, filter, remoteMessage);
                    }
                }
            }
            case TENANT -> {
                String tenantKey = packet.getTargetKey();
                if (tenantKey != null) {
                    try {
                        Long tenantId = Long.valueOf(tenantKey);
                        List<RealtimeSession> sessions = sessionManager.getSessionsByTenant(tenantId);
                        Predicate<RealtimeSession> filter = buildExcludePredicate(null, excludeKeys);
                        if (isRawText) {
                            sendToSessionsPrepared(sessions, filter, rawPrepared);
                        } else {
                            sendToSessions(sessions, filter, remoteMessage);
                        }
                    } catch (NumberFormatException e) {
                        log.warn("[Realtime-Cluster] 远端广播租户 ID 格式非法，忽略投递: tenantKey={}, error={}",
                                tenantKey, e.getMessage());
                    }
                }
            }
            case ENDPOINT -> {
                String endpointId = packet.getTargetKey();
                if (endpointId != null && !endpointId.isBlank()) {
                    List<RealtimeSession> sessions = sessionManager.getSessionsByEndpoint(endpointId);
                    Predicate<RealtimeSession> filter = buildExcludePredicate(null, excludeKeys);
                    if (isRawText) {
                        sendToSessionsPrepared(sessions, filter, rawPrepared);
                    } else {
                        sendToSessions(sessions, filter, remoteMessage);
                    }
                }
            }
            case ALL -> {
                List<RealtimeSession> sessions = sessionManager.getAllSessions();
                Predicate<RealtimeSession> filter = buildExcludePredicate(null, excludeKeys);
                if (isRawText) {
                    sendToSessionsPrepared(sessions, filter, rawPrepared);
                } else {
                    sendToSessions(sessions, filter, remoteMessage);
                }
            }
            case SESSION_BINARY -> {
                String targetSessionKey = packet.getTargetKey();
                byte[] payload = packet.decodeBinaryPayload();
                if (targetSessionKey != null && !targetSessionKey.isBlank() && payload != null) {
                    try {
                        SessionKey key = SessionKey.parse(targetSessionKey);
                        RealtimeSession session = sessionManager.getSession(key);
                        if (session != null && session.isOpen() && session.getChannelType() == ChannelType.WEBSOCKET) {
                            doSendBinary(session, payload);
                        }
                    } catch (IllegalArgumentException e) {
                        log.warn("[Realtime-Cluster] 远端单会话二进制投递 SessionKey 格式非法，忽略投递: targetKey={}", targetSessionKey);
                    }
                }
            }
            case USER_BINARY -> {
                String targetUserId = packet.getTargetKey();
                byte[] payload = packet.decodeBinaryPayload();
                if (targetUserId != null && payload != null) {
                    Long tenantId = packet.getTenantId();
                    List<RealtimeSession> sessions = sessionManager.getSessionsByUser(targetUserId);
                    for (RealtimeSession s : sessions) {
                        if (s != null && s.isOpen()
                                && s.getChannelType() == ChannelType.WEBSOCKET
                                && (tenantId == null || Objects.equals(tenantId, s.getTenantId()))) {
                            doSendBinary(s, payload);
                        }
                    }
                }
            }
            case GROUP_BINARY -> {
                String groupId = packet.getTargetKey();
                byte[] payload = packet.decodeBinaryPayload();
                if (groupId != null && payload != null) {
                    Set<SessionKey> members = groupManager.getGroupSessions(groupId);
                    for (SessionKey key : members) {
                        RealtimeSession s = sessionManager.getSession(key);
                        if (s != null && s.isOpen() && s.getChannelType() == ChannelType.WEBSOCKET) {
                            doSendBinary(s, payload);
                        }
                    }
                }
            }
            case KICKOUT -> {
                String targetUserId = packet.getTargetKey();
                if (targetUserId != null) {
                    CloseStatus closeStatus = packet.getCloseStatusCode() != null
                            ? new CloseStatus(packet.getCloseStatusCode(), packet.getReason())
                            : RealtimeCloseStatus.USER_KICKED_OUT;
                    kickoutUserLocally(
                            targetUserId,
                            packet.getTenantId(),
                            packet.getLoginType(),
                            packet.getTokenFingerprint(),
                            closeStatus
                    );
                }
            }
            case KICKOUT_SESSION -> {
                String targetSessionKey = packet.getTargetKey();
                if (targetSessionKey != null && !targetSessionKey.isBlank()) {
                    try {
                        SessionKey key = SessionKey.parse(targetSessionKey);
                        CloseStatus closeStatus = packet.getCloseStatusCode() != null
                                ? new CloseStatus(packet.getCloseStatusCode(), packet.getReason())
                                : RealtimeCloseStatus.USER_KICKED_OUT;
                        sessionManager.removeAndClose(key, closeStatus);
                    } catch (IllegalArgumentException e) {
                        log.warn("[Realtime-Cluster] 远端单会话踢人 SessionKey 格式非法，忽略处理: targetKey={}", targetSessionKey);
                    }
                }
            }
            case DISMISS_GROUP -> {
                String groupId = packet.getTargetKey();
                if (groupId != null) {
                    // 远端消费节点仅执行本节点内存解散与通知，严禁二次删除远端 Redis 键误伤并发重建群组
                    dismissGroupLocally(groupId, false);
                }
            }
            case KICKOUT_TENANT -> {
                String tenantKey = packet.getTargetKey();
                if (tenantKey != null) {
                    try {
                        Long tenantId = Long.valueOf(tenantKey);
                        CloseStatus closeStatus = packet.getCloseStatusCode() != null
                                ? new CloseStatus(packet.getCloseStatusCode(), packet.getReason())
                                : RealtimeCloseStatus.USER_KICKED_OUT;
                        kickoutTenantLocally(tenantId, closeStatus);
                    } catch (NumberFormatException e) {
                        log.warn("[Realtime-Cluster] 远端广播租户踢人 ID 格式非法，忽略处理: tenantKey={}", tenantKey);
                    }
                }
            }
            case KICKOUT_ENDPOINT -> {
                String endpointId = packet.getTargetKey();
                if (endpointId != null && !endpointId.isBlank()) {
                    CloseStatus closeStatus = packet.getCloseStatusCode() != null
                            ? new CloseStatus(packet.getCloseStatusCode(), packet.getReason())
                            : RealtimeCloseStatus.USER_KICKED_OUT;
                    for (RealtimeSession s : sessionManager.getSessionsByEndpoint(endpointId)) {
                        sessionManager.removeAndClose(s.getSessionKey(), closeStatus);
                    }
                }
            }
        }
    }

    // ==================== 点对点单播与批量多用户推流 (Unicast & Multi-User) ====================

    /**
     * 向指定精确三维坐标的会话发送实时消息（本节点未命中且开启集群模式时自动路由跨节点广播）
     *
     * @param sessionKey 会话坐标
     * @param message    实时业务消息
     * @return 本地投递成功或已路由至集群广播时返回 {@code true}
     */
    public boolean sendToSession(SessionKey sessionKey, RealtimeMessage<?> message) {
        if (sessionKey == null || message == null) {
            return false;
        }
        RealtimeSession session = sessionManager.getSession(sessionKey);
        if (session != null) {
            return doSend(session, message);
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofSession(
                    clusterBroadcaster.getNodeId(), sessionKey, null, message));
            return true;
        }
        return false;
    }

    /**
     * 向指定用户的指定客户端发送实时消息（默认设备）
     *
     * @param userId   用户标识
     * @param clientId 客户端标识
     * @param message  实时业务消息
     * @return 是否成功投递
     */
    public boolean sendToSession(Object userId, String clientId, RealtimeMessage<?> message) {
        if (userId == null || clientId == null || message == null) {
            return false;
        }
        SessionKey sessionKey = SessionKey.of(userId, clientId);
        return sendToSession(sessionKey, message);
    }

    /**
     * 向指定物理会话下发原生二进制数据帧（仅 WebSocket 通道支持，对 SSE 通道安全返回 {@code false} 且绝不误关健康会话；
     * 集群模式下本节点未命中目标会话时自动广播路由至持有该会话的远端节点）
     *
     * @param sessionKey 会话坐标
     * @param payload    二进制字节数组载荷
     * @return 本地投递成功或已路由至集群广播时返回 {@code true}
     */
    public boolean sendBinary(SessionKey sessionKey, byte[] payload) {
        if (sessionKey == null || payload == null) {
            return false;
        }
        RealtimeSession session = sessionManager.getSession(sessionKey);
        if (session != null) {
            return doSendBinary(session, payload);
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofSessionBinary(
                    clusterBroadcaster.getNodeId(), sessionKey, payload));
            return true;
        }
        return false;
    }

    /**
     * 向指定用户的所有在线 WebSocket 会话下发原生二进制帧（集群模式下自动跨节点广播）
     *
     * @param userId  用户标识
     * @param payload 二进制字节数组载荷
     * @return 本节点成功投递的 WebSocket 会话数量
     */
    public int sendBinaryToUser(Object userId, byte[] payload) {
        return sendBinaryToUser(userId, null, payload);
    }

    /**
     * 向指定租户下指定用户的所有在线 WebSocket 会话下发原生二进制帧（集群模式下自动跨节点广播）
     *
     * @param userId   用户标识
     * @param tenantId 可选租户标识
     * @param payload  二进制字节数组载荷
     * @return 本节点成功投递的 WebSocket 会话数量
     */
    public int sendBinaryToUser(Object userId, Long tenantId, byte[] payload) {
        if (userId == null || payload == null) {
            return 0;
        }
        int successCount = 0;
        for (RealtimeSession s : sessionManager.getSessionsByUser(userId)) {
            if (s != null && s.isOpen()
                    && s.getChannelType() == ChannelType.WEBSOCKET
                    && (tenantId == null || Objects.equals(tenantId, s.getTenantId()))) {
                if (doSendBinary(s, payload)) {
                    successCount++;
                }
            }
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            RealtimeClusterPacket packet = RealtimeClusterPacket.ofUserBinary(
                    clusterBroadcaster.getNodeId(), userId, payload);
            packet.setTenantId(tenantId);
            clusterBroadcaster.broadcast(packet);
        }
        return successCount;
    }

    /**
     * 向指定群组/房间内的所有在线 WebSocket 成员会话下发原生二进制帧（集群模式下自动跨节点广播）
     *
     * @param groupId 群组标识
     * @param payload 二进制字节数组载荷
     * @return 本节点成功投递的 WebSocket 会话数量
     */
    public int sendBinaryToGroup(String groupId, byte[] payload) {
        if (groupId == null || groupId.isBlank() || payload == null) {
            return 0;
        }
        int successCount = 0;
        Set<SessionKey> members = groupManager.getGroupSessions(groupId);
        for (SessionKey key : members) {
            RealtimeSession s = sessionManager.getSession(key);
            if (s != null && s.isOpen() && s.getChannelType() == ChannelType.WEBSOCKET) {
                if (doSendBinary(s, payload)) {
                    successCount++;
                }
            }
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofGroupBinary(
                    clusterBroadcaster.getNodeId(), groupId, payload));
        }
        return successCount;
    }

    /**
     * 向指定用户的所有在线设备/通道会话广播下发消息
     *
     * @param userId  用户标识
     * @param message 实时业务消息
     * @return 成功投递的会话数量
     */
    public int sendToUser(Object userId, RealtimeMessage<?> message) {
        return sendToUser(userId, null, message);
    }

    /**
     * 向指定租户下的指定用户的所有在线设备会话下发消息
     *
     * @param userId   用户标识
     * @param tenantId 租户标识
     * @param message  实时业务消息
     * @return 成功投递的会话数量
     */
    public int sendToUser(Object userId, Long tenantId, RealtimeMessage<?> message) {
        return sendToUserInternal(userId, tenantId, message, null);
    }

    /**
     * 向多个目标用户的在线会话批量推送同一消息（单次预序列化复用，去重目标用户，支持离线暂存与集群广播）
     *
     * @param userIds 目标用户标识集合
     * @param message 实时业务消息
     * @return 本节点成功投递的会话总数
     */
    public int sendToUsers(Collection<?> userIds, RealtimeMessage<?> message) {
        return sendToUsers(userIds, null, message);
    }

    /**
     * 向指定租户下多个目标用户的在线会话批量推送同一消息（单次预序列化复用，去重目标用户）
     *
     * @param userIds  目标用户标识集合
     * @param tenantId 可选租户标识
     * @param message  实时业务消息
     * @return 本节点成功投递的会话总数
     */
    public int sendToUsers(Collection<?> userIds, Long tenantId, RealtimeMessage<?> message) {
        if (userIds == null || userIds.isEmpty() || message == null) {
            return 0;
        }
        Set<Object> distinctUsers = new LinkedHashSet<>(userIds.size());
        for (Object uid : userIds) {
            if (uid != null) {
                distinctUsers.add(uid);
            }
        }
        if (distinctUsers.isEmpty()) {
            return 0;
        }
        PreparedRealtimeMessage prepared = PreparedRealtimeMessage.lazy(message);
        int totalDelivered = 0;
        for (Object uid : distinctUsers) {
            totalDelivered += sendToUserPreparedInternal(uid, tenantId, prepared, null);
        }
        return totalDelivered;
    }

    /**
     * 向指定用户的其余在线会话广播消息（排除指定发送方会话）
     *
     * @param userId             用户标识
     * @param message            实时业务消息
     * @param excludeSessionKeys 需要排除的会话坐标
     * @return 成功投递的会话数量
     */
    public int sendToUserExcept(Object userId, RealtimeMessage<?> message, SessionKey... excludeSessionKeys) {
        return sendToUserInternal(userId, null, message, toSessionKeySet(excludeSessionKeys));
    }

    /**
     * 向指定用户的其余在线会话广播消息（排除指定会话集合）
     *
     * @param userId             用户标识
     * @param message            实时业务消息
     * @param excludeSessionKeys 需要排除的会话坐标集合
     * @return 成功投递的会话数量
     */
    public int sendToUserExcept(Object userId, RealtimeMessage<?> message, Collection<SessionKey> excludeSessionKeys) {
        return sendToUserInternal(userId, null, message, toSessionKeySet(excludeSessionKeys));
    }

    /**
     * 向指定租户下指定用户的其余在线会话广播消息（排除指定会话）
     *
     * @param userId             用户标识
     * @param tenantId           租户标识（可为空，为空时匹配用户全部租户会话）
     * @param message            实时业务消息
     * @param excludeSessionKeys 需要排除的会话坐标
     * @return 成功投递的会话数量
     */
    public int sendToUserExcept(Object userId, Long tenantId, RealtimeMessage<?> message, SessionKey... excludeSessionKeys) {
        return sendToUserInternal(userId, tenantId, message, toSessionKeySet(excludeSessionKeys));
    }

    /**
     * 向指定租户下指定用户的其余在线会话广播消息（排除指定会话集合）
     *
     * @param userId             用户标识
     * @param tenantId           租户标识（可为空，为空时匹配用户全部租户会话）
     * @param message            实时业务消息
     * @param excludeSessionKeys 需要排除的会话坐标集合
     * @return 成功投递的会话数量
     */
    public int sendToUserExcept(Object userId, Long tenantId, RealtimeMessage<?> message, Collection<SessionKey> excludeSessionKeys) {
        return sendToUserInternal(userId, tenantId, message, toSessionKeySet(excludeSessionKeys));
    }

    private int sendToUserInternal(Object userId, Long tenantId, RealtimeMessage<?> message, Set<SessionKey> excludeSet) {
        if (userId == null || message == null) {
            return 0;
        }
        Set<String> excludeKeyStrings = toExcludeKeyStrings(excludeSet);
        Predicate<RealtimeSession> tenantPredicate = (tenantId == null)
                ? null
                : s -> Objects.equals(tenantId, s.getTenantId());
        Predicate<RealtimeSession> finalPredicate = buildExcludePredicate(tenantPredicate, excludeKeyStrings);
        List<RealtimeSession> userSessions = sessionManager.getSessionsByUser(userId);
        int localCount = sendToSessions(userSessions, finalPredicate, message);
        boolean clusterEnabled = clusterBroadcaster.isClusterEnabled();
        if (clusterEnabled) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofUser(
                    clusterBroadcaster.getNodeId(), userId, tenantId, message, excludeSet));
        }
        // 离线消息触发判定：严格按 (userId, tenantId) 作用域判定本地与跨节点在线态
        boolean hasActiveLocalSession = localCount > 0 || (!excludeKeyStrings.isEmpty()
                && userSessions.stream().anyMatch(s -> s.isOpen() && (tenantId == null || Objects.equals(tenantId, s.getTenantId()))));
        boolean remoteOnline = clusterEnabled && (tenantId != null
                ? clusterBroadcaster.isUserOnline(userId, tenantId)
                : clusterBroadcaster.isUserOnline(userId));
        boolean isOnline = hasActiveLocalSession || remoteOnline;
        if (!isOnline && isOfflineSaveEligible(message)) {
            if (tenantId != null && isOfflineTenantIsolated()) {
                offlineMessageProvider.saveOfflineMessage(userId, tenantId, message);
            } else {
                offlineMessageProvider.saveOfflineMessage(userId, message);
            }
        }
        return localCount;
    }

    // ==================== 协议定向推流 (Protocol-Directed Sending) ====================

    /**
     * 仅当指定会话为 WebSocket 协议时发送消息（集群模式下本节点未命中自动跨节点路由）
     *
     * @param sessionKey 会话坐标
     * @param message    实时业务消息
     * @return 本地投递成功或已路由集群时返回 {@code true}
     */
    public boolean sendViaWebSocket(SessionKey sessionKey, RealtimeMessage<?> message) {
        if (sessionKey == null || message == null) {
            return false;
        }
        RealtimeSession session = sessionManager.getSession(sessionKey);
        if (session != null) {
            if (session.getChannelType() != ChannelType.WEBSOCKET) {
                return false;
            }
            return doSend(session, message);
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofSession(
                    clusterBroadcaster.getNodeId(), sessionKey, ChannelType.WEBSOCKET, message));
            return true;
        }
        return false;
    }

    /**
     * 仅当指定会话为 SSE 协议时发送消息（集群模式下本节点未命中自动跨节点路由）
     *
     * @param sessionKey 会话坐标
     * @param message    实时业务消息
     * @return 本地投递成功或已路由集群时返回 {@code true}
     */
    public boolean sendViaSse(SessionKey sessionKey, RealtimeMessage<?> message) {
        if (sessionKey == null || message == null) {
            return false;
        }
        RealtimeSession session = sessionManager.getSession(sessionKey);
        if (session != null) {
            if (session.getChannelType() != ChannelType.SSE) {
                return false;
            }
            return doSend(session, message);
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofSession(
                    clusterBroadcaster.getNodeId(), sessionKey, ChannelType.SSE, message));
            return true;
        }
        return false;
    }

    /**
     * 向指定用户的所有在线 WebSocket 会话下发消息（集群模式下自动跨节点广播）
     *
     * @param userId  用户标识
     * @param message 实时业务消息
     * @return 本节点成功投递的会话数量
     */
    public int sendToUserViaWebSocket(Object userId, RealtimeMessage<?> message) {
        if (userId == null || message == null) {
            return 0;
        }
        int localCount = sendToSessions(sessionManager.getSessionsByUser(userId),
                s -> s.getChannelType() == ChannelType.WEBSOCKET,
                message);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofUserViaChannel(
                    clusterBroadcaster.getNodeId(), userId, ChannelType.WEBSOCKET, message));
        }
        return localCount;
    }

    /**
     * 向指定用户的所有在线 SSE 会话下发消息（集群模式下自动跨节点广播）
     *
     * @param userId  用户标识
     * @param message 实时业务消息
     * @return 本节点成功投递的会话数量
     */
    public int sendToUserViaSse(Object userId, RealtimeMessage<?> message) {
        if (userId == null || message == null) {
            return 0;
        }
        int localCount = sendToSessions(sessionManager.getSessionsByUser(userId),
                s -> s.getChannelType() == ChannelType.SSE,
                message);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofUserViaChannel(
                    clusterBroadcaster.getNodeId(), userId, ChannelType.SSE, message));
        }
        return localCount;
    }

    // ==================== 分组协同与频道组播 (Group Multicast) ====================

    /**
     * 向指定分组/房间内的所有活跃成员会话广播消息
     *
     * @param groupId 群组标识
     * @param message 实时业务消息
     * @return 成功投递的会话数量
     */
    public int sendToGroup(String groupId, RealtimeMessage<?> message) {
        return sendToGroupInternal(groupId, message, null);
    }

    /**
     * 向指定群组/房间成员广播消息并排除指定会话（典型用于聊天室不回显发送方自身）
     *
     * @param groupId            群组唯一标识
     * @param message            实时业务消息
     * @param excludeSessionKeys 需要排除的会话坐标
     * @return 成功投递的会话数量
     */
    public int sendToGroupExcept(String groupId, RealtimeMessage<?> message, SessionKey... excludeSessionKeys) {
        return sendToGroupInternal(groupId, message, toSessionKeySet(excludeSessionKeys));
    }

    /**
     * 向指定群组/房间成员广播消息并排除指定会话集合
     *
     * @param groupId            群组唯一标识
     * @param message            实时业务消息
     * @param excludeSessionKeys 需要排除的会话坐标集合
     * @return 成功投递的会话数量
     */
    public int sendToGroupExcept(String groupId, RealtimeMessage<?> message, Collection<SessionKey> excludeSessionKeys) {
        return sendToGroupInternal(groupId, message, toSessionKeySet(excludeSessionKeys));
    }

    private int sendToGroupInternal(String groupId, RealtimeMessage<?> message, Set<SessionKey> excludeSet) {
        if (groupId == null || groupId.isBlank() || message == null) {
            return 0;
        }
        Set<SessionKey> members = groupManager.getGroupSessions(groupId);
        List<RealtimeSession> sessions = new ArrayList<>(members.size());
        for (SessionKey key : members) {
            RealtimeSession session = sessionManager.getSession(key);
            if (session != null) {
                sessions.add(session);
            }
        }
        Predicate<RealtimeSession> predicate = buildExcludePredicate(null, toExcludeKeyStrings(excludeSet));
        int successCount = sendToSessions(sessions, predicate, message);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofGroup(
                    clusterBroadcaster.getNodeId(), groupId, message, excludeSet));
        }
        return successCount;
    }

    /**
     * 将指定会话加入分组
     */
    public boolean joinGroup(String groupId, SessionKey sessionKey) {
        return groupManager.joinGroup(groupId, sessionKey);
    }

    /**
     * 将指定会话移出分组
     */
    public boolean leaveGroup(String groupId, SessionKey sessionKey) {
        return groupManager.leaveGroup(groupId, sessionKey);
    }

    /**
     * 将指定用户当前所有的在线设备会话加入指定分组
     */
    public int joinGroup(String groupId, Object userId) {
        if (groupId == null || groupId.isBlank() || userId == null) {
            return 0;
        }
        List<RealtimeSession> sessions = sessionManager.getSessionsByUser(userId);
        int count = 0;
        for (RealtimeSession s : sessions) {
            if (groupManager.joinGroup(groupId, s.getSessionKey())) {
                count++;
            }
        }
        return count;
    }

    /**
     * 将指定用户当前所有的在线设备会话移出指定分组
     */
    public int leaveGroup(String groupId, Object userId) {
        if (groupId == null || groupId.isBlank() || userId == null) {
            return 0;
        }
        List<RealtimeSession> sessions = sessionManager.getSessionsByUser(userId);
        int count = 0;
        for (RealtimeSession s : sessions) {
            if (groupManager.leaveGroup(groupId, s.getSessionKey())) {
                count++;
            }
        }
        return count;
    }

    /**
     * 获取指定群组名下的所有会话坐标
     */
    public Set<SessionKey> getGroupSessions(String groupId) {
        return groupManager.getGroupSessions(groupId);
    }

    /**
     * 获取指定群组的在线成员总数
     */
    public int getGroupMemberCount(String groupId) {
        return groupManager.getGroupMemberCount(groupId);
    }

    /**
     * 获取全集群指定群组的在线成员总数
     */
    public int getClusterGroupMemberCount(String groupId) {
        return groupManager.getClusterGroupMemberCount(groupId);
    }

    /**
     * 获取全集群指定群组名下的所有在线成员会话坐标
     */
    public Set<SessionKey> getClusterGroupMembers(String groupId) {
        return groupManager.getClusterGroupMembers(groupId);
    }

    /**
     * 解散指定群组/房间，全集群广播通知并移出所有群组成员
     */
    public int dismissGroup(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return 0;
        }
        String cleanGroupId = groupId.trim();
        // 1. 发起节点执行全局解散（清理本地 + Redis 分布式索引）并通知本节点成员
        int localCount = dismissGroupLocally(cleanGroupId, true);
        // 2. 若处于集群模式，广播 DISMISS_GROUP 信令（远端节点仅执行本地内存解散与通知，不二次删 Redis 键）
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofDismissGroup(clusterBroadcaster.getNodeId(), cleanGroupId));
        }
        log.info("[Realtime] 解散群组完成: groupId={}, localEjectedCount={}", cleanGroupId, localCount);
        return localCount;
    }

    /**
     * 本地执行群组解散并向本地名下成员推送 group_dismissed 事件
     *
     * @param groupId     群组标识
     * @param deleteStore 是否同步清理分布式底层存储（仅发起节点为 {@code true}，远端消费节点为 {@code false}）
     * @return 成功投递的本地会话数量
     */
    private int dismissGroupLocally(String groupId, boolean deleteStore) {
        if (groupId == null || groupId.isBlank()) {
            return 0;
        }
        Set<SessionKey> members = deleteStore
                ? groupManager.dismissGroup(groupId)
                : groupManager.dismissGroupLocally(groupId);
        if (members == null || members.isEmpty()) {
            return 0;
        }
        RealtimeMessage<Map<String, Object>> dismissMessage = RealtimeMessage.of(
                RealtimeMessage.EVENT_GROUP_DISMISSED,
                Map.of("groupId", groupId, "message", "Group has been dismissed")
        );
        List<RealtimeSession> sessions = new ArrayList<>(members.size());
        for (SessionKey key : members) {
            RealtimeSession session = sessionManager.getSession(key);
            if (session != null) {
                sessions.add(session);
            }
        }
        return sendToSessions(sessions, null, dismissMessage);
    }

    // ==================== 端点、租户与全服广播 (Endpoint, Tenant & Global Broadcast) ====================

    /**
     * 向指定逻辑端点（如 {@code default} / {@code screen} / {@code sse}）上的全部活跃会话广播消息
     *
     * @param endpointId 逻辑端点标识
     * @param message    实时业务消息
     * @return 本节点成功投递的会话数量
     */
    public int sendToEndpoint(String endpointId, RealtimeMessage<?> message) {
        if (endpointId == null || endpointId.isBlank() || message == null) {
            return 0;
        }
        String cleanEndpoint = endpointId.trim();
        int localCount = sendToSessions(sessionManager.getSessionsByEndpoint(cleanEndpoint), null, message);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofEndpoint(
                    clusterBroadcaster.getNodeId(), cleanEndpoint, message));
        }
        return localCount;
    }

    /**
     * 向指定逻辑端点上的全部活跃会话广播预序列化消息
     */
    public int sendToEndpoint(String endpointId, PreparedRealtimeMessage prepared) {
        if (endpointId == null || endpointId.isBlank() || prepared == null) {
            return 0;
        }
        String cleanEndpoint = endpointId.trim();
        int localCount = sendToSessionsPrepared(sessionManager.getSessionsByEndpoint(cleanEndpoint), null, prepared);
        if (clusterBroadcaster.isClusterEnabled()) {
            if (prepared.getSourceMessage() != null) {
                RealtimeClusterPacket packet = RealtimeClusterPacket.ofEndpoint(
                        clusterBroadcaster.getNodeId(), cleanEndpoint, prepared.getSourceMessage());
                if (prepared.isDroppable()) {
                    packet.setDroppable(Boolean.TRUE);
                }
                clusterBroadcaster.broadcast(packet);
            } else {
                clusterBroadcaster.broadcast(RealtimeClusterPacket.ofRawText(
                        clusterBroadcaster.getNodeId(), ClusterBroadcastType.ENDPOINT,
                        cleanEndpoint, null, prepared.getWsJson(), prepared.isDroppable()));
            }
        }
        return localCount;
    }

    /**
     * 向指定多租户下的所有活跃会话广播消息
     */
    public int sendToTenant(Long tenantId, RealtimeMessage<?> message) {
        if (tenantId == null || message == null) {
            return 0;
        }
        int localCount = sendToSessions(sessionManager.getSessionsByTenant(tenantId), null, message);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofTenant(clusterBroadcaster.getNodeId(), tenantId, message));
        }
        return localCount;
    }

    /**
     * 向当前节点及集群全量活跃会话广播消息
     */
    public int sendToAll(RealtimeMessage<?> message) {
        return sendToAllInternal(message, null);
    }

    /**
     * 向全量活跃会话广播消息并排除指定会话
     */
    public int sendToAllExcept(RealtimeMessage<?> message, SessionKey... excludeSessionKeys) {
        return sendToAllInternal(message, toSessionKeySet(excludeSessionKeys));
    }

    /**
     * 向全量活跃会话广播消息并排除指定会话集合
     */
    public int sendToAllExcept(RealtimeMessage<?> message, Collection<SessionKey> excludeSessionKeys) {
        return sendToAllInternal(message, toSessionKeySet(excludeSessionKeys));
    }

    private int sendToAllInternal(RealtimeMessage<?> message, Set<SessionKey> excludeSet) {
        if (message == null) {
            return 0;
        }
        Predicate<RealtimeSession> predicate = buildExcludePredicate(null, toExcludeKeyStrings(excludeSet));
        int localCount = sendToSessions(sessionManager.getAllSessions(), predicate, message);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofAll(
                    clusterBroadcaster.getNodeId(), message, excludeSet));
        }
        return localCount;
    }

    // ==================== 事务提交后消息推送 (Transactional After-Commit Delivery) ====================

    public void sendToSessionAfterCommit(SessionKey sessionKey, RealtimeMessage<?> message) {
        if (sessionKey == null || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToSession(sessionKey, message));
    }

    public void sendToSessionAfterCommit(Object userId, String clientId, RealtimeMessage<?> message) {
        if (userId == null || clientId == null || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToSession(userId, clientId, message));
    }

    public void sendToUserAfterCommit(Object userId, RealtimeMessage<?> message) {
        sendToUserAfterCommit(userId, null, message);
    }

    public void sendToUserAfterCommit(Object userId, Long tenantId, RealtimeMessage<?> message) {
        if (userId == null || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToUser(userId, tenantId, message));
    }

    public void sendToUserExceptAfterCommit(Object userId, RealtimeMessage<?> message, SessionKey... excludeSessionKeys) {
        sendToUserExceptAfterCommit(userId, null, message, excludeSessionKeys);
    }

    public void sendToUserExceptAfterCommit(Object userId,
                                            Long tenantId,
                                            RealtimeMessage<?> message,
                                            SessionKey... excludeSessionKeys) {
        if (userId == null || message == null) {
            return;
        }
        Set<SessionKey> copiedExcludes = toSessionKeySet(excludeSessionKeys);
        executeAfterCommitWithContext(message, () -> sendToUserInternal(userId, tenantId, message, copiedExcludes));
    }

    public void sendToUsersAfterCommit(Collection<?> userIds, RealtimeMessage<?> message) {
        sendToUsersAfterCommit(userIds, null, message);
    }

    public void sendToUsersAfterCommit(Collection<?> userIds, Long tenantId, RealtimeMessage<?> message) {
        if (userIds == null || userIds.isEmpty() || message == null) {
            return;
        }
        List<Object> copiedUsers = new ArrayList<>(userIds);
        executeAfterCommitWithContext(message, () -> sendToUsers(copiedUsers, tenantId, message));
    }

    public void sendToGroupAfterCommit(String groupId, RealtimeMessage<?> message) {
        if (groupId == null || groupId.isBlank() || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToGroup(groupId, message));
    }

    public void sendToGroupExceptAfterCommit(String groupId, RealtimeMessage<?> message, SessionKey... excludeSessionKeys) {
        if (groupId == null || groupId.isBlank() || message == null) {
            return;
        }
        Set<SessionKey> copiedExcludes = toSessionKeySet(excludeSessionKeys);
        executeAfterCommitWithContext(message, () -> sendToGroupInternal(groupId, message, copiedExcludes));
    }

    public void sendToGroupCoalescedAfterCommit(String groupId,
                                                String coalesceKey,
                                                RealtimeMessage<?> message,
                                                CoalesceMode mode) {
        if (groupId == null || groupId.isBlank() || message == null || mode == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToGroupCoalesced(groupId, coalesceKey, message, mode));
    }

    public void sendToEndpointAfterCommit(String endpointId, RealtimeMessage<?> message) {
        if (endpointId == null || endpointId.isBlank() || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToEndpoint(endpointId, message));
    }

    public void sendToTenantAfterCommit(Long tenantId, RealtimeMessage<?> message) {
        if (tenantId == null || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToTenant(tenantId, message));
    }

    public void sendToAllAfterCommit(RealtimeMessage<?> message) {
        if (message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToAll(message));
    }

    public void sendToAllExceptAfterCommit(RealtimeMessage<?> message, SessionKey... excludeSessionKeys) {
        if (message == null) {
            return;
        }
        Set<SessionKey> copiedExcludes = toSessionKeySet(excludeSessionKeys);
        executeAfterCommitWithContext(message, () -> sendToAllInternal(message, copiedExcludes));
    }

    /**
     * 预冻结消息上下文元数据并按事务同步状态路由执行时机
     * 处于活跃事务时捕获调用线程四维上下文快照并在提交后执行与确定性清理；无事务时立即同步执行
     */
    private void executeAfterCommitWithContext(RealtimeMessage<?> message, Runnable sendAction) {
        message.freezeContextMetadata();
        if (TransactionUtil.isSynchronizationActive()) {
            Runnable contextWrappedAction = AsyncContext.wrap(sendAction);
            TransactionUtil.executeAfterCommit(contextWrappedAction);
            return;
        }
        sendAction.run();
    }

    private static Predicate<RealtimeSession> combinePredicates(Predicate<RealtimeSession> first,
                                                                Predicate<RealtimeSession> second) {
        if (first == null) {
            return second;
        }
        if (second == null) {
            return first;
        }
        return first.and(second);
    }

    private Predicate<RealtimeSession> buildExcludePredicate(Predicate<RealtimeSession> basePredicate,
                                                             Set<String> excludeKeyStrings) {
        if (excludeKeyStrings == null || excludeKeyStrings.isEmpty()) {
            return basePredicate;
        }
        Predicate<RealtimeSession> excludePredicate = session -> {
            SessionKey key = session.getSessionKey();
            return key == null || !excludeKeyStrings.contains(key.format());
        };
        return basePredicate == null ? excludePredicate : basePredicate.and(excludePredicate);
    }

    private Set<SessionKey> toSessionKeySet(SessionKey... excludeSessionKeys) {
        if (excludeSessionKeys == null || excludeSessionKeys.length == 0) {
            return Collections.emptySet();
        }
        return toSessionKeySet(Arrays.asList(excludeSessionKeys));
    }

    private Set<SessionKey> toSessionKeySet(Collection<SessionKey> excludeSessionKeys) {
        if (excludeSessionKeys == null || excludeSessionKeys.isEmpty()) {
            return Collections.emptySet();
        }
        Set<SessionKey> keys = new LinkedHashSet<>(excludeSessionKeys.size());
        for (SessionKey key : excludeSessionKeys) {
            if (key != null) {
                keys.add(key);
            }
        }
        return keys.isEmpty() ? Collections.emptySet() : keys;
    }

    private Set<String> toExcludeKeyStrings(Collection<SessionKey> excludeSessionKeys) {
        if (excludeSessionKeys == null || excludeSessionKeys.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> strings = new LinkedHashSet<>(excludeSessionKeys.size());
        for (SessionKey key : excludeSessionKeys) {
            if (key != null) {
                strings.add(key.format());
            }
        }
        return strings.isEmpty() ? Collections.emptySet() : strings;
    }

    // ==================== 主动会话驱逐与下线 (Kickout & Eviction) ====================

    /**
     * 主动驱逐指定会话下线（本节点未命中且开启集群模式时自动广播 {@code KICKOUT_SESSION} 信令）
     *
     * @param sessionKey 会话坐标
     * @param status     关闭状态原因
     * @return 本地成功驱逐或已路由集群广播时返回 {@code true}
     */
    public boolean kickoutSession(SessionKey sessionKey, CloseStatus status) {
        if (sessionKey == null) {
            return false;
        }
        CloseStatus closeStatus = status != null ? status : RealtimeCloseStatus.USER_KICKED_OUT;
        RealtimeSession session = sessionManager.removeAndClose(sessionKey, closeStatus);
        if (session != null) {
            return true;
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofKickoutSession(
                    clusterBroadcaster.getNodeId(), sessionKey, closeStatus.getCode(), closeStatus.getReason()));
            return true;
        }
        return false;
    }

    /**
     * 主动驱逐指定会话下线（以默认 USER_KICKED_OUT 状态码）
     */
    public boolean kickoutSession(SessionKey sessionKey) {
        return kickoutSession(sessionKey, RealtimeCloseStatus.USER_KICKED_OUT);
    }

    /**
     * 主动驱逐指定用户的所有在线设备会话下线（携带自定义关闭状态码）
     */
    public int kickoutUser(Object userId, CloseStatus status) {
        return kickoutUser(userId, null, (String) null, status);
    }

    /**
     * 仅在当前节点本地驱逐指定租户下指定用户的所有在线设备会话下线（不触发集群二次广播）
     */
    public int kickoutUserLocally(Object userId, Long tenantId, CloseStatus status) {
        return kickoutUserLocally(userId, tenantId, null, null, status);
    }

    /**
     * 仅在当前节点本地按租户、多账号体系与令牌指纹精确驱逐目标用户的在线会话（不触发集群二次广播）
     * <p>
     * 对缺失 {@code loginType} 或 {@code tokenFingerprint} 元数据的遗留/自定义会话执行 Fail-Closed 兜底匹配，
     * 对完整携带元数据的认证会话执行精确匹配，从而在同账号多端登录或异构多端点场景下精准隔离不误伤。
     * </p>
     *
     * @param userId           用户标识
     * @param tenantId         可选多租户标识（同时匹配 {@code tenantId} 与超管切租户场景的 {@code originTenantId}）
     * @param loginType        可选 Sa-Token 多账号体系标识
     * @param tokenFingerprint 可选不可逆 SHA-256 令牌指纹（单端精确登出/顶号）
     * @param status           关闭状态原因
     * @return 本地成功驱逐的会话数量
     */
    public int kickoutUserLocally(Object userId,
                                  Long tenantId,
                                  String loginType,
                                  String tokenFingerprint,
                                  CloseStatus status) {
        if (userId == null) {
            return 0;
        }
        String normalizedLoginType = (loginType != null && !loginType.isBlank()) ? loginType.trim() : null;
        String normalizedFp = (tokenFingerprint != null && !tokenFingerprint.isBlank()) ? tokenFingerprint.trim() : null;
        List<RealtimeSession> sessions = sessionManager.getSessionsByUser(userId);
        int count = 0;
        CloseStatus closeStatus = status != null ? status : RealtimeCloseStatus.USER_KICKED_OUT;
        for (RealtimeSession s : sessions) {
            boolean tenantMatch = (tenantId == null
                    || Objects.equals(tenantId, s.getTenantId())
                    || Objects.equals(tenantId, s.getOriginTenantId()));
            if (!tenantMatch) {
                continue;
            }
            boolean loginTypeMatch = (normalizedLoginType == null
                    || s.getLoginType() == null
                    || normalizedLoginType.equals(s.getLoginType()));
            if (!loginTypeMatch) {
                continue;
            }
            boolean tokenMatch = (normalizedFp == null
                    || s.getTokenFingerprint() == null
                    || normalizedFp.equals(s.getTokenFingerprint()));
            if (!tokenMatch) {
                continue;
            }
            if (sessionManager.removeAndClose(s.getSessionKey(), closeStatus) != null) {
                count++;
            }
        }
        return count;
    }

    /**
     * 主动驱逐指定租户下指定用户的所有在线设备会话下线（携带自定义关闭状态码）
     */
    public int kickoutUser(Object userId, Long tenantId, CloseStatus status) {
        return kickoutUser(userId, tenantId, null, status);
    }

    /**
     * 主动驱逐指定租户与账号体系下目标用户的所有在线设备会话下线（跨集群同步）
     */
    public int kickoutUser(Object userId, Long tenantId, String loginType, CloseStatus status) {
        if (userId == null) {
            return 0;
        }
        CloseStatus closeStatus = status != null ? status : RealtimeCloseStatus.USER_KICKED_OUT;
        int count = kickoutUserLocally(userId, tenantId, loginType, null, closeStatus);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofKickout(
                    clusterBroadcaster.getNodeId(), userId, tenantId, loginType, null,
                    closeStatus.getCode(), closeStatus.getReason()));
        }
        return count;
    }

    /**
     * 按不可逆 SHA-256 令牌指纹精准驱逐目标用户在指定账号体系下的单端长连接（不误伤该账号其他在线设备）
     */
    public int kickoutUserByToken(Object userId,
                                  Long tenantId,
                                  String loginType,
                                  String tokenFingerprint,
                                  CloseStatus status) {
        if (userId == null) {
            return 0;
        }
        CloseStatus closeStatus = status != null ? status : RealtimeCloseStatus.USER_KICKED_OUT;
        int count = kickoutUserLocally(userId, tenantId, loginType, tokenFingerprint, closeStatus);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofKickout(
                    clusterBroadcaster.getNodeId(), userId, tenantId, loginType, tokenFingerprint,
                    closeStatus.getCode(), closeStatus.getReason()));
        }
        return count;
    }

    /**
     * 主动驱逐指定用户的所有在线设备会话下线（以默认 USER_KICKED_OUT 状态码）
     */
    public int kickoutUser(Object userId) {
        return kickoutUser(userId, null, null, RealtimeCloseStatus.USER_KICKED_OUT);
    }

    /**
     * 主动驱逐指定多租户下的所有在线设备会话下线（覆盖目标租户及原始归属为该租户的切租户会话，跨集群同步）
     */
    public int kickoutTenant(Long tenantId, CloseStatus status) {
        if (tenantId == null) {
            return 0;
        }
        CloseStatus closeStatus = status != null ? status : RealtimeCloseStatus.USER_KICKED_OUT;
        int count = kickoutTenantLocally(tenantId, closeStatus);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofKickoutTenant(
                    clusterBroadcaster.getNodeId(), tenantId, closeStatus.getCode(), closeStatus.getReason()));
        }
        log.info("[Realtime] 主动驱逐租户全部会话下线: tenantId={}, localCount={}", tenantId, count);
        return count;
    }

    private int kickoutTenantLocally(Long tenantId, CloseStatus closeStatus) {
        Map<SessionKey, RealtimeSession> merged = new LinkedHashMap<>();
        for (RealtimeSession s : sessionManager.getSessionsByTenant(tenantId)) {
            if (s != null && s.getSessionKey() != null) {
                merged.put(s.getSessionKey(), s);
            }
        }
        for (RealtimeSession s : sessionManager.getSessionsByOriginTenant(tenantId)) {
            if (s != null && s.getSessionKey() != null) {
                merged.put(s.getSessionKey(), s);
            }
        }
        int count = 0;
        for (SessionKey key : merged.keySet()) {
            if (sessionManager.removeAndClose(key, closeStatus) != null) {
                count++;
            }
        }
        return count;
    }

    /**
     * 主动驱逐指定多租户下的所有在线设备会话下线（以默认 USER_KICKED_OUT 状态码）
     */
    public int kickoutTenant(Long tenantId) {
        return kickoutTenant(tenantId, RealtimeCloseStatus.USER_KICKED_OUT);
    }

    /**
     * 主动驱逐指定逻辑端点（如大屏只读端点）上的全量活跃会话下线（跨集群同步）
     */
    public int kickoutEndpoint(String endpointId, CloseStatus status) {
        if (endpointId == null || endpointId.isBlank()) {
            return 0;
        }
        String cleanEndpoint = endpointId.trim();
        CloseStatus closeStatus = status != null ? status : RealtimeCloseStatus.USER_KICKED_OUT;
        int count = 0;
        for (RealtimeSession s : sessionManager.getSessionsByEndpoint(cleanEndpoint)) {
            if (sessionManager.removeAndClose(s.getSessionKey(), closeStatus) != null) {
                count++;
            }
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofKickoutEndpoint(
                    clusterBroadcaster.getNodeId(), cleanEndpoint, closeStatus.getCode(), closeStatus.getReason()));
        }
        log.info("[Realtime] 主动驱逐端点全部会话下线: endpointId={}, localCount={}", cleanEndpoint, count);
        return count;
    }

    /**
     * 主动驱逐指定逻辑端点上的全量活跃会话下线（默认 USER_KICKED_OUT 状态码）
     */
    public int kickoutEndpoint(String endpointId) {
        return kickoutEndpoint(endpointId, RealtimeCloseStatus.USER_KICKED_OUT);
    }

    // ==================== 状态度量与会话查询 (Metrics & Status) ====================

    /**
     * 查询指定用户当前是否在线（是否存在至少一个活跃会话）
     */
    public boolean isUserOnline(Object userId) {
        return isUserOnline(userId, null);
    }

    /**
     * 查询指定租户作用域下指定用户当前是否在线（优先探测本节点，再穿透集群在线表）
     */
    public boolean isUserOnline(Object userId, Long tenantId) {
        if (userId == null) {
            return false;
        }
        List<RealtimeSession> sessions = sessionManager.getSessionsByUser(userId);
        for (RealtimeSession s : sessions) {
            if (s != null && s.isOpen() && (tenantId == null || Objects.equals(tenantId, s.getTenantId()))) {
                return true;
            }
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            return tenantId != null
                    ? clusterBroadcaster.isUserOnline(userId, tenantId)
                    : clusterBroadcaster.isUserOnline(userId);
        }
        return false;
    }

    public boolean isSessionOnline(SessionKey sessionKey) {
        return sessionManager.containsSession(sessionKey);
    }

    public int getOnlineCount() {
        return sessionManager.getOnlineCount();
    }

    public int getClusterOnlineCount() {
        return clusterMetricsProvider.getClusterOnlineCount();
    }

    public int getOnlineUserCount() {
        return sessionManager.getOnlineUserCount();
    }

    public int getOnlineCountByChannel(ChannelType channelType) {
        return sessionManager.getOnlineCountByChannel(channelType);
    }

    public int getOnlineCountByTenant(Long tenantId) {
        return sessionManager.getOnlineCountByTenant(tenantId);
    }

    public int getOnlineCountByEndpoint(String endpointId) {
        return sessionManager.getOnlineCountByEndpoint(endpointId);
    }

    public List<RealtimeSession> getSessionsByEndpoint(String endpointId) {
        return sessionManager.getSessionsByEndpoint(endpointId);
    }

    public List<RealtimeSession> getSessionsByTenant(Long tenantId) {
        if (tenantId == null) {
            return Collections.emptyList();
        }
        return sessionManager.getSessionsByTenant(tenantId);
    }

    public List<RealtimeSession> getSessionsByUser(Object userId) {
        return sessionManager.getSessionsByUser(userId);
    }

    public List<RealtimeSession> getAllSessions() {
        return sessionManager.getAllSessions();
    }

    public RealtimeSession getSession(SessionKey sessionKey) {
        return sessionManager.getSession(sessionKey);
    }

    // ==================== 离线消息暂存与补发 (Offline Messages) ====================

    public List<RealtimeMessage<?>> pullAndClearOfflineMessages(Object userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return offlineMessageProvider.pullAndClearOfflineMessages(userId);
    }

    public List<RealtimeMessage<?>> pullAndClearOfflineMessages(Object userId, Long tenantId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return tenantId != null
                ? offlineMessageProvider.pullAndClearOfflineMessages(userId, tenantId)
                : offlineMessageProvider.pullAndClearOfflineMessages(userId);
    }

    public int getOfflineMessageCount(Object userId) {
        if (userId == null) {
            return 0;
        }
        return offlineMessageProvider.getOfflineMessageCount(userId);
    }

    public int getOfflineMessageCount(Object userId, Long tenantId) {
        if (userId == null) {
            return 0;
        }
        return tenantId != null
                ? offlineMessageProvider.getOfflineMessageCount(userId, tenantId)
                : offlineMessageProvider.getOfflineMessageCount(userId);
    }

    public List<RealtimeMessage<?>> getOfflineMessages(Object userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return offlineMessageProvider.getOfflineMessages(userId);
    }

    public List<RealtimeMessage<?>> getOfflineMessages(Object userId, Long tenantId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return tenantId != null
                ? offlineMessageProvider.getOfflineMessages(userId, tenantId)
                : offlineMessageProvider.getOfflineMessages(userId);
    }

    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, long fromTimestamp) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return offlineMessageProvider.getOfflineMessagesSince(userId, fromTimestamp);
    }

    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, Long tenantId, long fromTimestamp) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return tenantId != null
                ? offlineMessageProvider.getOfflineMessagesSince(userId, tenantId, fromTimestamp)
                : offlineMessageProvider.getOfflineMessagesSince(userId, fromTimestamp);
    }

    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, String lastEventId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return offlineMessageProvider.getOfflineMessagesSince(userId, lastEventId);
    }

    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, Long tenantId, String lastEventId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return tenantId != null
                ? offlineMessageProvider.getOfflineMessagesSince(userId, tenantId, lastEventId)
                : offlineMessageProvider.getOfflineMessagesSince(userId, lastEventId);
    }

    public void clearOfflineMessages(Object userId) {
        if (userId != null) {
            offlineMessageProvider.clearOfflineMessages(userId);
        }
    }

    public void clearOfflineMessages(Object userId, Long tenantId) {
        if (userId != null) {
            if (tenantId != null) {
                offlineMessageProvider.clearOfflineMessages(userId, tenantId);
            } else {
                offlineMessageProvider.clearOfflineMessages(userId);
            }
        }
    }

    // ==================== 内部稳健发送核心 (Internal Defensive Send) ====================

    public PreparedRealtimeMessage prepareMessage(RealtimeMessage<?> message) {
        return PreparedRealtimeMessage.prepare(message);
    }

    public PreparedRealtimeMessage prepareRawText(String rawJson) {
        return PreparedRealtimeMessage.ofRawJson(rawJson);
    }

    public boolean sendToSession(SessionKey sessionKey, PreparedRealtimeMessage prepared) {
        if (sessionKey == null || prepared == null) {
            return false;
        }
        RealtimeSession session = sessionManager.getSession(sessionKey);
        if (session != null) {
            return doSendPrepared(session, prepared);
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            if (prepared.getSourceMessage() != null) {
                RealtimeClusterPacket packet = RealtimeClusterPacket.ofSession(
                        clusterBroadcaster.getNodeId(), sessionKey, null, prepared.getSourceMessage());
                if (prepared.isDroppable()) {
                    packet.setDroppable(Boolean.TRUE);
                }
                clusterBroadcaster.broadcast(packet);
            } else {
                clusterBroadcaster.broadcast(RealtimeClusterPacket.ofRawText(
                        clusterBroadcaster.getNodeId(), ClusterBroadcastType.SESSION,
                        sessionKey.format(), null, prepared.getWsJson(), prepared.isDroppable()));
            }
            return true;
        }
        return false;
    }

    public boolean sendRawTextToSession(SessionKey sessionKey, String rawJson) {
        if (sessionKey == null || rawJson == null) {
            return false;
        }
        return sendToSession(sessionKey, PreparedRealtimeMessage.ofRawJson(rawJson));
    }

    public int sendToUser(Object userId, PreparedRealtimeMessage prepared) {
        return sendToUser(userId, null, prepared);
    }

    public int sendToUser(Object userId, Long tenantId, PreparedRealtimeMessage prepared) {
        if (userId == null || prepared == null) {
            return 0;
        }
        if (prepared.getSourceMessage() != null) {
            return sendToUserPreparedInternal(userId, tenantId, prepared, null);
        }
        Predicate<RealtimeSession> predicate = (tenantId == null)
                ? null
                : s -> Objects.equals(tenantId, s.getTenantId());
        int localCount = sendToSessionsPrepared(sessionManager.getSessionsByUser(userId), predicate, prepared);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofRawText(
                    clusterBroadcaster.getNodeId(), ClusterBroadcastType.USER,
                    String.valueOf(userId), tenantId, prepared.getWsJson(), prepared.isDroppable()));
        }
        return localCount;
    }

    public int sendRawTextToUser(Object userId, String rawJson) {
        return sendRawTextToUser(userId, null, rawJson);
    }

    public int sendRawTextToUser(Object userId, Long tenantId, String rawJson) {
        if (userId == null || rawJson == null) {
            return 0;
        }
        return sendToUser(userId, tenantId, PreparedRealtimeMessage.ofRawJson(rawJson));
    }

    public int sendToGroup(String groupId, PreparedRealtimeMessage prepared) {
        if (groupId == null || groupId.isBlank() || prepared == null) {
            return 0;
        }
        Set<SessionKey> members = groupManager.getGroupSessions(groupId);
        List<RealtimeSession> sessions = new ArrayList<>(members.size());
        for (SessionKey key : members) {
            RealtimeSession session = sessionManager.getSession(key);
            if (session != null) {
                sessions.add(session);
            }
        }
        int successCount = sendToSessionsPrepared(sessions, null, prepared);
        if (clusterBroadcaster.isClusterEnabled()) {
            if (prepared.getSourceMessage() != null) {
                RealtimeClusterPacket packet = RealtimeClusterPacket.ofGroup(
                        clusterBroadcaster.getNodeId(), groupId, prepared.getSourceMessage(), null);
                if (prepared.isDroppable()) {
                    packet.setDroppable(Boolean.TRUE);
                }
                clusterBroadcaster.broadcast(packet);
            } else {
                clusterBroadcaster.broadcast(RealtimeClusterPacket.ofRawText(
                        clusterBroadcaster.getNodeId(), ClusterBroadcastType.GROUP,
                        groupId, null, prepared.getWsJson(), prepared.isDroppable()));
            }
        }
        return successCount;
    }

    public int sendRawTextToGroup(String groupId, String rawJson) {
        if (groupId == null || groupId.isBlank() || rawJson == null) {
            return 0;
        }
        return sendToGroup(groupId, PreparedRealtimeMessage.ofRawJson(rawJson));
    }

    public int sendToTenant(Long tenantId, PreparedRealtimeMessage prepared) {
        if (tenantId == null || prepared == null) {
            return 0;
        }
        int localCount = sendToSessionsPrepared(sessionManager.getSessionsByTenant(tenantId), null, prepared);
        if (clusterBroadcaster.isClusterEnabled()) {
            if (prepared.getSourceMessage() != null) {
                RealtimeClusterPacket packet = RealtimeClusterPacket.ofTenant(
                        clusterBroadcaster.getNodeId(), tenantId, prepared.getSourceMessage());
                if (prepared.isDroppable()) {
                    packet.setDroppable(Boolean.TRUE);
                }
                clusterBroadcaster.broadcast(packet);
            } else {
                clusterBroadcaster.broadcast(RealtimeClusterPacket.ofRawText(
                        clusterBroadcaster.getNodeId(), ClusterBroadcastType.TENANT,
                        String.valueOf(tenantId), tenantId, prepared.getWsJson(), prepared.isDroppable()));
            }
        }
        return localCount;
    }

    public int sendRawTextToTenant(Long tenantId, String rawJson) {
        if (tenantId == null || rawJson == null) {
            return 0;
        }
        return sendToTenant(tenantId, PreparedRealtimeMessage.ofRawJson(rawJson));
    }

    public int sendToAll(PreparedRealtimeMessage prepared) {
        if (prepared == null) {
            return 0;
        }
        int localCount = sendToSessionsPrepared(sessionManager.getAllSessions(), null, prepared);
        if (clusterBroadcaster.isClusterEnabled()) {
            if (prepared.getSourceMessage() != null) {
                RealtimeClusterPacket packet = RealtimeClusterPacket.ofAll(
                        clusterBroadcaster.getNodeId(), prepared.getSourceMessage(), null);
                if (prepared.isDroppable()) {
                    packet.setDroppable(Boolean.TRUE);
                }
                clusterBroadcaster.broadcast(packet);
            } else {
                clusterBroadcaster.broadcast(RealtimeClusterPacket.ofRawText(
                        clusterBroadcaster.getNodeId(), ClusterBroadcastType.ALL,
                        null, null, prepared.getWsJson(), prepared.isDroppable()));
            }
        }
        return localCount;
    }

    public int sendRawTextToAll(String rawJson) {
        if (rawJson == null) {
            return 0;
        }
        return sendToAll(PreparedRealtimeMessage.ofRawJson(rawJson));
    }

    private int sendToUserPreparedInternal(Object userId, Long tenantId, PreparedRealtimeMessage prepared, Set<SessionKey> excludeSet) {
        RealtimeMessage<?> message = prepared.getSourceMessage();
        Set<String> excludeKeyStrings = toExcludeKeyStrings(excludeSet);
        Predicate<RealtimeSession> tenantPredicate = (tenantId == null)
                ? null
                : s -> Objects.equals(tenantId, s.getTenantId());
        Predicate<RealtimeSession> finalPredicate = buildExcludePredicate(tenantPredicate, excludeKeyStrings);
        List<RealtimeSession> userSessions = sessionManager.getSessionsByUser(userId);
        int localCount = sendToSessionsPrepared(userSessions, finalPredicate, prepared);
        boolean clusterEnabled = clusterBroadcaster.isClusterEnabled();
        if (clusterEnabled && message != null) {
            RealtimeClusterPacket packet = RealtimeClusterPacket.ofUser(
                    clusterBroadcaster.getNodeId(), userId, tenantId, message, excludeSet);
            if (prepared.isDroppable()) {
                packet.setDroppable(Boolean.TRUE);
            }
            clusterBroadcaster.broadcast(packet);
        }
        boolean hasActiveLocalSession = localCount > 0 || (!excludeKeyStrings.isEmpty()
                && userSessions.stream().anyMatch(s -> s.isOpen() && (tenantId == null || Objects.equals(tenantId, s.getTenantId()))));
        boolean remoteOnline = clusterEnabled && (tenantId != null
                ? clusterBroadcaster.isUserOnline(userId, tenantId)
                : clusterBroadcaster.isUserOnline(userId));
        boolean isOnline = hasActiveLocalSession || remoteOnline;
        if (!isOnline && message != null && isOfflineSaveEligible(message)) {
            if (tenantId != null && isOfflineTenantIsolated()) {
                offlineMessageProvider.saveOfflineMessage(userId, tenantId, message);
            } else {
                offlineMessageProvider.saveOfflineMessage(userId, message);
            }
        }
        return localCount;
    }

    private int sendToSessions(Collection<RealtimeSession> sessions, Predicate<RealtimeSession> filter, RealtimeMessage<?> message) {
        if (sessions == null || sessions.isEmpty() || message == null) {
            return 0;
        }
        PreparedRealtimeMessage prepared = null;
        int successCount = 0;
        for (RealtimeSession session : sessions) {
            if (session != null && session.isOpen() && (filter == null || filter.test(session))) {
                if (prepared == null) {
                    prepared = PreparedRealtimeMessage.lazy(message);
                }
                if (doSendPrepared(session, prepared)) {
                    successCount++;
                }
            }
        }
        return successCount;
    }

    private int sendToSessionsPrepared(Collection<RealtimeSession> sessions, Predicate<RealtimeSession> filter, PreparedRealtimeMessage prepared) {
        if (sessions == null || sessions.isEmpty() || prepared == null) {
            return 0;
        }
        int successCount = 0;
        for (RealtimeSession session : sessions) {
            if (session != null && session.isOpen() && (filter == null || filter.test(session))) {
                if (doSendPrepared(session, prepared)) {
                    successCount++;
                }
            }
        }
        return successCount;
    }

    private boolean doSendPrepared(RealtimeSession session, PreparedRealtimeMessage prepared) {
        if (session == null || !session.isOpen() || prepared == null) {
            return false;
        }
        String channel = channelTag(session);
        try {
            session.sendPrepared(prepared);
            metricsRecorder.recordOutboundMessage(channel, "sent");
            return true;
        } catch (Throwable t) {
            handleSendFailure(session, channel, "预序列化消息", t);
            return false;
        }
    }

    private boolean doSend(RealtimeSession session, RealtimeMessage<?> message) {
        if (session == null || !session.isOpen() || message == null) {
            return false;
        }
        String channel = channelTag(session);
        try {
            session.sendMessage(message);
            metricsRecorder.recordOutboundMessage(channel, "sent");
            return true;
        } catch (Throwable t) {
            handleSendFailure(session, channel, "消息", t);
            return false;
        }
    }

    private boolean doSendBinary(RealtimeSession session, byte[] payload) {
        if (session == null || !session.isOpen() || payload == null) {
            return false;
        }
        // SSE 等非 WebSocket 通道不支持二进制帧，前置返回 false，严禁误关健康会话
        if (session.getChannelType() != ChannelType.WEBSOCKET) {
            return false;
        }
        try {
            session.sendBinary(payload);
            metricsRecorder.recordOutboundMessage("websocket", "sent");
            return true;
        } catch (Throwable t) {
            handleSendFailure(session, "websocket", "二进制帧", t);
            return false;
        }
    }

    /**
     * 统一发送失败隔离排空：放行 JVM 致命错误，通过实例级 CAS 摘除故障会话防止重连竞态误杀新会话
     */
    private void handleSendFailure(RealtimeSession session, String channel, String scene, Throwable t) {
        if (t instanceof VirtualMachineError err) {
            throw err;
        }
        metricsRecorder.recordOutboundMessage(channel, "failed");
        CloseStatus closeStatus;
        if (t instanceof SessionLimitExceededException limitEx) {
            closeStatus = limitEx.getStatus();
            log.warn("[Realtime] 发送{}触发慢消费者背压上限，执行实例隔离切断: sessionKey={}, error={}",
                    scene, session.getSessionKey(), limitEx.getMessage());
        } else if (t instanceof IOException) {
            closeStatus = CloseStatus.SERVER_ERROR;
            log.warn("[Realtime] 发送{}发生网络/通道异常，执行实例安全排空: sessionKey={}, error={}",
                    scene, session.getSessionKey(), t.getMessage());
        } else {
            closeStatus = CloseStatus.SERVER_ERROR;
            log.warn("[Realtime] 发送{}发生非预期运行时异常，实例隔离排空单会话防止中断群发: sessionKey={}, error={}",
                    scene, session.getSessionKey(), t.getMessage());
        }
        sessionManager.removeAndClose(session.getSessionKey(), session, closeStatus);
    }

    private static String channelTag(RealtimeSession session) {
        return session.getChannelType() == ChannelType.SSE ? "sse" : "websocket";
    }

    /**
     * 挂载有界推流合流器（由自动装配或外部测试注入，避免启动环路）
     */
    public void setCoalescer(RealtimeCoalescer coalescer) {
        this.coalescer = coalescer;
    }

    /**
     * 以时间窗口合流模式向指定群组推流（高频行情 LWW 覆盖或微批 List 聚合，减少下发与集群广播压力）
     */
    public void sendToGroupCoalesced(String groupId,
                                     String coalesceKey,
                                     RealtimeMessage<?> message,
                                     CoalesceMode mode) {
        if (groupId == null || groupId.isBlank() || message == null || mode == null) {
            return;
        }
        RealtimeCoalescer activeCoalescer = this.coalescer;
        if (activeCoalescer != null) {
            activeCoalescer.submit(groupId, coalesceKey, message, mode);
            return;
        }
        if (mode == CoalesceMode.MICRO_BATCH) {
            RealtimeMessage<List<Object>> singleBatch = RealtimeMessage.of(
                    message.getEvent(),
                    Collections.singletonList(message.getData())
            );
            singleBatch.setTenantId(message.getTenantId());
            singleBatch.setTraceId(message.getTraceId());
            singleBatch.setDroppable(message.getDroppable());
            if (message.getTimestamp() != null) {
                singleBatch.setTimestamp(message.getTimestamp());
            }
            sendToGroup(groupId, singleBatch);
        } else {
            sendToGroup(groupId, message);
        }
    }

    private boolean isOfflineSaveEligible(RealtimeMessage<?> message) {
        if (message == null) {
            return false;
        }
        return Boolean.TRUE.equals(message.getPersistent());
    }

    private boolean isOfflineTenantIsolated() {
        return properties != null
                && properties.getOffline() != null
                && properties.getOffline().isTenantIsolated();
    }
}
