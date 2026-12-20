package io.github.atengk.boot.realtime.satoken;

import io.github.atengk.boot.realtime.auth.RealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdentity;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.satoken.cluster.enums.SaTokenClusterEventType;
import io.github.atengk.boot.satoken.event.SaClusterSecuritySyncEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * 订阅 {@code ateng-boot-satoken} 异地安全下线集群同步事件并联动切断本地与当前节点实时会话。
 *
 * <p>适用于认证服务与实时通信业务服务物理拆分的微服务架构，使跨服务发起的
 * {@code KICKOUT}/{@code LOGOUT}/{@code REPLACED}/{@code DISABLE} 仍可秒级关闭既有 WS/SSE 长连接。</p>
 *
 * @author Ateng
 * @since 2026-12-05
 */
@Slf4j
public class RealtimeClusterSecuritySyncListener {

    private final RealtimeTemplate realtimeTemplate;
    private final RealtimeProperties properties;
    private final RealtimeUserIdResolver userIdResolver;

    public RealtimeClusterSecuritySyncListener(RealtimeTemplate realtimeTemplate,
                                               RealtimeProperties properties,
                                               RealtimeUserIdResolver userIdResolver) {
        this.realtimeTemplate = Objects.requireNonNull(realtimeTemplate, "realtimeTemplate must not be null");
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.userIdResolver = Objects.requireNonNull(userIdResolver, "userIdResolver must not be null");
    }

    /**
     * 消费异地节点转发而来的 Sa-Token 安全下线事件并执行受控实时断连。
     *
     * @param event 跨节点安全下线同步事件
     */
    @EventListener
    public void onClusterSecuritySync(SaClusterSecuritySyncEvent event) {
        if (event == null || event.getEventType() == null || !event.getEventType().isSecurityTerminationEvent()) {
            return;
        }
        String rawTargetKey = event.getTargetKey();
        if (rawTargetKey == null || rawTargetKey.isBlank()) {
            return;
        }
        String rawTenantId = event.getTenantId();
        Long explicitTenantId = null;
        if (rawTenantId != null && !rawTenantId.isBlank()) {
            try {
                explicitTenantId = Long.parseLong(rawTenantId.trim());
            } catch (NumberFormatException ignored) {
                log.warn("[Realtime] 忽略非数值租户集群安全同步事件，防止退化为全租户驱逐: eventType={}, tenantId={}, targetKey={}",
                        event.getEventType(), rawTenantId, rawTargetKey);
                return;
            }
        }
        String actualLoginType = RealtimeSaTokenListener.normalizeLoginType(event.getLoginType());
        RealtimeUserIdentity identity = userIdResolver.resolve(actualLoginType, rawTargetKey.trim(), null);
        String userId = (identity != null && identity.hasUserId()) ? identity.userId() : rawTargetKey.trim();
        Long tenantId = explicitTenantId != null ? explicitTenantId : (identity != null ? identity.tenantId() : null);

        RealtimeSaTokenListener.dispatchKickout(
                realtimeTemplate,
                properties,
                actualLoginType,
                userId,
                tenantId,
                "跨节点集群安全同步 (" + event.getEventType().name() + ")",
                true
        );
    }
}
