package io.github.atengk.boot.storage.cleaner;

import io.github.atengk.boot.core.autoconfigure.AsyncExecutorFactory;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import io.github.atengk.boot.storage.metrics.StorageMetricsRecorder;
import io.github.atengk.boot.storage.model.PrefixCleanupResult;
import io.github.atengk.boot.storage.model.StorageLifecycleCleanupSummary;
import io.github.atengk.boot.storage.properties.LifecycleCleanerProperties;
import io.github.atengk.boot.storage.properties.StorageProperties;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 通用可配置前缀对象 TTL 过期清理守护组件
 * 依托受管 {@link TaskScheduler} 按可配置前缀规则与对象修改时间定期扫描清理过期临时对象，
 * 具备防误删根目录硬护栏、{@link ReentrantLock} 单点防重入、可选分布式锁 SPI 协同与单规则/单驱动故障隔离能力
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Slf4j
public class StorageLifecycleCleaner implements DisposableBean {

    private static final String DEFAULT_LOCK_KEY = "ateng:storage:lifecycle-cleaner";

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
     * 构造前缀生命周期清理器（缺省创建 Spring 受管单线程调度器）
     *
     * @param properties            存储配置属性
     * @param driverFactoryProvider 存储驱动工厂提供者
     * @param defaultDriverProvider 默认存储驱动提供者
     */
    public StorageLifecycleCleaner(
            StorageProperties properties,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider) {
        this(properties, driverFactoryProvider, defaultDriverProvider, null, null);
    }

    /**
     * 构造前缀生命周期清理器（优先复用外部受管 TaskScheduler）
     *
     * @param properties            存储配置属性
     * @param driverFactoryProvider 存储驱动工厂提供者
     * @param defaultDriverProvider 默认存储驱动提供者
     * @param taskSchedulerProvider Spring 任务调度器提供者
     */
    public StorageLifecycleCleaner(
            StorageProperties properties,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider,
            ObjectProvider<TaskScheduler> taskSchedulerProvider) {
        this(properties, driverFactoryProvider, defaultDriverProvider, taskSchedulerProvider, null);
    }

    /**
     * 构造前缀生命周期清理器（支持外部 TaskScheduler 与分布式锁 SPI 扩展）
     *
     * @param properties            存储配置属性
     * @param driverFactoryProvider 存储驱动工厂提供者
     * @param defaultDriverProvider 默认存储驱动提供者
     * @param taskSchedulerProvider Spring 任务调度器提供者
     * @param lockProvider          可选的分布式锁扩展提供者
     */
    public StorageLifecycleCleaner(
            StorageProperties properties,
            ObjectProvider<StorageDriverFactory> driverFactoryProvider,
            ObjectProvider<StorageDriver> defaultDriverProvider,
            ObjectProvider<TaskScheduler> taskSchedulerProvider,
            ObjectProvider<StorageLifecycleLockProvider> lockProvider) {
        this(properties, driverFactoryProvider, defaultDriverProvider, taskSchedulerProvider, lockProvider, null);
    }

    /**
     * 构造前缀生命周期清理器（支持外部 TaskScheduler、分布式锁 SPI 与可观测指标埋点）
     */
    public StorageLifecycleCleaner(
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

        // 调度器分配前前置校验全部启用规则，确保非法前缀配置 Fail-Fast 且不泄漏后台线程资源
        validateConfiguredRules();

        TaskScheduler externalScheduler = taskSchedulerProvider != null ? taskSchedulerProvider.getIfAvailable() : null;
        if (externalScheduler != null) {
            this.taskScheduler = externalScheduler;
            this.ownedTaskScheduler = null;
        } else {
            ThreadPoolTaskScheduler fallback = AsyncExecutorFactory.createScheduledExecutor(
                    "storage-lifecycle-cleaner", 1, Duration.ofSeconds(5));
            fallback.setWaitForTasksToCompleteOnShutdown(false);
            fallback.initialize();
            this.taskScheduler = fallback;
            this.ownedTaskScheduler = fallback;
        }

        LifecycleCleanerProperties cleanerProps = resolveCleanerProperties();
        Duration configuredInterval = cleanerProps.getInterval();
        long periodSeconds = (configuredInterval != null && !configuredInterval.isNegative() && !configuredInterval.isZero())
                ? Math.max(10L, configuredInterval.toSeconds())
                : Duration.ofHours(1).toSeconds();

        Duration configuredInitialDelay = cleanerProps.getInitialDelay();
        long initialDelaySeconds = (configuredInitialDelay != null && !configuredInitialDelay.isNegative())
                ? configuredInitialDelay.toSeconds()
                : 60L;

        Instant startTime = Instant.now().plusSeconds(initialDelaySeconds);
        Duration delay = Duration.ofSeconds(periodSeconds);
        this.scheduledFuture = this.taskScheduler.scheduleWithFixedDelay(this::triggerClean, startTime, delay);
        log.info("存储前缀 TTL 生命周期清理器启动成功: rulesCount={}, initialDelay={}s, period={}s, managedScheduler={}",
                cleanerProps.getRules() != null ? cleanerProps.getRules().size() : 0,
                initialDelaySeconds,
                periodSeconds,
                externalScheduler != null ? "external" : "core-AsyncExecutorFactory");
    }

