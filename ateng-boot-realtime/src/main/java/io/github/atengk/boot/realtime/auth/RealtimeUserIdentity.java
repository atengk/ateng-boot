package io.github.atengk.boot.realtime.auth;

import java.io.Serial;
import java.io.Serializable;
import java.util.Objects;

/**
 * 实时通信身份归一化不可变值对象
 * <p>
 * 规范化承载经由 {@link RealtimeUserIdResolver} 解析出的会话用户主键（{@code userId}）
 * 与可选多租户归属标识（{@code tenantId}），保障握手建连与安全下线事件采用完全对称的会话索引坐标。
 * </p>
 *
 * @param userId   归一化后的会话用户主键
 * @param tenantId 可选多租户归属标识（无租户归属时为 {@code null}）
 * @author Ateng
 * @since 2026-12-02
 */
public record RealtimeUserIdentity(String userId, Long tenantId) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public RealtimeUserIdentity {
        userId = userId != null ? userId.trim() : null;
    }

    /**
     * 构建仅含用户主键的归一化身份
     *
     * @param userId 会话用户主键
     * @return 不可变身份值对象
     */
    public static RealtimeUserIdentity of(String userId) {
        return of(userId, null);
    }

    /**
     * 构建包含用户主键与多租户标识的归一化身份
     *
     * @param userId   会话用户主键
     * @param tenantId 多租户归属标识（可空）
     * @return 不可变身份值对象
     */
    public static RealtimeUserIdentity of(String userId, Long tenantId) {
        Objects.requireNonNull(userId, "userId must not be null");
        String normalized = userId.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("userId must not be blank");
        }
        return new RealtimeUserIdentity(normalized, tenantId);
    }

    /**
     * 判断当前身份是否携带有效非空用户主键
     *
     * @return true 表示 userId 非空
     */
    public boolean hasUserId() {
        return userId != null && !userId.isBlank();
    }
}
