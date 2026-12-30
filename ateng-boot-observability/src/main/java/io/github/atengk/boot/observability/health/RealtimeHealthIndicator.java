package io.github.atengk.boot.observability.health;

import io.github.atengk.boot.observability.properties.ObservabilityProperties;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.enums.ChannelType;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.actuate.health.Health;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * 实时双向通信与流式会话健康探针
 * <p>
 * 探查停机排空状态（{@code isDraining} → {@code OUT_OF_SERVICE}）、WebSocket 与 SSE 双通道 O(1) 活跃会话数、
 * 在线用户数及 Redis Pub/Sub 集群广播真实连通性（{@link RealtimeClusterBroadcaster#isHealthy()}），
 * 继承 {@link AbstractSafeHealthIndicator} 实施异步超时切断与状态降级防卫。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-22
 */
@Slf4j
public class RealtimeHealthIndicator extends AbstractSafeHealthIndicator {

    private final ObjectProvider<RealtimeSessionManager> sessionManagerProvider;
    private final ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider;
    private final ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider;

    public RealtimeHealthIndicator(
            ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
            ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider) {
        this(sessionManagerProvider, broadcasterProvider, (ObjectProvider<RealtimeGracefulShutdownHandler>) null, (Duration) null, null);
    }

    public RealtimeHealthIndicator(
            ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
            ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider,
            ObservabilityProperties properties) {
        this(sessionManagerProvider, broadcasterProvider, null, properties, null);
    }

    public RealtimeHealthIndicator(
            ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
            ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider,
            ObservabilityProperties properties,
            Executor executor) {
        this(sessionManagerProvider, broadcasterProvider, null, properties, executor);
    }

    public RealtimeHealthIndicator(
            ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
            ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider,
            ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
            ObservabilityProperties properties,
            Executor executor) {
        super(properties, executor);
        this.sessionManagerProvider = sessionManagerProvider;
        this.broadcasterProvider = broadcasterProvider;
        this.shutdownHandlerProvider = shutdownHandlerProvider;
    }

    public RealtimeHealthIndicator(
            ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
            ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider,
            Duration timeout,
            Executor executor) {
        this(sessionManagerProvider, broadcasterProvider, null, timeout, executor);
    }

    public RealtimeHealthIndicator(
            ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
            ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider,
            ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
            Duration timeout,
            Executor executor) {
        super(timeout, executor);
        this.sessionManagerProvider = sessionManagerProvider;
        this.broadcasterProvider = broadcasterProvider;
        this.shutdownHandlerProvider = shutdownHandlerProvider;
    }

    @Override
    protected String getComponentName() {
        return "realtime";
    }

    @Override
    protected void doCheck(Health.Builder builder) throws Exception {
        RealtimeGracefulShutdownHandler shutdownHandler =
                shutdownHandlerProvider != null ? shutdownHandlerProvider.getIfAvailable() : null;
        boolean draining = shutdownHandler != null && shutdownHandler.isDraining();

        RealtimeSessionManager sessionManager = sessionManagerProvider != null ? sessionManagerProvider.getIfAvailable() : null;
        if (sessionManager == null) {
            if (draining) {
                builder.outOfService().withDetail("draining", true);
                return;
            }
            builder.unknown().withDetail("message", "未检测到已装配的 RealtimeSessionManager 实例");
            return;
        }

        Map<String, Object> details = new LinkedHashMap<>();
        int onlineCount = sessionManager.getOnlineCount();
        int onlineUserCount = sessionManager.getOnlineUserCount();
        int wsSessions = sessionManager.getOnlineCountByChannel(ChannelType.WEBSOCKET);
        int sseSessions = sessionManager.getOnlineCountByChannel(ChannelType.SSE);

        details.put("draining", draining);
        details.put("onlineCount", onlineCount);
        details.put("onlineUserCount", onlineUserCount);
        details.put("websocketSessions", wsSessions);
        details.put("sseSessions", sseSessions);

        if (draining) {
            builder.outOfService().withDetails(details);
            return;
        }

        boolean healthy = true;
        RealtimeClusterBroadcaster broadcaster = broadcasterProvider != null ? broadcasterProvider.getIfAvailable() : null;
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
                    clusterDetails.put("error", io.github.atengk.boot.realtime.health.RealtimeHealthIndicator.sanitizeMessage(t.getMessage()));
                }
            } else {
                clusterDetails.put("status", "UP");
            }
            details.put("cluster", clusterDetails);
        }

        if (healthy) {
            builder.up().withDetails(details);
        } else {
            builder.down().withDetails(details);
        }
    }
}
