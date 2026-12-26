package io.github.atengk.boot.satoken.cluster.listener;

import cn.dev33.satoken.stp.StpUtil;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.satoken.cache.PermissionCacheService;
import io.github.atengk.boot.satoken.cluster.broadcaster.SaTokenClusterBroadcaster;
import io.github.atengk.boot.satoken.cluster.enums.SaTokenClusterEventType;
import io.github.atengk.boot.satoken.cluster.model.SaTokenClusterMessage;
import io.github.atengk.boot.satoken.constant.SaTokenConstant;
import io.github.atengk.boot.satoken.event.SaBeforeKickoutEvent;
import io.github.atengk.boot.satoken.event.SaBeforeLogoutEvent;
import io.github.atengk.boot.satoken.event.SaBeforeReplacedEvent;
import io.github.atengk.boot.satoken.event.SaClusterSecuritySyncEvent;
import io.github.atengk.boot.satoken.event.SaDisableEvent;
import io.github.atengk.boot.satoken.event.SaKickoutEvent;
import io.github.atengk.boot.satoken.event.SaLogoutEvent;
import io.github.atengk.boot.satoken.event.SaReplacedEvent;
import io.github.atengk.boot.satoken.event.SaUntieDisableEvent;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import io.github.atengk.boot.satoken.model.LoginUser;
import io.github.atengk.boot.satoken.model.ParsedLoginId;
import io.github.atengk.boot.satoken.util.LoginHelper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;

import java.time.Duration;
import java.util.Locale;

