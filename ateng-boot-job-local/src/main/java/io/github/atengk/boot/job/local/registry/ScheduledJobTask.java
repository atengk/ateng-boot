package io.github.atengk.boot.job.local.registry;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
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

    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicReference<Thread> executingThread = new AtomicReference<>();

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
        activeExecutions.incrementAndGet();
        Runnable rawWorkerTask = () -> {
            try {
                executeInternal(triggerType, Collections.emptyMap(), false, true);
            } catch (JobTimeoutException ex) {
                log.warn("Job [{}] scheduled execution timed out: {}", definition.getJobName(), ex.getMessage());
            } catch (Throwable ex) {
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
            if (claimedPending) {
                pendingDiscardDispatch.set(false);
            }
            activeExecutions.decrementAndGet();
            log.error("Failed to dispatch scheduled job [{}] onto workerExecutor: {}",
                    definition.getJobName(), submitEx.getMessage(), submitEx);
            invokeOnCompleteSafely(onComplete);
        }
    }

    private void invokeOnCompleteSafely(Runnable onComplete) {
        if (onComplete == null) {
            return;
        }
        try {
            onComplete.run();
        } catch (Throwable ex) {
            log.warn("Post-execution callback failed for job [{}]: {}", definition.getJobName(), ex.getMessage(), ex);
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
                CompletableFuture<JobResult> failed = new CompletableFuture<>();
                failed.completeExceptionally(ex);
                return failed;
            }
        }
        CompletableFuture<JobResult> future = new CompletableFuture<>();
        activeExecutions.incrementAndGet();
        Runnable rawWorkerTask = () -> {
            try {
                JobResult result = executeInternal(TriggerType.MANUAL, safeParams, false, true);
                future.complete(result);
            } catch (Throwable ex) {
                future.completeExceptionally(ex);
            }
        };
        try {
            workerExecutor.execute(AsyncContext.wrap(rawWorkerTask));
        } catch (Throwable submitEx) {
            activeExecutions.decrementAndGet();
            throw submitEx;
        }
        return future;
    }

    /**
     * 执行任务核心管道（集成四阶并发重叠策略、MDC 链路追踪与全上下文透传防御）
     */
    protected JobResult executeInternal(TriggerType triggerType, Map<String, Object> runtimeParams) {
        return executeInternal(triggerType, runtimeParams, true, false);
    }

    protected JobResult executeInternal(TriggerType triggerType, Map<String, Object> runtimeParams,
                                        boolean allowNestedWorker, boolean alreadyCounted) {
        OverlappingStrategy strategy = definition.getStrategy() != null ? definition.getStrategy() : OverlappingStrategy.DISCARD;
        String jobName = definition.getJobName();
        Map<String, Object> params = resolveEffectiveParams(runtimeParams);

        // 1. 抓取调用方当前线程上下文现场
        String previousTraceId = MDC.get("traceId");
        String previousUser = UserContextHolder.getExplicit();
        TenantContextHolder.TenantSnapshot previousTenant = TenantContextHolder.capturePrevious();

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

        if (!alreadyCounted) {
            activeExecutions.incrementAndGet();
        }
        try {
            switch (strategy) {
                case DISCARD:
                    if (!lock.tryLock()) {
                        log.info("Job [{}] execution skipped due to overlapping DISCARD policy (previous execution is still running)", jobName);
                        this.lastStatus = "DISCARDED";
                        this.lastResultMsg = "Skipped due to overlapping DISCARD policy";
                        saveExecutionRecord(traceId, resolveRecordTenantId(params), triggerType, Instant.now(), Instant.now(), 0L, "DISCARDED",
                                "Skipped due to overlapping DISCARD policy", null, null, 0, Collections.emptyList());
                        publishEvent(new JobDiscardedEvent(this, jobName, triggerType, traceId,
                                DiscardReason.OVERLAPPING_DISCARD, "Skipped due to overlapping DISCARD policy"));
                        return JobResult.builder().success(false).message("Skipped due to overlapping DISCARD policy").build();
                    }
                    return executeUnderLock(triggerType, params, traceId, allowNestedWorker);

                case QUEUE:
                    try {
                        lock.lockInterruptibly();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        log.warn("Job [{}] interrupted while waiting for lock in QUEUE policy", jobName);
                        return JobResult.failure("Interrupted while waiting in QUEUE policy");
                    }
                    return executeUnderLock(triggerType, params, traceId, allowNestedWorker);

                case CONCURRENT:
                    return executeWithClusterLock(triggerType, params, traceId, allowNestedWorker);

                case INTERRUPT:
                    Thread runningThread = executingThread.get();
                    if (runningThread != null && runningThread.isAlive() && runningThread != Thread.currentThread()) {
                        log.warn("Job [{}] interrupting previous active thread [{}] due to INTERRUPT policy", jobName, runningThread.getName());
                        runningThread.interrupt();
                    }
                    try {
                        lock.lockInterruptibly();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        log.warn("Job [{}] interrupted while waiting for lock in INTERRUPT policy", jobName);
                        return JobResult.failure("Interrupted while waiting in INTERRUPT policy");
                    }
                    return executeUnderLock(triggerType, params, traceId, allowNestedWorker);

                default:
                    throw new IllegalStateException("Unsupported overlapping strategy: " + strategy);
            }
        } finally {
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
                                       String traceId, boolean allowNestedWorker) {
        try {
            return executeWithClusterLock(triggerType, params, traceId, allowNestedWorker);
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
        return executeWithClusterLock(triggerType, params, traceId, true);
    }

    protected JobResult executeWithClusterLock(TriggerType triggerType, Map<String, Object> params,
                                               String traceId, boolean allowNestedWorker) {
        if (definition.isClusterLock() && clusterLockProvider != null) {
            Duration leaseTime = resolveClusterLockLeaseTime();
            Duration minHoldTime = resolveClusterLockMinHoldTime();
            String jobName = definition.getJobName();
            JobLockHandle lockHandle;
            try {
                lockHandle = clusterLockProvider.tryLock(jobName, leaseTime);
            } catch (Throwable ex) {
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
                    return doExecute(triggerType, params, traceId, allowNestedWorker, null);
                }

                Instant now = Instant.now();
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
                    saveExecutionRecord(traceId, resolveRecordTenantId(params), triggerType, Instant.now(), Instant.now(), 0L, "SKIPPED_CLUSTER_LOCKED",
                            "Skipped: cluster lock held by another node", null, null, 0, Collections.emptyList());
                }
                publishEvent(new JobDiscardedEvent(this, jobName, triggerType, traceId,
                        DiscardReason.CLUSTER_LOCKED, "Skipped: cluster lock held by another node"));
                return JobResult.builder().success(true).message("Skipped: cluster lock held by another node").build();
            }

            AtomicBoolean lockFinished = new AtomicBoolean(false);
            AtomicBoolean lockRenewFailed = new AtomicBoolean(false);
            ScheduledFuture<?> renewFuture = startClusterLockWatchdog(
                    jobName, triggerType, traceId, lockHandle, leaseTime, lockFinished, lockRenewFailed);
            try {
                return doExecute(triggerType, params, traceId, allowNestedWorker, lockRenewFailed);
            } finally {
                lockFinished.set(true);
                if (renewFuture != null) {
                    renewFuture.cancel(false);
                }
                if (lockRenewFailed.get() && isInterruptOnRenewFailure()) {
                    // 清除仅由续期失败中断置位的中断标志，避免影响 unlock/Redis/JDBC 归还与池化 Worker 复用
                    Thread.interrupted();
                }
                if (minHoldTime != null && !minHoldTime.isZero() && !minHoldTime.isNegative()) {
                    clusterLockProvider.unlock(lockHandle, minHoldTime);
                } else {
                    clusterLockProvider.unlock(lockHandle);
                }
            }
        }
        return doExecute(triggerType, params, traceId, allowNestedWorker, null);
    }

    private ScheduledFuture<?> startClusterLockWatchdog(String jobName,
                                                        TriggerType triggerType,
                                                        String traceId,
                                                        JobLockHandle lockHandle,
                                                        Duration leaseTime,
                                                        AtomicBoolean lockFinished,
                                                        AtomicBoolean lockRenewFailed) {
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
        AtomicReference<ScheduledFuture<?>> renewFutureRef = new AtomicReference<>();

        Runnable renewTask = () -> {
            if (lockFinished.get()) {
                return;
            }
            if (maxRenewDuration != null && !maxRenewDuration.isZero() && !maxRenewDuration.isNegative()) {
                Duration heldDuration = Duration.between(lockStartTime, clock.instant());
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
                boolean renewed = clusterLockProvider.renew(lockHandle, leaseTime);
                if (!renewed) {
                    handleRenewFailure(jobName, triggerType, traceId, renewFutureRef, lockRenewFailed, null,
                            "Cluster lock auto-renew returned false for job [" + jobName + "] on node [" + nodeId + "]");
                }
            } catch (Throwable ex) {
                handleRenewFailure(jobName, triggerType, traceId, renewFutureRef, lockRenewFailed, ex,
                        "Cluster lock auto-renew threw exception for job [" + jobName + "] on node [" + nodeId + "]: " + ex.getMessage());
            }
        };

        try {
            ScheduledFuture<?> future = taskScheduler.scheduleWithFixedDelay(
                    renewTask, Instant.now().plusMillis(renewIntervalMs), Duration.ofMillis(renewIntervalMs));
            renewFutureRef.set(future);
            return future;
        } catch (Throwable ex) {
            log.warn("Failed to schedule cluster lock auto-renew watchdog for job [{}]: {}", jobName, ex.getMessage());
            return null;
        }
    }

    private void handleRenewFailure(String jobName,
                                    TriggerType triggerType,
                                    String traceId,
                                    AtomicReference<ScheduledFuture<?>> renewFutureRef,
                                    AtomicBoolean lockRenewFailed,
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
        if (interruptWorker) {
            Thread worker = executingThread.get();
            if (worker != null && worker.isAlive()) {
                worker.interrupt();
            }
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
        return doExecute(triggerType, params, traceId, true, null);
    }

    protected JobResult doExecute(TriggerType triggerType, Map<String, Object> params, String traceId,
                                  boolean allowNestedWorker, AtomicBoolean lockRenewFailed) {
        Instant startTime = Instant.now();
        this.lastExecutionTime = startTime;
        this.lastTraceId = traceId;
        String jobName = definition.getJobName();

        JobContext outerContext = buildExecutionContext(triggerType, params, traceId, startTime, resolveInitialTenantId(params));
        List<LocalJobInterceptor> activeInterceptors = getEffectiveInterceptors();
        if (activeInterceptors.isEmpty()) {
            return executeDispatchedBody(triggerType, params, traceId, startTime, outerContext,
                    allowNestedWorker, lockRenewFailed).result();
        }

        int passedIndex = -1;
        JobResult finalResult = null;
        Throwable executionThrowable = null;
        try {
            // 1. 前置拦截正序判定
            for (int i = 0; i < activeInterceptors.size(); i++) {
                LocalJobInterceptor interceptor = activeInterceptors.get(i);
                boolean proceed;
                try {
                    proceed = interceptor.preHandle(outerContext);
                } catch (Throwable preEx) {
                    executionThrowable = preEx;
                    long duration = Duration.between(startTime, Instant.now()).toMillis();
                    String rejectMsg = "Skipped: interceptor [" + interceptor.getClass().getSimpleName()
                            + "] preHandle threw exception: " + preEx.getMessage();
                    this.lastDurationMs = duration;
                    this.lastStatus = "DISCARDED";
                    this.lastResultMsg = rejectMsg;
                    log.error("LocalJobInterceptor [{}] preHandle failed for job [{}]: {}",
                            interceptor.getClass().getSimpleName(), jobName, preEx.getMessage(), preEx);
                    saveExecutionRecord(traceId, outerContext.getTenantId(), triggerType, startTime, Instant.now(), duration, "DISCARDED",
                            rejectMsg, preEx.getMessage(), getStackTraceString(preEx), 0, outerContext.getLogs());
                    publishEvent(new JobDiscardedEvent(this, jobName, triggerType, traceId,
                            DiscardReason.INTERCEPTOR_REJECTED, rejectMsg));
                    finalResult = JobResult.failure(rejectMsg);
                    return finalResult;
                }
                if (!proceed) {
                    long duration = Duration.between(startTime, Instant.now()).toMillis();
                    String rejectMsg = "Skipped: rejected by interceptor [" + interceptor.getClass().getSimpleName() + "]";
                    this.lastDurationMs = duration;
                    this.lastStatus = "DISCARDED";
                    this.lastResultMsg = rejectMsg;
                    saveExecutionRecord(traceId, outerContext.getTenantId(), triggerType, startTime, Instant.now(), duration, "DISCARDED",
                            rejectMsg, null, null, 0, outerContext.getLogs());
                    publishEvent(new JobDiscardedEvent(this, jobName, triggerType, traceId,
                            DiscardReason.INTERCEPTOR_REJECTED, rejectMsg));
                    finalResult = JobResult.builder().success(false).message(rejectMsg).build();
                    return finalResult;
                }
                passedIndex = i;
            }

            // 2. 分派单次或全租户遍历执行（内部已完成状态记录与事件发布）
            ExecutionOutcome outcome = executeDispatchedBody(triggerType, params, traceId, startTime, outerContext,
                    allowNestedWorker, lockRenewFailed);
            finalResult = outcome.result();
            executionThrowable = outcome.exception();

            // 3. 正常或降级完成后正序执行 postHandle（隔离后置处理异常，防止重复落盘终态事件冲突）
            if (executionThrowable == null) {
                for (LocalJobInterceptor interceptor : activeInterceptors) {
                    try {
                        interceptor.postHandle(outerContext, finalResult);
                    } catch (Throwable postEx) {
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
            // 4. 终态对已通过 preHandle 的拦截器严格逆序执行 afterCompletion
            triggerAfterCompletion(activeInterceptors, passedIndex, outerContext, finalResult, executionThrowable);
        }
    }

    private ExecutionOutcome executeDispatchedBody(TriggerType triggerType, Map<String, Object> params, String traceId,
                                                   Instant startTime, JobContext outerContext,
                                                   boolean allowNestedWorker, AtomicBoolean lockRenewFailed) {
        if (definition.getTenantMode() == JobTenantMode.ITERATE) {
            return new ExecutionOutcome(doExecuteIterate(triggerType, params, traceId, startTime, lockRenewFailed), null);
        }
        return doExecuteSingle(triggerType, outerContext, startTime, allowNestedWorker, lockRenewFailed);
    }

    private ExecutionOutcome doExecuteSingle(TriggerType triggerType, JobContext context, Instant startTime,
                                             boolean allowNestedWorker, AtomicBoolean lockRenewFailed) {
        String jobName = definition.getJobName();
        String traceId = context.getTraceId();
        String tenantId = context.getTenantId();
        AtomicInteger retryCount = new AtomicInteger(0);

        try {
            log.debug("Executing job [{}] triggered by [{}] with traceId [{}]", jobName, triggerType, traceId);
            Object result = executeWithRetryAndTimeout(context, retryCount, allowNestedWorker, lockRenewFailed);

            long duration = Duration.between(startTime, Instant.now()).toMillis();
            this.lastDurationMs = duration;

            if (result instanceof JobResult jobResult && !jobResult.isSuccess()) {
                this.lastStatus = "FAILED";
                String resultMsg = extractResultMessage(jobResult);
                this.lastResultMsg = resultMsg;
                saveExecutionRecord(traceId, tenantId, triggerType, startTime, Instant.now(), duration, "FAILED",
                        resultMsg, jobResult.getMessage(), null, retryCount.get(), context.getLogs());
                publishEvent(new JobFailedEvent(this, jobName, triggerType, traceId, duration, retryCount.get(), null, resultMsg));
                return new ExecutionOutcome(jobResult, null);
            }

            this.lastStatus = "SUCCESS";
            String resultMsg = extractResultMessage(result);
            this.lastResultMsg = resultMsg;
            saveExecutionRecord(traceId, tenantId, triggerType, startTime, Instant.now(), duration, "SUCCESS",
                    resultMsg, null, null, retryCount.get(), context.getLogs());
            publishEvent(new JobSuccessEvent(this, jobName, triggerType, traceId, duration, result));
            JobResult finalResult = (result instanceof JobResult jobResult) ? jobResult : JobResult.success(resultMsg, result);
            return new ExecutionOutcome(finalResult, null);
        } catch (JobExecutionFailureException ex) {
            long duration = Duration.between(startTime, Instant.now()).toMillis();
            this.lastDurationMs = duration;
            this.lastStatus = "FAILED";
            JobResult jobResult = ex.getResult();
            String resultMsg = extractResultMessage(jobResult);
            this.lastResultMsg = resultMsg;
            saveExecutionRecord(traceId, tenantId, triggerType, startTime, Instant.now(), duration, "FAILED",
                    resultMsg, jobResult.getMessage(), null, retryCount.get(), context.getLogs());
            publishEvent(new JobFailedEvent(this, jobName, triggerType, traceId, duration, retryCount.get(), null, resultMsg));
            return new ExecutionOutcome(jobResult, null);
        } catch (JobTimeoutException ex) {
            // 始终先记录 TIMEOUT 状态并广播 JobTimeoutEvent，保障指标与防风暴告警不漏报
            long duration = Duration.between(startTime, Instant.now()).toMillis();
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
                    saveExecutionRecord(traceId, tenantId, triggerType, startTime, Instant.now(), duration, "TIMEOUT",
                            fallbackSummary, ex.getMessage(), getStackTraceString(ex), retryCount.get(), context.getLogs());
                    return new ExecutionOutcome(fallbackResult, null);
                }
            } catch (Throwable fallbackEx) {
                if (fallbackEx == ex) {
                    saveExecutionRecord(traceId, tenantId, triggerType, startTime, Instant.now(), duration, "TIMEOUT",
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
                saveExecutionRecord(traceId, tenantId, triggerType, startTime, Instant.now(), duration, "TIMEOUT",
                        this.lastResultMsg, this.lastResultMsg, getStackTraceString(wrappedFallbackEx),
                        retryCount.get(), context.getLogs());
                throw wrappedFallbackEx;
            }

            saveExecutionRecord(traceId, tenantId, triggerType, startTime, Instant.now(), duration, "TIMEOUT",
                    ex.getMessage(), ex.getMessage(), getStackTraceString(ex), retryCount.get(), context.getLogs());
            throw ex;
        } catch (Throwable ex) {
            long duration = Duration.between(startTime, Instant.now()).toMillis();
            this.lastDurationMs = duration;
            this.lastStatus = "FAILED";
            this.lastResultMsg = ex.getMessage();
            log.error("Execution failed for job [{}] with exception: {}", jobName, ex.getMessage(), ex);
            saveExecutionRecord(traceId, tenantId, triggerType, startTime, Instant.now(), duration, "FAILED",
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
                log.warn("LocalJobInterceptor [{}] afterCompletion threw exception for job [{}]: {}",
                        interceptor.getClass().getSimpleName(), definition.getJobName(), cleanupEx.getMessage(), cleanupEx);
            }
        }
    }

    private JobResult doExecuteIterate(TriggerType triggerType, Map<String, Object> params, String traceId,
                                       Instant startTime, AtomicBoolean lockRenewFailed) {
        String jobName = definition.getJobName();
        TenantProvider provider = this.tenantProvider != null ? this.tenantProvider : new DefaultTenantProvider();
        List<String> rawTenantIds = provider.getTenantIds();
        List<String> tenantIds = new ArrayList<>();
        if (rawTenantIds != null) {
            for (String tid : rawTenantIds) {
                if (tid != null && !tid.isBlank()) {
                    tenantIds.add(tid.trim());
                }
            }
        }
        if (tenantIds.isEmpty()) {
            log.warn("Job [{}] in ITERATE tenant mode found no active tenants from TenantProvider, skipping execution", jobName);
            String msg = "无有效租户，跳过全租户轮询调度";
            long duration = Duration.between(startTime, Instant.now()).toMillis();
            this.lastDurationMs = duration;
            this.lastStatus = "SUCCESS";
            this.lastResultMsg = msg;
            saveExecutionRecord(traceId, null, triggerType, startTime, Instant.now(), duration, "SUCCESS",
                    msg, null, null, 0, Collections.emptyList());
            publishEvent(new JobSuccessEvent(this, jobName, triggerType, traceId, duration, msg));
            return JobResult.success(msg);
        }

        int total = tenantIds.size();
        int concurrency = resolveTenantConcurrency();
        TenantIterationStats stats = new TenantIterationStats();

        if (concurrency > 1 && workerExecutor != null) {
            doExecuteIterateParallel(tenantIds, concurrency, triggerType, params, traceId, stats, lockRenewFailed);
        } else {
            for (String tenantId : tenantIds) {
                if (lockRenewFailed != null && lockRenewFailed.get() && isInterruptOnRenewFailure()) {
                    stats.failureCount.incrementAndGet();
                    stats.errorMessages.add("租户 [" + tenantId + "] 因集群锁续期失败停止调度");
                    continue;
                }
                executeForSingleTenant(tenantId, triggerType, params, traceId, true, stats, lockRenewFailed);
            }
        }

        int successCount = stats.successCount.get();
        int failureCount = stats.failureCount.get();
        long duration = Duration.between(startTime, Instant.now()).toMillis();
        this.lastDurationMs = duration;
        boolean allSuccess = (failureCount == 0);
        String summary = String.format("完成 %d/%d 租户调度，成功 %d，失败 %d%s",
                total, total, successCount, failureCount,
                stats.errorMessages.isEmpty() ? "" : "，详情: " + String.join("; ", stats.errorMessages));

        this.lastStatus = allSuccess ? "SUCCESS" : (successCount > 0 ? "PARTIAL_SUCCESS" : "FAILED");
        this.lastResultMsg = summary;

        List<String> logs = new ArrayList<>(stats.aggregatedLogs);
        saveExecutionRecord(traceId, null, triggerType, startTime, Instant.now(), duration, this.lastStatus,
                summary, allSuccess ? null : summary, null, stats.totalRetryCount.get(), logs);

        if (allSuccess) {
            publishEvent(new JobSuccessEvent(this, jobName, triggerType, traceId, duration, summary));
            return JobResult.success(summary);
        } else {
            publishEvent(new JobFailedEvent(this, jobName, triggerType, traceId, duration, stats.totalRetryCount.get(), null, summary));
            return JobResult.failure(summary);
        }
    }

    private void doExecuteIterateParallel(List<String> tenantIds, int concurrency, TriggerType triggerType,
                                          Map<String, Object> params, String traceId, TenantIterationStats stats,
                                          AtomicBoolean lockRenewFailed) {
        Semaphore semaphore = new Semaphore(concurrency);
        List<CompletableFuture<Void>> futures = new ArrayList<>(tenantIds.size());

        for (int i = 0; i < tenantIds.size(); i++) {
            String tenantId = tenantIds.get(i);
            try {
                semaphore.acquire();
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                for (int j = i; j < tenantIds.size(); j++) {
                    String skippedTenant = tenantIds.get(j);
                    stats.failureCount.incrementAndGet();
                    stats.errorMessages.add("租户 [" + skippedTenant + "] 因并发调度被中断而未执行");
                }
                break;
            }

            // 外层已由当前并发分发投入受管 Worker 池执行；超时通过独立调度器延时中断当前 Worker 线程实现，彻底杜绝同池嵌套饥饿死锁
            Runnable rawTenantTask = () -> {
                try {
                    executeForSingleTenant(tenantId, triggerType, params, traceId, false, stats, lockRenewFailed);
                } finally {
                    semaphore.release();
                }
            };
            Runnable wrappedTenantTask = AsyncContext.wrap(rawTenantTask);
            try {
                CompletableFuture<Void> future = CompletableFuture.runAsync(wrappedTenantTask, workerExecutor);
                futures.add(future);
            } catch (Throwable submitEx) {
                semaphore.release();
                stats.failureCount.incrementAndGet();
                stats.errorMessages.add("租户 [" + tenantId + "] 提交执行失败: " + submitEx.getMessage());
                log.error("Failed to submit concurrent tenant task for job [{}], tenant [{}]: {}",
                        definition.getJobName(), tenantId, submitEx.getMessage(), submitEx);
            }
        }

        if (!futures.isEmpty()) {
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        }
    }

    private void executeForSingleTenant(String tenantId, TriggerType triggerType, Map<String, Object> params,
                                        String traceId, boolean allowNestedWorker, TenantIterationStats stats,
                                        AtomicBoolean lockRenewFailed) {
        String jobName = definition.getJobName();
        TenantContextHolder.TenantSnapshot tenantSnapshot = TenantContextHolder.capturePrevious();
        try {
            TenantContextHolder.setTenantId(tenantId);
            JobContext tenantContext = buildExecutionContext(triggerType, params, traceId, Instant.now(), tenantId);
            tenantContext.log("Starting execution for tenant [" + tenantId + "]");
            AtomicInteger retryCount = new AtomicInteger(0);
            Object result = executeWithRetryAndTimeout(tenantContext, retryCount, allowNestedWorker, lockRenewFailed);
            stats.totalRetryCount.addAndGet(retryCount.get());
            stats.aggregatedLogs.addAll(tenantContext.getLogs());

            if (result instanceof JobResult jr && !jr.isSuccess()) {
                stats.failureCount.incrementAndGet();
                stats.errorMessages.add("租户 [" + tenantId + "] 失败: " + jr.getMessage());
                log.warn("Job [{}] failed for tenant [{}]: {}", jobName, tenantId, jr.getMessage());
            } else {
                stats.successCount.incrementAndGet();
                log.debug("Job [{}] succeeded for tenant [{}]", jobName, tenantId);
            }
        } catch (Throwable t) {
            stats.failureCount.incrementAndGet();
            stats.errorMessages.add("租户 [" + tenantId + "] 异常: " + t.getMessage());
            log.error("Job [{}] threw exception for tenant [{}]: {}", jobName, tenantId, t.getMessage(), t);
        } finally {
            TenantContextHolder.restore(tenantSnapshot);
        }
    }

    private JobContext buildExecutionContext(TriggerType triggerType, Map<String, Object> params,
                                             String traceId, Instant fireTime, String tenantId) {
        return JobContext.builder()
                .jobName(definition.getJobName())
                .triggerType(triggerType)
                .fireTime(fireTime)
                .tenantId(tenantId)
                .params(params != null ? params : Collections.emptyMap())
                .traceId(traceId)
                .maxLogLines(resolveMaxLogLines())
                .maxLogLineLength(resolveMaxLogLineLength())
                .build();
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

    private static final class TenantIterationStats {
        private final AtomicInteger successCount = new AtomicInteger(0);
        private final AtomicInteger failureCount = new AtomicInteger(0);
        private final AtomicInteger totalRetryCount = new AtomicInteger(0);
        private final Queue<String> errorMessages = new ConcurrentLinkedQueue<>();
        private final Queue<String> aggregatedLogs = new ConcurrentLinkedQueue<>();
    }

    private String resolveRecordTenantId(Map<String, Object> params) {
        if (definition.getTenantMode() == JobTenantMode.IGNORE || definition.getTenantMode() == JobTenantMode.ITERATE) {
            return null;
        }
        String current = TenantContextHolder.getTenantId();
        return (current != null && !current.isBlank()) ? current : null;
    }

    private Object executeWithRetryAndTimeout(JobContext context, AtomicInteger retryCount,
                                             boolean allowNestedWorker, AtomicBoolean lockRenewFailed) {
        int maxRetries = definition.getMaxRetries();
        Duration retryInterval = definition.getRetryInterval() != null ? definition.getRetryInterval() : Duration.ofSeconds(1);
        String jobName = definition.getJobName();

        Supplier<Object> supplier = () -> {
            try {
                Object res = executeSingleAttempt(context, allowNestedWorker);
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
                    .multiplier(2.0)
                    .maxDelay(Duration.ofSeconds(60))
                    .retryPredicate(error -> {
                        if (lockRenewFailed != null && lockRenewFailed.get()) {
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

    private Object executeSingleAttempt(JobContext context, boolean allowNestedWorker) throws Throwable {
        Duration timeout = definition.getTimeout();
        boolean hasTimeout = timeout != null && !timeout.isZero() && !timeout.isNegative();
        // 调度池与执行池物理隔离：允许切入 Worker 且配置了 workerExecutor 或超时控制时委托至 Worker 池
        if (allowNestedWorker && (workerExecutor != null || (taskScheduler != null && hasTimeout))) {
            return executeInWorker(context, timeout);
        }
        // 已运行在受管并发 Worker 线程且要求超时控制时：通过调度器延时中断看门狗或时间截止校验实现无同池嵌套阻塞的硬超时
        if (hasTimeout) {
            return executeDirectlyWithWatchdog(context, timeout);
        }
        return executeDirectly(context);
    }

    private Object executeDirectlyWithWatchdog(JobContext context, Duration timeout) throws Throwable {
        String jobName = definition.getJobName();
        Thread workerThread = Thread.currentThread();
        AtomicBoolean timedOut = new AtomicBoolean(false);
        Instant start = Instant.now();
        ScheduledFuture<?> timeoutTrigger = null;
        if (taskScheduler != null) {
            timeoutTrigger = taskScheduler.schedule(() -> {
                if (timedOut.compareAndSet(false, true)) {
                    workerThread.interrupt();
                }
            }, start.plus(timeout));
        }

        executingThread.set(workerThread);
        try {
            Object result = handler.execute(context);
            if (timedOut.get() || Duration.between(start, Instant.now()).compareTo(timeout) > 0) {
                throw new JobTimeoutException("Job [" + jobName + "] execution timed out after " + timeout, jobName, timeout, null);
            }
            return result;
        } catch (JobTimeoutException ex) {
            throw ex;
        } catch (Throwable ex) {
            if (timedOut.get() || (ex instanceof InterruptedException && Duration.between(start, Instant.now()).compareTo(timeout) >= 0)) {
                throw new JobTimeoutException("Job [" + jobName + "] execution timed out after " + timeout, jobName, timeout, ex);
            }
            throw ex;
        } finally {
            if (timeoutTrigger != null) {
                timeoutTrigger.cancel(false);
            }
            executingThread.compareAndSet(workerThread, null);
            if (timedOut.get()) {
                // 清除仅由看门狗超时中断置位的中断状态，避免污染池化 Worker 线程后续执行或上下文清理
                Thread.interrupted();
            }
        }
    }

    private Object executeDirectly(JobContext context) throws Throwable {
        Thread current = Thread.currentThread();
        executingThread.set(current);
        try {
            return handler.execute(context);
        } finally {
            executingThread.compareAndSet(current, null);
        }
    }

    private Object executeInWorker(JobContext context, Duration timeout) throws Throwable {
        String jobName = definition.getJobName();
        AtomicReference<Thread> workerThreadRef = new AtomicReference<>();

        Callable<Object> rawTask = () -> {
            Thread worker = Thread.currentThread();
            workerThreadRef.set(worker);
            executingThread.set(worker);
            try {
                return handler.execute(context);
            } finally {
                executingThread.compareAndSet(worker, null);
            }
        };

        // 依托 Core 模块 AsyncContext.wrap 实现四维/五维快照全链路透传并在执行后对称恢复现场
        Callable<Object> workerTask = AsyncContext.wrap(rawTask);
        Future<Object> future = submitTask(workerTask);

        try {
            if (timeout != null && !timeout.isZero() && !timeout.isNegative()) {
                return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
            } else {
                return future.get();
            }
        } catch (TimeoutException te) {
            future.cancel(true);
            Thread worker = workerThreadRef.get();
            if (worker != null && worker.isAlive()) {
                worker.interrupt();
            }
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
            future.cancel(true);
            Thread worker = workerThreadRef.get();
            if (worker != null && worker.isAlive()) {
                worker.interrupt();
            }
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
        Instant now = Instant.now();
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
        long nowMs = System.currentTimeMillis();
        while (true) {
            long lastMs = lastLogCleanupEpochMs.get();
            if (lastMs > 0L && (nowMs - lastMs) < intervalMs) {
                return;
            }
            if (lastLogCleanupEpochMs.compareAndSet(lastMs, nowMs)) {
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

    private String getStackTraceString(Throwable t) {
        if (t == null) {
            return null;
        }
        java.io.StringWriter sw = new java.io.StringWriter();
        t.printStackTrace(new java.io.PrintWriter(sw));
        return sw.toString();
    }
}
