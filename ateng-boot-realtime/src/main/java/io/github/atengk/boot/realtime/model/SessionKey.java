package io.github.atengk.boot.realtime.model;

import lombok.Getter;

import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;

/**
 * 用户端点会话唯一路由标识对象
 * <p>
 * 由用户标识（userId）、设备类型（deviceType）与客户端会话标识（clientId）构成的确定性三维坐标，
 * 完美支持同一用户在多端（PC/Mobile）或同设备多浏览器标签页（Multi-Tab）的并发独立路由。
 * 构造期严格校验 {@code deviceType} 与 {@code clientId} 禁止包含分隔符 {@code :}、控制字符或超长输入，
 * 保障跨节点集群 {@link #format()} / {@link #parse(String)} 双向完全可逆。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Getter
public final class SessionKey implements Serializable, Comparable<SessionKey> {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 默认设备类型标识
     */
    public static final String DEFAULT_DEVICE_TYPE = "default";

    /**
     * 匿名访客用户标识前缀
     */
    public static final String ANONYMOUS_USER_PREFIX = "anonymous:";

    private static final int MAX_USER_ID_LENGTH = 256;
    private static final int MAX_DEVICE_TYPE_LENGTH = 64;
    private static final int MAX_CLIENT_ID_LENGTH = 128;

    /**
     * 归属用户唯一标识（转为字符串统一存储）
     */
    private final String userId;

    /**
     * 客户端设备类型（如 pc, mobile, web, app，默认: default）
     */
    private final String deviceType;

    /**
     * 客户端端点会话唯一编号（如 WebSocket SessionId 或 SSE clientId）
     */
    private final String clientId;

    /**
     * 私有构造函数，保证对象不可变性与格式可逆性
     */
    private SessionKey(String userId, String deviceType, String clientId) {
        Objects.requireNonNull(userId, "userId must not be null");
        rejectControlChars("userId", userId);
        String trimmedUserId = userId.trim();
        validateSegment("userId", trimmedUserId, MAX_USER_ID_LENGTH, false);

        if (deviceType != null) {
            rejectControlChars("deviceType", deviceType);
        }
        String trimmedDevice = (deviceType != null && !deviceType.isBlank())
                ? deviceType.trim()
                : DEFAULT_DEVICE_TYPE;
        validateSegment("deviceType", trimmedDevice, MAX_DEVICE_TYPE_LENGTH, true);

        Objects.requireNonNull(clientId, "clientId must not be null");
        rejectControlChars("clientId", clientId);
        String trimmedClientId = clientId.trim();
        validateSegment("clientId", trimmedClientId, MAX_CLIENT_ID_LENGTH, true);

        this.userId = trimmedUserId;
        this.deviceType = trimmedDevice;
        this.clientId = trimmedClientId;
    }

    private static void rejectControlChars(String fieldName, String rawValue) {
        for (int i = 0; i < rawValue.length(); i++) {
            char c = rawValue.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException(fieldName + " must not contain control characters");
            }
        }
    }

    private static void validateSegment(String fieldName, String value, int maxLength, boolean forbidColon) {
        if (value.isEmpty()) {
            throw new IllegalArgumentException(fieldName + " must not be blank");
        }
        if (value.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + " length exceeds maximum " + maxLength);
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new IllegalArgumentException(fieldName + " must not contain control characters");
            }
            if (forbidColon && c == ':') {
                throw new IllegalArgumentException(fieldName + " must not contain ':' delimiter");
            }
        }
    }

    /**
     * 构建三维会话路由坐标
     *
     * @param userId     用户标识
     * @param deviceType 设备类型
     * @param clientId   客户端会话编号
     * @return 会话坐标实例
     */
    public static SessionKey of(Object userId, String deviceType, String clientId) {
        Objects.requireNonNull(userId, "userId must not be null");
        return new SessionKey(String.valueOf(userId), deviceType, clientId);
    }

    /**
     * 构建带有默认设备类型的会话路由坐标
     *
     * @param userId   用户标识
     * @param clientId 客户端会话编号
     * @return 会话坐标实例
     */
    public static SessionKey of(Object userId, String clientId) {
        return of(userId, DEFAULT_DEVICE_TYPE, clientId);
    }

    /**
     * 构建匿名访客会话路由坐标
     *
     * @param clientId 客户端会话编号
     * @return 匿名会话坐标实例
     */
    public static SessionKey anonymous(String clientId) {
        Objects.requireNonNull(clientId, "clientId must not be null");
        String trimmedClientId = clientId.trim();
        return of(ANONYMOUS_USER_PREFIX + trimmedClientId, DEFAULT_DEVICE_TYPE, trimmedClientId);
    }

    /**
     * 判断当前会话是否为匿名访客连接
     *
     * @return 是否匿名
     */
    public boolean isAnonymous() {
        return userId.startsWith(ANONYMOUS_USER_PREFIX);
    }

    /**
     * 格式化输出标准化唯一路由 Key（格式: userId:deviceType:clientId）
     *
     * @return 路由键字符串
     */
    public String format() {
        return userId + ":" + deviceType + ":" + clientId;
    }

    /**
     * 从标准化格式化字符串解析会话坐标
     *
     * @param formatted 标准化字符串 (userId:deviceType:clientId)
     * @return 会话坐标实例
     * @throws IllegalArgumentException 当格式非法或为空时抛出
     */
    public static SessionKey parse(String formatted) {
        if (formatted == null || formatted.isBlank()) {
            throw new IllegalArgumentException("formatted session key must not be null or blank");
        }
        String trimmed = formatted.trim();
        int lastColon = trimmed.lastIndexOf(':');
        if (lastColon <= 0 || lastColon >= trimmed.length() - 1) {
            throw new IllegalArgumentException("Invalid session key format: " + formatted);
        }
        int secondLastColon = trimmed.lastIndexOf(':', lastColon - 1);
        if (secondLastColon <= 0 || secondLastColon >= lastColon - 1) {
            throw new IllegalArgumentException("Invalid session key format: " + formatted);
        }
        String userId = trimmed.substring(0, secondLastColon);
        String deviceType = trimmed.substring(secondLastColon + 1, lastColon);
        String clientId = trimmed.substring(lastColon + 1);
        return of(userId, deviceType, clientId);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        SessionKey that = (SessionKey) o;
        return Objects.equals(userId, that.userId)
                && Objects.equals(deviceType, that.deviceType)
                && Objects.equals(clientId, that.clientId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(userId, deviceType, clientId);
    }

    @Override
    public String toString() {
        return format();
    }

    @Override
    public int compareTo(SessionKey other) {
        if (other == null) {
            return 1;
        }
        return this.format().compareTo(other.format());
    }
}
