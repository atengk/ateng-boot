package io.github.atengk.boot.web.shutdown;

import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.trace.TraceFilter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.context.SmartLifecycle;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Kubernetes 容器生命周期流量排空与优雅停机处理器
 * <p>
 * 核心能力：
 * 1. 翻转 Spring Boot 探针就绪状态至 {@link ReadinessState#REFUSING_TRAFFIC}；
 * 2. 两阶段自适应排空等待（{@code drain-timeout}、{@code quiet-period} 与 {@code poll-interval}）：先静默等待路由摘除传播，剩余窗口内按步长探测在途计数归零即提前退出；未装配 {@link TraceFilter} 时保守等待全量排空窗口并告警；
 * 3. 基于 {@link AtomicBoolean} 实现状态机原子幂等防重入，并配合 {@link CountDownLatch} 确保并发 {@link SmartLifecycle#stop()} 不会在排空尚未结束前提前释放容器销毁；
 * 4. 提供只读状态快照 {@link #getStatusSnapshot()} 支撑 GET 探测与 POST 触发分离。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-18
 */
@Slf4j
public class AtengGracefulShutdownHandler implements SmartLifecycle, ApplicationEventPublisherAware {

    /**
     * 安全纳秒转换上限（避免极端超大 Duration 导致 nanoTime 溢出）
     */
    private static final long MAX_SAFE_DRAIN_MILLIS = Long.MAX_VALUE / 4_000_000L;

    /**
     * 优雅停机与流量排空配置属性
     */
    private final WebProperties.GracefulShutdownProperties properties;

    /**
     * 可选链路过滤器，用于感知当前在途 HTTP 请求数
     */
    private final TraceFilter traceFilter;

    /**
     * Spring 事件发布器（用于向容器广播探针状态变更事件）
     */
    private volatile ApplicationEventPublisher eventPublisher;

    /**
     * 排空执行原子状态机（保证仅排空一次，并发幂等防重入）
     */
    private final AtomicBoolean drained = new AtomicBoolean(false);

    /**
     * 排空完成同步闭锁（预初始化消除 CAS 抢占与读取之间的竞态窗口，供并发到达的 SmartLifecycle#stop 等待排空真正结束）
     */
    private volatile CountDownLatch drainCompletionLatch = new CountDownLatch(1);

    /**
     * SmartLifecycle 运行中状态标志
     */
    private final AtomicBoolean running = new AtomicBoolean(false);

    public AtengGracefulShutdownHandler(WebProperties webProperties) {
        this(webProperties, null);
    }

    public AtengGracefulShutdownHandler(WebProperties webProperties, TraceFilter traceFilter) {
        this.properties = (webProperties != null && webProperties.getShutdown() != null)
                ? webProperties.getShutdown()
                : new WebProperties.GracefulShutdownProperties();
        this.traceFilter = traceFilter;
    }

    public AtengGracefulShutdownHandler(WebProperties.GracefulShutdownProperties properties) {
        this(properties, null);
    }

    public AtengGracefulShutdownHandler(WebProperties.GracefulShutdownProperties properties, TraceFilter traceFilter) {
        this.properties = properties != null ? properties : new WebProperties.GracefulShutdownProperties();
        this.traceFilter = traceFilter;
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this.eventPublisher = applicationEventPublisher;
    }

    /**
     * 获取当前优雅停机配置属性
     *
     * @return 优雅停机配置属性
     */
    public WebProperties.GracefulShutdownProperties getProperties() {
        return properties;
    }

    /**
     * 获取当前在途 HTTP 请求数（未装配 TraceFilter 时返回 0）
     *
     * @return 当前活跃在途请求数
     */
    public long getInFlightRequestCount() {
        return traceFilter != null ? traceFilter.getActiveRequestCount() : 0L;
    }

    /**
     * 获取当前只读排空状态快照（不翻转探针状态、不触发阻塞排空，专供 GET 探活与状态查询）
     *
     * @return 只读排空状态结果
     */
    public DrainResult getStatusSnapshot() {
        long inFlight = getInFlightRequestCount();
        if (!properties.isEnabled()) {
            return new DrainResult("DISABLED", false, "0s", "Traffic drain is disabled.", inFlight, inFlight);
        }
        if (drained.get()) {
            boolean inProgress = drainCompletionLatch.getCount() > 0;
            String msg = inProgress
                    ? "Traffic drain is currently in progress."
                    : "Traffic drain has already completed.";
            return new DrainResult(
                    ReadinessState.REFUSING_TRAFFIC.name(),
                    false,
                    formatDuration(properties.getDrainTimeout()),
                    msg,
                    inFlight,
                    inFlight
            );
        }
        return new DrainResult(
                ReadinessState.ACCEPTING_TRAFFIC.name(),
                false,
                formatDuration(properties.getDrainTimeout()),
                "Application is accepting traffic. Send HTTP POST to trigger graceful drain.",
                inFlight,
                inFlight
        );
    }

    /**
     * 执行流量排空与探针状态变更
     *
     * @return 排空结果摘要
     */
    public DrainResult drain() {
        long inFlightAtStart = getInFlightRequestCount();
        if (!properties.isEnabled()) {
            log.info("[Graceful Shutdown] Traffic drain handler is disabled via configuration.");
            return new DrainResult("DISABLED", false, "0s", "Traffic drain is disabled.",
                    inFlightAtStart, getInFlightRequestCount());
        }

        CountDownLatch latch = this.drainCompletionLatch;
        // 原子抢占排空执行权，保障幂等防重入
        if (!drained.compareAndSet(false, true)) {
            log.info("[Graceful Shutdown] Traffic drain has already been executed or is currently in progress. Skipping duplicate drain.");
            return new DrainResult(
                    ReadinessState.REFUSING_TRAFFIC.name(),
                    false,
                    formatDuration(properties.getDrainTimeout()),
                    "Traffic drain already executed or in progress.",
                    inFlightAtStart,
                    getInFlightRequestCount()
            );
        }

        DrainOutcome outcome;
        Duration timeout = properties.getDrainTimeout();
        try {
            // 1. 将 Spring Boot 就绪探针状态翻转为拒绝流量
            publishRefusingTraffic();

            // 2. 两阶段自适应排空：先执行静默期（未显式配置 quietPeriod 时等价于全量 drainTimeout），剩余窗口内按固定间隔探测在途计数归零即提前退出
            long totalMillis = toNonNegativeMillis(timeout);
            outcome = (totalMillis <= 0)
                    ? DrainOutcome.COMPLETED
                    : waitForAdaptiveDrain(timeout, totalMillis, inFlightAtStart);
        } finally {
            latch.countDown();
        }

        long inFlightRemaining = getInFlightRequestCount();
        String resultMessage = switch (outcome) {
            case COMPLETED -> {
                log.info("[Graceful Shutdown] Traffic drain finished (inFlightAtStart={}, inFlightRemaining={}).",
                        inFlightAtStart, inFlightRemaining);
                yield "Traffic drain completed successfully.";
            }
            case TIMED_OUT_WITH_IN_FLIGHT -> {
                log.warn("[Graceful Shutdown] Traffic drain timed out with remaining in-flight requests (inFlightAtStart={}, inFlightRemaining={}).",
                        inFlightAtStart, inFlightRemaining);
                yield "Traffic drain timed out with remaining in-flight requests.";
            }
            case INTERRUPTED -> {
                log.warn("[Graceful Shutdown] Traffic drain exited early due to thread interruption (inFlightAtStart={}, inFlightRemaining={}).",
                        inFlightAtStart, inFlightRemaining);
                yield "Traffic drain interrupted before completion.";
            }
        };
        return new DrainResult(
                ReadinessState.REFUSING_TRAFFIC.name(),
                true,
                formatDuration(timeout),
                resultMessage,
                inFlightAtStart,
                inFlightRemaining
        );
    }

    /**
     * 若当前已有并发线程正在执行流量排空，阻塞等待其结束（上限为排空超时 + 5 秒），
     * 防止 SIGTERM 触发的 {@link SmartLifecycle#stop()} 过早返回导致 WebServer/数据源提前销毁
     */
    public void awaitDrainCompletion() {
        if (!drained.get() || drainCompletionLatch.getCount() == 0) {
            return;
        }
        long waitMillis = Math.min(toNonNegativeMillis(properties.getDrainTimeout()) + 5_000L, MAX_SAFE_DRAIN_MILLIS);
        try {
            boolean finished = drainCompletionLatch.await(waitMillis, TimeUnit.MILLISECONDS);
            if (!finished) {
                log.warn("[Graceful Shutdown] Timed out waiting {} ms for concurrent traffic drain to finish.", waitMillis);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[Graceful Shutdown] Interrupted while awaiting concurrent traffic drain completion.");
        }
    }

    /**
     * 执行两阶段自适应流量排空等待。
     *
     * @param totalTimeout    总排空超时配置
     * @param totalMillis     总排空超时毫秒数
     * @param inFlightAtStart 停机开始时的在途请求数
     * @return 排空完成结果状态
     */
    private DrainOutcome waitForAdaptiveDrain(Duration totalTimeout, long totalMillis, long inFlightAtStart) {
        long startNanos = System.nanoTime();
        long totalNanos = TimeUnit.MILLISECONDS.toNanos(totalMillis);
        Duration configuredQuiet = properties.getQuietPeriod();

        // 若未装配 TraceFilter，无法可靠观测在途请求数：保守等待全量排空窗口并输出告警，防止误判为 0 而提前退出
        if (traceFilter == null) {
            if (configuredQuiet != null && toNonNegativeMillis(configuredQuiet) < totalMillis) {
                log.warn("[Graceful Shutdown] TraceFilter is not active; unable to observe in-flight requests. Conservatively waiting full drainTimeout ({} ms).",
                        totalMillis);
            } else {
                log.warn("[Graceful Shutdown] ReadinessState changed to REFUSING_TRAFFIC. Waiting {} ms for traffic drain...", totalMillis);
            }
            return sleepQuietly(totalMillis) ? DrainOutcome.COMPLETED : DrainOutcome.INTERRUPTED;
        }

        long quietMillis = (configuredQuiet == null)
                ? totalMillis
                : Math.min(toNonNegativeMillis(configuredQuiet), totalMillis);

        if (quietMillis > 0) {
            String quietDesc = configuredQuiet == null ? "default(drainTimeout)" : configuredQuiet.toString();
            log.warn("[Graceful Shutdown] ReadinessState changed to REFUSING_TRAFFIC (inFlightAtStart={}). Starting quiet period for {} ms (totalTimeout: {}, quietPeriod: {})...",
                    inFlightAtStart, quietMillis, totalTimeout, quietDesc);
            if (!sleepQuietly(quietMillis)) {
                return DrainOutcome.INTERRUPTED;
            }
        } else {
            log.warn("[Graceful Shutdown] ReadinessState changed to REFUSING_TRAFFIC (inFlightAtStart={}). Quiet period is 0 ms; entering adaptive in-flight polling (totalTimeout: {}).",
                    inFlightAtStart, totalTimeout);
        }

        if (getInFlightRequestCount() <= 0) {
            return DrainOutcome.COMPLETED;
        }
        if (totalNanos - (System.nanoTime() - startNanos) <= 0L) {
            return getInFlightRequestCount() > 0 ? DrainOutcome.TIMED_OUT_WITH_IN_FLIGHT : DrainOutcome.COMPLETED;
        }

        long pollMillis = resolvePollIntervalMillis(properties.getPollInterval());
        long pollNanos = TimeUnit.MILLISECONDS.toNanos(pollMillis);

        while (getInFlightRequestCount() > 0) {
            long remainingNanos = totalNanos - (System.nanoTime() - startNanos);
            if (remainingNanos <= 0L) {
                return getInFlightRequestCount() > 0 ? DrainOutcome.TIMED_OUT_WITH_IN_FLIGHT : DrainOutcome.COMPLETED;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(pollNanos, remainingNanos));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("[Graceful Shutdown] Adaptive drain polling interrupted: {}", e.getMessage());
                return DrainOutcome.INTERRUPTED;
            }
        }
        return DrainOutcome.COMPLETED;
    }

    private static boolean sleepQuietly(long millis) {
        if (millis <= 0L) {
            return true;
        }
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("[Graceful Shutdown] Traffic drain quiet period interrupted: {}", e.getMessage());
            return false;
        }
    }

    private static long toNonNegativeMillis(Duration duration) {
        if (duration == null || duration.isNegative()) {
            return 0L;
        }
        try {
            return Math.min(duration.toMillis(), MAX_SAFE_DRAIN_MILLIS);
        } catch (ArithmeticException ex) {
            return MAX_SAFE_DRAIN_MILLIS;
        }
    }

    private static long resolvePollIntervalMillis(Duration pollInterval) {
        return (pollInterval != null && pollInterval.toMillis() > 0) ? pollInterval.toMillis() : 100L;
    }

    /**
     * 判断是否已执行过流量排空
     *
     * @return true 若已执行排空
     */
    public boolean isDrained() {
        return drained.get();
    }

    /**
     * 重置排空状态（供测试用例或容器重置使用）
     */
    void reset() {
        this.drainCompletionLatch = new CountDownLatch(1);
        drained.set(false);
    }

    /**
     * 发布就绪探针拒绝流量事件
     */
    private void publishRefusingTraffic() {
        ApplicationEventPublisher publisher = this.eventPublisher;
        if (publisher != null) {
            try {
                AvailabilityChangeEvent.publish(publisher, this, ReadinessState.REFUSING_TRAFFIC);
                log.info("[Graceful Shutdown] Published AvailabilityChangeEvent: ReadinessState -> REFUSING_TRAFFIC");
            } catch (Exception e) {
                log.error("[Graceful Shutdown] Failed to publish AvailabilityChangeEvent: {}", e.getMessage(), e);
            }
        } else {
            log.warn("[Graceful Shutdown] ApplicationEventPublisher is null, cannot publish ReadinessState.REFUSING_TRAFFIC");
        }
    }

    @Override
    public void start() {
        this.running.set(true);
    }

    @Override
    public void stop() {
        if (this.running.compareAndSet(true, false)) {
            if (properties.isEnabled() && properties.isSmartLifecycleEnabled()) {
                log.info("[Graceful Shutdown] SmartLifecycle triggered shutdown fallback...");
                DrainResult result = drain();
                if (!result.executed()) {
                    // 若已有并发 preStop 正在排空，阻塞等待其结束再放行容器销毁
                    awaitDrainCompletion();
                }
            }
        }
    }

    private enum DrainOutcome {
        COMPLETED,
        TIMED_OUT_WITH_IN_FLIGHT,
        INTERRUPTED
    }

    @Override
    public void stop(Runnable callback) {
        try {
            stop();
        } finally {
            callback.run();
        }
    }

    @Override
    public boolean isRunning() {
        return this.running.get();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        // 返回 Integer.MAX_VALUE，确保在容器停机阶段最先执行（先于 WebServer 停止），
        // 使得排空期间 WebServer 仍可正常处理在途请求与响应 preStop 探测
        return Integer.MAX_VALUE;
    }

    private String formatDuration(Duration duration) {
        return duration != null ? duration.toString() : "0s";
    }

    /**
     * 排空结果模型契约
     */
    public record DrainResult(
            String status,
            boolean executed,
            String drainTimeout,
            String message,
            long inFlightRequestsAtStart,
            long inFlightRequestsRemaining
    ) {
        /**
         * 向后兼容四参数构造器（在途请求数默认记为 0）
         */
        public DrainResult(String status, boolean executed, String drainTimeout, String message) {
            this(status, executed, drainTimeout, message, 0L, 0L);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("status", status);
            map.put("executed", executed);
            map.put("drainTimeout", drainTimeout);
            map.put("message", message);
            map.put("inFlightRequestsAtStart", inFlightRequestsAtStart);
            map.put("inFlightRequestsRemaining", inFlightRequestsRemaining);
            return map;
        }
    }
}