/**
 * Sa-Token 集群同步监听器
 * <p>
 * 1. 监听 {@code SaBeforeLogoutEvent} / {@code SaBeforeKickoutEvent} / {@code SaBeforeReplacedEvent} 前置钩子，
 *    在 {@code SaSession} 被删除前短暂捕获主体归属租户，确保跨租户管理员踢人或全端注销时仍能精确还原租户上下文；<br>
 * 2. 监听 Spring 原生安全生命周期事件，同步清理发起节点自身的本地权限缓存并向全集群广播事件；<br>
 * 3. 消费集群广播消息，执行自重入防卫（Self-Consumption Guard）并对异地消息精准执行本地缓存失效与实时断连联动；<br>
 * 4. 纯 Spring / POJO 组件，零依赖外部 Redis 类型，确保单机无 Redis 环境下的绝对平滑降级。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
@Slf4j
public class SaTokenClusterSyncListener {

    private static final int PRE_TERMINATION_CACHE_CAPACITY = 2048;
    private static final Duration PRE_TERMINATION_CACHE_TTL = Duration.ofSeconds(30);

    private final SaTokenClusterBroadcaster broadcaster;
    private final PermissionCacheService cacheService;
    private final ApplicationEventPublisher eventPublisher;
    private final SaTokenMetricsRecorder metricsRecorder;

    /**
     * 在注销/踢人/顶替删除 SaSession 前暂存 (loginType|loginId -> tenantId)，30s 自动过期防止内存泄漏
     */
    private final ConcurrentLruCache<String, String> preTerminationTenants =
            new ConcurrentLruCache<>(PRE_TERMINATION_CACHE_CAPACITY, PRE_TERMINATION_CACHE_TTL);

    public SaTokenClusterSyncListener(SaTokenClusterBroadcaster broadcaster, PermissionCacheService cacheService) {
        this(broadcaster, cacheService, null, SaTokenMetricsRecorder.NOOP);
    }

    public SaTokenClusterSyncListener(SaTokenClusterBroadcaster broadcaster,
                                      PermissionCacheService cacheService,
                                      ApplicationEventPublisher eventPublisher) {
        this(broadcaster, cacheService, eventPublisher, SaTokenMetricsRecorder.NOOP);
    }

    public SaTokenClusterSyncListener(SaTokenClusterBroadcaster broadcaster,
                                      PermissionCacheService cacheService,
                                      ApplicationEventPublisher eventPublisher,
                                      SaTokenMetricsRecorder metricsRecorder) {
        this.broadcaster = broadcaster;
        this.cacheService = cacheService;
        this.eventPublisher = eventPublisher;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : SaTokenMetricsRecorder.NOOP;
    }

    // ==================== 1. 前置钩子租户快照捕获 ====================

    @EventListener
    public void onBeforeLogout(SaBeforeLogoutEvent event) {
        capturePreTerminationTenant(event != null ? event.getLoginType() : null, event != null ? event.getLoginId() : null);
    }

    @EventListener
    public void onBeforeKickout(SaBeforeKickoutEvent event) {
        capturePreTerminationTenant(event != null ? event.getLoginType() : null, event != null ? event.getLoginId() : null);
    }

    @EventListener
    public void onBeforeReplaced(SaBeforeReplacedEvent event) {
        capturePreTerminationTenant(event != null ? event.getLoginType() : null, event != null ? event.getLoginId() : null);
    }

    private void capturePreTerminationTenant(String loginType, Object loginIdObj) {
        if (loginIdObj == null) {
            return;
        }
        String loginId = String.valueOf(loginIdObj).trim();
        if (loginId.isEmpty()) {
            return;
        }
        LoginUser sessionUser = LoginHelper.getSessionLoginUser(loginId, loginType);
        if (sessionUser != null && sessionUser.getTenantId() != null && !sessionUser.getTenantId().isBlank()) {
            preTerminationTenants.put(buildPreTerminationKey(loginType, loginId), sessionUser.getTenantId().trim());
        }
    }

    private static String buildPreTerminationKey(String loginType, String loginId) {
        String normalizedType = PermissionCacheService.isDefaultLoginType(loginType) ? StpUtil.TYPE : loginType.trim();
        return normalizedType + "|" + loginId;
    }

    // ==================== 2. Spring 安全事件监听、本机清理与广播触发 ====================

    @EventListener
    public void onLogout(SaLogoutEvent event) {
        broadcastLifecycle(SaTokenClusterEventType.LOGOUT, event.getLoginType(), event.getLoginId());
    }

    @EventListener
    public void onKickout(SaKickoutEvent event) {
        broadcastLifecycle(SaTokenClusterEventType.KICKOUT, event.getLoginType(), event.getLoginId());
    }

    @EventListener
    public void onReplaced(SaReplacedEvent event) {
        broadcastLifecycle(SaTokenClusterEventType.REPLACED, event.getLoginType(), event.getLoginId());
    }

    @EventListener
    public void onDisable(SaDisableEvent event) {
        broadcastLifecycle(SaTokenClusterEventType.DISABLE, event.getLoginType(), event.getLoginId());
    }

    @EventListener
    public void onUntieDisable(SaUntieDisableEvent event) {
        broadcastLifecycle(SaTokenClusterEventType.UNTIE_DISABLE, event.getLoginType(), event.getLoginId());
    }

    private void broadcastLifecycle(SaTokenClusterEventType eventType, String loginType, Object loginIdObj) {
        String loginId = loginIdObj != null ? String.valueOf(loginIdObj) : null;
        boolean defaultType = PermissionCacheService.isDefaultLoginType(loginType);
        String effectiveLoginType = defaultType ? null : loginType.trim();
        if (loginId != null && !loginId.isBlank()) {
            String trimmedLoginId = loginId.trim();
            String capturedTenant = preTerminationTenants.remove(buildPreTerminationKey(loginType, trimmedLoginId));

            LoginUser sessionUser = LoginHelper.getSessionLoginUser(trimmedLoginId, loginType);
            if (sessionUser != null && sessionUser.getTenantId() != null && !sessionUser.getTenantId().isBlank()) {
                ParsedLoginId parsed = LoginHelper.parseCompositeLoginId(loginIdObj, loginType);
                evictOriginatingNodeLocalCache(effectiveLoginType, parsed.tenantId(), parsed.userId());
                broadcaster.broadcast(eventType, effectiveLoginType, parsed.tenantId(), parsed.userId(), null);
                return;
            }
            if (capturedTenant != null && !capturedTenant.isBlank()) {
                String plainUserId = stripTenantPrefixIfPresent(trimmedLoginId, capturedTenant);
                evictOriginatingNodeLocalCache(effectiveLoginType, capturedTenant, plainUserId);
                broadcaster.broadcast(eventType, effectiveLoginType, capturedTenant, plainUserId, null);
                return;
            }
            if (sessionUser == null) {
                String contextTenant = TenantContextHolder.getTenantId();
                if (contextTenant != null && !contextTenant.isBlank()) {
                    String normalizedTenant = contextTenant.trim();
                    String prefix = normalizedTenant + SaTokenConstant.TENANT_DELIMITER;
                    if (trimmedLoginId.startsWith(prefix) && trimmedLoginId.length() > prefix.length()) {
                        String plainUserId = trimmedLoginId.substring(prefix.length());
                        evictOriginatingNodeLocalCache(effectiveLoginType, normalizedTenant, plainUserId);
                        broadcaster.broadcast(eventType, effectiveLoginType, normalizedTenant, plainUserId, null);
                        return;
                    }
                }
            }
            evictOriginatingNodeLocalCache(effectiveLoginType, null, trimmedLoginId);
        }
        if (defaultType) {
            broadcaster.broadcast(eventType, loginId);
        } else {
            broadcaster.broadcast(eventType, effectiveLoginType, loginId);
        }
    }

    private void evictOriginatingNodeLocalCache(String effectiveLoginType, String tenantId, String userId) {
        if (cacheService == null || userId == null || userId.isBlank()) {
            return;
        }
        try {
            if (tenantId != null && !tenantId.isBlank()) {
                cacheService.clearLocalUserCache(effectiveLoginType, tenantId.trim(), userId);
            } else if (effectiveLoginType == null) {
                cacheService.clearLocalUserCache(userId);
            } else {
                cacheService.clearLocalUserCache(effectiveLoginType, userId);
            }
        } catch (RuntimeException ex) {
            log.debug("发起节点清理本地用户权限缓存异常（已隔离忽略）: userId={}, error={}", userId, ex.getMessage());
        }
    }

    private static String stripTenantPrefixIfPresent(String rawLoginId, String tenantId) {
        String prefix = tenantId + SaTokenConstant.TENANT_DELIMITER;
        if (rawLoginId.startsWith(prefix) && rawLoginId.length() > prefix.length()) {
            return rawLoginId.substring(prefix.length());
        }
        return rawLoginId;
    }

    // ==================== 3. 集群广播消息消费与本地精准失效 ====================

    /**
     * 接收并处理集群广播 JSON 载荷
     *
     * @param payload 消息 JSON 字符串
     */
    public void onClusterMessage(String payload) {
        if (payload == null || payload.isBlank()) {
            return;
        }
        try {
            SaTokenClusterMessage clusterMessage = JsonUtil.parseObject(payload, SaTokenClusterMessage.class);
            if (clusterMessage == null || clusterMessage.getEventType() == null) {
                return;
            }

            // 1. 自重入防卫过滤（Self-Consumption Guard）
            if (broadcaster != null && broadcaster.getInstanceId() != null
                    && broadcaster.getInstanceId().equals(clusterMessage.getInstanceId())) {
                metricsRecorder.recordClusterSync("drop_self", clusterMessage.getEventType().name().toLowerCase(Locale.ROOT));
                log.trace("忽略处理本机节点广播的集群同步消息（防自重入）: instanceId={}, eventType={}",
                        clusterMessage.getInstanceId(), clusterMessage.getEventType());
                return;
            }

            // 2. 异地消息精准分发失效
            metricsRecorder.recordClusterSync("receive", clusterMessage.getEventType().name().toLowerCase(Locale.ROOT));
            log.info("收到异地节点集群广播同步消息: sourceInstanceId={}, eventType={}, targetKey={}",
                    clusterMessage.getInstanceId(), clusterMessage.getEventType(), clusterMessage.getTargetKey());

            processRemoteMessage(clusterMessage);
        } catch (Throwable ex) {
            metricsRecorder.recordClusterSync("error", "receive");
            log.warn("处理 Sa-Token 集群广播同步消息异常: error={}", ex.getMessage(), ex);
        }
    }

    /**
     * 处理异地节点集群广播消息的具体失效逻辑
     *
     * @param clusterMessage 广播消息
     */
    public void processRemoteMessage(SaTokenClusterMessage clusterMessage) {
        if (clusterMessage == null || clusterMessage.getEventType() == null) {
            return;
        }
        String targetKey = clusterMessage.getTargetKey();
        String loginType = clusterMessage.getLoginType();
        boolean defaultType = PermissionCacheService.isDefaultLoginType(loginType);
        switch (clusterMessage.getEventType()) {
            case USER_PERMISSION_REFRESH, KICKOUT, LOGOUT, REPLACED, DISABLE, UNTIE_DISABLE -> {
                if (targetKey != null && !targetKey.isBlank()) {
                    String tenantId = clusterMessage.getTenantId();
                    String normalizedTenantId = (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : null;
                    if (normalizedTenantId != null) {
                        cacheService.clearLocalUserCache(defaultType ? null : loginType.trim(), normalizedTenantId, targetKey);
                    } else if (defaultType) {
                        cacheService.clearLocalUserCache(targetKey);
                    } else {
                        cacheService.clearLocalUserCache(loginType.trim(), targetKey);
                    }
                    if (clusterMessage.getEventType().isSecurityTerminationEvent() && eventPublisher != null) {
                        String normalizedLoginType = defaultType ? StpUtil.TYPE : loginType.trim();
                        eventPublisher.publishEvent(new SaClusterSecuritySyncEvent(
                                this,
                                clusterMessage.getEventType(),
                                normalizedLoginType,
                                normalizedTenantId,
                                targetKey.trim()
                        ));
                    }
                }
            }
            case ROLE_PERMISSION_REFRESH -> {
                if (targetKey != null && !targetKey.isBlank()) {
                    String tenantId = clusterMessage.getTenantId();
                    if (tenantId != null && !tenantId.isBlank()) {
                        cacheService.clearLocalRoleCache(defaultType ? null : loginType.trim(), tenantId.trim(), targetKey);
                    } else if (defaultType) {
                        cacheService.clearLocalRoleCache(targetKey);
                    } else {
                        cacheService.clearLocalRoleCache(loginType.trim(), targetKey);
                    }
                }
            }
            case ALL_CACHE_CLEAR -> cacheService.clearLocalAllCache();
            default -> log.debug("收到未特殊处理的异地集群消息: eventType={}", clusterMessage.getEventType());
        }
    }
}
