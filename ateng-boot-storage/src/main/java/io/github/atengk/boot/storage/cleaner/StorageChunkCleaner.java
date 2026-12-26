package io.github.atengk.boot.storage.cleaner;

import io.github.atengk.boot.core.autoconfigure.AsyncExecutorFactory;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.metrics.StorageMetricsRecorder;
import io.github.atengk.boot.storage.properties.StorageProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 孤儿分片碎片生命周期治理受管守护组件
 * <p>
 * 依托 Core 受管调度器周期性扫描并清理 Local 驱动 {@code .chunks} 目录超时碎片（含孤儿 {@code .meta/}）
 * 与 S3 未决 Multipart 会话，具备 {@link ReentrantLock} 单点防重入、可选分布式锁 SPI 协同与指标埋点。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
@Slf4j
public class StorageChunkCleaner implements DisposableBean {

    private static final String DEFAULT_LOCK_KEY = "ateng:storage:chunk-cleaner";
    private static final Duration DEFAULT_LOCK_LEASE_TIME = Duration.ofMinutes(10);

    private final StorageProperties properties;
    private final ObjectProvider<StorageDriverFactory> driverFactoryProvider;
    private final ObjectProvider<StorageDriver> defaultDriverProvider;
    private final ObjectProvider<StorageLifecycleLockProvider> lockProvider;
    private final StorageMetricsRecorder metricsRecorder;
    private final TaskScheduler taskScheduler;
    private final ThreadPoolTaskScheduler ownedTaskScheduler;
    private final ScheduledFuture<?> scheduledFuture;
    private final ReentrantLock runLock = new ReentrantLock();

    /**
     * 构造孤儿分片清理器（缺省复用 Core 受管单线程调度器）
     */
    public StorageChunkCleaner(
            StorageProperties properties,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider) {
        this(properties, driverFactoryProvider, defaultDriverProvider, null, null, null);
    }

    /**
     * 构造孤儿分片清理器（优先复用外部受管 TaskScheduler）
     */
    public StorageChunkCleaner(
            StorageProperties properties,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider,
            ObjectProvider<TaskScheduler> taskSchedulerProvider) {
        this(properties, driverFactoryProvider, defaultDriverProvider, taskSchedulerProvider, null, null);
    }

    /**
     * 构造完整孤儿分片清理器（支持外部 TaskScheduler、分布式锁 SPI 与低基数可观测指标）
     */
    public StorageChunkCleaner(
            StorageProperties properties,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider,
            ObjectProvider<TaskScheduler> taskSchedulerProvider,
            ObjectProvider<StorageLifecycleLockProvider> lockProvider,
            ObjectProvider<StorageMetricsRecorder> metricsRecorderProvider) {
        this.properties = properties;
        this.driverFactoryProvider = driverFactoryProvider;
        this.defaultDriverProvider = defaultDriverProvider;
        this.lockProvider = lockProvider;
        this.metricsRecorder = metricsRecorderProvider != null
                ? metricsRecorderProvider.getIfAvailable(() -> StorageMetricsRecorder.NOOP)
                : StorageMetricsRecorder.NOOP;

        TaskScheduler externalScheduler = taskSchedulerProvider != null ? taskSchedulerProvider.getIfAvailable() : null;
        if (externalScheduler != null) {
            this.taskScheduler = externalScheduler;
            this.ownedTaskScheduler = null;
        } else {
            ThreadPoolTaskScheduler fallback = AsyncExecutorFactory.createScheduledExecutor(
                    "storage-chunk-cleaner", 1, Duration.ofSeconds(5));
            fallback.setWaitForTasksToCompleteOnShutdown(false);
            fallback.initialize();
            this.taskScheduler = fallback;
            this.ownedTaskScheduler = fallback;
        }

        Duration interval = (properties != null && properties.getChunkCleaner() != null && properties.getChunkCleaner().getInterval() != null)
                ? properties.getChunkCleaner().getInterval()
                : Duration.ofHours(2);

        long initialDelaySeconds = Math.max(10, Math.min(300, interval.toSeconds()));
        long periodSeconds = Math.max(60, interval.toSeconds());

        Instant startTime = Instant.now().plusSeconds(initialDelaySeconds);
        Duration delay = Duration.ofSeconds(periodSeconds);
        this.scheduledFuture = this.taskScheduler.scheduleWithFixedDelay(this::cleanAllSafely, startTime, delay);
        log.info("存储孤儿分片定时清理器启动成功: initialDelay={}s, period={}s, managedScheduler={}",
                initialDelaySeconds, periodSeconds, externalScheduler != null ? "external" : "core-AsyncExecutorFactory");
    }

