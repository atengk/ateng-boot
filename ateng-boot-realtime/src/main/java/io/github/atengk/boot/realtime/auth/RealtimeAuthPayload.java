package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.model.SessionKey;
import lombok.Builder;
import lombok.Getter;

import java.io.Serial;
import java.io.Serializable;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 实时通信握手身份认证解析载荷
 * <p>
 * 封装由认证提供者（如 Sa-Token）解析出的用户标识、设备类型、租户标识及扩展属性。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Getter
@Builder
public class RealtimeAuthPayload implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 认证通过的用户唯一标识
     */
    private final String userId;

    /**
     * 客户端设备端类型（如 PC, APP, WEB，默认: default）
     */
    @Builder.Default
    private final String deviceType = SessionKey.DEFAULT_DEVICE_TYPE;

    /**
     * 多租户标识（当前工作租户，可空）
     */
    private final Long tenantId;

    /**
     * 原始登录归属租户标识（当超管切换工作租户时保留原归属租户以对齐强退联动，可空）
     */
    private final Long originTenantId;

    /**
     * 认证方式标识（如 satoken、ws_ticket、share_ticket 等，可空）
     */
    private final String authType;

    /**
     * 绑定的 Sa-Token 多账号体系类型（例如 login / admin / member，可空）
     */
    private final String loginType;

    /**
     * 不可逆 SHA-256 令牌指纹摘要（用于单端精确登出/顶替联动，绝不保存明文 Token，可空）
     */
    private final String tokenFingerprint;

    /**
     * 是否为只读会话（开启后阻断非心跳的业务写上行动作与二进制帧）
     */
    private final boolean readOnly;

    /**
     * 授权范围集合（不可变空安全，用于无 Servlet 上下文权限/投屏范围判定）
     */
    @Builder.Default
    private final Set<String> scopes = Collections.emptySet();

    /**
     * 角色编码快照集合（不可变空安全）
     */
    @Builder.Default
    private final Set<String> roles = Collections.emptySet();

    /**
     * 权限码快照集合（不可变空安全）
     */
    @Builder.Default
    private final Set<String> permissions = Collections.emptySet();

    /**
     * 是否为匿名访客
     */
    private final boolean anonymous;

    /**
     * 扩展身份属性映射
     */
    @Builder.Default
    private final Map<String, Object> extraAttributes = Collections.emptyMap();

    /**
     * 获取不可变授权范围集合（空安全防御）
     */
    public Set<String> getScopes() {
        return toUnmodifiableSet(scopes);
    }

    /**
     * 获取不可变角色编码集合（空安全防御）
     */
    public Set<String> getRoles() {
        return toUnmodifiableSet(roles);
    }

    /**
     * 获取不可变权限码集合（空安全防御）
     */
    public Set<String> getPermissions() {
        return toUnmodifiableSet(permissions);
    }

    /**
     * 获取不可变扩展属性字典（空安全防御）
     */
    public Map<String, Object> getExtraAttributes() {
        return extraAttributes != null ? Collections.unmodifiableMap(extraAttributes) : Collections.emptyMap();
    }

    private static Set<String> toUnmodifiableSet(Collection<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> sanitized = new LinkedHashSet<>(raw.size());
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                sanitized.add(item.trim());
            }
        }
        return sanitized.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(sanitized);
    }

    /**
     * 构建认证通过的用户载荷
     *
     * @param userId 用户标识
     * @return 身份载荷
     */
    public static RealtimeAuthPayload of(Object userId) {
        return of(userId, SessionKey.DEFAULT_DEVICE_TYPE, null);
    }

    /**
     * 构建认证通过的用户载荷（完整属性）
     *
     * @param userId     用户标识
     * @param deviceType 设备端类型
     * @param tenantId   多租户标识
     * @return 身份载荷
     */
    public static RealtimeAuthPayload of(Object userId, String deviceType, Long tenantId) {
        Objects.requireNonNull(userId, "userId must not be null");
        return RealtimeAuthPayload.builder()
                .userId(String.valueOf(userId))
                .deviceType((deviceType != null && !deviceType.isBlank()) ? deviceType.trim() : SessionKey.DEFAULT_DEVICE_TYPE)
                .tenantId(tenantId)
                .anonymous(false)
                .extraAttributes(Collections.emptyMap())
                .build();
    }

    /**
     * 构建匿名访客身份载荷
     *
     * @param clientId 客户端会话唯一标识
     * @return 匿名身份载荷
     */
    public static RealtimeAuthPayload anonymous(String clientId) {
        String actualClientId = (clientId != null && !clientId.isBlank()) ? clientId.trim() : "anon";
        String anonymousUserId = SessionKey.ANONYMOUS_USER_PREFIX + actualClientId;
        return RealtimeAuthPayload.builder()
                .userId(anonymousUserId)
                .deviceType(SessionKey.DEFAULT_DEVICE_TYPE)
                .tenantId(null)
                .anonymous(true)
                .extraAttributes(Collections.emptyMap())
                .build();
    }
}
