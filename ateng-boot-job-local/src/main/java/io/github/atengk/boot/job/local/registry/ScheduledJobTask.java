package io.github.atengk.boot.job.local.registry;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.helper.FatalExceptionClassifier;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.RetryUtil;
import io.github.atengk.boot.core.util.RetryUtil.RetryConfig;
import io.github.atengk.boot.job.local.enums.ClusterLockFailurePolicy;
import io.github.atengk.boot.job.local.enums.DiscardReason;
import io.github.atengk.boot.job.local.enums.JobStatus;
import io.github.atengk.boot.job.local.enums.JobTenantMode;
import io.github.atengk.boot.job.local.enums.OverlappingStrategy;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.event.JobClusterLockErrorEvent;
import io.github.atengk.boot.job.local.event.JobClusterLockRenewFailedEvent;
import io.github.atengk.boot.job.local.event.JobDiscardedEvent;
import io.github.atengk.boot.job.local.event.JobFailedEvent;
import io.github.atengk.boot.job.local.event.JobSlowEvent;
import io.github.atengk.boot.job.local.event.JobStartingEvent;
import io.github.atengk.boot.job.local.event.JobSuccessEvent;
import io.github.atengk.boot.job.local.event.JobTimeoutEvent;
import io.github.atengk.boot.job.local.exception.JobTimeoutException;
import io.github.atengk.boot.job.local.fallback.LocalJobTimeoutFallbackHandler;
import io.github.atengk.boot.job.local.handler.JobHandler;
import io.github.atengk.boot.job.local.interceptor.LocalJobInterceptor;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobLockHandle;
import io.github.atengk.boot.job.local.model.JobContext;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.model.JobExecutionRecord;
import io.github.atengk.boot.job.local.model.JobInfo;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.storage.JobLogStorageProvider;
import io.github.atengk.boot.job.local.tenant.DefaultTenantProvider;
import io.github.atengk.boot.job.local.tenant.TenantProvider;
import io.github.atengk.boot.job.local.util.JobIdentitySupport;
import lombok.Getter;
import lombok.Setter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.scheduling.support.PeriodicTrigger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * 受管定时任务运行时封装包装器
 *
 * @author Ateng
 * @since 2026-10-25
 */
public class ScheduledJobTask implements Runnable {

    private static final Logger log = LoggerFactory.getLogger(ScheduledJobTask.class);

    public static final String CANCEL_REASON_MANUAL_INTERRUPT = "MANUAL_INTERRUPT";
    public static final String CANCEL_REASON_SHUTDOWN = "SHUTDOWN";
    public static final String CANCEL_REASON_TIMEOUT = "TIMEOUT";
    public static final String CANCEL_REASON_LOCK_RENEW_FAILED = "LOCK_RENEW_FAILED";
    public static final String CANCEL_REASON_OVERLAPPING_INTERRUPT = "OVERLAPPING_INTERRUPT";

    private final ReentrantLock lock = new ReentrantLock();
    /**
     * 当前正在执行的全部活跃执行句柄集合（支持 CONCURRENT、并行 ITERATE 与重试退避线程的并发追踪与精准中断）
     */
    private final Set<ExecutionHandle> activeHandles = ConcurrentHashMap.newKeySet();

    @Getter
    private final JobDefinition definition;

    @Getter
    private final JobHandler handler;

    private final ThreadPoolTaskScheduler taskScheduler;
    private final AsyncTaskExecutor workerExecutor;
    private final JobLogStorageProvider logStorageProvider;
    private final JobClusterLockProvider clusterLockProvider;
    private final ApplicationEventPublisher eventPublisher;
    private final TenantProvider tenantProvider;
    private final JobLocalProperties properties;
    private final Supplier<List<LocalJobInterceptor>> interceptorsProvider;
    private final Supplier<LocalJobTimeoutFallbackHandler> timeoutFallbackHandlerProvider;
    private final AtomicLong lastLogCleanupEpochMs;
    private final String nodeId;
    private final Clock clock;
    private final AtomicLong scheduleGeneration = new AtomicLong(0L);
    private final AtomicBoolean pendingDiscardDispatch = new AtomicBoolean(false);
    private final AtomicInteger activeExecutions = new AtomicInteger(0);

    @Getter
    @Setter
    private volatile JobStatus status;

    @Getter
    @Setter
    private volatile ScheduledFuture<?> scheduledFuture;

    @Getter
    @Setter
    private volatile Trigger trigger;

    @Getter
    private volatile Instant lastExecutionTime;

    @Getter
    private volatile Long lastDurationMs;

    @Getter
    private volatile String lastStatus;

    @Getter
    private volatile String lastResultMsg;

    @Getter
    private volatile String lastTraceId;

    public ScheduledJobTask(JobDefinition definition, JobHandler handler) {
        this(definition, handler, null, null, null, null, null);
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler, ThreadPoolTaskScheduler taskScheduler) {
        this(definition, handler, taskScheduler, null, null, null, null);
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler,
                            ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor) {
        this(definition, handler, taskScheduler, workerExecutor, null, null, null);
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler,
                            ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobLogStorageProvider logStorageProvider) {
        this(definition, handler, taskScheduler, workerExecutor, logStorageProvider, null, null);
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler,
                            ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider) {
        this(definition, handler, taskScheduler, workerExecutor, logStorageProvider, clusterLockProvider, null);
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler,
                            ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            ApplicationEventPublisher eventPublisher) {
        this(definition, handler, taskScheduler, workerExecutor, logStorageProvider, clusterLockProvider, eventPublisher, null);
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler,
                            ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            ApplicationEventPublisher eventPublisher,
                            TenantProvider tenantProvider) {
        this(definition, handler, taskScheduler, workerExecutor, logStorageProvider, clusterLockProvider,
                eventPublisher, tenantProvider, null);
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler,
                            ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            ApplicationEventPublisher eventPublisher,
                            TenantProvider tenantProvider,
                            JobLocalProperties properties) {
        this(definition, handler, taskScheduler, workerExecutor, logStorageProvider, clusterLockProvider,
                eventPublisher, tenantProvider, properties, Collections.emptyList(), null);
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler,
                            ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            ApplicationEventPublisher eventPublisher,
                            TenantProvider tenantProvider,
                            JobLocalProperties properties,
                            List<LocalJobInterceptor> interceptors,
                            LocalJobTimeoutFallbackHandler timeoutFallbackHandler) {
        this(definition, handler, taskScheduler, workerExecutor, logStorageProvider, clusterLockProvider,
                eventPublisher, tenantProvider, properties,
                () -> LocalJobRegistry.normalizeInterceptors(interceptors),
                () -> timeoutFallbackHandler);
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler,
                            ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            ApplicationEventPublisher eventPublisher,
                            TenantProvider tenantProvider,
                            JobLocalProperties properties,
                            Supplier<List<LocalJobInterceptor>> interceptorsProvider,
                            Supplier<LocalJobTimeoutFallbackHandler> timeoutFallbackHandlerProvider) {
        this(definition, handler, taskScheduler, workerExecutor, logStorageProvider, clusterLockProvider,
                eventPublisher, tenantProvider, properties, interceptorsProvider, timeoutFallbackHandlerProvider,
                new AtomicLong(0L));
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler,
                            ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            ApplicationEventPublisher eventPublisher,
                            TenantProvider tenantProvider,
                            JobLocalProperties properties,
                            Supplier<List<LocalJobInterceptor>> interceptorsProvider,
                            Supplier<LocalJobTimeoutFallbackHandler> timeoutFallbackHandlerProvider,
                            AtomicLong lastLogCleanupEpochMs) {
        this(definition, handler, taskScheduler, workerExecutor, logStorageProvider, clusterLockProvider,
                eventPublisher, tenantProvider, properties, interceptorsProvider, timeoutFallbackHandlerProvider,
                lastLogCleanupEpochMs, null, null);
    }

    public ScheduledJobTask(JobDefinition definition, JobHandler handler,
                            ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            ApplicationEventPublisher eventPublisher,
                            TenantProvider tenantProvider,
                            JobLocalProperties properties,
                            Supplier<List<LocalJobInterceptor>> interceptorsProvider,
                            Supplier<LocalJobTimeoutFallbackHandler> timeoutFallbackHandlerProvider,
                            AtomicLong lastLogCleanupEpochMs,
                            String nodeId,
                            Clock clock) {
        this.definition = definition;
        this.handler = handler;
        this.taskScheduler = taskScheduler;
        this.workerExecutor = workerExecutor;
        this.logStorageProvider = logStorageProvider;
        this.clusterLockProvider = clusterLockProvider;
        this.eventPublisher = eventPublisher;
        this.tenantProvider = tenantProvider != null ? tenantProvider : new DefaultTenantProvider();
        this.properties = properties;
        this.interceptorsProvider = interceptorsProvider;
        this.timeoutFallbackHandlerProvider = timeoutFallbackHandlerProvider;
        this.lastLogCleanupEpochMs = lastLogCleanupEpochMs != null ? lastLogCleanupEpochMs : new AtomicLong(0L);
        this.nodeId = (nodeId != null && !nodeId.isBlank()) ? nodeId.trim() : JobIdentitySupport.resolveNodeId(properties);
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.status = definition.getStatus() != null ? definition.getStatus()
                : (definition.isEnabled() ? JobStatus.RUNNING : JobStatus.PAUSED);
        ZoneId globalZone = properties != null && properties.getZone() != null && !properties.getZone().isBlank()
                ? JobIdentitySupport.resolveZoneId(null, properties.getZone())
                : null;
        this.trigger = buildTrigger(definition, globalZone);
    }

    private List<LocalJobInterceptor> getEffectiveInterceptors() {
        List<LocalJobInterceptor> resolved = interceptorsProvider != null ? interceptorsProvider.get() : Collections.emptyList();
        return resolved != null ? resolved : Collections.emptyList();
    }

    /**
     * 判断当前任务是否有正在运行中的执行实例
     *
     * @return true 表示存在活跃执行
     */
    public boolean isExecuting() {
        return activeExecutions.get() > 0;
    }

    /**
     * 获取当前任务正在并发执行的活跃 Worker 实例数
     *
     * @return 活跃并发数
     */
    public int getActiveCount() {
        return activeExecutions.get();
    }

    public long nextScheduleGeneration() {
        return scheduleGeneration.incrementAndGet();
    }

    public long getScheduleGeneration() {
        return scheduleGeneration.get();
    }

    /**
     * 对当前任务全部活跃执行实例发出协作式取消信号，并按需在执行级锁保护下安全投递线程中断
     *
     * @param reason           取消原因标识
     * @param interruptThreads 是否向活跃工作线程发送 {@link Thread#interrupt()}
     * @return 实际收到取消信号的活跃执行实例数量
     */
    public int cancelActiveExecutions(String reason, boolean interruptThreads) {
        return cancelActiveExecutionsExcept(null, reason, interruptThreads);
    }

    private int cancelActiveExecutionsExcept(ExecutionHandle excluded, String reason, boolean interruptThreads) {
        int cancelledCount = 0;
        for (ExecutionHandle handle : activeHandles) {
            if (handle == excluded) {
                continue;
            }
            if (handle.cancel(reason, interruptThreads)) {
                cancelledCount++;
            }
        }
        return cancelledCount;
    }

    /**
     * 触发定时周期执行（存在受管 Worker 池时非阻塞分发至 Worker 池，避免长任务占满调度池）
     */
    @Override
    public void run() {
        if (status != JobStatus.RUNNING) {
            log.debug("Job [{}] is currently paused or stopped, skipping scheduled execution", definition.getJobName());
            return;
        }
        TriggerType triggerType = TriggerType.CRON.equals(definition.getTriggerType()) ? TriggerType.CRON
                : (definition.getFixedRate() != null ? TriggerType.FIXED_RATE : TriggerType.FIXED_DELAY);
        if (workerExecutor != null) {
            dispatchScheduledAsync(triggerType, null);
            return;
        }
        runScheduledSynchronously(triggerType);
    }