    /**
     * 手动触发一次针对所有已注册存储源的孤儿分片清理扫描
     *
     * @return 本次扫描清理的孤儿分片会话总数
     */
    public int triggerClean() {
        return cleanAllSafely();
    }

    /**
     * 安全执行所有存储源的超时分片碎片清理（具备 ReentrantLock 单点防重入与可选分布式锁协同）
     */
    private int cleanAllSafely() {
        if (!runLock.tryLock()) {
            log.debug("存储孤儿分片定时清理正在执行中，跳过本次并发重入触发");
            return 0;
        }
        try {
            StorageLifecycleLockProvider externalLock = lockProvider != null ? lockProvider.getIfAvailable() : null;
            if (externalLock != null) {
                Duration leaseTime = (properties != null && properties.getChunkCleaner() != null
                        && properties.getChunkCleaner().getLockLeaseTime() != null
                        && !properties.getChunkCleaner().getLockLeaseTime().isNegative()
                        && !properties.getChunkCleaner().getLockLeaseTime().isZero())
                        ? properties.getChunkCleaner().getLockLeaseTime()
                        : DEFAULT_LOCK_LEASE_TIME;
                AtomicInteger cleanedRef = new AtomicInteger(0);
                boolean acquired = externalLock.tryExecuteWithLock(DEFAULT_LOCK_KEY, leaseTime,
                        () -> cleanedRef.set(executeCleanAcrossDrivers()));
                if (!acquired) {
                    log.debug("未获取到分布式锁 [{}]，本轮孤儿分片清理跳过执行", DEFAULT_LOCK_KEY);
                    return 0;
                }
                return cleanedRef.get();
            }
            return executeCleanAcrossDrivers();
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError err) {
                throw err;
            }
            metricsRecorder.recordCleanup("chunk", "failed", 1L);
            log.warn("执行后台孤儿分片碎片定时清理异常: {}", t.getMessage());
            return 0;
        } finally {
            if (runLock.isHeldByCurrentThread()) {
                runLock.unlock();
            }
        }
    }

    private int executeCleanAcrossDrivers() {
        int totalCleaned = 0;
        long totalFailed = 0;
        Duration maxAge = (properties != null && properties.getChunkCleaner() != null && properties.getChunkCleaner().getMaxAge() != null)
                ? properties.getChunkCleaner().getMaxAge()
                : Duration.ofHours(24);

        StorageDriverFactory factory = driverFactoryProvider != null ? driverFactoryProvider.getIfAvailable() : null;
        if (factory != null && !factory.getAllDrivers().isEmpty()) {
            for (Map.Entry<String, StorageDriver> entry : factory.getAllDrivers().entrySet()) {
                try {
                    int cleaned = entry.getValue().cleanExpiredChunkSessions(maxAge);
                    totalCleaned += cleaned;
                    if (cleaned > 0) {
                        log.info("存储源 [{}] 清理超时孤儿分片会话完成: cleanedCount={}", entry.getKey(), cleaned);
                    }
                } catch (Exception e) {
                    totalFailed++;
                    log.warn("存储源 [{}] 清理孤儿分片会话异常: {}", entry.getKey(), e.getMessage());
                }
            }
        } else if (defaultDriverProvider != null) {
            StorageDriver defaultDriver = defaultDriverProvider.getIfAvailable();
            if (defaultDriver != null) {
                try {
                    int cleaned = defaultDriver.cleanExpiredChunkSessions(maxAge);
                    totalCleaned += cleaned;
                    if (cleaned > 0) {
                        log.info("默认存储驱动清理超时孤儿分片会话完成: cleanedCount={}", cleaned);
                    }
                } catch (Exception e) {
                    totalFailed++;
                    log.warn("默认存储驱动清理孤儿分片会话异常: {}", e.getMessage());
                }
            }
        }

        if (totalCleaned > 0) {
            metricsRecorder.recordCleanup("chunk", "deleted", totalCleaned);
        }
        if (totalFailed > 0) {
            metricsRecorder.recordCleanup("chunk", "failed", totalFailed);
        }
        return totalCleaned;
    }

    @Override
    public void destroy() {
        if (this.scheduledFuture != null) {
            this.scheduledFuture.cancel(false);
        }
        if (this.ownedTaskScheduler != null) {
            this.ownedTaskScheduler.shutdown();
        }
    }
}
