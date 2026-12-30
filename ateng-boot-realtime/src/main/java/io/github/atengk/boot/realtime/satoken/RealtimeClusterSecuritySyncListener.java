package io.github.atengk.boot.realtime.satoken;

import io.github.atengk.boot.realtime.auth.DefaultRealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.RealtimeHandshakeTicketService;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdResolver;
import io.github.atengk.boot.realtime.auth.RealtimeUserIdentity;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.template.RealtimeTemplate;
import io.github.atengk.boot.satoken.event.SaClusterSecuritySyncEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * 订阅 {@code ateng-boot-satoken} 异地安全下线集群同步事件并联动切断本地与当前节点实时会话。
 *
 * <p>适用于认证服务与实时通信业务服务物理拆分的微服务架构，使跨服务发起的
 * {@code KICKOUT}/{@code LOGOUT}/{@code REPLACED}/{@code DISABLE} 仍可秒级关闭既有 WS/SSE 长连接，
 * 并严格避免显式 {@code tenantId} 场景下对数值前缀用户名（如 {@code 2026_alice}）的二次启发式误拆。</p>
 *
 * @author Ateng
 * @since 2026-12-05
 */
@Slf4j
public class RealtimeClusterSecuritySyncListener {

    private final RealtimeTemplate directTemplate;
    private final ObjectProvider<RealtimeTemplate> templateProvider;
    private final ObjectProvider<RealtimeHandshakeTicketService> ticketServiceProvider;
    private final RealtimeProperties properties;
    private final RealtimeUserIdResolver userIdResolver;

    public RealtimeClusterSecuritySyncListener(RealtimeTemplate realtimeTemplate,
                                               RealtimeProperties properties,
                                               RealtimeUserIdResolver userIdResolver) {
        this.directTemplate = Objects.requireNonNull(realtimeTemplate, "realtimeTemplate must not be null");
        this.templateProvider = null;
        this.ticketServiceProvider = null;
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.userIdResolver = Objects.requireNonNull(userIdResolver, "userIdResolver must not be null");
    }

    public RealtimeClusterSecuritySyncListener(ObjectProvider<RealtimeTemplate> templateProvider,
                                               RealtimeProperties properties,
                                               RealtimeUserIdResolver userIdResolver,
                                               ObjectProvider<RealtimeHandshakeTicketService> ticketServiceProvider) {
        this.directTemplate = null;
        this.templateProvider = Objects.requireNonNull(templateProvider, "templateProvider must not be null");
        this.ticketServiceProvider = ticketServiceProvider;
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
        String trimmedTargetKey = rawTargetKey.trim();
        String rawTenantId = event.getTenantId();
        Long explicitTenantId = null;
        if (rawTenantId != null && !rawTenantId.isBlank()) {
            try {
                explicitTenantId = Long.parseLong(rawTenantId.trim());
            } catch (NumberFormatException ignored) {
                log.warn("[Realtime] 忽略非数值租户集群安全同步事件，防止退化为全租户驱逐: eventType={}, tenantId={}, targetKey={}",
                        event.getEventType(), rawTenantId, trimmedTargetKey);
                return;
            }
        }
        String actualLoginType = RealtimeSaTokenListener.normalizeLoginType(event.getLoginType());
        if (!RealtimeSaTokenListener.isManagedLoginType(properties, actualLoginType)) {
            return;
        }

        String userId;
        Long tenantId;
        if (explicitTenantId != null) {
            // 显式租户存在时：若使用默认解析器，仅剥离精确匹配的 "<explicitTenantId>_" 前缀，严禁二次启发式拆解（防 2026_alice 误拆）
            tenantId = explicitTenantId;
            if (userIdResolver instanceof DefaultRealtimeUserIdResolver) {
                String exactPrefix = explicitTenantId + "_";
                if (trimmedTargetKey.startsWith(exactPrefix) && trimmedTargetKey.length() > exactPrefix.length()) {
                    userId = trimmedTargetKey.substring(exactPrefix.length()).trim();
                } else {
                    userId = trimmedTargetKey;
                }
            } else {
                RealtimeUserIdentity identity = userIdResolver.resolve(actualLoginType, trimmedTargetKey, null);
                userId = (identity != null && identity.hasUserId()) ? identity.userId() : trimmedTargetKey;
            }
        } else {
            RealtimeUserIdentity identity = userIdResolver.resolve(actualLoginType, trimmedTargetKey, null);
            userId = (identity != null && identity.hasUserId()) ? identity.userId() : trimmedTargetKey;
            tenantId = identity != null ? identity.tenantId() : null;
        }

        // 同步写入本节点短票据用户级撤销水位，阻断异地强退前预签发的存量票据
        if (ticketServiceProvider != null && userId != null && !userId.isBlank()) {
            try {
                RealtimeHandshakeTicketService ticketService = ticketServiceProvider.getIfAvailable();
                if (ticketService != null) {
                    ticketService.revokeUserTickets(actualLoginType, userId);
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.debug("[Realtime] 跨节点安全同步撤销短票据异常（已忽略）: userId={}, error={}", userId, t.getMessage());
            }
        }

        RealtimeTemplate template = directTemplate != null
                ? directTemplate
                : (templateProvider != null ? templateProvider.getIfAvailable() : null);
        RealtimeSaTokenListener.dispatchKickout(
                template,
                properties,
                actualLoginType,
                userId,
                tenantId,
                null,
                "跨节点集群安全同步 (" + event.getEventType().name() + ")",
                true
        );
    }
}