    /**
     * 手动触发一轮所有已启用前缀规则的过期对象清理扫描（使用当前系统时间）
     *
     * @return 本轮清理汇总结果
     */
    public StorageLifecycleCleanupSummary triggerClean() {
        return triggerClean(Instant.now());
    }

    /**
     * 手动触发一轮所有已启用前缀规则的过期对象清理扫描（指定基准判定时间）
     *
     * @param now 基准当前时间（为空时回退至 {@link Instant#now()}）
     * @return 本轮清理汇总结果
     */
    public StorageLifecycleCleanupSummary triggerClean(Instant now) {
        if (!runLock.tryLock()) {
            log.debug("存储前缀 TTL 生命周期清理正在执行中，跳过本次并发重入触发");
            return StorageLifecycleCleanupSummary.skipped();
        }
        try {
            Instant effectiveNow = now != null ? now : Instant.now();
            LifecycleCleanerProperties cleanerProps = resolveCleanerProperties();
            StorageLifecycleLockProvider externalLock = lockProvider != null ? lockProvider.getIfAvailable() : null;
            if (externalLock != null) {
                Duration leaseTime = (cleanerProps.getLockLeaseTime() != null
                        && !cleanerProps.getLockLeaseTime().isNegative()
                        && !cleanerProps.getLockLeaseTime().isZero())
                        ? cleanerProps.getLockLeaseTime()
                        : Duration.ofMinutes(10);
                AtomicReference<StorageLifecycleCleanupSummary> summaryRef = new AtomicReference<>();
                boolean acquired = externalLock.tryExecuteWithLock(DEFAULT_LOCK_KEY, leaseTime,
                        () -> summaryRef.set(executeAllRulesSafely(effectiveNow)));
                if (!acquired) {
                    log.debug("未获取到分布式锁 [{}]，本轮存储前缀生命周期清理跳过执行", DEFAULT_LOCK_KEY);
                    return StorageLifecycleCleanupSummary.skipped();
                }
                StorageLifecycleCleanupSummary summary = summaryRef.get();
                return summary != null ? summary : StorageLifecycleCleanupSummary.empty();
            }
            return executeAllRulesSafely(effectiveNow);
        } finally {
            if (runLock.isHeldByCurrentThread()) {
                runLock.unlock();
            }
        }
    }

    private LifecycleCleanerProperties resolveCleanerProperties() {
        if (properties != null && properties.getLifecycleCleaner() != null) {
            return properties.getLifecycleCleaner();
        }
        return new LifecycleCleanerProperties();
    }

    private void validateConfiguredRules() {
        LifecycleCleanerProperties cleanerProps = resolveCleanerProperties();
        List<LifecycleCleanerProperties.PrefixRule> rules = cleanerProps.getRules();
        if (rules == null || rules.isEmpty()) {
            return;
        }
        for (LifecycleCleanerProperties.PrefixRule rule : rules) {
            if (rule == null || !rule.isEnabled()) {
                continue;
            }
            try {
                validateRule(rule);
            } catch (StorageException ex) {
                if (cleanerProps.isFailFastOnInvalidRule()) {
                    throw ex;
                }
                log.error("检测到非法生命周期清理规则并已跳过（failFastOnInvalidRule=false）: rule={}, prefix={}, cause={}",
                        rule.getName(), rule.getPrefix(), ex.getMessage());
            }
        }
    }

