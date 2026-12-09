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
 * 提供对等统一的高并发单机消息推送能力，屏蔽底层 WebSocket 与 SSE 协议异构性，
 * 完备覆盖点对点单播（sendToSession/sendToUser）、多端协议定向推流（sendViaWebSocket/sendViaSse）、
 * 房间分组组播（sendToGroup）、租户隔离广播（sendToTenant）、全局广播（sendToAll）、
 * 主动会话驱逐（kickoutUser/kickoutSession）及全维实时在线度量统计等工业级 API。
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
    private volatile RealtimeCoalescer coalescer;

    public RealtimeTemplate(RealtimeSessionManager sessionManager,
                            RealtimeGroupManager groupManager,
                            RealtimeProperties properties) {
        this(sessionManager, groupManager, properties, new StandaloneRealtimeClusterBroadcaster(), new NoOpRealtimeOfflineMessageProvider(), new StandaloneClusterMetricsProvider(sessionManager));
    }

    public RealtimeTemplate(RealtimeSessionManager sessionManager,
                            RealtimeGroupManager groupManager,
                            RealtimeProperties properties,
                            RealtimeClusterBroadcaster clusterBroadcaster) {
        this(sessionManager, groupManager, properties, clusterBroadcaster, new NoOpRealtimeOfflineMessageProvider(), new StandaloneClusterMetricsProvider(sessionManager));
    }

    public RealtimeTemplate(RealtimeSessionManager sessionManager,
                            RealtimeGroupManager groupManager,
                            RealtimeProperties properties,
                            RealtimeClusterBroadcaster clusterBroadcaster,
                            RealtimeOfflineMessageProvider offlineMessageProvider) {
        this(sessionManager, groupManager, properties, clusterBroadcaster, offlineMessageProvider, new StandaloneClusterMetricsProvider(sessionManager));
    }

    public RealtimeTemplate(RealtimeSessionManager sessionManager,
                            RealtimeGroupManager groupManager,
                            RealtimeProperties properties,
                            RealtimeClusterBroadcaster clusterBroadcaster,
                            RealtimeOfflineMessageProvider offlineMessageProvider,
                            RealtimeClusterMetricsProvider clusterMetricsProvider) {
        this.sessionManager = Objects.requireNonNull(sessionManager, "sessionManager must not be null");
        this.groupManager = Objects.requireNonNull(groupManager, "groupManager must not be null");
        this.properties = properties;
        this.clusterBroadcaster = clusterBroadcaster != null ? clusterBroadcaster : new StandaloneRealtimeClusterBroadcaster();
        this.offlineMessageProvider = offlineMessageProvider != null ? offlineMessageProvider : new NoOpRealtimeOfflineMessageProvider();
        this.clusterMetricsProvider = clusterMetricsProvider != null ? clusterMetricsProvider : new StandaloneClusterMetricsProvider(sessionManager);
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
        switch (packet.getBroadcastType()) {
            case USER -> {
                String targetUserId = packet.getTargetKey();
                if (targetUserId != null) {
                    List<RealtimeSession> sessions = sessionManager.getSessionsByUser(targetUserId);
                    Long tenantId = packet.getTenantId();
                    Predicate<RealtimeSession> tenantPredicate = tenantId == null
                            ? null
                            : s -> Objects.equals(tenantId, s.getTenantId());
                    Predicate<RealtimeSession> filter = buildExcludePredicate(tenantPredicate, excludeKeys);
                    if (isRawText) {
                        sendToSessionsPrepared(sessions, filter, rawPrepared);
                    } else {
                        sendToSessions(sessions, filter, remoteMessage);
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
            case ALL -> {
                List<RealtimeSession> sessions = sessionManager.getAllSessions();
                Predicate<RealtimeSession> filter = buildExcludePredicate(null, excludeKeys);
                if (isRawText) {
                    sendToSessionsPrepared(sessions, filter, rawPrepared);
                } else {
                    sendToSessions(sessions, filter, remoteMessage);
                }
            }
            case KICKOUT -> {
                String targetUserId = packet.getTargetKey();
                if (targetUserId != null) {
                    CloseStatus closeStatus = packet.getCloseStatusCode() != null
                            ? new CloseStatus(packet.getCloseStatusCode(), packet.getReason())
                            : RealtimeCloseStatus.USER_KICKED_OUT;
                    kickoutUserLocally(targetUserId, packet.getTenantId(), closeStatus);
                }
            }
            case DISMISS_GROUP -> {
                String groupId = packet.getTargetKey();
                if (groupId != null) {
                    dismissGroupLocally(groupId);
                }
            }
            case KICKOUT_TENANT -> {
                String tenantKey = packet.getTargetKey();
                if (tenantKey != null) {
                    try {
                        Long tenantId = Long.valueOf(tenantKey);
                        List<RealtimeSession> sessions = sessionManager.getSessionsByTenant(tenantId);
                        CloseStatus closeStatus = packet.getCloseStatusCode() != null
                                ? new CloseStatus(packet.getCloseStatusCode(), packet.getReason())
                                : RealtimeCloseStatus.USER_KICKED_OUT;
                        for (RealtimeSession s : sessions) {
                            sessionManager.removeAndClose(s.getSessionKey(), closeStatus);
                        }
                    } catch (NumberFormatException e) {
                        log.warn("[Realtime-Cluster] 远端广播租户踢人 ID 格式非法，忽略处理: tenantKey={}", tenantKey);
                    }
                }
            }
        }
    }

    // ==================== 点对点单播 (Point-to-Point Unicast) ====================

    /**
     * 向指定精确三维坐标的会话发送实时消息
     *
     * @param sessionKey 会话坐标
     * @param message    实时业务消息
     * @return 是否成功投递
     */
    public boolean sendToSession(SessionKey sessionKey, RealtimeMessage<?> message) {
        if (sessionKey == null || message == null) {
            return false;
        }
        RealtimeSession session = sessionManager.getSession(sessionKey);
        return doSend(session, message);
    }

    /**
     * 向指定用户的指定客户端发送实时消息（默认默认设备）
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
     * 向指定物理会话下发原生二进制数据帧（仅 WebSocket 通道支持）
     *
     * @param sessionKey 会话坐标
     * @param payload    二进制字节数组载荷
     * @return 是否成功投递
     */
    public boolean sendBinary(SessionKey sessionKey, byte[] payload) {
        if (sessionKey == null || payload == null) {
            return false;
        }
        RealtimeSession session = sessionManager.getSession(sessionKey);
        if (session == null || !session.isOpen()) {
            return false;
        }
        try {
            session.sendBinary(payload);
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            log.warn("[Realtime] 发送二进制帧发生异常，执行安全排空: sessionKey={}, error={}",
                    sessionKey, e.getMessage());
            sessionManager.removeAndClose(sessionKey, CloseStatus.SERVER_ERROR);
            return false;
        }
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
        // 离线消息触发判定：排除发送端自身标签页时，仅当目标用户在对应租户作用域下仍持有本地活跃连接时视作在线
        boolean hasActiveLocalSession = localCount > 0 || (!excludeKeyStrings.isEmpty()
                && userSessions.stream().anyMatch(s -> s.isOpen() && (tenantId == null || Objects.equals(tenantId, s.getTenantId()))));
        boolean isOnline = hasActiveLocalSession || (clusterEnabled && clusterBroadcaster.isUserOnline(userId));
        if (!isOnline && isOfflineSaveEligible(message)) {
            offlineMessageProvider.saveOfflineMessage(userId, message);
        }
        return localCount;
    }

    // ==================== 协议定向推流 (Protocol-Directed Sending) ====================

    /**
     * 仅当指定会话为 WebSocket 协议时发送消息
     *
     * @param sessionKey 会话坐标
     * @param message    实时业务消息
     * @return 是否成功投递
     */
    public boolean sendViaWebSocket(SessionKey sessionKey, RealtimeMessage<?> message) {
        if (sessionKey == null || message == null) {
            return false;
        }
        RealtimeSession session = sessionManager.getSession(sessionKey);
        if (session == null || session.getChannelType() != ChannelType.WEBSOCKET) {
            return false;
        }
        return doSend(session, message);
    }

    /**
     * 仅当指定会话为 SSE 协议时发送消息
     *
     * @param sessionKey 会话坐标
     * @param message    实时业务消息
     * @return 是否成功投递
     */
    public boolean sendViaSse(SessionKey sessionKey, RealtimeMessage<?> message) {
        if (sessionKey == null || message == null) {
            return false;
        }
        RealtimeSession session = sessionManager.getSession(sessionKey);
        if (session == null || session.getChannelType() != ChannelType.SSE) {
            return false;
        }
        return doSend(session, message);
    }

    /**
     * 向指定用户的所有在线 WebSocket 会话下发消息
     *
     * @param userId  用户标识
     * @param message 实时业务消息
     * @return 成功投递的会话数量
     */
    public int sendToUserViaWebSocket(Object userId, RealtimeMessage<?> message) {
        if (userId == null || message == null) {
            return 0;
        }
        return sendToSessions(sessionManager.getSessionsByUser(userId),
                s -> s.getChannelType() == ChannelType.WEBSOCKET,
                message);
    }

    /**
     * 向指定用户的所有在线 SSE 会话下发消息
     *
     * @param userId  用户标识
     * @param message 实时业务消息
     * @return 成功投递的会话数量
     */
    public int sendToUserViaSse(Object userId, RealtimeMessage<?> message) {
        if (userId == null || message == null) {
            return 0;
        }
        return sendToSessions(sessionManager.getSessionsByUser(userId),
                s -> s.getChannelType() == ChannelType.SSE,
                message);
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
     *
     * @param groupId    群组标识
     * @param sessionKey 会话坐标
     * @return 是否加入成功
     */
    public boolean joinGroup(String groupId, SessionKey sessionKey) {
        return groupManager.joinGroup(groupId, sessionKey);
    }

    /**
     * 将指定会话移出分组
     *
     * @param groupId    群组标识
     * @param sessionKey 会话坐标
     * @return 是否移出成功
     */
    public boolean leaveGroup(String groupId, SessionKey sessionKey) {
        return groupManager.leaveGroup(groupId, sessionKey);
    }

    /**
     * 将指定用户当前所有的在线设备会话加入指定分组
     *
     * @param groupId 群组标识
     * @param userId  用户标识
     * @return 加入成功的会话数量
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
     *
     * @param groupId 群组标识
     * @param userId  用户标识
     * @return 移出成功的会话数量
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
     *
     * @param groupId 群组标识
     * @return 会话坐标集合（空安全防御，绝不返回 null）
     */
    public Set<SessionKey> getGroupSessions(String groupId) {
        return groupManager.getGroupSessions(groupId);
    }

    /**
     * 获取指定群组的在线成员总数
     *
     * @param groupId 群组标识
     */
    public int getGroupMemberCount(String groupId) {
        return groupManager.getGroupMemberCount(groupId);
    }

    /**
     * 获取全集群指定群组的在线成员总数
     * <p>
     * 若处于集群协同模式，从分布式协调中心 (Redis) 汇总全域存活节点的在线成员总数；
     * 若处于单机模式或未启用分布式群组，平滑回退为当前单机节点的在线成员数。
     * </p>
     *
     * @param groupId 群组标识
     * @return 全集群成员连接总数
     */
    public int getClusterGroupMemberCount(String groupId) {
        return groupManager.getClusterGroupMemberCount(groupId);
    }

    /**
     * 获取全集群指定群组名下的所有在线成员会话坐标
     * <p>
     * 若处于集群协同模式，从分布式协调中心 (Redis) 检索全域存活节点的名下成员坐标集合；
     * 若处于单机模式或未启用分布式群组，平滑回退为当前单机节点的成员坐标集合。
     * </p>
     *
     * @param groupId 群组标识
     * @return 会话坐标集合（空安全防御，绝不返回 null）
     */
    public Set<SessionKey> getClusterGroupMembers(String groupId) {
        return groupManager.getClusterGroupMembers(groupId);
    }

    /**
     * 解散指定群组/房间，全集群广播通知并移出所有群组成员
     *
     * @param groupId 群组标识
     * @return 本节点解散并通知的成员会话数量
     */
    public int dismissGroup(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return 0;
        }
        String cleanGroupId = groupId.trim();
        // 1. 本地解散并通知本地成员
        int localCount = dismissGroupLocally(cleanGroupId);
        // 2. 若处于集群模式，广播 DISMISS_GROUP 信令
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofDismissGroup(clusterBroadcaster.getNodeId(), cleanGroupId));
        }
        log.info("[Realtime] 解散群组完成: groupId={}, localEjectedCount={}", cleanGroupId, localCount);
        return localCount;
    }

    /**
     * 本地执行群组解散并向本地名下成员推送 group_dismissed 事件
     *
     * @param groupId 群组标识
     * @return 成功投递的本地会话数量
     */
    private int dismissGroupLocally(String groupId) {
        if (groupId == null || groupId.isBlank()) {
            return 0;
        }
        Set<SessionKey> members = groupManager.dismissGroup(groupId);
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

    // ==================== 租户隔离广播与全服广播 (Tenant & Global Broadcast) ====================

    /**
     * 向指定多租户下的所有活跃会话广播消息
     *
     * @param tenantId 租户标识
     * @param message  实时业务消息
     * @return 成功投递的会话数量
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
     * 向当前单机节点纳管的全量活跃会话广播消息
     *
     * @param message 实时业务消息
     * @return 成功投递的会话数量
     */
    public int sendToAll(RealtimeMessage<?> message) {
        return sendToAllInternal(message, null);
    }

    /**
     * 向全量活跃会话广播消息并排除指定会话
     *
     * @param message            实时业务消息
     * @param excludeSessionKeys 需要排除的会话坐标
     * @return 成功投递的会话数量
     */
    public int sendToAllExcept(RealtimeMessage<?> message, SessionKey... excludeSessionKeys) {
        return sendToAllInternal(message, toSessionKeySet(excludeSessionKeys));
    }

    /**
     * 向全量活跃会话广播消息并排除指定会话集合
     *
     * @param message            实时业务消息
     * @param excludeSessionKeys 需要排除的会话坐标集合
     * @return 成功投递的会话数量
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

    /**
     * 在当前事务提交成功后向指定物理会话投递实时消息（无活跃事务时立即同步下发）
     *
     * @param sessionKey 会话坐标
     * @param message    实时业务消息
     */
    public void sendToSessionAfterCommit(SessionKey sessionKey, RealtimeMessage<?> message) {
        if (sessionKey == null || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToSession(sessionKey, message));
    }

    /**
     * 在当前事务提交成功后向指定用户的指定客户端会话投递实时消息（无活跃事务时立即同步下发）
     *
     * @param userId   用户标识
     * @param clientId 客户端标识
     * @param message  实时业务消息
     */
    public void sendToSessionAfterCommit(Object userId, String clientId, RealtimeMessage<?> message) {
        if (userId == null || clientId == null || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToSession(userId, clientId, message));
    }

    /**
     * 在当前事务提交成功后向指定用户的所有在线会话广播消息（无活跃事务时立即同步下发）
     *
     * @param userId  用户标识
     * @param message 实时业务消息
     */
    public void sendToUserAfterCommit(Object userId, RealtimeMessage<?> message) {
        sendToUserAfterCommit(userId, null, message);
    }

    /**
     * 在当前事务提交成功后向指定租户下指定用户的所有在线会话广播消息（无活跃事务时立即同步下发）
     *
     * @param userId   用户标识
     * @param tenantId 租户标识（可为空，为空时匹配用户全部租户会话）
     * @param message  实时业务消息
     */
    public void sendToUserAfterCommit(Object userId, Long tenantId, RealtimeMessage<?> message) {
        if (userId == null || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToUser(userId, tenantId, message));
    }

    /**
     * 在当前事务提交成功后向指定群组/房间的所有成员会话广播消息（无活跃事务时立即同步下发）
     *
     * @param groupId 群组唯一标识
     * @param message 实时业务消息
     */
    public void sendToGroupAfterCommit(String groupId, RealtimeMessage<?> message) {
        if (groupId == null || groupId.isBlank() || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToGroup(groupId, message));
    }

    /**
     * 在当前事务提交成功后向指定多租户下的所有活跃会话广播消息（无活跃事务时立即同步下发）
     *
     * @param tenantId 租户标识
     * @param message  实时业务消息
     */
    public void sendToTenantAfterCommit(Long tenantId, RealtimeMessage<?> message) {
        if (tenantId == null || message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToTenant(tenantId, message));
    }

    /**
     * 在当前事务提交成功后向全量活跃会话广播消息（无活跃事务时立即同步下发）
     *
     * @param message 实时业务消息
     */
    public void sendToAllAfterCommit(RealtimeMessage<?> message) {
        if (message == null) {
            return;
        }
        executeAfterCommitWithContext(message, () -> sendToAll(message));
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
     * 主动驱逐指定会话下线（携带自定义关闭状态码）
     *
     * @param sessionKey 会话坐标
     * @param status     关闭状态原因
     * @return 是否成功执行驱逐
     */
    public boolean kickoutSession(SessionKey sessionKey, CloseStatus status) {
        if (sessionKey == null) {
            return false;
        }
        RealtimeSession session = sessionManager.removeAndClose(sessionKey, status != null ? status : RealtimeCloseStatus.USER_KICKED_OUT);
        return session != null;
    }

    /**
     * 主动驱逐指定会话下线（以默认 USER_KICKED_OUT 状态码）
     *
     * @param sessionKey 会话坐标
     * @return 是否成功执行驱逐
     */
    public boolean kickoutSession(SessionKey sessionKey) {
        return kickoutSession(sessionKey, RealtimeCloseStatus.USER_KICKED_OUT);
    }

    /**
     * 主动驱逐指定用户的所有在线设备会话下线（携带自定义关闭状态码）
     *
     * @param userId 用户标识
     * @param status 关闭状态原因
     * @return 成功驱逐的会话数量
     */
    public int kickoutUser(Object userId, CloseStatus status) {
        return kickoutUser(userId, null, status);
    }

    /**
     * 仅在当前节点本地驱逐指定租户下指定用户的所有在线设备会话下线（不触发集群二次广播）。
     *
     * <p>专用于消费来自上游安全同步事件或远端 {@code KICKOUT} 集群信令包的场景，
     * 避免每个订阅节点再次向实时集群重复发送 {@code KICKOUT} 广播。</p>
     *
     * @param userId   用户标识
     * @param tenantId 可选多租户标识（为 null 时匹配该用户全租户会话）
     * @param status   关闭状态原因
     * @return 本地成功驱逐的会话数量
     */
    public int kickoutUserLocally(Object userId, Long tenantId, CloseStatus status) {
        if (userId == null) {
            return 0;
        }
        List<RealtimeSession> sessions = sessionManager.getSessionsByUser(userId);
        int count = 0;
        CloseStatus closeStatus = status != null ? status : RealtimeCloseStatus.USER_KICKED_OUT;
        for (RealtimeSession s : sessions) {
            if (tenantId == null
                    || Objects.equals(tenantId, s.getTenantId())
                    || Objects.equals(tenantId, s.getOriginTenantId())) {
                if (sessionManager.removeAndClose(s.getSessionKey(), closeStatus) != null) {
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * 主动驱逐指定租户下指定用户的所有在线设备会话下线（携带自定义关闭状态码）
     *
     * @param userId   用户标识
     * @param tenantId 可选多租户标识（为 null 时匹配该用户全租户会话）
     * @param status   关闭状态原因
     * @return 成功驱逐的会话数量
     */
    public int kickoutUser(Object userId, Long tenantId, CloseStatus status) {
        if (userId == null) {
            return 0;
        }
        CloseStatus closeStatus = status != null ? status : RealtimeCloseStatus.USER_KICKED_OUT;
        int count = kickoutUserLocally(userId, tenantId, closeStatus);
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofKickout(
                    clusterBroadcaster.getNodeId(), userId, tenantId, closeStatus.getCode(), closeStatus.getReason()));
        }
        return count;
    }

    /**
     * 主动驱逐指定用户的所有在线设备会话下线（以默认 USER_KICKED_OUT 状态码）
     *
     * @param userId 用户标识
     * @return 成功驱逐的会话数量
     */
    public int kickoutUser(Object userId) {
        return kickoutUser(userId, null, RealtimeCloseStatus.USER_KICKED_OUT);
    }

    /**
     * 主动驱逐指定多租户下的所有在线设备会话下线（携带自定义关闭状态码）
     *
     * @param tenantId 租户标识
     * @param status   关闭状态原因
     * @return 成功驱逐的会话数量
     */
    public int kickoutTenant(Long tenantId, CloseStatus status) {
        if (tenantId == null) {
            return 0;
        }
        List<RealtimeSession> sessions = sessionManager.getSessionsByTenant(tenantId);
        int count = 0;
        CloseStatus closeStatus = status != null ? status : RealtimeCloseStatus.USER_KICKED_OUT;
        for (RealtimeSession s : sessions) {
            if (sessionManager.removeAndClose(s.getSessionKey(), closeStatus) != null) {
                count++;
            }
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            clusterBroadcaster.broadcast(RealtimeClusterPacket.ofKickoutTenant(
                    clusterBroadcaster.getNodeId(), tenantId, closeStatus.getCode(), closeStatus.getReason()));
        }
        log.info("[Realtime] 主动驱逐租户全部会话下线: tenantId={}, localCount={}", tenantId, count);
        return count;
    }

    /**
     * 主动驱逐指定多租户下的所有在线设备会话下线（以默认 USER_KICKED_OUT 状态码）
     *
     * @param tenantId 租户标识
     * @return 成功驱逐的会话数量
     */
    public int kickoutTenant(Long tenantId) {
        return kickoutTenant(tenantId, RealtimeCloseStatus.USER_KICKED_OUT);
    }

    // ==================== 状态度量与会话查询 (Metrics & Status) ====================

    /**
     * 查询指定用户当前是否在线（是否存在至少一个活跃会话）
     *
     * @param userId 用户标识
     */
    public boolean isUserOnline(Object userId) {
        if (userId == null) {
            return false;
        }
        List<RealtimeSession> sessions = sessionManager.getSessionsByUser(userId);
        if (!sessions.isEmpty()) {
            return true;
        }
        if (clusterBroadcaster.isClusterEnabled()) {
            return clusterBroadcaster.isUserOnline(userId);
        }
        return false;
    }

    /**
     * 查询指定会话坐标当前是否处于活跃在线状态
     *
     * @param sessionKey 会话坐标
     */
    public boolean isSessionOnline(SessionKey sessionKey) {
        return sessionManager.containsSession(sessionKey);
    }

    /**
     * 获取当前节点在线总连接数
     */
    public int getOnlineCount() {
        return sessionManager.getOnlineCount();
    }

    /**
     * 获取全集群当前在线连接总数
     * <p>
     * 若处于集群协同模式，从分布式协调中心汇总全网存活节点的在线连接总数；
     * 若处于单机模式或未启用集群度量，平滑回退为当前单机节点的在线连接数。
     * </p>
     *
     * @return 全集群活跃连接总数
     */
    public int getClusterOnlineCount() {
        return clusterMetricsProvider.getClusterOnlineCount();
    }

    /**
     * 获取当前节点在线独立用户数
     */
    public int getOnlineUserCount() {
        return sessionManager.getOnlineUserCount();
    }

    /**
     * 获取指定协议通道的在线连接数
     *
     * @param channelType 协议通道类型
     */
    public int getOnlineCountByChannel(ChannelType channelType) {
        return sessionManager.getOnlineCountByChannel(channelType);
    }

    /**
     * 获取指定多租户维度的在线连接数
     *
     * @param tenantId 租户标识
     * @return 租户在线连接数
     */
    public int getOnlineCountByTenant(Long tenantId) {
        return sessionManager.getOnlineCountByTenant(tenantId);
    }

    /**
     * 获取指定多租户维度的全量活跃会话列表
     *
     * @param tenantId 租户标识
     * @return 会话不可变列表（保底返回空列表，绝不返回 null）
     */
    public List<RealtimeSession> getSessionsByTenant(Long tenantId) {
        if (tenantId == null) {
            return Collections.emptyList();
        }
        return sessionManager.getSessionsByTenant(tenantId);
    }

    /**
     * 获取指定用户的全量活跃会话列表
     *
     * @param userId 用户标识
     * @return 会话不可变列表（保底返回空列表，绝不返回 null）
     */
    public List<RealtimeSession> getSessionsByUser(Object userId) {
        return sessionManager.getSessionsByUser(userId);
    }

    /**
     * 获取全量活跃会话快照
     *
     * @return 全量会话不可变列表
     */
    public List<RealtimeSession> getAllSessions() {
        return sessionManager.getAllSessions();
    }

    /**
     * 精确获取指定会话
     *
     * @param sessionKey 会话坐标
     * @return 会话实体（若不存在或已关闭返回 null）
     */
    public RealtimeSession getSession(SessionKey sessionKey) {
        return sessionManager.getSession(sessionKey);
    }

    // ==================== 离线消息暂存与补发 (Offline Messages) ====================

    /**
     * 一次性拉取并清空指定用户的离线暂存消息
     *
     * @param userId 用户标识
     * @return 离线消息列表（保底返回空列表，绝不返回 null）
     */
    public List<RealtimeMessage<?>> pullAndClearOfflineMessages(Object userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return offlineMessageProvider.pullAndClearOfflineMessages(userId);
    }

    /**
     * 获取指定用户当前暂存的离线消息总数
     *
     * @param userId 用户标识
     * @return 离线消息数量
     */
    public int getOfflineMessageCount(Object userId) {
        if (userId == null) {
            return 0;
        }
        return offlineMessageProvider.getOfflineMessageCount(userId);
    }

    /**
     * 只读获取指定用户的离线暂存消息（不执行清空操作，支持 CQS 幂等探测）
     *
     * @param userId 用户标识
     * @return 离线消息列表（保底返回空列表，绝不返回 null）
     */
    public List<RealtimeMessage<?>> getOfflineMessages(Object userId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return offlineMessageProvider.getOfflineMessages(userId);
    }

    /**
     * 根据起始时间戳（不含）只读获取指定用户的增量离线消息（支持 W3C SSE Last-Event-ID 断点重放与 CQS 幂等读取）
     *
     * @param userId        目标用户标识
     * @param fromTimestamp 起始时间戳（毫秒）
     * @return 增量离线消息列表
     */
    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, long fromTimestamp) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return offlineMessageProvider.getOfflineMessagesSince(userId, fromTimestamp);
    }

    /**
     * 根据客户端上报的 Last-Event-ID 只读获取指定用户的增量离线消息（支持 W3C SSE 断点重放与 CQS 幂等读取）
     *
     * @param userId      目标用户标识
     * @param lastEventId 客户端上报的最后事件标识
     * @return 增量离线消息列表
     */
    public List<RealtimeMessage<?>> getOfflineMessagesSince(Object userId, String lastEventId) {
        if (userId == null) {
            return Collections.emptyList();
        }
        return offlineMessageProvider.getOfflineMessagesSince(userId, lastEventId);
    }

    /**
     * 清空指定用户的离线暂存消息
     *
     * @param userId 用户标识
     */
    public void clearOfflineMessages(Object userId) {
        if (userId != null) {
            offlineMessageProvider.clearOfflineMessages(userId);
        }
    }

    // ==================== 内部稳健发送核心 (Internal Defensive Send) ====================

    /**
     * 显式预序列化包装标准业务消息，供外部调用方复用并在多路扇出时消除重复序列化耗时
     */
    public PreparedRealtimeMessage prepareMessage(RealtimeMessage<?> message) {
        return PreparedRealtimeMessage.prepare(message);
    }

    /**
     * 将外部已序列化的 JSON 字符串直接封装为预序列化载体（零反序列化/再序列化）
     */
    public PreparedRealtimeMessage prepareRawText(String rawJson) {
        return PreparedRealtimeMessage.ofRawJson(rawJson);
    }

    /**
     * 向指定物理会话下发预序列化消息
     */
    public boolean sendToSession(SessionKey sessionKey, PreparedRealtimeMessage prepared) {
        if (sessionKey == null || prepared == null) {
            return false;
        }
        return doSendPrepared(sessionManager.getSession(sessionKey), prepared);
    }

    /**
     * 向指定物理会话直接下发原始 JSON/文本字符串
     */
    public boolean sendRawTextToSession(SessionKey sessionKey, String rawJson) {
        if (sessionKey == null || rawJson == null) {
            return false;
        }
        return sendToSession(sessionKey, PreparedRealtimeMessage.ofRawJson(rawJson));
    }

    /**
     * 向指定用户的全部在线会话下发预序列化消息
     */
    public int sendToUser(Object userId, PreparedRealtimeMessage prepared) {
        return sendToUser(userId, null, prepared);
    }

    /**
     * 向指定租户下指定用户的全部在线会话下发预序列化消息
     */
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

    /**
     * 向指定用户下发原始 JSON/文本字符串
     */
    public int sendRawTextToUser(Object userId, String rawJson) {
        return sendRawTextToUser(userId, null, rawJson);
    }

    /**
     * 向指定租户下指定用户下发原始 JSON/文本字符串
     */
    public int sendRawTextToUser(Object userId, Long tenantId, String rawJson) {
        if (userId == null || rawJson == null) {
            return 0;
        }
        return sendToUser(userId, tenantId, PreparedRealtimeMessage.ofRawJson(rawJson));
    }

    /**
     * 向指定群组下的全部成员下发预序列化消息
     */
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

    /**
     * 向指定群组下发原始 JSON/文本字符串（零反序列化直通）
     */
    public int sendRawTextToGroup(String groupId, String rawJson) {
        if (groupId == null || groupId.isBlank() || rawJson == null) {
            return 0;
        }
        return sendToGroup(groupId, PreparedRealtimeMessage.ofRawJson(rawJson));
    }

    /**
     * 向指定租户下的在线会话下发预序列化消息
     */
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

    /**
     * 向指定租户下的在线会话直接下发原始 JSON/文本字符串
     */
    public int sendRawTextToTenant(Long tenantId, String rawJson) {
        if (tenantId == null || rawJson == null) {
            return 0;
        }
        return sendToTenant(tenantId, PreparedRealtimeMessage.ofRawJson(rawJson));
    }

    /**
     * 向全局全网在线会话下发预序列化消息
     */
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

    /**
     * 向全局全网在线会话直接下发原始 JSON/文本字符串
     */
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
        boolean isOnline = hasActiveLocalSession || (clusterEnabled && clusterBroadcaster.isUserOnline(userId));
        if (!isOnline && message != null && isOfflineSaveEligible(message)) {
            offlineMessageProvider.saveOfflineMessage(userId, message);
        }
        return localCount;
    }

    /**
     * 向候选会话集合批量执行稳健投递，支持按需谓词过滤
     *
     * @param sessions 候选会话列表
     * @param filter   过滤谓词条件（可空，为空时全量发送）
     * @param message  实时业务消息
     * @return 成功投递的会话数量
     */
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
        try {
            session.sendPrepared(prepared);
            return true;
        } catch (SessionLimitExceededException e) {
            log.warn("[Realtime] 慢消费者发送缓冲溢出触发隔离切断: sessionKey={}, error={}",
                    session.getSessionKey(), e.getMessage());
            sessionManager.removeAndClose(session.getSessionKey(), e.getStatus());
            return false;
        } catch (IOException e) {
            log.warn("[Realtime] 发送预序列化消息发生网络/通道异常，执行安全排空: sessionKey={}, error={}",
                    session.getSessionKey(), e.getMessage());
            sessionManager.removeAndClose(session.getSessionKey(), CloseStatus.SERVER_ERROR);
            return false;
        }
    }

    private boolean doSend(RealtimeSession session, RealtimeMessage<?> message) {
        if (session == null || !session.isOpen()) {
            return false;
        }
        try {
            session.sendMessage(message);
            return true;
        } catch (SessionLimitExceededException e) {
            log.warn("[Realtime] 慢消费者发送缓冲溢出触发隔离切断: sessionKey={}, error={}",
                    session.getSessionKey(), e.getMessage());
            sessionManager.removeAndClose(session.getSessionKey(), e.getStatus());
            return false;
        } catch (IOException e) {
            log.warn("[Realtime] 发送消息发生网络/通道异常，执行安全排空: sessionKey={}, error={}",
                    session.getSessionKey(), e.getMessage());
            sessionManager.removeAndClose(session.getSessionKey(), CloseStatus.SERVER_ERROR);
            return false;
        }
    }

    /**
     * 挂载有界推流合流器（由自动装配或外部测试注入，避免启动环路）
     */
    public void setCoalescer(RealtimeCoalescer coalescer) {
        this.coalescer = coalescer;
    }

    /**
     * 以时间窗口合流模式向指定群组推流（高频行情 LWW 覆盖或微批 List 聚合，减少下发与集群广播压力）
     *
     * @param groupId     目标群组标识
     * @param coalesceKey 同群组内合流区分键（可为空）
     * @param message     待推流原始业务消息
     * @param mode        合流策略（LATEST_ONLY / MICRO_BATCH）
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
            if (message.getTimestamp() != null) {
                singleBatch.setTimestamp(message.getTimestamp());
            }
            sendToGroup(groupId, singleBatch);
        } else {
            sendToGroup(groupId, message);
        }
    }

    /**
     * 判断消息是否符合离线持久化暂存条件
     *
     * @param message 待下发消息
     * @return 是否应暂存
     */
    private boolean isOfflineSaveEligible(RealtimeMessage<?> message) {
        if (message == null) {
            return false;
        }
        return Boolean.TRUE.equals(message.getPersistent());
    }
}
