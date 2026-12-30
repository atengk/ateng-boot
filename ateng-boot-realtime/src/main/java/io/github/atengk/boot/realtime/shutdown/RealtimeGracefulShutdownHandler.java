package io.github.atengk.boot.realtime.shutdown;

import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterMetricsProvider;
import io.github.atengk.boot.realtime.cluster.RedissonClusterMetricsReporter;
import io.github.atengk.boot.realtime.constant.RealtimeCloseStatus;
import io.github.atengk.boot.realtime.group.RealtimeGroupManager;
import io.github.atengk.boot.realtime.heartbeat.GhostConnectionDetector;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.template.RealtimeCoalescer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationListener;
import org.springframework.context.SmartLifecycle;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 实时通信底座云原生就绪态联动优雅停机排空管理器（Readiness-Aware Graceful Shutdown）
 * <p>
 * 1. 监听 {@link AvailabilityChangeEvent}({@link ReadinessState#REFUSING_TRAFFIC}) 与 Web 层排空协同：
 *    默认 {@code close-on-refusing-traffic=true} 时立即幂等触发四阶排空并关闭长连接，根治 SSE 拖死 Web 排空 10s 超时；
 *    配置 {@code false} 时仅阻断新握手且在恢复 {@link ReadinessState#ACCEPTING_TRAFFIC} 后自动恢复接入；<br/>
 * 2. 零活跃会话极速快路径：0 连接时自动跳过 {@code quietPeriod} 与 {@code drainTimeout} 盲等；<br/>
 * 3. 正确排空顺序：先握手熔断 + 停心跳 + 冲刷合流器 → 轮询在途发送缓冲排空至 0 → 向活跃会话发 1012 断连 → 集群 {@code RBatch} 批量注销；<br/>
 * 4. 全程幂等守卫：与 {@link SmartLifecycle#stop()} 协同保证排空序列至多执行一次。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class RealtimeGracefulShutdownHandler implements SmartLifecycle, ApplicationListener<AvailabilityChangeEvent<?>> {

    private static final long DRAIN_POLL_INTERVAL_MILLIS = 20L;

    private final RealtimeProperties properties;
    private final RealtimeSessionManager sessionManager;
    private final ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider;
    private final ObjectProvider<RealtimeClusterMetricsProvider> metricsReporterProvider;
    private final ObjectProvider<RealtimeGroupManager> groupManagerProvider;
    private final ObjectProvider<RealtimeCoalescer> coalescerProvider;
    private final ObjectProvider<GhostConnectionDetector> ghostDetectorProvider;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean draining = new AtomicBoolean(false);
    private final AtomicBoolean drainExecuted = new AtomicBoolean(false);

    public RealtimeGracefulShutdownHandler(RealtimeProperties properties,
                                           RealtimeSessionManager sessionManager) {
        this(properties, sessionManager, null, null, null, null, null);
    }

    public RealtimeGracefulShutdownHandler(RealtimeProperties properties,
                                           RealtimeSessionManager sessionManager,
                                           ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider,
                                           ObjectProvider<RealtimeClusterMetricsProvider> metricsReporterProvider) {
        this(properties, sessionManager, clusterBroadcasterProvider, metricsReporterProvider, null, null, null);
    }

    public RealtimeGracefulShutdownHandler(RealtimeProperties properties,
                                           RealtimeSessionManager sessionManager,
                                           ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider,
                                           ObjectProvider<RealtimeClusterMetricsProvider> metricsReporterProvider,
                                           ObjectProvider<RealtimeGroupManager> groupManagerProvider) {
        this(properties, sessionManager, clusterBroadcasterProvider, metricsReporterProvider, groupManagerProvider, null, null);
    }

    public RealtimeGracefulShutdownHandler(RealtimeProperties properties,
                                           RealtimeSessionManager sessionManager,
                                           ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider,
                                           ObjectProvider<RealtimeClusterMetricsProvider> metricsReporterProvider,
                                           ObjectProvider<RealtimeGroupManager> groupManagerProvider,
                                           ObjectProvider<RealtimeCoalescer> coalescerProvider) {
        this(properties, sessionManager, clusterBroadcasterProvider, metricsReporterProvider,
                groupManagerProvider, coalescerProvider, null);
    }

    public RealtimeGracefulShutdownHandler(RealtimeProperties properties,
                                           RealtimeSessionManager sessionManager,
                                           ObjectProvider<RealtimeClusterBroadcaster> clusterBroadcasterProvider,
                                           ObjectProvider<RealtimeClusterMetricsProvider> metricsReporterProvider,
                                           ObjectProvider<RealtimeGroupManager> groupManagerProvider,
                                           ObjectProvider<RealtimeCoalescer> coalescerProvider,
                                           ObjectProvider<GhostConnectionDetector> ghostDetectorProvider) {
        this.properties = Objects.requireNonNull(properties, "properties must not be null");
        this.sessionManager = Objects.requireNonNull(sessionManager, "sessionManager must not be null");
        this.clusterBroadcasterProvider = clusterBroadcasterProvider;
        this.metricsReporterProvider = metricsReporterProvider;
        this.groupManagerProvider = groupManagerProvider;
        this.coalescerProvider = coalescerProvider;
        this.ghostDetectorProvider = ghostDetectorProvider;
    }

    /**
     * 当前是否正处于停机排空或拒绝流量状态（用于握手入口 Fail-Fast 503 拦截与健康探针 OUT_OF_SERVICE）
     */
    public boolean isDraining() {
        return draining.get();
    }

    @Override
    public void onApplicationEvent(AvailabilityChangeEvent<?> event) {
        if (event == null || !properties.getShutdown().isEnabled()) {
            return;
        }
        Object state = event.getState();
        if (state == ReadinessState.REFUSING_TRAFFIC) {
            draining.set(true);
            if (properties.getShutdown().isCloseOnRefusingTraffic()) {
                log.info("[Realtime] 收到 ReadinessState.REFUSING_TRAFFIC，提前联动触发幂等优雅排空以释放长连接与 SSE 请求...");
                executeDrainSequence();
            } else {
                log.info("[Realtime] 收到 ReadinessState.REFUSING_TRAFFIC（close-on-refusing-traffic=false），已熔断新握手并保留现有活跃连接");
            }
        } else if (state == ReadinessState.ACCEPTING_TRAFFIC) {
            if (!properties.getShutdown().isCloseOnRefusingTraffic() && !drainExecuted.get()) {
                draining.set(false);
                log.info("[Realtime] 收到 ReadinessState.ACCEPTING_TRAFFIC，已恢复实时长连接握手接入");
            }
        }
    }

    @Override
    public void start() {
        if (running.compareAndSet(false, true)) {
            draining.set(false);
            drainExecuted.set(false);
            log.info("[Realtime] 优雅停机处理器已就绪 (SmartLifecycle Phase={})", getPhase());
        }
    }

    @Override
    public void stop() {
        stop(() -> {
        });
    }

    @Override
    public void stop(Runnable callback) {
        boolean wasRunning = running.compareAndSet(true, false);
        try {
            if (wasRunning || !drainExecuted.get()) {
                executeDrainSequence();
            }
        } finally {
            if (callback != null) {
                callback.run();
            }
        }
    }

    private void executeDrainSequence() {
        if (!drainExecuted.compareAndSet(false, true)) {
            return;
        }
        draining.set(true);
        log.info("[Realtime] 触发优雅停机流程，开始四阶渐进排空...");
        try {
            // Phase 1: 握手熔断 + 停止心跳探测 + 抢先冲刷合流挂起桶
            GhostConnectionDetector ghostDetector = ghostDetectorProvider != null ? ghostDetectorProvider.getIfAvailable() : null;
            if (ghostDetector != null) {
                try {
                    ghostDetector.stop();
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError err) {
                        throw err;
                    }
                    log.warn("[Realtime] 优雅停机停止心跳探测器异常: error={}", t.getMessage());
                }
            }

            RealtimeCoalescer coalescer = coalescerProvider != null ? coalescerProvider.getIfAvailable() : null;
            if (coalescer != null) {
                try {
                    int flushed = coalescer.flushAll();
                    if (flushed > 0) {
                        log.info("[Realtime] 优雅停机 Phase 1: 已抢先冲刷合流挂起桶数量={}", flushed);
                    }
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError err) {
                        throw err;
                    }
                    log.warn("[Realtime] 优雅停机冲刷合流器异常: error={}", t.getMessage());
                }
            }

            int activeCount = sessionManager.getOnlineCount();
            if (activeCount > 0) {
                Duration quietPeriod = properties.getShutdown().getQuietPeriod();
                if (quietPeriod != null && !quietPeriod.isZero() && !quietPeriod.isNegative()) {
                    sleepQuietly(quietPeriod.toMillis());
                }

                // Phase 2: 先轮询等待在途 WebSocket 发送缓冲排空至 0，确保不丢失合流刚刷出的数据帧
                Duration drainTimeout = properties.getShutdown().getDrainTimeout();
                if (drainTimeout != null && !drainTimeout.isZero() && !drainTimeout.isNegative()) {
                    awaitBufferDrain(drainTimeout.toMillis());
                }

                // Phase 3: 向全部活跃会话广播 1012 SERVICE_RESTART 并物理关闭（集群模式下跳过逐会话 Redis RTT，交由 Phase 4 RBatch 批注销）
                RealtimeClusterBroadcaster broadcaster = clusterBroadcasterProvider != null
                        ? clusterBroadcasterProvider.getIfAvailable()
                        : null;
                boolean clusterEnabled = broadcaster != null && broadcaster.isClusterEnabled();
                int closed = sessionManager.closeAllSessions(RealtimeCloseStatus.SERVICE_RESTART, !clusterEnabled);
                log.info("[Realtime] 优雅停机 Phase 3: 已向 [{}] 个活跃会话广播 1012 (SERVICE_RESTART) 并关闭", closed);
            } else {
                log.info("[Realtime] 优雅停机快路径: 当前活跃会话为 0，跳过静默与缓冲等待");
            }

            // Phase 4: 物理注销与集群资源 RBatch 批量清理（均具备幂等防重保护）
            log.info("[Realtime] 优雅停机 Phase 4: 物理资源释放与集群注销...");
            if (metricsReporterProvider != null) {
                RealtimeClusterMetricsProvider reporter = metricsReporterProvider.getIfAvailable();
                if (reporter instanceof RedissonClusterMetricsReporter redissonReporter) {
                    try {
                        redissonReporter.cleanup();
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError err) {
                            throw err;
                        }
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
                        if (t instanceof VirtualMachineError err) {
                            throw err;
                        }
                        log.warn("[Realtime] 注销集群广播器异常: {}", t.getMessage());
                    }
                }
            }
            if (groupManagerProvider != null) {
                RealtimeGroupManager groupManager = groupManagerProvider.getIfAvailable();
                if (groupManager != null) {
                    try {
                        groupManager.clear();
                    } catch (Throwable t) {
                        if (t instanceof VirtualMachineError err) {
                            throw err;
                        }
                        log.warn("[Realtime] 清理群组注册表异常: {}", t.getMessage());
                    }
                }
            }
        } finally {
            running.set(false);
            log.info("[Realtime] 优雅停机排空完成");
        }
    }

    private void awaitBufferDrain(long timeoutMillis) {
        long pending = sessionManager.getTotalPendingBufferBytes();
        if (pending <= 0L) {
            return;
        }
        log.info("[Realtime] 优雅停机 Phase 2: 等待在途发送缓冲冲刷 (pendingBytes={}, drainTimeout={}ms)...",
                pending, timeoutMillis);
        long deadlineNanos = System.nanoTime() + timeoutMillis * 1_000_000L;
        while (pending > 0L && System.nanoTime() < deadlineNanos) {
            long remainingMs = Math.max(1L, (deadlineNanos - System.nanoTime()) / 1_000_000L);
            sleepQuietly(Math.min(DRAIN_POLL_INTERVAL_MILLIS, remainingMs));
            pending = sessionManager.getTotalPendingBufferBytes();
        }
        if (pending > 0L) {
            log.warn("[Realtime] 优雅停机缓冲等待超时，仍有 {}B 在途字节未完全冲刷，将继续发送 1012 关闭会话", pending);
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
