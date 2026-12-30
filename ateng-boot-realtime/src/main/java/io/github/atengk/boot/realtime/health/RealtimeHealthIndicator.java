package io.github.atengk.boot.realtime.health;

import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * Spring Boot Actuator 实时通信底座独立健康探针组件
 * <p>
 * 在未引入 {@code ateng-boot-observability} 时仍可直接为 K8s Readiness / Liveness 与监控系统提供健康状态：
 * <ul>
 *     <li>停机排空或就绪态拒绝流量（{@code isDraining() == true}）时绕过缓存立即返回 {@code OUT_OF_SERVICE}；</li>
 *     <li>全程采用 O(1) 计数接口（{@code getOnlineCountByChannel}），严禁高并发下全量拷贝会话列表；</li>
 *     <li>集群模式下实时探测 {@link RealtimeClusterBroadcaster#isHealthy()}，异常时脱敏凭据并准确上报 {@code DOWN}，
 *         始终放行致命 JVM {@link VirtualMachineError}；</li>
 *     <li>支持通过 {@code ateng.boot.realtime.health.cache-ttl} 开启单调时钟轻量防刷缓存。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class RealtimeHealthIndicator implements HealthIndicator {

    /**
     * 脱敏异常信息中的键值对敏感凭据
     */
    private static final Pattern SENSITIVE_KV_PATTERN = Pattern.compile(
            "(?i)(password|passwd|pwd|secret|token|auth|credential)\\s*[=:]\\s*[^,&\\s\"']+"
    );

    /**
     * 脱敏 Authorization 请求头整段内容
     */
    private static final Pattern AUTHORIZATION_PATTERN = Pattern.compile(
            "(?i)(Authorization)\\s*[=:]\\s*[^\\r\\n;]+"
    );

    /**
     * 脱敏 URL/Redis URI 内嵌明文凭据（如 redis://user:pass@host / rediss://:pass@host）
     */
    private static final Pattern URI_CREDENTIAL_PATTERN = Pattern.compile(
            "(?i)((?:https?|rediss?)://)[^/\\s@]*:[^/\\s@]+@"
    );

    private final ObjectProvider<RealtimeSessionManager> sessionManagerProvider;
    private final ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider;
    private final ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider;
    private final long cacheTtlNanos;
    private final ReentrantLock cacheLock = new ReentrantLock();

    private volatile Health cachedHealth;
    private volatile long cachedAtNanos;

    public RealtimeHealthIndicator(
            ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
            ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider,
            ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider) {
        this(sessionManagerProvider, broadcasterProvider, shutdownHandlerProvider, Duration.ZERO);
    }

    /**
     * 构造支持可选防刷缓存的实时通信健康探针
     *
     * @param sessionManagerProvider  会话管理器提供者
     * @param broadcasterProvider     集群广播器提供者
     * @param shutdownHandlerProvider 优雅停机排空处理器提供者
     * @param cacheTtl                探针结果缓存时长（{@code null} 或 {@code <= 0} 表示实时探测）
     */
    public RealtimeHealthIndicator(
            ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
            ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider,
            ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
            Duration cacheTtl) {
        this.sessionManagerProvider = sessionManagerProvider;
        this.broadcasterProvider = broadcasterProvider;
        this.shutdownHandlerProvider = shutdownHandlerProvider;
        this.cacheTtlNanos = (cacheTtl != null && !cacheTtl.isNegative() && !cacheTtl.isZero())
                ? cacheTtl.toNanos()
                : 0L;
    }

    @Override
    public Health health() {
        // 停机排空态绕过缓存立即暴露 OUT_OF_SERVICE，保障 K8s 摘流零延迟
        RealtimeGracefulShutdownHandler shutdownHandler =
                shutdownHandlerProvider != null ? shutdownHandlerProvider.getIfAvailable() : null;
        if (shutdownHandler != null && shutdownHandler.isDraining()) {
            return buildDrainingHealth();
        }

        if (this.cacheTtlNanos <= 0L) {
            return computeHealth();
        }
        Health snapshot = this.cachedHealth;
        long nowNanos = System.nanoTime();
        if (snapshot != null && (nowNanos - this.cachedAtNanos) < this.cacheTtlNanos) {
            return snapshot;
        }
        cacheLock.lock();
        try {
            if (shutdownHandler != null && shutdownHandler.isDraining()) {
                return buildDrainingHealth();
            }
            nowNanos = System.nanoTime();
            snapshot = this.cachedHealth;
            if (snapshot != null && (nowNanos - this.cachedAtNanos) < this.cacheTtlNanos) {
                return snapshot;
            }
            Health fresh = computeHealth();
            this.cachedAtNanos = System.nanoTime();
            this.cachedHealth = fresh;
            return fresh;
        } finally {
            if (cacheLock.isHeldByCurrentThread()) {
                cacheLock.unlock();
            }
        }
    }

    private Health buildDrainingHealth() {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("draining", true);
        RealtimeSessionManager sessionManager =
                sessionManagerProvider != null ? sessionManagerProvider.getIfAvailable() : null;
        if (sessionManager != null) {
            details.put("onlineCount", sessionManager.getOnlineCount());
            details.put("onlineUserCount", sessionManager.getOnlineUserCount());
            details.put("websocketSessions", sessionManager.getOnlineCountByChannel(ChannelType.WEBSOCKET));
            details.put("sseSessions", sessionManager.getOnlineCountByChannel(ChannelType.SSE));
        }
        return Health.outOfService().withDetails(details).build();
    }

    private Health computeHealth() {
        RealtimeSessionManager sessionManager =
                sessionManagerProvider != null ? sessionManagerProvider.getIfAvailable() : null;
        if (sessionManager == null) {
            return Health.unknown()
                    .withDetail("message", "未检测到已装配的 RealtimeSessionManager 实例")
                    .build();
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("draining", false);
        details.put("onlineCount", sessionManager.getOnlineCount());
        details.put("onlineUserCount", sessionManager.getOnlineUserCount());
        details.put("websocketSessions", sessionManager.getOnlineCountByChannel(ChannelType.WEBSOCKET));
        details.put("sseSessions", sessionManager.getOnlineCountByChannel(ChannelType.SSE));

        boolean healthy = true;
        RealtimeClusterBroadcaster broadcaster =
                broadcasterProvider != null ? broadcasterProvider.getIfAvailable() : null;
        if (broadcaster != null) {
            Map<String, Object> clusterDetails = new LinkedHashMap<>();
            boolean clusterEnabled = broadcaster.isClusterEnabled();
            clusterDetails.put("clusterEnabled", clusterEnabled);
            clusterDetails.put("nodeId", broadcaster.getNodeId());
            if (clusterEnabled) {
                try {
                    boolean clusterHealthy = broadcaster.isHealthy();
                    clusterDetails.put("status", clusterHealthy ? "UP" : "DOWN");
                    if (!clusterHealthy) {
                        healthy = false;
                        clusterDetails.put("error", "集群广播通道健康探测失败");
                    }
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError err) {
                        throw err;
                    }
                    healthy = false;
                    clusterDetails.put("status", "DOWN");
                    clusterDetails.put("error", sanitizeMessage(t.getMessage()));
                }
            } else {
                clusterDetails.put("status", "UP");
            }
            details.put("cluster", clusterDetails);
        }

        return (healthy ? Health.up() : Health.down()).withDetails(details).build();
    }

    /**
     * 脱敏异常信息中的明文凭据、Redis/HTTP URI 内嵌账密与 Authorization 头
     */
    public static String sanitizeMessage(String message) {
        if (message == null || message.isBlank()) {
            return "实时通信集群探测异常";
        }
        String masked = URI_CREDENTIAL_PATTERN.matcher(message).replaceAll("$1****:****@");
        masked = AUTHORIZATION_PATTERN.matcher(masked).replaceAll("$1=******");
        masked = SENSITIVE_KV_PATTERN.matcher(masked).replaceAll("$1=******");
        return masked;
    }
}
