package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.model.SessionKey;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 一次性实时建连握手短票据载荷模型
 * <p>
 * 绑定用户唯一标识、工作租户、原始归属租户、账号体系、授权范围、可选目标端点、通道类型及来源令牌指纹，
 * 用于在浏览器原生 {@code WebSocket}/{@code EventSource} 建连前通过 HTTP 换取短效一次性票据，
 * 避免在 URL Query 参数中暴露长效会话令牌。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RealtimeHandshakeTicket implements Serializable {

    @Serial
    private static final long serialVersionUID = 2L;

    /**
     * 票据认证方式默认标识
     */
    public static final String DEFAULT_AUTH_TYPE = "ws_ticket";

    /**
     * 用户唯一标识（必填）
     */
    private String userId;

    /**
     * 当前工作租户标识（若超管已切租户则为目标租户，可空）
     */
    private Long tenantId;

    /**
     * 原始登录归属租户标识（用于原租户登出/封禁时精准踢出已切租户的长连接，可空）
     */
    private Long originTenantId;

    /**
     * Sa-Token 多账号体系类型（可选）
     */
    private String loginType;

    /**
     * 签发来源的原始 Sa-Token loginId（可选，用于核销期复核封禁态）
     */
    private String sourceLoginId;

    /**
     * 签发来源长效令牌的不可逆 SHA-256 指纹（可选，用于单端登出撤销短票据与关联长连接强退）
     */
    private String sourceTokenFingerprint;

    /**
     * 设备类型（默认 default）
     */
    @Builder.Default
    private String deviceType = SessionKey.DEFAULT_DEVICE_TYPE;

    /**
     * 认证方式标识（默认 ws_ticket，投屏场景可自定义为 share_ticket 等）
     */
    @Builder.Default
    private String authType = DEFAULT_AUTH_TYPE;

    /**
     * 是否强制标记为只读连接
     */
    private boolean readOnly;

    /**
     * 授权范围集合
     */
    @Builder.Default
    private Set<String> scopes = Collections.emptySet();

    /**
     * 角色编码快照集合
     */
    @Builder.Default
    private Set<String> roles = Collections.emptySet();

    /**
     * 权限码快照集合
     */
    @Builder.Default
    private Set<String> permissions = Collections.emptySet();

    /**
     * 可选绑定的目标逻辑端点标识（非空时握手端点必须严格一致，防跨端点重放）
     */
    private String endpointId;

    /**
     * 可选绑定的目标实时通道类型（WEBSOCKET / SSE；非空时严格校验防跨通道重放）
     */
    private ChannelType channelType;

    /**
     * 扩展属性字典
     */
    @Builder.Default
    private Map<String, Object> extraAttributes = Collections.emptyMap();

    /**
     * 票据签发时间戳（毫秒）
     */
    @Builder.Default
    private long issuedAt = System.currentTimeMillis();

    /**
     * 创建独立防御副本，防止内存模式下调用方外部修改污染存储载荷
     *
     * @return 深拷贝集合容器后的票据副本
     */
    public RealtimeHandshakeTicket copy() {
        return RealtimeHandshakeTicket.builder()
                .userId(this.userId)
                .tenantId(this.tenantId)
                .originTenantId(this.originTenantId)
                .loginType(this.loginType)
                .sourceLoginId(this.sourceLoginId)
                .sourceTokenFingerprint(this.sourceTokenFingerprint)
                .deviceType(this.deviceType)
                .authType(this.authType)
                .readOnly(this.readOnly)
                .scopes(this.scopes != null && !this.scopes.isEmpty()
                        ? Collections.unmodifiableSet(new LinkedHashSet<>(this.scopes))
                        : Collections.emptySet())
                .roles(this.roles != null && !this.roles.isEmpty()
                        ? Collections.unmodifiableSet(new LinkedHashSet<>(this.roles))
                        : Collections.emptySet())
                .permissions(this.permissions != null && !this.permissions.isEmpty()
                        ? Collections.unmodifiableSet(new LinkedHashSet<>(this.permissions))
                        : Collections.emptySet())
                .endpointId(this.endpointId)
                .channelType(this.channelType)
                .extraAttributes(this.extraAttributes != null && !this.extraAttributes.isEmpty()
                        ? Collections.unmodifiableMap(new LinkedHashMap<>(this.extraAttributes))
                        : Collections.emptyMap())
                .issuedAt(this.issuedAt)
                .build();
    }
}