    private String validateRule(LifecycleCleanerProperties.PrefixRule rule) {
        String safePrefix = StorageSecurityUtil.validateLifecyclePrefix(rule.getPrefix());
        Duration maxAge = rule.getMaxAge();
        if (maxAge == null || maxAge.isNegative() || maxAge.isZero()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                    "生命周期清理规则 maxAge 必须大于 0: prefix=" + rule.getPrefix());
        }
        if (rule.getBatchSize() != null && rule.getBatchSize() <= 0) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                    "生命周期清理规则 batchSize 必须大于 0: prefix=" + rule.getPrefix());
        }
        return safePrefix;
    }

    private StorageLifecycleCleanupSummary executeAllRulesSafely(Instant now) {
        LifecycleCleanerProperties cleanerProps = resolveCleanerProperties();
        List<LifecycleCleanerProperties.PrefixRule> rules = cleanerProps.getRules();
        if (rules == null || rules.isEmpty()) {
            return StorageLifecycleCleanupSummary.empty();
        }

        List<PrefixCleanupResult> results = new ArrayList<>();
        long totalScanned = 0;
        long totalExpired = 0;
        long totalDeleted = 0;
        long totalFailed = 0;
        long totalPrunedDirectories = 0;

        for (LifecycleCleanerProperties.PrefixRule rule : rules) {
            if (rule == null || !rule.isEnabled()) {
                continue;
            }
            String safePrefix;
            try {
                safePrefix = validateRule(rule);
            } catch (StorageException ex) {
                log.error("生命周期清理规则安全校验未通过，已阻断跳过本条规则: rule={}, prefix={}, cause={}",
                        rule.getName(), rule.getPrefix(), ex.getMessage());
                continue;
            }

            int batchSize = rule.getBatchSize() != null
                    ? rule.getBatchSize()
                    : cleanerProps.getDefaultBatchSize();
            int maxDeletePerRun = rule.getMaxDeletePerRun() != null
                    ? rule.getMaxDeletePerRun()
                    : cleanerProps.getMaxDeletePerRun();
            boolean pruneEmptyDirs = rule.getPruneEmptyDirectories() != null
                    ? rule.getPruneEmptyDirectories()
                    : cleanerProps.isPruneEmptyDirectories();

            Map<String, StorageDriver> targets = resolveTargetDrivers(rule);
            if (targets.isEmpty()) {
                log.debug("生命周期清理规则未解析到可用存储驱动，跳过执行: rule={}, source={}, prefix={}",
                        rule.getName(), rule.getSource(), safePrefix);
                continue;
            }

            for (Map.Entry<String, StorageDriver> entry : targets.entrySet()) {
                String sourceKey = entry.getKey();
                StorageDriver driver = entry.getValue();
                if (driver == null) {
                    continue;
                }
                try {
                    PrefixCleanupResult rawResult = driver.cleanExpiredObjects(
                            safePrefix, rule.getMaxAge(), batchSize, maxDeletePerRun, pruneEmptyDirs, now);
                    PrefixCleanupResult result = rawResult.toBuilder().source(sourceKey).build();
                    results.add(result);
                    totalScanned += result.getScannedCount();
                    totalExpired += result.getExpiredCount();
                    totalDeleted += result.getDeletedCount();
                    totalFailed += result.getFailedCount();
                    totalPrunedDirectories += result.getPrunedDirectoryCount();

                    if (result.getExpiredCount() > 0 || result.getFailedCount() > 0 || result.getPrunedDirectoryCount() > 0) {
                        log.info("存储源 [{}] 生命周期清理完成: rule={}, prefix={}, scanned={}, expired={}, deleted={}, failed={}, prunedDirs={}, truncated={}, elapsedMs={}",
                                sourceKey,
                                rule.getName() != null ? rule.getName() : "-",
                                result.getPrefix(),
                                result.getScannedCount(),
                                result.getExpiredCount(),
                                result.getDeletedCount(),
                                result.getFailedCount(),
                                result.getPrunedDirectoryCount(),
                                result.isTruncated(),
                                result.getElapsedMillis());
                    }
                } catch (Exception e) {
                    totalFailed++;
                    log.warn("存储源 [{}] 前缀 [{}] 生命周期清理异常，已隔离继续后续任务: {}",
                            sourceKey, safePrefix, e.getMessage());
                }
            }
        }

        if (totalDeleted > 0) {
            metricsRecorder.recordCleanup("lifecycle", "deleted", totalDeleted);
        }
        if (totalFailed > 0) {
            metricsRecorder.recordCleanup("lifecycle", "failed", totalFailed);
        }

        return StorageLifecycleCleanupSummary.builder()
                .skipped(false)
                .totalScanned(totalScanned)
                .totalExpired(totalExpired)
                .totalDeleted(totalDeleted)
                .totalFailed(totalFailed)
                .totalPrunedDirectories(totalPrunedDirectories)
                .results(Collections.unmodifiableList(results))
                .build();
    }

    private Map<String, StorageDriver> resolveTargetDrivers(LifecycleCleanerProperties.PrefixRule rule) {
        StorageDriverFactory factory = driverFactoryProvider != null ? driverFactoryProvider.getIfAvailable() : null;
        StorageDriver defaultDriver = defaultDriverProvider != null ? defaultDriverProvider.getIfAvailable() : null;
        String targetSource = rule.getSource();

        if (targetSource != null && !targetSource.isBlank()) {
            String trimmedSource = targetSource.trim();
            if (factory != null) {
                try {
                    return Map.of(trimmedSource, factory.getDriver(trimmedSource));
                } catch (Exception e) {
                    log.warn("生命周期清理规则指定的存储源 [{}] 不可用或未注册，跳过执行: prefix={}, cause={}",
                            trimmedSource, rule.getPrefix(), e.getMessage());
                    return Collections.emptyMap();
                }
            }
            if (defaultDriver != null
                    && ("primary".equalsIgnoreCase(trimmedSource) || "default".equalsIgnoreCase(trimmedSource))) {
                return Map.of(trimmedSource, defaultDriver);
            }
            log.warn("生命周期清理规则指定的存储源 [{}] 找不到对应驱动工厂，跳过执行: prefix={}",
                    trimmedSource, rule.getPrefix());
            return Collections.emptyMap();
        }

        if (factory != null && !factory.getAllDrivers().isEmpty()) {
            return new LinkedHashMap<>(factory.getAllDrivers());
        }
        if (defaultDriver != null) {
            return Map.of("default", defaultDriver);
        }
        return Collections.emptyMap();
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