    /**
     * 执行单轮 FIXED_DELAY 周期任务并在完成后触发回调预约下一次执行
     *
     * @param expectedGeneration 调度代际号（用于与 pause/remove/update 并发隔离）
     * @param onComplete         本轮完成后触发的预约回调
     */
    public void runFixedDelayCycle(long expectedGeneration, Runnable onComplete) {
        if (status != JobStatus.RUNNING || scheduleGeneration.get() != expectedGeneration) {
            log.debug("Job [{}] FIXED_DELAY cycle skipped (status={}, expectedGen={}, actualGen={})",
                    definition.getJobName(), status, expectedGeneration, scheduleGeneration.get());
            return;
        }
        if (workerExecutor != null) {
            dispatchScheduledAsync(TriggerType.FIXED_DELAY, onComplete);
            return;
        }
        try {
            runScheduledSynchronously(TriggerType.FIXED_DELAY);
        } finally {
            if (onComplete != null) {
                onComplete.run();
            }
        }
    }

    private void runScheduledSynchronously(TriggerType triggerType) {
        try {
            executeInternal(triggerType, Collections.emptyMap(), true, false);
        } catch (JobTimeoutException ex) {
            log.warn("Job [{}] scheduled execution timed out: {}", definition.getJobName(), ex.getMessage());
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            log.error("Job [{}] scheduled execution failed: {}", definition.getJobName(), ex.getMessage(), ex);
        }
    }

    private void dispatchScheduledAsync(TriggerType triggerType, Runnable onComplete) {
        OverlappingStrategy strategy = definition.getStrategy() != null ? definition.getStrategy() : OverlappingStrategy.DISCARD;
        final boolean claimedPending = (strategy == OverlappingStrategy.DISCARD);
        if (claimedPending) {
            if (lock.isLocked() || !pendingDiscardDispatch.compareAndSet(false, true)) {
                try {
                    recordImmediateScheduledDiscard(triggerType);
                } finally {
                    invokeOnCompleteSafely(onComplete);
                }
                return;
            }
        }
        ExecutionHandle preRegisteredHandle = new ExecutionHandle();
        activeHandles.add(preRegisteredHandle);
        activeExecutions.incrementAndGet();
        Runnable rawWorkerTask = () -> {
            try {
                executeInternal(triggerType, Collections.emptyMap(), false, true, preRegisteredHandle);
            } catch (JobTimeoutException ex) {
                log.warn("Job [{}] scheduled execution timed out: {}", definition.getJobName(), ex.getMessage());
            } catch (Throwable ex) {
                rethrowIfFatalError(ex);
                log.error("Job [{}] scheduled execution failed: {}", definition.getJobName(), ex.getMessage(), ex);
            } finally {
                if (claimedPending) {
                    pendingDiscardDispatch.set(false);
                }
                invokeOnCompleteSafely(onComplete);
            }
        };
        try {
            workerExecutor.execute(AsyncContext.wrap(rawWorkerTask));
        } catch (Throwable submitEx) {
            rethrowIfFatalError(submitEx);
            if (claimedPending) {
                pendingDiscardDispatch.set(false);
            }
            preRegisteredHandle.markFinished();
            activeHandles.remove(preRegisteredHandle);
            activeExecutions.decrementAndGet();
            log.error("Failed to dispatch scheduled job [{}] onto workerExecutor (pool saturated): {}",
                    definition.getJobName(), submitEx.getMessage(), submitEx);
            recordWorkerPoolSaturatedDiscard(triggerType, submitEx);
            // 饱和拒单时严禁对 FIXED_DELAY 立即续挂引发雪崩；若配置了调度器则施加退避冷却后再预约下一周期
            if (onComplete != null && taskScheduler != null) {
                Duration backoff = resolveSaturationBackoffDelay();
                try {
                    taskScheduler.schedule(() -> invokeOnCompleteSafely(onComplete), Instant.now().plus(backoff));
                } catch (Throwable scheduleEx) {
                    rethrowIfFatalError(scheduleEx);
                    log.warn("Failed to schedule saturation backoff reschedule for job [{}]: {}",
                            definition.getJobName(), scheduleEx.getMessage());
                }
            }
        }
    }

    private Duration resolveSaturationBackoffDelay() {
        Duration fixedDelay = definition.getFixedDelay();
        Duration floor = Duration.ofSeconds(1);
        if (fixedDelay != null && !fixedDelay.isNegative() && fixedDelay.compareTo(floor) > 0) {
            return fixedDelay;
        }
        return floor;
    }

    private void invokeOnCompleteSafely(Runnable onComplete) {
        if (onComplete == null) {
            return;
        }
        try {
            onComplete.run();
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            log.warn("Post-execution callback failed for job [{}]: {}", definition.getJobName(), ex.getMessage(), ex);
        }
    }

    private void recordWorkerPoolSaturatedDiscard(TriggerType triggerType, Throwable submitEx) {
        String jobName = definition.getJobName();
        String traceId = IdUtil.fastSimpleUUID();
        String previousTraceId = MDC.get("traceId");
        MDC.put("traceId", traceId);
        try {
            String msg = "Skipped: worker pool saturated (" + (submitEx.getMessage() != null ? submitEx.getMessage() : submitEx.getClass().getSimpleName()) + ")";
            this.lastStatus = "DISCARDED";
            this.lastResultMsg = msg;
            Instant now = clock.instant();
            saveExecutionRecord(traceId, resolveRecordTenantId(null), triggerType, now, now, 0L, "DISCARDED",
                    msg, submitEx.getMessage(), getStackTraceString(submitEx), 0, Collections.emptyList());
            publishEvent(new JobDiscardedEvent(this, jobName, triggerType, traceId,
                    DiscardReason.WORKER_POOL_SATURATED, msg));
        } finally {
            if (previousTraceId != null) {
                MDC.put("traceId", previousTraceId);
            } else {
                MDC.remove("traceId");
            }
        }
    }

    private void recordImmediateScheduledDiscard(TriggerType triggerType) {
        String jobName = definition.getJobName();
        String traceId = IdUtil.fastSimpleUUID();
        String previousTraceId = MDC.get("traceId");
        MDC.put("traceId", traceId);
        try {
            log.info("Job [{}] execution skipped due to overlapping DISCARD policy (previous execution is still running)", jobName);
            this.lastStatus = "DISCARDED";
            this.lastResultMsg = "Skipped due to overlapping DISCARD policy";
            Instant now = clock.instant();
            saveExecutionRecord(traceId, resolveRecordTenantId(null), triggerType, now, now, 0L, "DISCARDED",
                    "Skipped due to overlapping DISCARD policy", null, null, 0, Collections.emptyList());
            publishEvent(new JobDiscardedEvent(this, jobName, triggerType, traceId,
                    DiscardReason.OVERLAPPING_DISCARD, "Skipped due to overlapping DISCARD policy"));
        } finally {
            if (previousTraceId != null) {
                MDC.put("traceId", previousTraceId);
            } else {
                MDC.remove("traceId");
            }
        }
    }

    /**
     * 手动触发执行一次
     *
     * @param params 业务自定义入参
     * @return 执行产物结果
     */
    public JobResult triggerOnce(Map<String, Object> params) {
        return executeInternal(TriggerType.MANUAL, params, true, false);
    }

