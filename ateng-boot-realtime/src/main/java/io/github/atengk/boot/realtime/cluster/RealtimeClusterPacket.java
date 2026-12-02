package io.github.atengk.boot.realtime.cluster;

import io.github.atengk.boot.realtime.enums.ClusterBroadcastType;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 集群分布式广播数据包契约载荷
 * <p>
 * 统一承载跨节点广播的事件类型、路由目标、业务消息及踢人信令，
 * 内置 {@code sourceNodeId} 以支持自发自收防反射过滤。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RealtimeClusterPacket implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 发送方源节点唯一标识（用于自发自收防反射过滤）
     */
    private String sourceNodeId;

    /**
     * 集群广播类型（USER / GROUP / TENANT / ALL / KICKOUT）
     */
    private ClusterBroadcastType broadcastType;

    /**
     * 目标路由键（根据 broadcastType 分别为 userId、groupId 或 tenantId）
     */
    private String targetKey;

    /**
     * 关联的租户标识（用于多租户单播隔离过滤，可选）
     */
    private Long tenantId;

    /**
     * 实时业务消息载荷（踢人信令时可为空）
     */
    private RealtimeMessage<?> message;

    /**
     * 踢人下线时的关闭状态码（如 4002）
     */
    private Integer closeStatusCode;

    /**
     * 踢人下线原因说明
     */
    private String reason;

    /**
     * 排除投递的会话标识集合（存储 {@link SessionKey#format()} 字符串，用于跨节点排除发送端等指定会话）
     */
    private Set<String> excludeSessionKeys;

    /**
     * 广播发送时间戳（毫秒）
     */
    @Builder.Default
    private long timestamp = System.currentTimeMillis();

    /**
     * 构建指定用户单播广播包
     */
    public static RealtimeClusterPacket ofUser(String sourceNodeId, Object userId, RealtimeMessage<?> message) {
        return ofUser(sourceNodeId, userId, null, message, null);
    }

    /**
     * 构建指定租户下指定用户单播广播包
     */
    public static RealtimeClusterPacket ofUser(String sourceNodeId, Object userId, Long tenantId, RealtimeMessage<?> message) {
        return ofUser(sourceNodeId, userId, tenantId, message, null);
    }

    /**
     * 构建指定租户下指定用户单播广播包（支持排除指定会话）
     */
    public static RealtimeClusterPacket ofUser(String sourceNodeId,
                                               Object userId,
                                               Long tenantId,
                                               RealtimeMessage<?> message,
                                               Collection<SessionKey> excludeSessionKeys) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.USER)
                .targetKey(userId != null ? String.valueOf(userId) : null)
                .tenantId(tenantId)
                .message(message)
                .excludeSessionKeys(toExcludeKeySet(excludeSessionKeys))
                .build();
    }

    /**
     * 构建房间/频道群组组播广播包
     */
    public static RealtimeClusterPacket ofGroup(String sourceNodeId, String groupId, RealtimeMessage<?> message) {
        return ofGroup(sourceNodeId, groupId, message, null);
    }

    /**
     * 构建房间/频道群组组播广播包（支持排除指定会话）
     */
    public static RealtimeClusterPacket ofGroup(String sourceNodeId,
                                                String groupId,
                                                RealtimeMessage<?> message,
                                                Collection<SessionKey> excludeSessionKeys) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.GROUP)
                .targetKey(groupId)
                .message(message)
                .excludeSessionKeys(toExcludeKeySet(excludeSessionKeys))
                .build();
    }

    /**
     * 构建指定租户隔离广播包
     */
    public static RealtimeClusterPacket ofTenant(String sourceNodeId, Long tenantId, RealtimeMessage<?> message) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.TENANT)
                .targetKey(tenantId != null ? String.valueOf(tenantId) : null)
                .tenantId(tenantId)
                .message(message)
                .build();
    }

    /**
     * 构建全网全员广播包
     */
    public static RealtimeClusterPacket ofAll(String sourceNodeId, RealtimeMessage<?> message) {
        return ofAll(sourceNodeId, message, null);
    }

    /**
     * 构建全网全员广播包（支持排除指定会话）
     */
    public static RealtimeClusterPacket ofAll(String sourceNodeId,
                                              RealtimeMessage<?> message,
                                              Collection<SessionKey> excludeSessionKeys) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.ALL)
                .message(message)
                .excludeSessionKeys(toExcludeKeySet(excludeSessionKeys))
                .build();
    }

    private static Set<String> toExcludeKeySet(Collection<SessionKey> excludeSessionKeys) {
        if (excludeSessionKeys == null || excludeSessionKeys.isEmpty()) {
            return null;
        }
        Set<String> keys = new LinkedHashSet<>(excludeSessionKeys.size());
        for (SessionKey key : excludeSessionKeys) {
            if (key != null) {
                keys.add(key.format());
            }
        }
        return keys.isEmpty() ? null : keys;
    }

    /**
     * 构建踢人下线信令广播包
     */
    public static RealtimeClusterPacket ofKickout(String sourceNodeId, Object userId, Integer closeStatusCode, String reason) {
        return ofKickout(sourceNodeId, userId, null, closeStatusCode, reason);
    }

    /**
     * 构建租户作用域踢人下线信令广播包
     *
     * @param sourceNodeId    源节点标识
     * @param userId          目标用户标识
     * @param tenantId        可选租户标识（为 null 时匹配该用户全部租户会话）
     * @param closeStatusCode 关闭状态码
     * @param reason          关闭原因说明
     * @return 集群踢人信令包
     */
    public static RealtimeClusterPacket ofKickout(String sourceNodeId,
                                                  Object userId,
                                                  Long tenantId,
                                                  Integer closeStatusCode,
                                                  String reason) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.KICKOUT)
                .targetKey(userId != null ? String.valueOf(userId) : null)
                .tenantId(tenantId)
                .closeStatusCode(closeStatusCode)
                .reason(reason)
                .build();
    }

    /**
     * 构建解散群组房间信令广播包
     */
    public static RealtimeClusterPacket ofDismissGroup(String sourceNodeId, String groupId) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.DISMISS_GROUP)
                .targetKey(groupId)
                .build();
    }

    /**
     * 构建租户全量剔除信令广播包
     */
    public static RealtimeClusterPacket ofKickoutTenant(String sourceNodeId, Long tenantId, Integer closeStatusCode, String reason) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.KICKOUT_TENANT)
                .targetKey(tenantId != null ? String.valueOf(tenantId) : null)
                .tenantId(tenantId)
                .closeStatusCode(closeStatusCode)
                .reason(reason)
                .build();
    }
}
