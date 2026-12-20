package io.github.atengk.boot.realtime.shutdown;

import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterMetricsProvider;
import io.github.atengk.boot.realtime.cluster.RedissonClusterMetricsReporter;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.template.RealtimeCoalescer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 实时通信底座云原生优雅停机排空生命周期管理器
 * <p>
 * 接入 Spring SmartLifecycle 并在 Phase = Integer.MAX_VALUE - 1000 高优先级下执行，
 * 确保在底层 Servlet/Tomcat 物理网络层断开前完成：
 * <ul>
 *     <li>Phase 1: 握手熔断（拒绝新连接，返回 HTTP 503）；</li>
 *     <li>Phase 2: 状态码广播（向活跃会话广播 1012 SERVICE_RESTART 关闭帧，提示客户端随机抖动退避重连）；</li>
 *     <li>Phase 3: 缓冲排空等待（供并发安全装饰器冲刷在途数据帧）；</li>
 *     <li>Phase 4: 物理资源清理与集群度量/监听注销。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class RealtimeGracefulShutdownHandler implements SmartLifecycle {

    private final RealtimeProperties properties;
    private final RealtimeSessionManager sessionManager;
    private final ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider;
    private final ObjectProvider<RealtimeClusterMetricsProvider> metricsReporterProvider;
    private final ObjectProvider<io.github.atengk.boot.realtime.group.RealtimeGroupManager> groupManagerProvider;
    private final ObjectProvider<RealtimeCoalescer> coalescerProvider;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean draining = new AtomicBoolean(false);

    public RealtimeGracefulShutdownHandler(RealtimeProperties properties,
                                           RealtimeSessionManager sessionManager) {
        this(properties, sessionManager, null, null, null, null);
    }

    public RealtimeGracefulShutdownHandler(RealtimeProperties properties,
                                           RealtimeSessionManager sessionManager,
                                           ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider,
                                           ObjectProvider<RealtimeClusterMetricsProvider> metricsReporterProvider) {
        this(properties, sessionManager, clusterBroadcasterProvider, metricsReporterProvider, null, null);
    }

    public RealtimeGracefulShutdownHandler(RealtimeProperties properties,
                                           RealtimeSessionManager sessionManager,
                                           ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider,
                                           ObjectProvider<RealtimeClusterMetricsProvider> metricsReporterProvider,
                                           ObjectProvider<io.github.atengk.boot.realtime.group.RealtimeGroupManager> groupManagerProvider) {
        this(properties, sessionManager, clusterBroadcasterProvider, metricsReporterProvider, groupManagerProvider, null);
    }

    public RealtimeGracefulShutdownHandler(RealtimeProperties properties,
                                           RealtimeSessionManager sessionManager,
                                           ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider,
                                           ObjectProvider<RealtimeClusterMetricsProvider> metricsReporterProvider,
                                           ObjectProvider<io.github.atengk.boot.realtime.group.RealtimeGroupManager> groupManagerProvider,
                                           ObjectProvider<RealtimeCoalescer> coalescerProvider) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.sessionManager = Objects.requireNonNull(sessionManager, "sessionManager must not be null");
        this.clusterBroadcasterProvider = clusterBroadcasterProvider;
        this.metricsReporterProvider = metricsReporterProvider;
        this.groupManagerProvider = groupManagerProvider;
        this.coalescerProvider = coalescerProvider;
    }

    /**
     * 当前是否正处于停机排空状态（用于握手入口 Fail-Fast 拦截）
     *
     * @return true 表示正在停机排空
     */
    public boolean isDraining() {
        return draining.get();
    }

    @Override
    public void start() {
        if (running.compareAndSet(false, true)) {
            draining.set(false);
            log.info("[Realtime] 优雅停机处理器已就绪 (SmartLifecycle Phase={})", getPhase());
        }
    }

    @Override
    public void stop() {
        stop(() -> {});
    }

    @Override
    public void stop(Runnable callback) {
        if (!running.compareAndSet(true, false)) {
            if (callback != null) {
                callback.run();
            }
            return;
        }

        log.info("[Realtime] 触发优雅停机流程，开始四阶渐进排空...");
        try {
            // 1. Phase 1: 握手熔断 (Handshake Ingress Cutoff)
            draining.set(true);
            Duration quietPeriod = properties.getShutdown().getQuietPeriod();
            if (quietPeriod != null && !quietPeriod.isZero() && !quietPeriod.isNegative()) {
                sleepQuietly(quietPeriod.toMillis());
            }

            // 1.5 在关闭活跃会话之前，先同步排空推送合流队列中尚待发送的最新/微批消息
            RealtimeCoalescer coalescer = coalescerProvider != null ? coalescerProvider.getIfAvailable() : null;
            if (coalescer != null) {
                try {
                    int flushed = coalescer.flushAll();
                    if (flushed > 0) {
                        log.info("[Realtime] 优雅停机 Phase 1.5: 已抢先冲刷合流挂起桶数量={}", flushed);
                    }
                } catch (Throwable t) {
                    log.warn("[Realtime] 优雅停机冲刷合流器异常: error={}", t.getMessage());
                }
            }

            // 2. Phase 2: 状态码广播 (Status Code Broadcast: 1012 SERVICE_RESTART)
            List<RealtimeSession> activeSessions = sessionManager.getAllSessions();
            log.info("[Realtime] 优雅停机 Phase 2: 向当前纳管的 [{}] 个活跃会话广播 1012 (SERVICE_RESTART) 状态码", activeSessions.size());
            for (RealtimeSession session : activeSessions) {
                try {
                    sessionManager.removeAndClose(session.getSessionKey(), RealtimeCloseStatus.SERVICE_RESTART);
                } catch (Throwable t) {
                    log.warn("[Realtime] 优雅停机关闭会话异常: sessionKey={}, error={}", session.getSessionKey(), t.getMessage());
                }
            }

            // 3. Phase 3: 缓冲排空等待 (Buffer Draining Wait)
            Duration drainTimeout = properties.getShutdown().getDrainTimeout();
            if (drainTimeout != null && !drainTimeout.isZero() && !drainTimeout.isNegative()) {
                log.info("[Realtime] 优雅停机 Phase 3: 等待在途缓冲区物理冲刷 (drainTimeout={}ms)...", drainTimeout.toMillis());
                sleepQuietly(drainTimeout.toMillis());
            }

            // 4. Phase 4: 物理注销与资源清理 (Physical Teardown & Unregistration)
            log.info("[Realtime] 优雅停机 Phase 4: 物理资源释放与集群注销...");
            if (metricsReporterProvider != null) {
                RealtimeClusterMetricsProvider reporter = metricsReporterProvider.getIfAvailable();
                if (reporter instanceof RedissonClusterMetricsReporter redissonReporter) {
                    try {
                        redissonReporter.cleanup();
                    } catch (Throwable t) {
                        log.warn("[Realtime] 清理集群在线度量异常: {}", t.getMessage());
                    }
                }
            }
            if (clusterBroadcasterProvider != null) {
                RealtimeClusterBroadcaster broadcaster = clusterBroadcasterProvider.getIfAvailable();
                if (broadcaster instanceof DisposableBean disposable) {
                    try {
                        disposable.destroy();
                    } catch (Throwable t) {
                        log.warn("[Realtime] 注销集群广播器异常: {}", t.getMessage());
                    }
                }
            }
            if (groupManagerProvider != null) {
                io.github.atengk.boot.realtime.group.RealtimeGroupManager groupManager = groupManagerProvider.getIfAvailable();
                if (groupManager != null) {
                    try {
                        groupManager.clear();
                    } catch (Throwable t) {
                        log.warn("[Realtime] 清理群组注册表异常: {}", t.getMessage());
                    }
                }
            }
        } finally {
            log.info("[Realtime] 优雅停机排空完成");
            if (callback != null) {
                callback.run();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 1000;
    }

    @Override
    public boolean isAutoStartup() {
        return properties.getShutdown().isEnabled();
    }

    private void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
