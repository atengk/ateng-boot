package io.github.atengk.boot.realtime.cluster;

import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.enums.ClusterBroadcastType;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.model.SessionKey;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 集群分布式广播数据包契约载荷
 * <p>
 * 统一承载跨节点广播的事件类型、路由目标、协议通道过滤、账号体系与令牌指纹、
 * 业务消息/预序列化文本/Base64 二进制载荷及踢人信令，内置 {@code sourceNodeId} 防反射自发自收过滤。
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
    private static final long serialVersionUID = 2L;

    /**
     * 发送方源节点唯一标识（用于自发自收防反射过滤）
     */
    private String sourceNodeId;

    /**
     * 集群广播类型
     */
    private ClusterBroadcastType broadcastType;

    /**
     * 目标路由键（根据 broadcastType 分别为 userId、groupId、tenantId、endpointId 或格式化 SessionKey）
     */
    private String targetKey;

    /**
     * 关联的租户标识（用于多租户单播与踢人隔离过滤，可选）
     */
    private Long tenantId;

    /**
     * 可选协议通道定向过滤（WEBSOCKET / SSE，为空时双通道投递）
     */
    private ChannelType channelType;

    /**
     * 可选 Sa-Token 多账号体系过滤（用于多端点异构账号体系精确强退，防误伤其他体系会话）
     */
    private String loginType;

    /**
     * 可选不可逆 SHA-256 令牌指纹（用于单端精确登出/顶替强退，绝不传输明文 Token）
     */
    private String tokenFingerprint;

    /**
     * 实时业务消息载荷（踢人或二进制信令时可为空）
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
     * 可选：预构建原始文本广播载体（仅 sendRawText* 路径填充，常规消息路径恒为 null 不膨胀数据包）
     */
    private String rawText;

    /**
     * 可选：Base64 编码的二进制帧载荷（仅 SESSION_BINARY / USER_BINARY / GROUP_BINARY 路径填充，常规文本路径恒为 null）
     */
    private String binaryPayloadBase64;

    /**
     * 慢消费者背压策略下是否允许作为可丢弃帧优先驱逐（仅在为 {@code true} 时随广播包透传）
     */
    private Boolean droppable;

    /**
     * 广播发送时间戳（毫秒）
     */
    @Builder.Default
    private long timestamp = System.currentTimeMillis();

    public static RealtimeClusterPacket ofUser(String sourceNodeId, Object userId, RealtimeMessage<?> message) {
        return ofUser(sourceNodeId, userId, null, message, null);
    }

    public static RealtimeClusterPacket ofUser(String sourceNodeId, Object userId, Long tenantId, RealtimeMessage<?> message) {
        return ofUser(sourceNodeId, userId, tenantId, message, null);
    }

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
                .droppable(message != null && message.isDroppableFlag() ? Boolean.TRUE : null)
                .excludeSessionKeys(toExcludeKeySet(excludeSessionKeys))
                .build();
    }

    public static RealtimeClusterPacket ofUserViaChannel(String sourceNodeId,
                                                         Object userId,
                                                         ChannelType channelType,
                                                         RealtimeMessage<?> message) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.USER)
                .targetKey(userId != null ? String.valueOf(userId) : null)
                .channelType(channelType)
                .message(message)
                .droppable(message != null && message.isDroppableFlag() ? Boolean.TRUE : null)
                .build();
    }

    public static RealtimeClusterPacket ofSession(String sourceNodeId,
                                                  SessionKey sessionKey,
                                                  ChannelType channelType,
                                                  RealtimeMessage<?> message) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.SESSION)
                .targetKey(sessionKey != null ? sessionKey.format() : null)
                .channelType(channelType)
                .message(message)
                .droppable(message != null && message.isDroppableFlag() ? Boolean.TRUE : null)
                .build();
    }

    public static RealtimeClusterPacket ofSessionBinary(String sourceNodeId,
                                                        SessionKey sessionKey,
                                                        byte[] binaryPayload) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.SESSION_BINARY)
                .targetKey(sessionKey != null ? sessionKey.format() : null)
                .binaryPayloadBase64(binaryPayload != null ? Base64.getEncoder().encodeToString(binaryPayload) : null)
                .build();
    }

    public static RealtimeClusterPacket ofGroup(String sourceNodeId, String groupId, RealtimeMessage<?> message) {
        return ofGroup(sourceNodeId, groupId, message, null);
    }

    public static RealtimeClusterPacket ofGroup(String sourceNodeId,
                                                String groupId,
                                                RealtimeMessage<?> message,
                                                Collection<SessionKey> excludeSessionKeys) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.GROUP)
                .targetKey(groupId)
                .message(message)
                .droppable(message != null && message.isDroppableFlag() ? Boolean.TRUE : null)
                .excludeSessionKeys(toExcludeKeySet(excludeSessionKeys))
                .build();
    }

    public static RealtimeClusterPacket ofTenant(String sourceNodeId, Long tenantId, RealtimeMessage<?> message) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.TENANT)
                .targetKey(tenantId != null ? String.valueOf(tenantId) : null)
                .tenantId(tenantId)
                .message(message)
                .droppable(message != null && message.isDroppableFlag() ? Boolean.TRUE : null)
                .build();
    }

    public static RealtimeClusterPacket ofEndpoint(String sourceNodeId, String endpointId, RealtimeMessage<?> message) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.ENDPOINT)
                .targetKey(endpointId)
                .message(message)
                .droppable(message != null && message.isDroppableFlag() ? Boolean.TRUE : null)
                .build();
    }

    public static RealtimeClusterPacket ofAll(String sourceNodeId, RealtimeMessage<?> message) {
        return ofAll(sourceNodeId, message, null);
    }

    public static RealtimeClusterPacket ofAll(String sourceNodeId,
                                              RealtimeMessage<?> message,
                                              Collection<SessionKey> excludeSessionKeys) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.ALL)
                .message(message)
                .droppable(message != null && message.isDroppableFlag() ? Boolean.TRUE : null)
                .excludeSessionKeys(toExcludeKeySet(excludeSessionKeys))
                .build();
    }

    public static RealtimeClusterPacket ofUserBinary(String sourceNodeId, Object userId, byte[] payload) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.USER_BINARY)
                .targetKey(userId != null ? String.valueOf(userId) : null)
                .channelType(ChannelType.WEBSOCKET)
                .binaryPayloadBase64(payload != null ? Base64.getEncoder().encodeToString(payload) : null)
                .build();
    }

    public static RealtimeClusterPacket ofGroupBinary(String sourceNodeId, String groupId, byte[] payload) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.GROUP_BINARY)
                .targetKey(groupId)
                .channelType(ChannelType.WEBSOCKET)
                .binaryPayloadBase64(payload != null ? Base64.getEncoder().encodeToString(payload) : null)
                .build();
    }

    public static RealtimeClusterPacket ofKickout(String sourceNodeId, Object userId, Integer closeStatusCode, String reason) {
        return ofKickout(sourceNodeId, userId, null, null, null, closeStatusCode, reason);
    }

    public static RealtimeClusterPacket ofKickout(String sourceNodeId,
                                                  Object userId,
                                                  Long tenantId,
                                                  Integer closeStatusCode,
                                                  String reason) {
        return ofKickout(sourceNodeId, userId, tenantId, null, null, closeStatusCode, reason);
    }

    public static RealtimeClusterPacket ofKickout(String sourceNodeId,
                                                  Object userId,
                                                  Long tenantId,
                                                  String loginType,
                                                  String tokenFingerprint,
                                                  Integer closeStatusCode,
                                                  String reason) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.KICKOUT)
                .targetKey(userId != null ? String.valueOf(userId) : null)
                .tenantId(tenantId)
                .loginType(loginType)
                .tokenFingerprint(tokenFingerprint)
                .closeStatusCode(closeStatusCode)
                .reason(reason)
                .build();
    }

    public static RealtimeClusterPacket ofKickoutSession(String sourceNodeId,
                                                         SessionKey sessionKey,
                                                         Integer closeStatusCode,
                                                         String reason) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.KICKOUT_SESSION)
                .targetKey(sessionKey != null ? sessionKey.format() : null)
                .closeStatusCode(closeStatusCode)
                .reason(reason)
                .build();
    }

    public static RealtimeClusterPacket ofKickoutEndpoint(String sourceNodeId,
                                                          String endpointId,
                                                          Integer closeStatusCode,
                                                          String reason) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.KICKOUT_ENDPOINT)
                .targetKey(endpointId)
                .closeStatusCode(closeStatusCode)
                .reason(reason)
                .build();
    }

    public static RealtimeClusterPacket ofDismissGroup(String sourceNodeId, String groupId) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(ClusterBroadcastType.DISMISS_GROUP)
                .targetKey(groupId)
                .build();
    }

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

    public static RealtimeClusterPacket ofRawText(String sourceNodeId,
                                                  ClusterBroadcastType broadcastType,
                                                  String targetKey,
                                                  Long tenantId,
                                                  String rawText) {
        return ofRawText(sourceNodeId, broadcastType, targetKey, tenantId, rawText, false);
    }

    public static RealtimeClusterPacket ofRawText(String sourceNodeId,
                                                  ClusterBroadcastType broadcastType,
                                                  String targetKey,
                                                  Long tenantId,
                                                  String rawText,
                                                  boolean droppable) {
        return RealtimeClusterPacket.builder()
                .sourceNodeId(sourceNodeId)
                .broadcastType(broadcastType)
                .targetKey(targetKey)
                .tenantId(tenantId)
                .rawText(rawText)
                .droppable(droppable ? Boolean.TRUE : null)
                .build();
    }

    /**
     * 解码 Base64 二进制载荷（无二进制载荷或非法 Base64 时返回 null）
     */
    public byte[] decodeBinaryPayload() {
        if (binaryPayloadBase64 == null || binaryPayloadBase64.isEmpty()) {
            return null;
        }
        try {
            return Base64.getDecoder().decode(binaryPayloadBase64);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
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
}