    /**
     * 异步手动触发执行一次（透传调用方四维上下文至受管 Worker 池；满队时同步抛出拒绝异常）
     *
     * @param params 业务自定义入参
     * @return 异步结果 Future
     */
    public CompletableFuture<JobResult> triggerOnceAsync(Map<String, Object> params) {
        Map<String, Object> safeParams = params != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(params))
                : Collections.emptyMap();
        if (workerExecutor == null) {
            try {
                return CompletableFuture.completedFuture(executeInternal(TriggerType.MANUAL, safeParams, true, false));
            } catch (Throwable ex) {
                rethrowIfFatalError(ex);
                CompletableFuture<JobResult> failed = new CompletableFuture<>();
                failed.completeExceptionally(ex);
                return failed;
            }
        }
        CompletableFuture<JobResult> future = new CompletableFuture<>();
        // 先于 activeExecutions 递增预注册 ExecutionHandle，保证任何观测到 isExecuting()==true 的调用方都能确定性命中 interrupt()
        ExecutionHandle preRegisteredHandle = new ExecutionHandle();
        activeHandles.add(preRegisteredHandle);
        activeExecutions.incrementAndGet();
        Runnable rawWorkerTask = () -> {
            try {
                JobResult result = executeInternal(TriggerType.MANUAL, safeParams, false, true, preRegisteredHandle);
                future.complete(result);
            } catch (Throwable ex) {
                rethrowIfFatalError(ex);
                future.completeExceptionally(ex);
            }
        };
        try {
            workerExecutor.execute(AsyncContext.wrap(rawWorkerTask));
        } catch (Throwable submitEx) {
            preRegisteredHandle.markFinished();
            activeHandles.remove(preRegisteredHandle);
            activeExecutions.decrementAndGet();
            throw submitEx;
        }
        return future;
    }

    /**
     * 执行任务核心管道（集成四阶并发重叠策略、MDC 链路追踪与全上下文透传防御）
     */
    protected JobResult executeInternal(TriggerType triggerType, Map<String, Object> runtimeParams) {
        return executeInternal(triggerType, runtimeParams, true, false, null);
    }

    protected JobResult executeInternal(TriggerType triggerType, Map<String, Object> runtimeParams,
                                        boolean allowNestedWorker, boolean alreadyCounted) {
        return executeInternal(triggerType, runtimeParams, allowNestedWorker, alreadyCounted, null);
    }

    private JobResult executeInternal(TriggerType triggerType, Map<String, Object> runtimeParams,
                                      boolean allowNestedWorker, boolean alreadyCounted,
                                      ExecutionHandle preRegisteredHandle) {
        ExecutionHandle currentHandle = preRegisteredHandle != null ? preRegisteredHandle : new ExecutionHandle();
        if (preRegisteredHandle == null) {
            activeHandles.add(currentHandle);
        }
        if (!alreadyCounted) {
            activeExecutions.incrementAndGet();
        }

        // 1. 抓取调用方当前线程上下文现场
        String previousTraceId = MDC.get("traceId");
        String previousUser = UserContextHolder.getExplicit();
        TenantContextHolder.TenantSnapshot previousTenant = TenantContextHolder.capturePrevious();

        try {
            OverlappingStrategy strategy = definition.getStrategy() != null ? definition.getStrategy() : OverlappingStrategy.DISCARD;
            String jobName = definition.getJobName();
            Map<String, Object> params = resolveEffectiveParams(runtimeParams);

            // 2. 生成无锁 32 位 UUID 注入 MDC，按安全开关受控挂载用户与租户上下文（彻底拦截 null/空白注入）
            boolean allowOverride = properties != null && properties.isAllowContextOverrideFromParams();
            String traceId = allowOverride ? extractNonBlankParam(params, "traceId") : null;
            if (traceId == null) {
                traceId = IdUtil.fastSimpleUUID();
            }
            MDC.put("traceId", traceId);

            String paramUserId = allowOverride ? extractNonBlankParam(params, "userId") : null;
            if (paramUserId != null) {
                UserContextHolder.set(paramUserId);
            } else {
                String currentUser = UserContextHolder.get();
                if (currentUser == null || currentUser.isBlank()) {
                    UserContextHolder.set("SYSTEM");
                }
            }

            if (definition.getTenantMode() == JobTenantMode.IGNORE) {
                TenantContextHolder.setIgnoreTenant(true);
            } else {
                String paramTenantId = extractNonBlankParam(params, "tenantId");
                if (paramTenantId != null) {
                    if (definition.getTenantMode() == JobTenantMode.PARAM) {
                        String currentTenant = TenantContextHolder.getTenantId();
                        if (allowOverride || currentTenant == null || currentTenant.isBlank()) {
                            TenantContextHolder.setTenantId(paramTenantId);
                        }
                    } else if (allowOverride) {
                        TenantContextHolder.setTenantId(paramTenantId);
                    }
                }
            }

            publishEvent(new JobStartingEvent(this, jobName, triggerType, traceId, params));

            currentHandle.attachThread(Thread.currentThread());
            switch (strategy) {
                case DISCARD:
                    if (!lock.tryLock()) {
                        log.info("Job [{}] execution skipped due to overlapping DISCARD policy (previous execution is still running)", jobName);
                        this.lastStatus = "DISCARDED";
                        this.lastResultMsg = "Skipped due to overlapping DISCARD policy";
                        Instant now = clock.instant();
                        saveExecutionRecord(traceId, resolveRecordTenantId(params), triggerType, now, now, 0L, "DISCARDED",
                                "Skipped due to overlapping DISCARD policy", null, null, 0, Collections.emptyList());
                        publishEvent(new JobDiscardedEvent(this, jobName, triggerType, traceId,
                                DiscardReason.OVERLAPPING_DISCARD, "Skipped due to overlapping DISCARD policy"));
                        return JobResult.builder().success(false).message("Skipped due to overlapping DISCARD policy").build();
                    }
                    return executeUnderLock(triggerType, params, traceId, allowNestedWorker, currentHandle);

                case QUEUE:
                    try {
                        lock.lockInterruptibly();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        if (currentHandle.isManualInterrupt()) {
                            String cancelMsg = "Job execution cancelled by manual interrupt";
                            this.lastStatus = "CANCELLED";
                            this.lastResultMsg = cancelMsg;
                            return JobResult.failure(cancelMsg);
                        }
                        log.warn("Job [{}] interrupted while waiting for lock in QUEUE policy", jobName);
                        return JobResult.failure("Interrupted while waiting in QUEUE policy");
                    }
                    return executeUnderLock(triggerType, params, traceId, allowNestedWorker, currentHandle);

                case CONCURRENT:
                    return executeWithClusterLock(triggerType, params, traceId, allowNestedWorker, currentHandle);

                case INTERRUPT:
                    int interruptedPrevious = cancelActiveExecutionsExcept(currentHandle, CANCEL_REASON_OVERLAPPING_INTERRUPT, true);
                    if (interruptedPrevious > 0) {
                        log.warn("Job [{}] interrupted {} previous active execution(s) due to INTERRUPT policy",
                                jobName, interruptedPrevious);
                    }
                    try {
                        lock.lockInterruptibly();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        if (currentHandle.isManualInterrupt()) {
                            String cancelMsg = "Job execution cancelled by manual interrupt";
                            this.lastStatus = "CANCELLED";
                            this.lastResultMsg = cancelMsg;
                            return JobResult.failure(cancelMsg);
                        }
                        log.warn("Job [{}] interrupted while waiting for lock in INTERRUPT policy", jobName);
                        return JobResult.failure("Interrupted while waiting in INTERRUPT policy");
                    }
                    return executeUnderLock(triggerType, params, traceId, allowNestedWorker, currentHandle);

                default:
                    throw new IllegalStateException("Unsupported overlapping strategy: " + strategy);
            }
        } finally {
            currentHandle.markFinished();
            activeHandles.remove(currentHandle);
            activeExecutions.decrementAndGet();
            // 3. 严格清理现场或精准恢复原现场，100% 杜绝线程池污染
            if (previousTraceId != null) {
                MDC.put("traceId", previousTraceId);
            } else {
                MDC.remove("traceId");
            }
            if (previousUser != null) {
                UserContextHolder.set(previousUser);
            } else {
                UserContextHolder.clear();
            }
            TenantContextHolder.restore(previousTenant);
        }
    }

    /**
     * 在细粒度条带锁保护下安全执行任务并确保锁确定性释放
     */
    private JobResult executeUnderLock(TriggerType triggerType, Map<String, Object> params,
                                       String traceId, boolean allowNestedWorker, ExecutionHandle executionHandle) {
        try {
            return executeWithClusterLock(triggerType, params, traceId, allowNestedWorker, executionHandle);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 挂载轻量集群互斥锁防重门禁与 Watchdog 自动续期守护
     */
    protected JobResult executeWithClusterLock(TriggerType triggerType, Map<String, Object> params, String traceId) {
        return executeWithClusterLock(triggerType, params, traceId, true, new ExecutionHandle());
    }

    protected JobResult executeWithClusterLock(TriggerType triggerType, Map<String, Object> params,
                                               String traceId, boolean allowNestedWorker) {
        return executeWithClusterLock(triggerType, params, traceId, allowNestedWorker, new ExecutionHandle());
    }

    protected JobResult executeWithClusterLock(TriggerType triggerType, Map<String, Object> params,
                                               String traceId, boolean allowNestedWorker,
                                               ExecutionHandle executionHandle) {
        if (definition.isClusterLock() && clusterLockProvider != null) {
            Duration leaseTime = resolveClusterLockLeaseTime();
            Duration minHoldTime = resolveClusterLockMinHoldTime();
            String jobName = definition.getJobName();
            JobLockHandle lockHandle;
            try {
                lockHandle = clusterLockProvider.tryLock(jobName, leaseTime);
            } catch (Throwable ex) {
                rethrowIfFatalError(ex);
                log.debug("Cluster lock provider threw exception for job [{}]: {}", jobName, ex.getMessage());
                lockHandle = JobLockHandle.error(jobName, ex);
            }

            if (lockHandle != null && lockHandle.isError()) {
                ClusterLockFailurePolicy policy = resolveClusterLockFailurePolicy();
                Throwable errorCause = lockHandle.getError();
                String causeMsg = (errorCause != null && errorCause.getMessage() != null && !errorCause.getMessage().isBlank())
                        ? errorCause.getMessage()
                        : "Cluster lock storage error";
                String errorMsg = "Cluster lock error for job [" + jobName + "]: " + causeMsg;
                log.error("Cluster lock error for job [{}] (policy={}): {}", jobName, policy, causeMsg, errorCause);
                publishEvent(new JobClusterLockErrorEvent(this, jobName, triggerType, traceId, policy, errorCause, errorMsg));

                if (policy == ClusterLockFailurePolicy.FAIL_OPEN) {
                    return doExecute(triggerType, params, traceId, allowNestedWorker, null, executionHandle);
                }

                Instant now = clock.instant();
                this.lastExecutionTime = now;
                this.lastDurationMs = 0L;
                this.lastStatus = "CLUSTER_LOCK_ERROR";
                this.lastResultMsg = errorMsg;
                this.lastTraceId = traceId;
                saveExecutionRecord(traceId, resolveRecordTenantId(params), triggerType, now, now, 0L, "CLUSTER_LOCK_ERROR",
                        errorMsg, errorMsg, getStackTraceString(errorCause), 0, Collections.emptyList());
                publishEvent(new JobFailedEvent(this, jobName, triggerType, traceId, 0L, 0, errorCause, errorMsg));
                return JobResult.failure(errorMsg);
            }

            if (lockHandle == null || !lockHandle.isAcquired()) {
                log.info("Job [{}] skipped execution because cluster lock is currently held by another node", jobName);
                this.lastStatus = "SKIPPED_CLUSTER_LOCKED";
                this.lastResultMsg = "Skipped: cluster lock held by another node";
                if (properties != null && properties.isPersistClusterLockedLog()) {
                    Instant now = clock.instant();
                    saveExecutionRecord(traceId, resolveRecordTenantId(params), triggerType, now, now, 0L, "SKIPPED_CLUSTER_LOCKED",
                            "Skipped: cluster lock held by another node", null, null, 0, Collections.emptyList());
                }
                publishEvent(new JobDiscardedEvent(this, jobName, triggerType, traceId,
                        DiscardReason.CLUSTER_LOCKED, "Skipped: cluster lock held by another node"));
                return JobResult.builder().success(true).message("Skipped: cluster lock held by another node").build();
            }

            AtomicBoolean lockFinished = new AtomicBoolean(false);
            AtomicBoolean lockRenewFailed = new AtomicBoolean(false);
            ScheduledFuture<?> renewFuture = startClusterLockWatchdog(
                    jobName, triggerType, traceId, lockHandle, leaseTime, lockFinished, lockRenewFailed, executionHandle);
            try {
                return doExecute(triggerType, params, traceId, allowNestedWorker, lockRenewFailed, executionHandle);
            } finally {
                lockFinished.set(true);
                if (renewFuture != null) {
                    renewFuture.cancel(false);
                }
                // 在释放集群锁前安全剥离中断位（处于 executionHandle 锁保护与退出前窗口，防止干扰 Redis/JDBC 解锁 I/O）
                executionHandle.clearThreadInterruptIfCancelled();
                try {
                    if (minHoldTime != null && !minHoldTime.isZero() && !minHoldTime.isNegative()) {
                        clusterLockProvider.unlock(lockHandle, minHoldTime);
                    } else {
                        clusterLockProvider.unlock(lockHandle);
                    }
                } catch (Throwable unlockEx) {
                    rethrowIfFatalError(unlockEx);
                    log.warn("Failed to release cluster lock for job [{}] in finally block (suppressed to preserve job outcome): {}",
                            jobName, unlockEx.getMessage(), unlockEx);
                }
            }
        }
        return doExecute(triggerType, params, traceId, allowNestedWorker, null, executionHandle);
    }

    private ScheduledFuture<?> startClusterLockWatchdog(String jobName,
                                                        TriggerType triggerType,
                                                        String traceId,
                                                        JobLockHandle lockHandle,
                                                        Duration leaseTime,
                                                        AtomicBoolean lockFinished,
                                                        AtomicBoolean lockRenewFailed,
                                                        ExecutionHandle executionHandle) {
        if (!resolveEffectiveClusterLockAutoRenew() || taskScheduler == null || leaseTime == null) {
            return null;
        }
        long leaseMs = leaseTime.toMillis();
        if (leaseMs <= 0) {
            return null;
        }
        long renewIntervalMs = leaseMs >= 3000L
                ? Math.max(1000L, leaseMs / 3L)
                : Math.max(50L, leaseMs / 3L);
        Duration maxRenewDuration = resolveMaxRenewDuration();
        Instant lockStartTime = clock.instant();
        long lockStartNanos = System.nanoTime();
        boolean useMonotonic = Clock.systemUTC().equals(clock);
        AtomicReference<ScheduledFuture<?>> renewFutureRef = new AtomicReference<>();

        Runnable renewTask = () -> {
            if (lockFinished.get()) {
                return;
            }
            if (maxRenewDuration != null && !maxRenewDuration.isZero() && !maxRenewDuration.isNegative()) {
                Duration heldDuration = useMonotonic
                        ? Duration.ofNanos(Math.max(0L, System.nanoTime() - lockStartNanos))
                        : Duration.between(lockStartTime, clock.instant());
                if (heldDuration.compareTo(maxRenewDuration) >= 0) {
                    log.warn("Cluster lock auto-renew for job [{}] on node [{}] reached max-renew-duration [{}], stopping renew",
                            jobName, nodeId, maxRenewDuration);
                    ScheduledFuture<?> rf = renewFutureRef.get();
                    if (rf != null) {
                        rf.cancel(false);
                    }
                    return;
                }
            }
            try {
                JobClusterLockProvider.RenewResult renewResult = clusterLockProvider.renewWithResult(lockHandle, leaseTime);
                if (renewResult == null || !renewResult.isRenewed()) {
                    Throwable cause = renewResult != null ? renewResult.cause() : null;
                    String detail = cause != null
                            ? "Cluster lock auto-renew threw exception for job [" + jobName + "] on node [" + nodeId + "]: " + cause.getMessage()
                            : "Cluster lock auto-renew returned false for job [" + jobName + "] on node [" + nodeId + "]";
                    handleRenewFailure(jobName, triggerType, traceId, renewFutureRef, lockRenewFailed, executionHandle, cause, detail);
                }
            } catch (Throwable ex) {
                rethrowIfFatalError(ex);
                handleRenewFailure(jobName, triggerType, traceId, renewFutureRef, lockRenewFailed, executionHandle, ex,
                        "Cluster lock auto-renew threw exception for job [" + jobName + "] on node [" + nodeId + "]: " + ex.getMessage());
            }
        };

        try {
            ScheduledFuture<?> future = taskScheduler.scheduleWithFixedDelay(
                    renewTask, Instant.now().plusMillis(renewIntervalMs), Duration.ofMillis(renewIntervalMs));
            renewFutureRef.set(future);
            return future;
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            log.warn("Failed to schedule cluster lock auto-renew watchdog for job [{}]: {}", jobName, ex.getMessage());
            return null;
        }
    }

    private void handleRenewFailure(String jobName,
                                    TriggerType triggerType,
                                    String traceId,
                                    AtomicReference<ScheduledFuture<?>> renewFutureRef,
                                    AtomicBoolean lockRenewFailed,
                                    ExecutionHandle executionHandle,
                                    Throwable cause,
                                    String errorMsg) {
        lockRenewFailed.set(true);
        ScheduledFuture<?> rf = renewFutureRef.get();
        if (rf != null) {
            rf.cancel(false);
        }
        boolean interruptWorker = isInterruptOnRenewFailure();
        log.error("{} (interruptOnRenewFailure={})", errorMsg, interruptWorker, cause);
        publishEvent(new JobClusterLockRenewFailedEvent(this, jobName, triggerType, traceId, nodeId, cause, errorMsg));
        if (executionHandle != null) {
            executionHandle.cancel(CANCEL_REASON_LOCK_RENEW_FAILED, interruptWorker);
        }
    }

    private Duration resolveMaxRenewDuration() {
        if (properties != null && properties.getClusterLock() != null) {
            return properties.getClusterLock().getMaxRenewDuration();
        }
        return Duration.ofHours(2);
    }

    private boolean isInterruptOnRenewFailure() {
        return properties != null
                && properties.getClusterLock() != null
                && properties.getClusterLock().isInterruptOnRenewFailure();
    }

    private Duration resolveClusterLockLeaseTime() {
        if (definition.getClusterLockLeaseTime() != null) {
            return definition.getClusterLockLeaseTime();
        }
        if (properties != null && properties.getClusterLock() != null
                && properties.getClusterLock().getDefaultLeaseTime() != null) {
            return properties.getClusterLock().getDefaultLeaseTime();
        }
        return Duration.ofMinutes(5);
    }

    private Duration resolveClusterLockMinHoldTime() {
        if (definition.getClusterLockMinHoldTime() != null) {
            return definition.getClusterLockMinHoldTime();
        }
        if (properties != null && properties.getClusterLock() != null
                && properties.getClusterLock().getDefaultMinHoldTime() != null) {
            return properties.getClusterLock().getDefaultMinHoldTime();
        }
        return Duration.ZERO;
    }

    private ClusterLockFailurePolicy resolveClusterLockFailurePolicy() {
        if (properties != null && properties.getClusterLock() != null
                && properties.getClusterLock().getFailurePolicy() != null) {
            return properties.getClusterLock().getFailurePolicy();
        }
        return ClusterLockFailurePolicy.FAIL_CLOSED;
    }

    /**
     * 实际调用处理器执行任务并计算统计指标（外层挂载三阶段拦截器，内层支持两级超时降级与信号量多租户并发遍历）
     */
    protected JobResult doExecute(TriggerType triggerType, Map<String, Object> params, String traceId) {
        return doExecute(triggerType, params, traceId, true, null, new ExecutionHandle());
    }

    protected JobResult doExecute(TriggerType triggerType, Map<String, Object> params, String traceId,
                                  boolean allowNestedWorker, AtomicBoolean lockRenewFailed) {
        return doExecute(triggerType, params, traceId, allowNestedWorker, lockRenewFailed, new ExecutionHandle());
    }

    protected JobResult doExecute(TriggerType triggerType, Map<String, Object> params, String traceId,
                                  boolean allowNestedWorker, AtomicBoolean lockRenewFailed,
                                  ExecutionHandle executionHandle) {
        Instant startTime = clock.instant();
        long startNanos = System.nanoTime();
        this.lastExecutionTime = startTime;
        this.lastTraceId = traceId;
        String jobName = definition.getJobName();

        JobContext outerContext = buildExecutionContext(triggerType, params, traceId, startTime, resolveInitialTenantId(params), executionHandle);
        List<LocalJobInterceptor> activeInterceptors = getEffectiveInterceptors();
        if (activeInterceptors.isEmpty()) {
            AtomicBoolean slowEmitted = new AtomicBoolean(false);
            ScheduledFuture<?> slowFuture = startSlowMonitor(executionHandle, triggerType, traceId, startNanos, slowEmitted);
            try {
                return executeDispatchedBody(triggerType, params, traceId, startTime, startNanos, outerContext,
                        allowNestedWorker, lockRenewFailed, executionHandle).result();
            } finally {
                stopAndCheckSlowMonitor(slowFuture, triggerType, traceId, startNanos, slowEmitted);
            }
        }

        int passedIndex = -1;
        JobResult finalResult = null;
        Throwable executionThrowable = null;
        AtomicBoolean slowEmitted = new AtomicBoolean(false);
        ScheduledFuture<?> slowFuture = null;
        try {
            // 1. 前置拦截正序判定
            for (int i = 0; i < activeInterceptors.size(); i++) {
                LocalJobInterceptor interceptor = activeInterceptors.get(i);
                boolean proceed;
                try {
                    proceed = interceptor.preHandle(outerContext);
                } catch (Throwable preEx) {
                    rethrowIfFatalError(preEx);
                    executionThrowable = preEx;
                    long duration = elapsedMillisSince(startNanos);
                    String rejectMsg = "Skipped: interceptor [" + interceptor.getClass().getSimpleName()
                            + "] preHandle threw exception: " + preEx.getMessage();
                    this.lastDurationMs = duration;
                    this.lastStatus = "DISCARDED";
                    this.lastResultMsg = rejectMsg;
                    log.error("LocalJobInterceptor [{}] preHandle failed for job [{}]: {}",
                            interceptor.getClass().getSimpleName(), jobName, preEx.getMessage(), preEx);
                    saveExecutionRecord(traceId, outerContext.getTenantId(), triggerType, startTime, clock.instant(), duration, "DISCARDED",
                            rejectMsg, preEx.getMessage(), getStackTraceString(preEx), 0, outerContext.getLogs());
                    publishEvent(new JobDiscardedEvent(this, jobName, triggerType, traceId,
                            DiscardReason.INTERCEPTOR_REJECTED, rejectMsg));
                    finalResult = JobResult.failure(rejectMsg);
                    return finalResult;
                }
                if (!proceed) {
                    long duration = elapsedMillisSince(startNanos);
                    String rejectMsg = "Skipped: rejected by interceptor [" + interceptor.getClass().getSimpleName() + "]";
                    this.lastDurationMs = duration;
                    this.lastStatus = "DISCARDED";
                    this.lastResultMsg = rejectMsg;
                    saveExecutionRecord(traceId, outerContext.getTenantId(), triggerType, startTime, clock.instant(), duration, "DISCARDED",
                            rejectMsg, null, null, 0, outerContext.getLogs());
                    publishEvent(new JobDiscardedEvent(this, jobName, triggerType, traceId,
                            DiscardReason.INTERCEPTOR_REJECTED, rejectMsg));
                    finalResult = JobResult.builder().success(false).message(rejectMsg).build();
                    return finalResult;
                }
                passedIndex = i;
            }

            // 2. 启动非中断软性慢任务计时器并分派执行主体（内部已完成状态记录与事件发布）
            slowFuture = startSlowMonitor(executionHandle, triggerType, traceId, startNanos, slowEmitted);
            ExecutionOutcome outcome = executeDispatchedBody(triggerType, params, traceId, startTime, startNanos, outerContext,
                    allowNestedWorker, lockRenewFailed, executionHandle);
            finalResult = outcome.result();
            executionThrowable = outcome.exception();

            // 3. 正常或降级完成后正序执行 postHandle（隔离后置处理异常，防止重复落盘终态事件冲突）
            if (executionThrowable == null) {
                for (LocalJobInterceptor interceptor : activeInterceptors) {
                    try {
                        interceptor.postHandle(outerContext, finalResult);
                    } catch (Throwable postEx) {
                        rethrowIfFatalError(postEx);
                        if (executionThrowable == null) {
                            executionThrowable = postEx;
                        }
                        log.warn("LocalJobInterceptor [{}] postHandle threw exception for job [{}]: {}",
                                interceptor.getClass().getSimpleName(), jobName, postEx.getMessage(), postEx);
                    }
                }
            }
            return finalResult;
        } catch (Throwable ex) {
            executionThrowable = ex;
            throw ex;
        } finally {
            stopAndCheckSlowMonitor(slowFuture, triggerType, traceId, startNanos, slowEmitted);
            // 4. 终态对已通过 preHandle 的拦截器严格逆序执行 afterCompletion
            triggerAfterCompletion(activeInterceptors, passedIndex, outerContext, finalResult, executionThrowable);
        }
    }

    private ScheduledFuture<?> startSlowMonitor(ExecutionHandle executionHandle,
                                                TriggerType triggerType,
                                                String traceId,
                                                long startNanos,
                                                AtomicBoolean slowEmitted) {
        Duration slowThreshold = definition.getSlowThreshold();
        if (slowThreshold == null || slowThreshold.isZero() || slowThreshold.isNegative() || taskScheduler == null) {
            return null;
        }
        String jobName = definition.getJobName();
        try {
            return taskScheduler.schedule(() -> {
                if (executionHandle != null && executionHandle.isFinished()) {
                    return;
                }
                if (slowEmitted.compareAndSet(false, true)) {
                    long elapsedMs = elapsedMillisSince(startNanos);
                    log.warn("Job [{}] execution exceeded soft slow threshold [{}] (in-flight elapsed: {} ms, traceId={})",
                            jobName, slowThreshold, elapsedMs, traceId);
                    publishEvent(new JobSlowEvent(this, jobName, triggerType, traceId, elapsedMs, slowThreshold, true));
                }
            }, Instant.now().plus(slowThreshold));
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            log.debug("Failed to schedule soft slow monitor for job [{}]: {}", jobName, ex.getMessage());
            return null;
        }
    }

    private void stopAndCheckSlowMonitor(ScheduledFuture<?> slowFuture,
                                         TriggerType triggerType,
                                         String traceId,
                                         long startNanos,
                                         AtomicBoolean slowEmitted) {
        if (slowFuture != null) {
            slowFuture.cancel(false);
        }
        Duration slowThreshold = definition.getSlowThreshold();
        if (slowThreshold == null || slowThreshold.isZero() || slowThreshold.isNegative()) {
            return;
        }
        long elapsedMs = elapsedMillisSince(startNanos);
        if (elapsedMs >= slowThreshold.toMillis() && slowEmitted.compareAndSet(false, true)) {
            String jobName = definition.getJobName();
            log.warn("Job [{}] execution completed exceeding soft slow threshold [{}] (elapsed: {} ms, traceId={})",
                    jobName, slowThreshold, elapsedMs, traceId);
            publishEvent(new JobSlowEvent(this, jobName, triggerType, traceId, elapsedMs, slowThreshold, false));
        }
    }

    private ExecutionOutcome executeDispatchedBody(TriggerType triggerType, Map<String, Object> params, String traceId,
                                                   Instant startTime, long startNanos, JobContext outerContext,
                                                   boolean allowNestedWorker, AtomicBoolean lockRenewFailed,
                                                   ExecutionHandle executionHandle) {
        if (definition.getTenantMode() == JobTenantMode.ITERATE) {
            return new ExecutionOutcome(doExecuteIterate(triggerType, params, traceId, startTime, startNanos, lockRenewFailed, executionHandle), null);
        }
        return doExecuteSingle(triggerType, outerContext, startTime, startNanos, allowNestedWorker, lockRenewFailed, executionHandle);
    }

    private ExecutionOutcome doExecuteSingle(TriggerType triggerType, JobContext context, Instant startTime,
                                             long startNanos, boolean allowNestedWorker,
                                             AtomicBoolean lockRenewFailed, ExecutionHandle executionHandle) {
        String jobName = definition.getJobName();
        String traceId = context.getTraceId();
        String tenantId = context.getTenantId();
        AtomicInteger retryCount = new AtomicInteger(0);

        try {
            log.debug("Executing job [{}] triggered by [{}] with traceId [{}]", jobName, triggerType, traceId);
            Object result = executeWithRetryAndTimeout(context, retryCount, allowNestedWorker, lockRenewFailed, executionHandle);

            long duration = elapsedMillisSince(startNanos);
            this.lastDurationMs = duration;

            // 若由运维主动 interrupt(jobName) 触发协作退出，落为独立终态 CANCELLED 且不发送故障告警
            if (executionHandle != null && executionHandle.isManualInterrupt()) {
                String cancelMsg = (result instanceof JobResult jr && jr.getMessage() != null && !jr.getMessage().isBlank())
                        ? jr.getMessage()
                        : "Job execution cancelled by manual interrupt";
                this.lastStatus = "CANCELLED";
                this.lastResultMsg = cancelMsg;
                saveExecutionRecord(traceId, tenantId, triggerType, startTime, clock.instant(), duration, "CANCELLED",
                        cancelMsg, null, null, retryCount.get(), context.getLogs());
                return new ExecutionOutcome(JobResult.failure(cancelMsg), null);
            }

            if (result instanceof JobResult jobResult && !jobResult.isSuccess()) {
                this.lastStatus = "FAILED";
                String resultMsg = extractResultMessage(jobResult);
                this.lastResultMsg = resultMsg;
                saveExecutionRecord(traceId, tenantId, triggerType, startTime, clock.instant(), duration, "FAILED",
                        resultMsg, jobResult.getMessage(), null, retryCount.get(), context.getLogs());
                publishEvent(new JobFailedEvent(this, jobName, triggerType, traceId, duration, retryCount.get(), null, resultMsg));
                return new ExecutionOutcome(jobResult, null);
            }

            this.lastStatus = "SUCCESS";
            String resultMsg = extractResultMessage(result);
            this.lastResultMsg = resultMsg;
            saveExecutionRecord(traceId, tenantId, triggerType, startTime, clock.instant(), duration, "SUCCESS",
                    resultMsg, null, null, retryCount.get(), context.getLogs());
            publishEvent(new JobSuccessEvent(this, jobName, triggerType, traceId, duration, result, retryCount.get()));
            JobResult finalResult = (result instanceof JobResult jobResult) ? jobResult : JobResult.success(resultMsg, result);
            return new ExecutionOutcome(finalResult, null);
        } catch (JobExecutionFailureException ex) {
            long duration = elapsedMillisSince(startNanos);
            this.lastDurationMs = duration;
            this.lastStatus = "FAILED";
            JobResult jobResult = ex.getResult();
            String resultMsg = extractResultMessage(jobResult);
            this.lastResultMsg = resultMsg;
            saveExecutionRecord(traceId, tenantId, triggerType, startTime, clock.instant(), duration, "FAILED",
                    resultMsg, jobResult.getMessage(), null, retryCount.get(), context.getLogs());
            publishEvent(new JobFailedEvent(this, jobName, triggerType, traceId, duration, retryCount.get(), null, resultMsg));
            return new ExecutionOutcome(jobResult, null);
        } catch (JobTimeoutException ex) {
            // 始终先记录 TIMEOUT 状态并广播 JobTimeoutEvent，保障指标与防风暴告警不漏报
            long duration = elapsedMillisSince(startNanos);
            this.lastDurationMs = duration;
            this.lastStatus = "TIMEOUT";
            this.lastResultMsg = ex.getMessage();
            publishEvent(new JobTimeoutEvent(this, jobName, triggerType, traceId, duration, ex.getTimeout(), retryCount.get()));

            try {
                JobResult fallbackResult = LocalJobTimeoutFallbackSupport.resolveTimeoutFallback(
                        definition, handler, timeoutFallbackHandlerProvider, context, ex);
                if (fallbackResult != null) {
                    String fallbackSummary = extractResultMessage(fallbackResult);
                    context.log("Timeout fallback executed: " + fallbackSummary);
                    this.lastResultMsg = fallbackSummary;
                    saveExecutionRecord(traceId, tenantId, triggerType, startTime, clock.instant(), duration, "TIMEOUT",
                            fallbackSummary, ex.getMessage(), getStackTraceString(ex), retryCount.get(), context.getLogs());
                    return new ExecutionOutcome(fallbackResult, null);
                }
            } catch (Throwable fallbackEx) {
                rethrowIfFatalError(fallbackEx);
                if (fallbackEx == ex) {
                    saveExecutionRecord(traceId, tenantId, triggerType, startTime, clock.instant(), duration, "TIMEOUT",
                            ex.getMessage(), ex.getMessage(), getStackTraceString(ex),
                            retryCount.get(), context.getLogs());
                    throw ex;
                }
                // 降级补偿自身失败时仍必须保留 TIMEOUT 审计记录，且将降级根因与原始 JobTimeoutException 完整保留在抛出异常链中
                RuntimeException wrappedFallbackEx = (fallbackEx instanceof BusinessException be)
                        ? be
                        : new BusinessException("Timeout fallback execution failed for job [" + jobName + "]: " + fallbackEx.getMessage(), fallbackEx);
                wrappedFallbackEx.addSuppressed(ex);
                context.log("Timeout fallback execution failed: " + fallbackEx.getMessage());
                this.lastResultMsg = ex.getMessage() + " (fallback failed: " + fallbackEx.getMessage() + ")";
                saveExecutionRecord(traceId, tenantId, triggerType, startTime, clock.instant(), duration, "TIMEOUT",
                        this.lastResultMsg, this.lastResultMsg, getStackTraceString(wrappedFallbackEx),
                        retryCount.get(), context.getLogs());
                throw wrappedFallbackEx;
            }

            saveExecutionRecord(traceId, tenantId, triggerType, startTime, clock.instant(), duration, "TIMEOUT",
                    ex.getMessage(), ex.getMessage(), getStackTraceString(ex), retryCount.get(), context.getLogs());
            throw ex;
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            long duration = elapsedMillisSince(startNanos);
            this.lastDurationMs = duration;
            if (executionHandle != null && (executionHandle.isManualInterrupt()
                    || (CANCEL_REASON_SHUTDOWN.equals(executionHandle.getCancelReason()) && isInterruptedCause(ex)))) {
                String cancelMsg = "Job execution cancelled (" + executionHandle.getCancelReason() + ")";
                this.lastStatus = "CANCELLED";
                this.lastResultMsg = cancelMsg;
                log.info("Job [{}] cancelled ({}) after {} ms", jobName, executionHandle.getCancelReason(), duration);
                saveExecutionRecord(traceId, tenantId, triggerType, startTime, clock.instant(), duration, "CANCELLED",
                        cancelMsg, null, null, retryCount.get(), context.getLogs());
                return new ExecutionOutcome(JobResult.failure(cancelMsg), null);
            }
            this.lastStatus = "FAILED";
            this.lastResultMsg = ex.getMessage();
            log.error("Execution failed for job [{}] with exception: {}", jobName, ex.getMessage(), ex);
            saveExecutionRecord(traceId, tenantId, triggerType, startTime, clock.instant(), duration, "FAILED",
                    ex.getMessage(), ex.getMessage(), getStackTraceString(ex), retryCount.get(), context.getLogs());
            publishEvent(new JobFailedEvent(this, jobName, triggerType, traceId, duration, retryCount.get(), ex, ex.getMessage()));
            return new ExecutionOutcome(JobResult.failure(ex.getMessage()), ex);
        }
    }

    private void triggerAfterCompletion(List<LocalJobInterceptor> activeInterceptors, int passedIndex,
                                        JobContext context, JobResult result, Throwable ex) {
        for (int i = passedIndex; i >= 0; i--) {
            LocalJobInterceptor interceptor = activeInterceptors.get(i);
            try {
                interceptor.afterCompletion(context, result, ex);
            } catch (Throwable cleanupEx) {
                rethrowIfFatalError(cleanupEx);
                log.warn("LocalJobInterceptor [{}] afterCompletion threw exception for job [{}]: {}",
                        interceptor.getClass().getSimpleName(), definition.getJobName(), cleanupEx.getMessage(), cleanupEx);
            }
        }
    }

    private JobResult doExecuteIterate(TriggerType triggerType, Map<String, Object> params, String traceId,
                                       Instant startTime, long startNanos, AtomicBoolean lockRenewFailed,
                                       ExecutionHandle executionHandle) {
        String jobName = definition.getJobName();
        TenantProvider provider = this.tenantProvider != null ? this.tenantProvider : new DefaultTenantProvider();
        List<String> rawTenantIds;
        try {
            rawTenantIds = provider.getTenantIds();
        } catch (Throwable providerEx) {
            rethrowIfFatalError(providerEx);
            long duration = elapsedMillisSince(startNanos);
            String errorMsg = "TenantProvider.getTenantIds() failed for job [" + jobName + "]: " + providerEx.getMessage();
            this.lastDurationMs = duration;
            this.lastStatus = "FAILED";
            this.lastResultMsg = errorMsg;
            log.error("{}", errorMsg, providerEx);
            saveExecutionRecord(traceId, null, triggerType, startTime, clock.instant(), duration, "FAILED",
                    errorMsg, errorMsg, getStackTraceString(providerEx), 0, Collections.emptyList());
            publishEvent(new JobFailedEvent(this, jobName, triggerType, traceId, duration, 0, providerEx, errorMsg));
            return JobResult.failure(errorMsg);
        }

        // 去重并过滤空白租户 ID，保持发现顺序确定性
        LinkedHashSet<String> uniqueTenants = new LinkedHashSet<>();
        if (rawTenantIds != null) {
            for (String tid : rawTenantIds) {
                if (tid != null && !tid.isBlank()) {
                    uniqueTenants.add(tid.trim());
                }
            }
        }
        List<String> tenantIds = new ArrayList<>(uniqueTenants);
        if (tenantIds.isEmpty()) {
            log.warn("Job [{}] in ITERATE tenant mode found no active tenants from TenantProvider, skipping execution", jobName);
            String msg = "无有效租户，跳过全租户轮询调度";
            long duration = elapsedMillisSince(startNanos);
            this.lastDurationMs = duration;
            this.lastStatus = "SUCCESS";
            this.lastResultMsg = msg;
            saveExecutionRecord(traceId, null, triggerType, startTime, clock.instant(), duration, "SUCCESS",
                    msg, null, null, 0, Collections.emptyList());
            publishEvent(new JobSuccessEvent(this, jobName, triggerType, traceId, duration, msg));
            return JobResult.success(msg);
        }

        int total = tenantIds.size();
        int concurrency = resolveTenantConcurrency();
        int maxTotalLogs = resolveMaxLogLines();
        TenantIterationStats stats = new TenantIterationStats(maxTotalLogs);

        if (concurrency > 1 && workerExecutor != null) {
            doExecuteIterateParallel(tenantIds, concurrency, triggerType, params, traceId, stats, lockRenewFailed, executionHandle);
        } else {
            for (String tenantId : tenantIds) {
                if (shouldStopIterate(lockRenewFailed, executionHandle)) {
                    stats.failureCount.incrementAndGet();
                    stats.addErrorMessage("租户 [" + tenantId + "] 因取消或锁续期失败停止调度");
                    continue;
                }
                executeForSingleTenant(tenantId, triggerType, params, traceId, true, stats, lockRenewFailed, executionHandle);
            }
        }

        int successCount = stats.successCount.get();
        int failureCount = stats.failureCount.get();
        long duration = elapsedMillisSince(startNanos);
        this.lastDurationMs = duration;

        if (executionHandle != null && executionHandle.isManualInterrupt()) {
            String cancelSummary = String.format("任务被主动中断，已完成 %d/%d 租户（成功 %d，中止/失败 %d）",
                    successCount + failureCount, total, successCount, failureCount);
            this.lastStatus = "CANCELLED";
            this.lastResultMsg = cancelSummary;
            saveExecutionRecord(traceId, null, triggerType, startTime, clock.instant(), duration, "CANCELLED",
                    cancelSummary, null, null, stats.totalRetryCount.get(), stats.snapshotLogs());
            return JobResult.failure(cancelSummary);
        }

        boolean allSuccess = (failureCount == 0);
        String summary = String.format("完成 %d/%d 租户调度，成功 %d，失败 %d%s",
                total, total, successCount, failureCount,
                stats.errorMessages.isEmpty() ? "" : "，详情: " + String.join("; ", stats.errorMessages));

        this.lastStatus = allSuccess ? "SUCCESS" : (successCount > 0 ? "PARTIAL_SUCCESS" : "FAILED");
        this.lastResultMsg = summary;

        List<String> logs = stats.snapshotLogs();
        saveExecutionRecord(traceId, null, triggerType, startTime, clock.instant(), duration, this.lastStatus,
                summary, allSuccess ? null : summary, null, stats.totalRetryCount.get(), logs);

        if (allSuccess) {
            publishEvent(new JobSuccessEvent(this, jobName, triggerType, traceId, duration, summary, stats.totalRetryCount.get()));
            return JobResult.success(summary);
        } else {
            publishEvent(new JobFailedEvent(this, jobName, triggerType, traceId, duration, stats.totalRetryCount.get(), null, summary));
            return JobResult.failure(summary);
        }
    }

    private boolean shouldStopIterate(AtomicBoolean lockRenewFailed, ExecutionHandle executionHandle) {
        if (lockRenewFailed != null && lockRenewFailed.get() && isInterruptOnRenewFailure()) {
            return true;
        }
        return executionHandle != null && executionHandle.isCancelled();
    }

    private void doExecuteIterateParallel(List<String> tenantIds, int concurrency, TriggerType triggerType,
                                          Map<String, Object> params, String traceId, TenantIterationStats stats,
                                          AtomicBoolean lockRenewFailed, ExecutionHandle executionHandle) {
        Semaphore semaphore = new Semaphore(concurrency);
        List<CompletableFuture<Void>> futures = new ArrayList<>(tenantIds.size());

        for (int i = 0; i < tenantIds.size(); i++) {
            String tenantId = tenantIds.get(i);
            if (shouldStopIterate(lockRenewFailed, executionHandle)) {
                for (int j = i; j < tenantIds.size(); j++) {
                    String skippedTenant = tenantIds.get(j);
                    stats.failureCount.incrementAndGet();
                    stats.addErrorMessage("租户 [" + skippedTenant + "] 因取消或锁续期失败停止调度");
                }
                break;
            }
            try {
                semaphore.acquire();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                for (int j = i; j < tenantIds.size(); j++) {
                    String skippedTenant = tenantIds.get(j);
                    stats.failureCount.incrementAndGet();
                    stats.addErrorMessage("租户 [" + skippedTenant + "] 因并发调度被中断而未执行");
                }
                break;
            }

            if (shouldStopIterate(lockRenewFailed, executionHandle)) {
                semaphore.release();
                for (int j = i; j < tenantIds.size(); j++) {
                    String skippedTenant = tenantIds.get(j);
                    stats.failureCount.incrementAndGet();
                    stats.addErrorMessage("租户 [" + skippedTenant + "] 因取消或锁续期失败停止调度");
                }
                break;
            }

            // 外层已由当前并发分发投入受管 Worker 池执行；超时通过独立调度器延时中断当前 Worker 线程实现，彻底杜绝同池嵌套饥饿死锁
            Runnable rawTenantTask = () -> {
                Thread worker = Thread.currentThread();
                if (executionHandle != null) {
                    executionHandle.attachThread(worker);
                }
                try {
                    executeForSingleTenant(tenantId, triggerType, params, traceId, false, stats, lockRenewFailed, executionHandle);
                } finally {
                    if (executionHandle != null) {
                        executionHandle.detachThread(worker);
                    }
                    semaphore.release();
                }
            };
            Runnable wrappedTenantTask = AsyncContext.wrap(rawTenantTask);
            try {
                CompletableFuture<Void> future = CompletableFuture.runAsync(wrappedTenantTask, workerExecutor);
                futures.add(future);
            } catch (Throwable submitEx) {
                rethrowIfFatalError(submitEx);
                semaphore.release();
                stats.failureCount.incrementAndGet();
                stats.addErrorMessage("租户 [" + tenantId + "] 提交执行失败: " + submitEx.getMessage());
                log.error("Failed to submit concurrent tenant task for job [{}], tenant [{}]: {}",
                        definition.getJobName(), tenantId, submitEx.getMessage(), submitEx);
            }
        }

        // 使用可响应中断的 Future.get() 替代不可中断的 join()，保障 INTERRUPT、失锁中止与停机排空即时响应
        for (CompletableFuture<Void> future : futures) {
            try {
                future.get();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                for (CompletableFuture<Void> remaining : futures) {
                    remaining.cancel(true);
                }
                break;
            } catch (ExecutionException ee) {
                Throwable cause = ee.getCause();
                if (cause != null) {
                    rethrowIfFatalError(cause);
                    log.debug("Parallel tenant task completed exceptionally for job [{}]: {}",
                            definition.getJobName(), cause.getMessage());
                }
            } catch (java.util.concurrent.CancellationException ignored) {
                // 已被主动取消
            }
        }
    }

    private void executeForSingleTenant(String tenantId, TriggerType triggerType, Map<String, Object> params,
                                        String traceId, boolean allowNestedWorker, TenantIterationStats stats,
                                        AtomicBoolean lockRenewFailed, ExecutionHandle executionHandle) {
        String jobName = definition.getJobName();
        TenantContextHolder.TenantSnapshot tenantSnapshot = TenantContextHolder.capturePrevious();
        try {
            TenantContextHolder.setTenantId(tenantId);
            JobContext tenantContext = buildExecutionContext(triggerType, params, traceId, clock.instant(), tenantId, executionHandle);
            tenantContext.log("Starting execution for tenant [" + tenantId + "]");
            AtomicInteger retryCount = new AtomicInteger(0);
            Object result = executeWithRetryAndTimeout(tenantContext, retryCount, allowNestedWorker, lockRenewFailed, executionHandle);
            stats.totalRetryCount.addAndGet(retryCount.get());
            stats.appendLogsBounded(tenantContext.getLogs());

            if (result instanceof JobResult jr && !jr.isSuccess()) {
                stats.failureCount.incrementAndGet();
                stats.addErrorMessage("租户 [" + tenantId + "] 失败: " + jr.getMessage());
                log.warn("Job [{}] failed for tenant [{}]: {}", jobName, tenantId, jr.getMessage());
            } else {
                stats.successCount.incrementAndGet();
                log.debug("Job [{}] succeeded for tenant [{}]", jobName, tenantId);
            }
        } catch (Throwable t) {
            rethrowIfFatalError(t);
            stats.failureCount.incrementAndGet();
            stats.addErrorMessage("租户 [" + tenantId + "] 异常: " + t.getMessage());
            log.error("Job [{}] threw exception for tenant [{}]: {}", jobName, tenantId, t.getMessage(), t);
        } finally {
            TenantContextHolder.restore(tenantSnapshot);
        }
    }

    private JobContext buildExecutionContext(TriggerType triggerType, Map<String, Object> params,
                                             String traceId, Instant fireTime, String tenantId,
                                             ExecutionHandle executionHandle) {
        JobContext ctx = JobContext.builder()
                .jobName(definition.getJobName())
                .triggerType(triggerType)
                .fireTime(fireTime)
                .tenantId(tenantId)
                .params(params != null ? params : Collections.emptyMap())
                .traceId(traceId)
                .maxLogLines(resolveMaxLogLines())
                .maxLogLineLength(resolveMaxLogLineLength())
                .build();
        if (executionHandle != null) {
            ctx.bindCancellation(executionHandle::isCancelled, executionHandle::getCancelReason);
        }
        return ctx;
    }

    private String resolveInitialTenantId(Map<String, Object> params) {
        if (definition.getTenantMode() == JobTenantMode.ITERATE || definition.getTenantMode() == JobTenantMode.IGNORE) {
            return null;
        }
        return TenantContextHolder.getTenantId();
    }

    private static String extractNonBlankParam(Map<String, Object> params, String key) {
        if (params == null || key == null) {
            return null;
        }
        Object raw = params.get(key);
        if (raw == null) {
            return null;
        }
        String value = String.valueOf(raw).trim();
        return value.isEmpty() ? null : value;
    }

    private int resolveTenantConcurrency() {
        return definition.getTenantConcurrency() > 0 ? definition.getTenantConcurrency() : 1;
    }

    private record ExecutionOutcome(JobResult result, Throwable exception) {
    }

    /**
     * 多租户轮询统计容器（全量聚合日志与错误消息均受严格上限保护，杜绝千租户堆 OOM）
     */
    private static final class TenantIterationStats {
        private static final int MAX_ERROR_MESSAGES = 50;

        private final int maxTotalLogs;
        private final AtomicInteger successCount = new AtomicInteger(0);
        private final AtomicInteger failureCount = new AtomicInteger(0);
        private final AtomicInteger totalRetryCount = new AtomicInteger(0);
        private final AtomicInteger errorMsgCount = new AtomicInteger(0);
        private final AtomicBoolean errorTruncated = new AtomicBoolean(false);
        private final Queue<String> errorMessages = new ConcurrentLinkedQueue<>();
        private final ReentrantLock logsLock = new ReentrantLock();
        private final List<String> aggregatedLogs = new ArrayList<>();
        private boolean logsTruncated;

        private TenantIterationStats(int maxTotalLogs) {
            this.maxTotalLogs = maxTotalLogs > 0 ? maxTotalLogs : JobContext.DEFAULT_MAX_LOG_LINES;
        }

        void addErrorMessage(String msg) {
            if (msg == null) {
                return;
            }
            if (errorMsgCount.incrementAndGet() <= MAX_ERROR_MESSAGES) {
                errorMessages.add(msg);
            } else if (errorTruncated.compareAndSet(false, true)) {
                errorMessages.add("... (其余错误已截断防 OOM)");
            }
        }

        void appendLogsBounded(List<String> tenantLogs) {
            if (tenantLogs == null || tenantLogs.isEmpty()) {
                return;
            }
            logsLock.lock();
            try {
                for (String line : tenantLogs) {
                    if (aggregatedLogs.size() < maxTotalLogs) {
                        aggregatedLogs.add(line);
                    } else if (!logsTruncated) {
                        logsTruncated = true;
                        aggregatedLogs.add("[" + Instant.now() + "] " + JobContext.LOG_TRUNCATED_MARKER
                                + " Max aggregated log lines across ITERATE tenants (" + maxTotalLogs + ") reached");
                        break;
                    }
                }
            } finally {
                if (logsLock.isHeldByCurrentThread()) {
                    logsLock.unlock();
                }
            }
        }

        List<String> snapshotLogs() {
            logsLock.lock();
            try {
                return new ArrayList<>(aggregatedLogs);
            } finally {
                if (logsLock.isHeldByCurrentThread()) {
                    logsLock.unlock();
                }
            }
        }
    }

    private String resolveRecordTenantId(Map<String, Object> params) {
        if (definition.getTenantMode() == JobTenantMode.IGNORE || definition.getTenantMode() == JobTenantMode.ITERATE) {
            return null;
        }
        String current = TenantContextHolder.getTenantId();
        return (current != null && !current.isBlank()) ? current : null;
    }

    private Object executeWithRetryAndTimeout(JobContext context, AtomicInteger retryCount,
                                             boolean allowNestedWorker, AtomicBoolean lockRenewFailed,
                                             ExecutionHandle executionHandle) {
        int maxRetries = definition.getMaxRetries();
        Duration retryInterval = definition.getRetryInterval() != null ? definition.getRetryInterval() : Duration.ofSeconds(1);
        double retryMultiplier = resolveRetryMultiplier();
        Duration maxRetryDelay = resolveMaxRetryDelay();
        boolean retryJitter = resolveRetryJitter();
        boolean skipFatal = resolveRetrySkipFatalExceptions();
        String jobName = definition.getJobName();
        AtomicInteger attemptSeq = new AtomicInteger(0);

        Supplier<Object> supplier = () -> {
            context.updateAttempt(attemptSeq.incrementAndGet());
            try {
                Object res = executeSingleAttempt(context, allowNestedWorker, executionHandle);
                if (res instanceof JobResult jr && !jr.isSuccess() && maxRetries > 0) {
                    throw new JobExecutionFailureException(jr);
                }
                return res;
            } catch (Throwable t) {
                sneakyThrow(t);
                return null;
            }
        };

        if (maxRetries > 0) {
            RetryConfig retryConfig = RetryConfig.builder()
                    .maxAttempts(1 + maxRetries)
                    .delay(retryInterval)
                    .multiplier(retryMultiplier)
                    .maxDelay(maxRetryDelay)
                    .jitter(retryJitter)
                    .retryPredicate(error -> {
                        if (error instanceof VirtualMachineError || error instanceof LinkageError) {
                            return false;
                        }
                        if (executionHandle != null && executionHandle.isCancelled()) {
                            return false;
                        }
                        if (lockRenewFailed != null && lockRenewFailed.get()) {
                            return false;
                        }
                        if (skipFatal && !(error instanceof JobTimeoutException) && FatalExceptionClassifier.isFatal(error)) {
                            return false;
                        }
                        return (error instanceof JobTimeoutException) || !(error instanceof BusinessException);
                    })
                    .onRetry((attempt, error) -> {
                        retryCount.incrementAndGet();
                        log.warn("Job [{}] execution attempt [{}] failed ({}), retrying with exponential backoff...",
                                jobName, attempt, error.getMessage());
                        context.log("Retry attempt " + attempt + " after failure: " + error.getMessage());
                    })
                    .build();
            return RetryUtil.execute(supplier, retryConfig);
        } else {
            return supplier.get();
        }
    }

    private Object executeSingleAttempt(JobContext context, boolean allowNestedWorker,
                                        ExecutionHandle executionHandle) throws Throwable {
        Duration timeout = definition.getTimeout();
        boolean hasTimeout = timeout != null && !timeout.isZero() && !timeout.isNegative();
        // 调度池与执行池物理隔离：允许切入 Worker 且配置了 workerExecutor 或超时控制时委托至 Worker 池
        if (allowNestedWorker && (workerExecutor != null || (taskScheduler != null && hasTimeout))) {
            return executeInWorker(context, timeout, executionHandle);
        }
        // 已运行在受管并发 Worker 线程且要求超时控制时：通过调度器延时中断看门狗或单调时钟截止校验实现无同池嵌套阻塞的硬超时
        if (hasTimeout) {
            return executeDirectlyWithWatchdog(context, timeout, executionHandle);
        }
        return executeDirectly(context);
    }

    private Object executeDirectlyWithWatchdog(JobContext context, Duration timeout, ExecutionHandle executionHandle) throws Throwable {
        String jobName = definition.getJobName();
        Thread workerThread = Thread.currentThread();
        AttemptGuard guard = new AttemptGuard(workerThread);
        JobContext attemptContext = forkAttemptContext(context, executionHandle, guard);
        long startNanos = System.nanoTime();
        long timeoutNanos = timeout.toNanos();
        ScheduledFuture<?> timeoutTrigger = null;
        if (taskScheduler != null) {
            timeoutTrigger = taskScheduler.schedule(guard::triggerTimeoutInterrupt, Instant.now().plus(timeout));
        }

        try {
            Object result = handler.execute(attemptContext);
            if (guard.isTimedOut() || (System.nanoTime() - startNanos) > timeoutNanos) {
                throw new JobTimeoutException("Job [" + jobName + "] execution timed out after " + timeout, jobName, timeout, null);
            }
            return result;
        } catch (JobTimeoutException ex) {
            throw ex;
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            if (guard.isTimedOut() || (ex instanceof InterruptedException && (System.nanoTime() - startNanos) >= timeoutNanos)) {
                throw new JobTimeoutException("Job [" + jobName + "] execution timed out after " + timeout, jobName, timeout, ex);
            }
            throw ex;
        } finally {
            if (timeoutTrigger != null) {
                timeoutTrigger.cancel(false);
            }
            // 在受 AttemptGuard 锁保护窗口内原子标记结束并清理超时中断位，彻底杜绝看门狗迟到误杀池中下一个无关任务
            guard.completeAndClearTimeoutInterrupt();
        }
    }

    private static JobContext forkAttemptContext(JobContext parentContext, ExecutionHandle executionHandle, AttemptGuard guard) {
        if (parentContext == null) {
            return null;
        }
        return parentContext.forkForAttempt(
                parentContext.getAttempt(),
                () -> (executionHandle != null && executionHandle.isCancelled()) || guard.isTimedOut(),
                () -> {
                    if (executionHandle != null && executionHandle.isCancelled()) {
                        return executionHandle.getCancelReason();
                    }
                    return guard.isTimedOut() ? CANCEL_REASON_TIMEOUT : null;
                }
        );
    }

    private Object executeDirectly(JobContext context) throws Throwable {
        return handler.execute(context);
    }

    private Object executeInWorker(JobContext context, Duration timeout, ExecutionHandle executionHandle) throws Throwable {
        String jobName = definition.getJobName();
        AttemptGuard attemptGuard = new AttemptGuard(null);
        // 派生独立尝试级上下文视图：永久绑定本轮 attemptGuard 超时态，即使主线程先返回或发起重试，超时 Worker 异步收尾仍确定性可见 CANCEL_REASON_TIMEOUT
        JobContext attemptContext = forkAttemptContext(context, executionHandle, attemptGuard);

        Callable<Object> rawTask = () -> {
            Thread worker = Thread.currentThread();
            attemptGuard.attachWorker(worker);
            if (executionHandle != null) {
                executionHandle.attachThread(worker);
            }
            try {
                return handler.execute(attemptContext);
            } finally {
                if (executionHandle != null) {
                    executionHandle.detachThread(worker);
                }
                // 在归还 Worker 线程前受锁保护完成退出清场，杜绝外部 Timeout/Cancel 迟到误中断池内下一任务
                attemptGuard.completeAndClearTimeoutInterrupt();
            }
        };

        // 依托 Core 模块 AsyncContext.wrap 实现四维/五维快照全链路透传并在执行后对称恢复现场
        Callable<Object> workerTask = AsyncContext.wrap(rawTask);
        Future<Object> future = submitTask(workerTask);

        try {
            if (timeout != null && !timeout.isZero() && !timeout.isNegative()) {
                return future.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            } else {
                return future.get();
            }
        } catch (TimeoutException te) {
            // 使用 cancel(false) 避免在 AttemptGuard 锁外直接发 Thread.interrupt() 泄漏至复用 Worker；中断统一由 AttemptGuard 锁内精准投递
            // 注意：超时属于单次 attempt 级取消（由 attemptGuard 暴露 CANCEL_REASON_TIMEOUT），绝不污染 executionHandle 以免阻断后续重试
            future.cancel(false);
            attemptGuard.triggerTimeoutInterrupt();
            throw new JobTimeoutException(
                    "Job [" + jobName + "] execution timed out after " + timeout,
                    jobName,
                    timeout,
                    te
            );
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause();
            throw cause != null ? cause : ee;
        } catch (InterruptedException ie) {
            future.cancel(false);
            attemptGuard.triggerTimeoutInterrupt();
            Thread.currentThread().interrupt();
            throw ie;
        }
    }

    private Future<Object> submitTask(Callable<Object> task) {
        if (workerExecutor != null) {
            return workerExecutor.submit(task);
        }
        if (taskScheduler != null) {
            return taskScheduler.submit(task);
        }
        // 兜底降级：严禁私自 new Thread 创建野线程，同步执行并返回已完成的 CompletableFuture
        try {
            return CompletableFuture.completedFuture(task.call());
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            CompletableFuture<Object> cf = new CompletableFuture<>();
            cf.completeExceptionally(ex);
            return cf;
        }
    }

    /**
     * 用于在自适应重试期间触发 JobResult.failure 退避重试的受控标记异常
     */
    static class JobExecutionFailureException extends RuntimeException {
        private final JobResult result;

        JobExecutionFailureException(JobResult result) {
            super(result != null ? result.getMessage() : "Job execution failed");
            this.result = result;
        }

        public JobResult getResult() {
            return result;
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void sneakyThrow(Throwable e) throws E {
        throw (E) e;
    }

    private String extractResultMessage(Object result) {
        if (result == null) {
            return "SUCCESS";
        }
        if (result instanceof JobResult jobResult) {
            return jobResult.getMessage() != null ? jobResult.getMessage() : (jobResult.isSuccess() ? "SUCCESS" : "FAILED");
        }
        if (result instanceof String str) {
            return str;
        }
        return result.toString();
    }

    /**
     * 转换为任务信息视图对象
     *
     * @return JobInfo
     */
    public JobInfo toJobInfo() {
        return JobInfo.builder()
                .jobName(definition.getJobName())
                .triggerType(definition.getTriggerType())
                .status(this.status)
                .cron(definition.getCron())
                .fixedRate(definition.getFixedRate())
                .fixedDelay(definition.getFixedDelay())
                .initialDelay(definition.getInitialDelay())
                .zone(resolveEffectiveZoneId().getId())
                .strategy(definition.getStrategy())
                .timeout(definition.getTimeout())
                .slowThreshold(definition.getSlowThreshold())
                .maxRetries(definition.getMaxRetries())
                .clusterLock(definition.isClusterLock())
                .clusterLockMinHoldTime(definition.getClusterLockMinHoldTime())
                .clusterLockAutoRenew(resolveEffectiveClusterLockAutoRenew())
                .fallbackMethod(definition.getFallbackMethod())
                .tenantConcurrency(resolveTenantConcurrency())
                .description(definition.getDescription())
                .tenantMode(definition.getTenantMode())
                .nextExecutionTime(resolveNextExecutionTime())
                .lastExecutionTime(this.lastExecutionTime)
                .lastDurationMs(this.lastDurationMs)
                .lastStatus(this.lastStatus)
                .lastResultMsg(this.lastResultMsg)
                .lastTraceId(this.lastTraceId)
                .executing(isExecuting())
                .build();
    }

    private Instant resolveNextExecutionTime() {
        if (this.status != JobStatus.RUNNING || TriggerType.MANUAL.equals(definition.getTriggerType())) {
            return null;
        }
        Instant now = clock.instant();
        if (TriggerType.CRON.equals(definition.getTriggerType())
                || (definition.getCron() != null && !definition.getCron().isBlank())) {
            try {
                if (definition.getCron() != null && !definition.getCron().isBlank()) {
                    CronExpression cronExpression = CronExpression.parse(definition.getCron().trim());
                    ZonedDateTime next = cronExpression.next(ZonedDateTime.ofInstant(now, resolveEffectiveZoneId()));
                    return next != null ? next.toInstant() : null;
                }
            } catch (Exception ex) {
                log.debug("Failed to calculate next execution time from cron [{}]: {}",
                        definition.getCron(), ex.getMessage());
            }
        }
        ScheduledFuture<?> future = this.scheduledFuture;
        if (future != null && !future.isCancelled() && !future.isDone()) {
            long delayMs = future.getDelay(TimeUnit.MILLISECONDS);
            if (delayMs > 0) {
                return now.plusMillis(delayMs);
            }
        }
        Duration interval = TriggerType.FIXED_RATE.equals(definition.getTriggerType())
                ? definition.getFixedRate()
                : definition.getFixedDelay();
        if (interval == null) {
            interval = definition.getFixedRate() != null ? definition.getFixedRate() : definition.getFixedDelay();
        }
        if (interval != null && !interval.isZero() && !interval.isNegative()) {
            // FIXED_DELAY 任务正在执行中时，下一次触发最早也只能发生在本次结束后的 interval 之后，避免误用 lastExecutionTime 估算偏早
            if (TriggerType.FIXED_DELAY.equals(definition.getTriggerType()) && isExecuting()) {
                return now.plus(interval);
            }
            Instant base = this.lastExecutionTime;
            if (base != null) {
                Instant candidate = base.plus(interval);
                if (candidate.isAfter(now)) {
                    return candidate;
                }
            } else if (definition.getInitialDelay() != null
                    && !definition.getInitialDelay().isZero()
                    && !definition.getInitialDelay().isNegative()) {
                return now.plus(definition.getInitialDelay());
            }
            return now.plus(interval);
        }
        return null;
    }

    /**
     * 根据任务定义构建对应的 Trigger
     */
    public static Trigger buildTrigger(JobDefinition definition) {
        return buildTrigger(definition, null);
    }

    /**
     * 根据任务定义与可选全局默认时区构建对应的 Trigger
     */
    public static Trigger buildTrigger(JobDefinition definition, ZoneId fallbackZone) {
        if (TriggerType.MANUAL.equals(definition.getTriggerType())) {
            return null;
        }
        if (definition.getCron() != null && !definition.getCron().isBlank()) {
            ZoneId effectiveZone = JobIdentitySupport.resolveZoneId(
                    definition.getZone(), fallbackZone != null ? fallbackZone.getId() : null);
            return new CronTrigger(definition.getCron().trim(), effectiveZone);
        }
        if (definition.getFixedRate() != null) {
            PeriodicTrigger periodicTrigger = new PeriodicTrigger(definition.getFixedRate());
            periodicTrigger.setFixedRate(true);
            if (definition.getInitialDelay() != null) {
                periodicTrigger.setInitialDelay(definition.getInitialDelay());
            }
            return periodicTrigger;
        }
        if (definition.getFixedDelay() != null) {
            PeriodicTrigger periodicTrigger = new PeriodicTrigger(definition.getFixedDelay());
            periodicTrigger.setFixedRate(false);
            if (definition.getInitialDelay() != null) {
                periodicTrigger.setInitialDelay(definition.getInitialDelay());
            }
            return periodicTrigger;
        }
        return null;
    }

    private void publishEvent(ApplicationEvent event) {
        if (eventPublisher != null) {
            try {
                eventPublisher.publishEvent(event);
            } catch (Throwable t) {
                rethrowIfFatalError(t);
                log.warn("Failed to publish job event [{}]: {}", event.getClass().getSimpleName(), t.getMessage());
            }
        }
    }

    private void saveExecutionRecord(String traceId, String tenantId, TriggerType triggerType, Instant fireTime, Instant finishTime,
                                     Long durationMs, String status, String resultMsg, String errorMsg,
                                     String errorStack, int retryCount, List<String> logs) {
        if (logStorageProvider == null) {
            return;
        }
        try {
            JobExecutionRecord record = JobExecutionRecord.builder()
                    .id(IdUtil.fastSimpleUUID())
                    .jobName(definition.getJobName())
                    .traceId(traceId)
                    .nodeId(nodeId)
                    .tenantId(tenantId)
                    .triggerType(triggerType)
                    .fireTime(fireTime)
                    .finishTime(finishTime)
                    .durationMs(durationMs)
                    .status(status)
                    .resultMsg(resultMsg)
                    .errorMessage(errorMsg)
                    .errorStack(errorStack)
                    .retryCount(retryCount)
                    .logs(logs != null ? new ArrayList<>(logs) : Collections.emptyList())
                    .build();
            logStorageProvider.saveLog(record);
            maybeCleanExpiredLogs();
        } catch (Throwable t) {
            rethrowIfFatalError(t);
            log.warn("Failed to persist execution log for job [{}]: {}", definition.getJobName(), t.getMessage());
        }
    }

    private void maybeCleanExpiredLogs() {
        Duration logRetention = resolveLogRetention();
        Duration cleanupInterval = resolveLogCleanupInterval();
        if (logRetention == null || logRetention.isZero() || logRetention.isNegative()
                || cleanupInterval == null || cleanupInterval.isZero() || cleanupInterval.isNegative()) {
            return;
        }
        long intervalMs = cleanupInterval.toMillis();
        if (intervalMs <= 0) {
            return;
        }
        // 使用单调时钟毫秒（规避 0 值初始哨兵），免疫 NTP 挂钟回拨导致永久不清理
        long nowMonoMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) & Long.MAX_VALUE);
        while (true) {
            long lastMs = lastLogCleanupEpochMs.get();
            if (lastMs > 0L && (nowMonoMs - lastMs) >= 0L && (nowMonoMs - lastMs) < intervalMs) {
                return;
            }
            if (lastLogCleanupEpochMs.compareAndSet(lastMs, nowMonoMs)) {
                logStorageProvider.cleanExpiredLogs(logRetention);
                return;
            }
        }
    }

    private ZoneId resolveEffectiveZoneId() {
        return JobIdentitySupport.resolveZoneId(
                definition.getZone(), properties != null ? properties.getZone() : null);
    }

    private boolean resolveEffectiveClusterLockAutoRenew() {
        if (definition.hasExplicitClusterLockAutoRenew()) {
            return definition.isClusterLockAutoRenew();
        }
        if (properties != null && properties.getClusterLock() != null) {
            return properties.getClusterLock().isAutoRenew();
        }
        return true;
    }

    private Map<String, Object> resolveEffectiveParams(Map<String, Object> runtimeParams) {
        Map<String, Object> defaults = definition.getDefaultParams();
        boolean hasDefaults = defaults != null && !defaults.isEmpty();
        boolean hasRuntime = runtimeParams != null && !runtimeParams.isEmpty();
        if (!hasDefaults && !hasRuntime) {
            return Collections.emptyMap();
        }
        if (!hasDefaults) {
            return Collections.unmodifiableMap(new LinkedHashMap<>(runtimeParams));
        }
        if (!hasRuntime) {
            return Collections.unmodifiableMap(new LinkedHashMap<>(defaults));
        }
        Map<String, Object> merged = new LinkedHashMap<>(defaults);
        merged.putAll(runtimeParams);
        return Collections.unmodifiableMap(merged);
    }

    private Duration resolveLogCleanupInterval() {
        if (properties != null) {
            return properties.getLogCleanupInterval();
        }
        return Duration.ofHours(1);
    }

    private int resolveMaxLogLines() {
        if (properties != null && properties.getMaxLogLinesPerExecution() > 0) {
            return properties.getMaxLogLinesPerExecution();
        }
        return JobContext.DEFAULT_MAX_LOG_LINES;
    }

    private int resolveMaxLogLineLength() {
        if (properties != null) {
            return properties.getMaxLogLineLength();
        }
        return JobContext.DEFAULT_MAX_LOG_LINE_LENGTH;
    }

    private Duration resolveLogRetention() {
        if (properties != null) {
            return properties.getLogRetention();
        }
        return Duration.ofDays(7);
    }

    private double resolveRetryMultiplier() {
        if (definition.getRetryMultiplier() != null && Double.isFinite(definition.getRetryMultiplier())
                && definition.getRetryMultiplier() >= 1.0d) {
            return definition.getRetryMultiplier();
        }
        if (properties != null && properties.getRetry() != null
                && Double.isFinite(properties.getRetry().getMultiplier())
                && properties.getRetry().getMultiplier() >= 1.0d) {
            return properties.getRetry().getMultiplier();
        }
        return 2.0d;
    }

    private Duration resolveMaxRetryDelay() {
        if (definition.getMaxRetryDelay() != null && !definition.getMaxRetryDelay().isZero()
                && !definition.getMaxRetryDelay().isNegative()) {
            return definition.getMaxRetryDelay();
        }
        if (properties != null && properties.getRetry() != null
                && properties.getRetry().getMaxDelay() != null
                && !properties.getRetry().getMaxDelay().isZero()
                && !properties.getRetry().getMaxDelay().isNegative()) {
            return properties.getRetry().getMaxDelay();
        }
        return Duration.ofSeconds(60);
    }

    private boolean resolveRetryJitter() {
        if (definition.getRetryJitter() != null) {
            return definition.getRetryJitter();
        }
        if (properties != null && properties.getRetry() != null) {
            return properties.getRetry().isJitter();
        }
        return true;
    }

    private boolean resolveRetrySkipFatalExceptions() {
        if (definition.getRetrySkipFatalExceptions() != null) {
            return definition.getRetrySkipFatalExceptions();
        }
        if (properties != null && properties.getRetry() != null) {
            return properties.getRetry().isSkipFatalExceptions();
        }
        return false;
    }

    private static long elapsedMillisSince(long startNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
    }

    private static void rethrowIfFatalError(Throwable t) {
        if (t instanceof VirtualMachineError || t instanceof LinkageError) {
            throw (Error) t;
        }
    }

    private static boolean isInterruptedCause(Throwable t) {
        Throwable cursor = t;
        int depth = 0;
        while (cursor != null && depth++ < 16) {
            if (cursor instanceof InterruptedException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    /**
     * 单次任务调度的受锁保护并发执行与协作取消句柄
     * <p>
     * 追踪本次执行关联的全部活跃线程（含外层重试退避线程、Worker 线程及并行 ITERATE 多租户线程），
     * 并以细粒度 {@link ReentrantLock} 原子封锁中断投递与线程归还清场窗口，彻底根治向复用池线程误发中断的竞态。
     * </p>
     */
    private static final class ExecutionHandle {
        private final ReentrantLock stateLock = new ReentrantLock();
        private final Set<Thread> activeThreads = Collections.newSetFromMap(new IdentityHashMap<>());
        private volatile boolean finished;
        private volatile boolean cancelled;
        private volatile String cancelReason;
        private volatile boolean interruptDelivered;

        void attachThread(Thread thread) {
            if (thread == null) {
                return;
            }
            stateLock.lock();
            try {
                if (!finished) {
                    activeThreads.add(thread);
                    if (interruptDelivered) {
                        thread.interrupt();
                    }
                }
            } finally {
                if (stateLock.isHeldByCurrentThread()) {
                    stateLock.unlock();
                }
            }
        }

        void detachThread(Thread thread) {
            if (thread == null) {
                return;
            }
            stateLock.lock();
            try {
                activeThreads.remove(thread);
                if (interruptDelivered && thread == Thread.currentThread()) {
                    Thread.interrupted();
                }
            } finally {
                if (stateLock.isHeldByCurrentThread()) {
                    stateLock.unlock();
                }
            }
        }

        boolean cancel(String reason, boolean interruptThreads) {
            stateLock.lock();
            try {
                if (finished) {
                    return false;
                }
                if (!cancelled) {
                    cancelled = true;
                    cancelReason = reason;
                }
                if (interruptThreads) {
                    interruptDelivered = true;
                    for (Thread t : activeThreads) {
                        if (t != null && t.isAlive()) {
                            t.interrupt();
                        }
                    }
                }
                return true;
            } finally {
                if (stateLock.isHeldByCurrentThread()) {
                    stateLock.unlock();
                }
            }
        }

        void clearThreadInterruptIfCancelled() {
            stateLock.lock();
            try {
                if (interruptDelivered) {
                    Thread.interrupted();
                }
            } finally {
                if (stateLock.isHeldByCurrentThread()) {
                    stateLock.unlock();
                }
            }
        }

        void markFinished() {
            stateLock.lock();
            try {
                finished = true;
                activeThreads.clear();
                if (interruptDelivered) {
                    Thread.interrupted();
                }
            } finally {
                if (stateLock.isHeldByCurrentThread()) {
                    stateLock.unlock();
                }
            }
        }

        boolean isFinished() {
            return finished;
        }

        boolean isCancelled() {
            return cancelled;
        }

        String getCancelReason() {
            return cancelReason;
        }

        boolean isManualInterrupt() {
            return CANCEL_REASON_MANUAL_INTERRUPT.equals(cancelReason);
        }
    }

    /**
     * 单次尝试级超时看门狗防误杀守卫
     * <p>
     * 在 {@link ReentrantLock} 临界区内原子仲裁“看门狗发出中断”与“Worker 结束清场归还线程池”的先后顺序，
     * 确保 Worker 离开 {@code finally} 之后看门狗绝不可能再触发迟到的 {@link Thread#interrupt()}。
     * </p>
     */
    private static final class AttemptGuard {
        private final ReentrantLock attemptLock = new ReentrantLock();
        private Thread workerThread;
        private boolean finished;
        private volatile boolean timedOut;

        private AttemptGuard(Thread initialWorker) {
            this.workerThread = initialWorker;
        }

        void attachWorker(Thread worker) {
            attemptLock.lock();
            try {
                if (!finished) {
                    this.workerThread = worker;
                    if (timedOut && worker != null && worker.isAlive()) {
                        worker.interrupt();
                    }
                }
            } finally {
                if (attemptLock.isHeldByCurrentThread()) {
                    attemptLock.unlock();
                }
            }
        }

        void triggerTimeoutInterrupt() {
            attemptLock.lock();
            try {
                if (finished) {
                    return;
                }
                timedOut = true;
                if (workerThread != null && workerThread.isAlive()) {
                    workerThread.interrupt();
                }
            } finally {
                if (attemptLock.isHeldByCurrentThread()) {
                    attemptLock.unlock();
                }
            }
        }

        void completeAndClearTimeoutInterrupt() {
            attemptLock.lock();
            try {
                finished = true;
                Thread bound = this.workerThread;
                this.workerThread = null;
                if (timedOut && bound == Thread.currentThread()) {
                    Thread.interrupted();
                }
            } finally {
                if (attemptLock.isHeldByCurrentThread()) {
                    attemptLock.unlock();
                }
            }
        }

        boolean isTimedOut() {
            return timedOut;
        }
    }

    private String getStackTraceString(Throwable t) {
        if (t == null) {
            return null;
        }
        java.io.StringWriter sw = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(sw));
        return sw.toString();
    }
}
