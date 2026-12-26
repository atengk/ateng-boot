package io.github.atengk.boot.job.local.registry;

import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.job.local.enums.JobStatus;
import io.github.atengk.boot.job.local.enums.LocalJobSyncEventType;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.event.JobClusterSyncEvent;
import io.github.atengk.boot.job.local.fallback.LocalJobTimeoutFallbackHandler;
import io.github.atengk.boot.job.local.handler.JobHandler;
import io.github.atengk.boot.job.local.interceptor.LocalJobInterceptor;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.model.JobExecutionRecord;
import io.github.atengk.boot.job.local.model.JobInfo;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.model.LocalJobRuntimeInfo;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.storage.InMemoryJobLogStorageProvider;
import io.github.atengk.boot.job.local.storage.InMemoryJobMetadataRepository;
import io.github.atengk.boot.job.local.storage.JobLogStorageProvider;
import io.github.atengk.boot.job.local.storage.JobMetadataRepository;
import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.sync.LocalJobDynamicReloadHandler;
import io.github.atengk.boot.job.local.sync.LocalJobRegistration;
import io.github.atengk.boot.job.local.sync.LocalJobSyncMessage;
import io.github.atengk.boot.job.local.sync.NoopLocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.tenant.DefaultTenantProvider;
import io.github.atengk.boot.job.local.tenant.TenantProvider;
import io.github.atengk.boot.job.local.util.JobIdentitySupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.scheduling.support.PeriodicTrigger;
import org.springframework.util.Assert;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 单机定时任务注册中心与调度运行时持有者
 * <p>
 * 纳管任务运行时映射、两级元数据与日志存储 SPI、固定 64 条带任务级 {@link ReentrantLock} 并发保护、
 * 轻量集群动态变更同步、生命周期激活调度与优雅停机排空。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-25
 */
public class LocalJobRegistry implements DisposableBean, ApplicationEventPublisherAware, SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(LocalJobRegistry.class);
    private static final int JOB_LOCK_STRIPES = 64;
    private static final int SYNC_TIMESTAMP_CACHE_MAX_SIZE = 4096;

    private final ConcurrentMap<String, ScheduledJobTask> taskMap = new ConcurrentHashMap<>();
    /**
     * 追踪因 remove() 或 reload() 已被移出 taskMap 但仍在运行中的孤儿在途任务，确保活跃统计与优雅停机排空零遗漏
     */
    private final Set<ScheduledJobTask> orphanActiveTasks = ConcurrentHashMap.newKeySet();
    private final ReentrantLock[] jobLocks = createJobLockStripes();
    private final ConcurrentLruCache<String, Long> lastAppliedSyncTimestampMap = new ConcurrentLruCache<>(SYNC_TIMESTAMP_CACHE_MAX_SIZE);
    private final AtomicLong lastPublishedSyncTimestamp = new AtomicLong(0L);

    private final ThreadPoolTaskScheduler taskScheduler;
    private final AsyncTaskExecutor workerExecutor;
    private final JobMetadataRepository metadataRepository;
    private final JobLogStorageProvider logStorageProvider;
    private final JobClusterLockProvider clusterLockProvider;
    private final JobLocalProperties properties;
    private final TenantProvider tenantProvider;
    private final Supplier<List<LocalJobInterceptor>> interceptorsProvider;
    private final Supplier<LocalJobTimeoutFallbackHandler> timeoutFallbackHandlerProvider;
    private final LocalJobClusterSyncProvider clusterSyncProvider;
    private final Supplier<LocalJobDynamicReloadHandler> dynamicReloadHandlerProvider;
    private final String effectiveNamespace;
    private final String effectiveNodeId;
    private final String workerMode;
    private final AtomicReference<List<LocalJobInterceptor>> resolvedInterceptors = new AtomicReference<>();
    private final AtomicReference<Optional<LocalJobTimeoutFallbackHandler>> resolvedFallbackHandler = new AtomicReference<>();
    private final AtomicReference<Optional<LocalJobDynamicReloadHandler>> resolvedDynamicReloadHandler = new AtomicReference<>();
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicLong lastLogCleanupEpochMs = new AtomicLong(0L);
    private ApplicationEventPublisher eventPublisher;

    public LocalJobRegistry(ThreadPoolTaskScheduler taskScheduler) {
        this(taskScheduler, null, null, null, null, null, null, Collections.emptyList(), null);
    }

    public LocalJobRegistry(ThreadPoolTaskScheduler taskScheduler, AsyncTaskExecutor workerExecutor) {
        this(taskScheduler, workerExecutor, null, null, null, null, null, Collections.emptyList(), null);
    }

    public LocalJobRegistry(ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobMetadataRepository metadataRepository,
                            JobLogStorageProvider logStorageProvider,
                            JobLocalProperties properties) {
        this(taskScheduler, workerExecutor, metadataRepository, logStorageProvider, null, properties, null,
                Collections.emptyList(), null);
    }

    public LocalJobRegistry(ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobMetadataRepository metadataRepository,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            JobLocalProperties properties) {
        this(taskScheduler, workerExecutor, metadataRepository, logStorageProvider, clusterLockProvider, properties, null,
                Collections.emptyList(), null);
    }

    public LocalJobRegistry(ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobMetadataRepository metadataRepository,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            JobLocalProperties properties,
                            TenantProvider tenantProvider) {
        this(taskScheduler, workerExecutor, metadataRepository, logStorageProvider, clusterLockProvider, properties,
                tenantProvider, Collections.emptyList(), null);
    }

    public LocalJobRegistry(ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobMetadataRepository metadataRepository,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            JobLocalProperties properties,
                            TenantProvider tenantProvider,
                            List<LocalJobInterceptor> interceptors,
                            LocalJobTimeoutFallbackHandler timeoutFallbackHandler) {
        this(taskScheduler, workerExecutor, metadataRepository, logStorageProvider, clusterLockProvider, properties,
                tenantProvider, () -> interceptors, () -> timeoutFallbackHandler);
        resolveInterceptors();
        resolveTimeoutFallbackHandler();
    }

    public LocalJobRegistry(ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobMetadataRepository metadataRepository,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            JobLocalProperties properties,
                            TenantProvider tenantProvider,
                            Supplier<List<LocalJobInterceptor>> interceptorsProvider,
                            Supplier<LocalJobTimeoutFallbackHandler> timeoutFallbackHandlerProvider) {
        this(taskScheduler, workerExecutor, metadataRepository, logStorageProvider, clusterLockProvider, properties,
                tenantProvider, interceptorsProvider, timeoutFallbackHandlerProvider, null, null);
    }

    public LocalJobRegistry(ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobMetadataRepository metadataRepository,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            JobLocalProperties properties,
                            TenantProvider tenantProvider,
                            Supplier<List<LocalJobInterceptor>> interceptorsProvider,
                            Supplier<LocalJobTimeoutFallbackHandler> timeoutFallbackHandlerProvider,
                            LocalJobClusterSyncProvider clusterSyncProvider,
                            Supplier<LocalJobDynamicReloadHandler> dynamicReloadHandlerProvider) {
        this(taskScheduler, workerExecutor, metadataRepository, logStorageProvider, clusterLockProvider,
                properties, tenantProvider, interceptorsProvider, timeoutFallbackHandlerProvider,
                clusterSyncProvider, dynamicReloadHandlerProvider, null, null, null);
    }

    public LocalJobRegistry(ThreadPoolTaskScheduler taskScheduler,
                            AsyncTaskExecutor workerExecutor,
                            JobMetadataRepository metadataRepository,
                            JobLogStorageProvider logStorageProvider,
                            JobClusterLockProvider clusterLockProvider,
                            JobLocalProperties properties,
                            TenantProvider tenantProvider,
                            Supplier<List<LocalJobInterceptor>> interceptorsProvider,
                            Supplier<LocalJobTimeoutFallbackHandler> timeoutFallbackHandlerProvider,
                            LocalJobClusterSyncProvider clusterSyncProvider,
                            Supplier<LocalJobDynamicReloadHandler> dynamicReloadHandlerProvider,
                            String effectiveNamespace,
                            String effectiveNodeId,
                            String workerMode) {
        this.taskScheduler = taskScheduler;
        this.workerExecutor = workerExecutor;
        this.metadataRepository = metadataRepository;
        this.logStorageProvider = logStorageProvider;
        this.clusterLockProvider = clusterLockProvider;
        this.properties = properties;
        this.tenantProvider = tenantProvider != null ? tenantProvider : new DefaultTenantProvider();
        this.interceptorsProvider = interceptorsProvider;
        this.timeoutFallbackHandlerProvider = timeoutFallbackHandlerProvider;
        this.clusterSyncProvider = clusterSyncProvider != null
                ? clusterSyncProvider
                : new NoopLocalJobClusterSyncProvider();
        this.dynamicReloadHandlerProvider = dynamicReloadHandlerProvider;
        this.effectiveNamespace = effectiveNamespace != null
                ? effectiveNamespace.trim()
                : JobIdentitySupport.resolveNamespace(properties, null);
        this.effectiveNodeId = (effectiveNodeId != null && !effectiveNodeId.isBlank())
                ? effectiveNodeId.trim()
                : resolveDefaultNodeId(properties, this.clusterSyncProvider);
        if (workerMode != null && !workerMode.isBlank()) {
            this.workerMode = workerMode.trim();
        } else if (properties != null && properties.getWorker() != null && properties.getWorker().getMode() != null) {
            this.workerMode = properties.getWorker().getMode().name();
        } else {
            this.workerMode = "AUTO";
        }
        this.clusterSyncProvider.subscribe(this::handleSyncMessage);
    }

    private static String resolveDefaultNodeId(JobLocalProperties properties, LocalJobClusterSyncProvider syncProvider) {
        if (properties != null) {
            if (properties.getNodeId() != null && !properties.getNodeId().isBlank()) {
                return properties.getNodeId().trim();
            }
            if (properties.getClusterSync() != null
                    && properties.getClusterSync().getNodeId() != null
                    && !properties.getClusterSync().getNodeId().isBlank()) {
                return properties.getClusterSync().getNodeId().trim();
            }
        }
        if (syncProvider != null && syncProvider.getNodeId() != null && !syncProvider.getNodeId().isBlank()) {
            return syncProvider.getNodeId().trim();
        }
        return JobIdentitySupport.resolveNodeId(properties);
    }

    private static ReentrantLock[] createJobLockStripes() {
        ReentrantLock[] stripes = new ReentrantLock[JOB_LOCK_STRIPES];
        for (int i = 0; i < JOB_LOCK_STRIPES; i++) {
            stripes[i] = new ReentrantLock();
        }
        return stripes;
    }

    private ReentrantLock stripeLockFor(String jobName) {
        int index = (jobName.hashCode() & Integer.MAX_VALUE) % JOB_LOCK_STRIPES;
        return jobLocks[index];
    }

    private <T> T executeWithJobLock(String jobName, Supplier<T> action) {
        ReentrantLock stripeLock = stripeLockFor(jobName);
        stripeLock.lock();
        try {
            return action.get();
        } finally {
            if (stripeLock.isHeldByCurrentThread()) {
                stripeLock.unlock();
            }
        }
    }

    @Override
    public void afterSingletonsInstantiated() {
        resolveInterceptors();
        resolveTimeoutFallbackHandler();
        resolveDynamicReloadHandler();
    }

    private List<LocalJobInterceptor> resolveInterceptors() {
        List<LocalJobInterceptor> cached = resolvedInterceptors.get();
        if (cached != null) {
            return cached;
        }
        List<LocalJobInterceptor> raw = interceptorsProvider != null ? interceptorsProvider.get() : Collections.emptyList();
        List<LocalJobInterceptor> normalized = normalizeInterceptors(raw);
        resolvedInterceptors.compareAndSet(null, normalized);
        return resolvedInterceptors.get();
    }

    static List<LocalJobInterceptor> normalizeInterceptors(List<LocalJobInterceptor> interceptors) {
        if (interceptors == null || interceptors.isEmpty()) {
            return Collections.emptyList();
        }
        List<LocalJobInterceptor> sorted = new ArrayList<>(interceptors);
        AnnotationAwareOrderComparator.sort(sorted);
        return Collections.unmodifiableList(sorted);
    }

    private LocalJobTimeoutFallbackHandler resolveTimeoutFallbackHandler() {
        Optional<LocalJobTimeoutFallbackHandler> cached = resolvedFallbackHandler.get();
        if (cached != null) {
            return cached.orElse(null);
        }
        LocalJobTimeoutFallbackHandler handler = timeoutFallbackHandlerProvider != null
                ? timeoutFallbackHandlerProvider.get()
                : null;
        resolvedFallbackHandler.compareAndSet(null, Optional.ofNullable(handler));
        return resolvedFallbackHandler.get().orElse(null);
    }

    private LocalJobDynamicReloadHandler resolveDynamicReloadHandler() {
        Optional<LocalJobDynamicReloadHandler> cached = resolvedDynamicReloadHandler.get();
        if (cached != null) {
            return cached.orElse(null);
        }
        LocalJobDynamicReloadHandler handler = dynamicReloadHandlerProvider != null
                ? dynamicReloadHandlerProvider.get()
                : null;
        resolvedDynamicReloadHandler.compareAndSet(null, Optional.ofNullable(handler));
        return resolvedDynamicReloadHandler.get().orElse(null);
    }

    /**
     * 注册一个任务（仅本机装配，不触发集群 RELOAD 广播风暴）
     *
     * @param definition 任务定义
     * @param handler    任务处理器
     * @return 注册后的受管任务
     */
    public ScheduledJobTask register(JobDefinition definition, JobHandler handler) {
        Assert.notNull(definition, "JobDefinition must not be null");
        Assert.hasText(definition.getJobName(), "jobName must not be empty");
        Assert.notNull(handler, "JobHandler must not be null");

        String jobName = definition.getJobName().trim();
        return executeWithJobLock(jobName, () -> {
            if (taskMap.containsKey(jobName)) {
                throw new IllegalArgumentException("Duplicate job registration detected for job name: " + jobName);
            }

            // 防御性拷贝调用方入参并规范化 jobName，避免原地篡改外部对象
            JobDefinition workingDef = definition.copy();
            workingDef.setJobName(jobName);

            // 1. YAML 任务级外部化覆写（仅作用于本次注册，优先级低于数据库持久化配置）
            applyYamlOverride(workingDef, properties);

            // 2. preferDatabaseConfig 状态仲裁：若持久层已存在该任务配置，全量合并持久化调优配置并禁止反向覆盖仓储
            boolean loadedFromRepository = false;
            if (metadataRepository != null && (properties == null || properties.isPreferDatabaseConfig())) {
                Optional<JobDefinition> persistedOpt = metadataRepository.findByJobName(jobName);
                if (persistedOpt.isPresent()) {
                    mergePersistedDefinition(workingDef, persistedOpt.get());
                    loadedFromRepository = true;
                }
            }

            // 3. 前置校验配置约束并先构造 ScheduledJobTask（校验 Cron/Trigger 合法性），再落库保证异常原子性
            validateDefinitionConstraints(workingDef);
            ScheduledJobTask task = new ScheduledJobTask(workingDef, handler, taskScheduler, workerExecutor,
                    logStorageProvider, clusterLockProvider, eventPublisher, tenantProvider, properties,
                    this::resolveInterceptors, this::resolveTimeoutFallbackHandler, lastLogCleanupEpochMs,
                    effectiveNodeId, Clock.systemUTC());

            // 4. 校验通过后再持久化存储元数据：仅在仓储无记录或关闭 preferDatabaseConfig 时写入
            if (metadataRepository != null && !loadedFromRepository) {
                metadataRepository.save(workingDef);
            }

            ScheduledJobTask existing = taskMap.putIfAbsent(jobName, task);
            if (existing != null) {
                throw new IllegalArgumentException("Duplicate job registration detected for job name: " + jobName);
            }

            // 5. 仅在已启动（started == true）且任务状态为 RUNNING 时调度
            if (started.get() && task.getStatus() == JobStatus.RUNNING && taskScheduler != null) {
                scheduleTask(task);
            }
            log.info("Registered local job [{}] with trigger type [{}] (started={}, status={})",
                    jobName, workingDef.getTriggerType(), started.get(), task.getStatus());
            return task;
        });
    }

    private static void validateDefinitionConstraints(JobDefinition def) {
        if (def.getSlowThreshold() != null) {
            if (def.getSlowThreshold().isZero() || def.getSlowThreshold().isNegative()) {
                throw new IllegalArgumentException(
                        "Job [" + def.getJobName() + "] slowThreshold must be positive, got: " + def.getSlowThreshold());
            }
            if (def.getTimeout() != null && !def.getTimeout().isZero() && !def.getTimeout().isNegative()
                    && def.getSlowThreshold().compareTo(def.getTimeout()) >= 0) {
                throw new IllegalArgumentException(
                        "Job [" + def.getJobName() + "] slowThreshold (" + def.getSlowThreshold()
                                + ") must be strictly less than timeout (" + def.getTimeout() + ")");
            }
        }
    }

    /**
     * 将持久化存储中的在线调优配置全量合并至目标定义（未显式持久化字段保留静态注解默认）
     *
     * @param target    目标任务定义
     * @param persisted 持久化任务定义
     */
    static void mergePersistedDefinition(JobDefinition target, JobDefinition persisted) {
        if (target == null || persisted == null) {
            return;
        }
        if (persisted.hasExplicitStatus()) {
            JobStatus persistedStatus = persisted.getStatus();
            target.setStatus(persistedStatus);
            target.setEnabled(persisted.hasExplicitEnabled() ? persisted.isEnabled() : persistedStatus == JobStatus.RUNNING);
        } else if (persisted.hasExplicitEnabled()) {
            boolean persistedEnabled = persisted.isEnabled();
            target.setEnabled(persistedEnabled);
            target.setStatus(persistedEnabled ? JobStatus.RUNNING : JobStatus.PAUSED);
        }

        TriggerType effectiveTrigger = persisted.getTriggerType() != null
                ? persisted.getTriggerType()
                : inferPersistedTriggerType(persisted);
        if (effectiveTrigger != null) {
            target.setTriggerType(effectiveTrigger);
            switch (effectiveTrigger) {
                case CRON -> {
                    if (persisted.getCron() != null && !persisted.getCron().isBlank()) {
                        target.setCron(persisted.getCron().trim());
                    }
                    target.setFixedRate(null);
                    target.setFixedDelay(null);
                }
                case FIXED_RATE -> {
                    if (persisted.getFixedRate() != null) {
                        target.setFixedRate(persisted.getFixedRate());
                    }
                    target.setCron(null);
                    target.setFixedDelay(null);
                }
                case FIXED_DELAY -> {
                    if (persisted.getFixedDelay() != null) {
                        target.setFixedDelay(persisted.getFixedDelay());
                    }
                    target.setCron(null);
                    target.setFixedRate(null);
                }
                case MANUAL -> {
                    target.setCron(null);
                    target.setFixedRate(null);
                    target.setFixedDelay(null);
                }
            }
        }

        if (persisted.getInitialDelay() != null) {
            target.setInitialDelay(persisted.getInitialDelay());
        }
        if (persisted.getDescription() != null && !persisted.getDescription().isBlank()) {
            target.setDescription(persisted.getDescription());
        }
        if (persisted.hasExplicitStrategy()) {
            target.setStrategy(persisted.getStrategy());
        }
        if (persisted.getTimeout() != null) {
            target.setTimeout(persisted.getTimeout());
        }
        if (persisted.getSlowThreshold() != null) {
            target.setSlowThreshold(persisted.getSlowThreshold());
        }
        if (persisted.hasExplicitMaxRetries()) {
            target.setMaxRetries(persisted.getMaxRetries());
        }
        if (persisted.getRetryInterval() != null) {
            target.setRetryInterval(persisted.getRetryInterval());
        }
        if (persisted.getRetryMultiplier() != null) {
            target.setRetryMultiplier(persisted.getRetryMultiplier());
        }
        if (persisted.getMaxRetryDelay() != null) {
            target.setMaxRetryDelay(persisted.getMaxRetryDelay());
        }
        if (persisted.getRetryJitter() != null) {
            target.setRetryJitter(persisted.getRetryJitter());
        }
        if (persisted.getRetrySkipFatalExceptions() != null) {
            target.setRetrySkipFatalExceptions(persisted.getRetrySkipFatalExceptions());
        }
        if (persisted.hasExplicitClusterLock()) {
            target.setClusterLock(persisted.isClusterLock());
        }
        if (persisted.getClusterLockLeaseTime() != null) {
            target.setClusterLockLeaseTime(persisted.getClusterLockLeaseTime());
        }
        if (persisted.getClusterLockMinHoldTime() != null) {
            target.setClusterLockMinHoldTime(persisted.getClusterLockMinHoldTime());
        }
        if (persisted.getFallbackMethod() != null && !persisted.getFallbackMethod().isBlank()) {
            target.setFallbackMethod(persisted.getFallbackMethod().trim());
        }
        if (persisted.hasExplicitTenantConcurrency()) {
            target.setTenantConcurrency(persisted.getTenantConcurrency());
        }
        if (persisted.hasExplicitTenantMode()) {
            target.setTenantMode(persisted.getTenantMode());
        }
        if (persisted.hasExplicitZone()) {
            target.setZone(JobIdentitySupport.normalizeAndValidateZone(persisted.getZone()));
        }
        if (persisted.hasExplicitClusterLockAutoRenew()) {
            target.setClusterLockAutoRenew(persisted.isClusterLockAutoRenew());
        }
        if (persisted.hasExplicitDefaultParams()) {
            target.setDefaultParams(persisted.getDefaultParams());
        }
    }

    /**
     * 应用配置文件 {@code ateng.boot.job.local.jobs.<jobName>.*} 轻量覆写配置
     */
    static void applyYamlOverride(JobDefinition target, JobLocalProperties properties) {
        if (target == null || properties == null || properties.getJobs() == null || properties.getJobs().isEmpty()) {
            return;
        }
        JobLocalProperties.JobOverrideProperties override = properties.getJobs().get(target.getJobName());
        if (override == null) {
            return;
        }
        if (override.getEnabled() != null) {
            boolean enabled = override.getEnabled();
            target.setEnabled(enabled);
            target.setStatus(enabled ? JobStatus.RUNNING : JobStatus.PAUSED);
        }
        if (override.getCron() != null && !override.getCron().isBlank()) {
            target.setTriggerType(TriggerType.CRON);
            target.setCron(override.getCron().trim());
            target.setFixedRate(null);
            target.setFixedDelay(null);
        } else if (override.getFixedRate() != null) {
            target.setTriggerType(TriggerType.FIXED_RATE);
            target.setFixedRate(override.getFixedRate());
            target.setCron(null);
            target.setFixedDelay(null);
        } else if (override.getFixedDelay() != null) {
            target.setTriggerType(TriggerType.FIXED_DELAY);
            target.setFixedDelay(override.getFixedDelay());
            target.setCron(null);
            target.setFixedRate(null);
        }
        if (override.getInitialDelay() != null) {
            target.setInitialDelay(override.getInitialDelay());
        }
        if (override.getZone() != null && !override.getZone().isBlank()) {
            target.setZone(JobIdentitySupport.normalizeAndValidateZone(override.getZone()));
        }
        if (override.getStrategy() != null) {
            target.setStrategy(override.getStrategy());
        }
        if (override.getTimeout() != null) {
            target.setTimeout(override.getTimeout());
        }
        if (override.getSlowThreshold() != null) {
            target.setSlowThreshold(override.getSlowThreshold());
        }
        if (override.getMaxRetries() != null) {
            target.setMaxRetries(override.getMaxRetries());
        }
        if (override.getRetryInterval() != null) {
            target.setRetryInterval(override.getRetryInterval());
        }
        if (override.getRetryMultiplier() != null) {
            target.setRetryMultiplier(override.getRetryMultiplier());
        }
        if (override.getMaxRetryDelay() != null) {
            target.setMaxRetryDelay(override.getMaxRetryDelay());
        }
        if (override.getRetryJitter() != null) {
            target.setRetryJitter(override.getRetryJitter());
        }
        if (override.getRetrySkipFatalExceptions() != null) {
            target.setRetrySkipFatalExceptions(override.getRetrySkipFatalExceptions());
        }
        if (override.getClusterLock() != null) {
            target.setClusterLock(override.getClusterLock());
        }
        if (override.getClusterLockLeaseTime() != null) {
            target.setClusterLockLeaseTime(override.getClusterLockLeaseTime());
        }
        if (override.getClusterLockMinHoldTime() != null) {
            target.setClusterLockMinHoldTime(override.getClusterLockMinHoldTime());
        }
        if (override.getClusterLockAutoRenew() != null) {
            target.setClusterLockAutoRenew(override.getClusterLockAutoRenew());
        }
        if (override.getParams() != null) {
            target.setDefaultParams(override.getParams());
        }
    }

    private static TriggerType inferPersistedTriggerType(JobDefinition persisted) {
        if (persisted.getCron() != null && !persisted.getCron().isBlank()) {
            return TriggerType.CRON;
        }
        if (persisted.getFixedRate() != null) {
            return TriggerType.FIXED_RATE;
        }
        if (persisted.getFixedDelay() != null) {
            return TriggerType.FIXED_DELAY;
        }
        return null;
    }

    /**
     * 激活并启动所有已注册且状态为 RUNNING 的受管任务
     */
    public void startAll() {
        if (started.compareAndSet(false, true)) {
            log.info("Activating all registered local jobs on task scheduler (job count: {})", taskMap.size());
            for (String jobName : taskMap.keySet()) {
                executeWithJobLock(jobName, () -> {
                    ScheduledJobTask task = taskMap.get(jobName);
                    if (task != null && task.getStatus() == JobStatus.RUNNING && taskScheduler != null) {
                        scheduleTask(task);
                    }
                    return null;
                });
            }
        }
    }

    /**
     * 优雅停止所有任务，取消未来调度并在指定超时内等待正在运行中的任务排空
     *
     * @param awaitPeriod 优雅停机等待超时
     */
    public void stopAll(Duration awaitPeriod) {
        started.set(false);
        log.info("Stopping all local jobs, canceling future triggers (job count: {})", taskMap.size());
        for (String jobName : taskMap.keySet()) {
            executeWithJobLock(jobName, () -> {
                ScheduledJobTask task = taskMap.get(jobName);
                if (task != null) {
                    cancelSchedule(task);
                    // 优雅停机排空期向协作式任务置位 SHUTDOWN 取消信号（不发暴力 Thread.interrupt() 避免打断事务提交收尾）
                    task.cancelActiveExecutions(ScheduledJobTask.CANCEL_REASON_SHUTDOWN, false);
                }
                return null;
            });
        }
        for (ScheduledJobTask orphan : orphanActiveTasks) {
            orphan.cancelActiveExecutions(ScheduledJobTask.CANCEL_REASON_SHUTDOWN, false);
        }

        long awaitNanos = (awaitPeriod != null && !awaitPeriod.isNegative())
                ? awaitPeriod.toNanos()
                : Duration.ofSeconds(30).toNanos();
        long startNanos = System.nanoTime();
        boolean loggedWait = false;
        while ((System.nanoTime() - startNanos) < awaitNanos) {
            if (getActiveExecutionCount() == 0) {
                log.info("All active local jobs drained cleanly");
                return;
            }
            if (!loggedWait) {
                log.info("Awaiting running local jobs to complete within {}...", awaitPeriod);
                loggedWait = true;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.warn("Interrupted while waiting for local jobs to complete", e);
                break;
            }
        }
        if (getActiveExecutionCount() == 0) {
            log.info("All active local jobs drained cleanly");
            return;
        }
        log.warn("Some local jobs did not complete within await period {} (remaining active: {})",
                awaitPeriod, getActiveExecutionCount());
    }

    /**
     * 将任务调度到底层线程调度器（FIXED_DELAY 在配备受管 Worker 池时采用异步完成回调预约，彻底消除调度池阻塞）
     */
    protected void scheduleTask(ScheduledJobTask task) {
        scheduleTask(task, true);
    }

    protected void scheduleTask(ScheduledJobTask task, boolean applyInitialDelay) {
        cancelSchedule(task);
        Trigger trigger = task.getTrigger();
        if (trigger == null || taskScheduler == null) {
            return;
        }
        JobDefinition def = task.getDefinition();
        if (workerExecutor != null
                && TriggerType.FIXED_DELAY.equals(def.getTriggerType())
                && def.getFixedDelay() != null
                && !def.getFixedDelay().isZero()
                && !def.getFixedDelay().isNegative()) {
            long generation = task.nextScheduleGeneration();
            Duration initialDelay = applyInitialDelay ? def.getInitialDelay() : null;
            Instant firstFire = (initialDelay != null && !initialDelay.isZero() && !initialDelay.isNegative())
                    ? Instant.now().plus(initialDelay)
                    : Instant.now();
            ScheduledFuture<?> future = taskScheduler.schedule(
                    () -> task.runFixedDelayCycle(generation, () -> rescheduleFixedDelayIfActive(task, generation)),
                    firstFire
            );
            task.setScheduledFuture(future);
            task.setStatus(JobStatus.RUNNING);
            log.debug("Scheduled non-blocking FIXED_DELAY job [{}] onto task scheduler (gen={}, applyInitialDelay={})",
                    def.getJobName(), generation, applyInitialDelay);
            return;
        }
        ScheduledFuture<?> future = taskScheduler.schedule(task, trigger);
        task.setScheduledFuture(future);
        task.setStatus(JobStatus.RUNNING);
        log.debug("Scheduled job [{}] onto task scheduler", def.getJobName());
    }

    private void rescheduleFixedDelayIfActive(ScheduledJobTask task, long expectedGeneration) {
        String jobName = task.getDefinition().getJobName();
        executeWithJobLock(jobName, () -> {
            if (!started.get()
                    || taskMap.get(jobName) != task
                    || task.getStatus() != JobStatus.RUNNING
                    || !TriggerType.FIXED_DELAY.equals(task.getDefinition().getTriggerType())
                    || task.getScheduleGeneration() != expectedGeneration
                    || taskScheduler == null) {
                return null;
            }
            Duration delay = task.getDefinition().getFixedDelay();
            if (delay == null || delay.isZero() || delay.isNegative()) {
                return null;
            }
            Instant nextFire = Instant.now().plus(delay);
            ScheduledFuture<?> nextFuture = taskScheduler.schedule(
                    () -> task.runFixedDelayCycle(expectedGeneration, () -> rescheduleFixedDelayIfActive(task, expectedGeneration)),
                    nextFire
            );
            task.setScheduledFuture(nextFuture);
            return null;
        });
    }

    /**
     * 取消底层线程调度
     */
    protected void cancelSchedule(ScheduledJobTask task) {
        task.nextScheduleGeneration();
        ScheduledFuture<?> future = task.getScheduledFuture();
        if (future != null && !future.isCancelled()) {
            future.cancel(false);
            task.setScheduledFuture(null);
        }
    }

    /**
     * 暂停任务（更新本机调度、持久化元数据并向集群广播 PAUSE）
     *
     * @param jobName 任务名称
     * @return 是否暂停成功
     */
    public boolean pause(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return false;
        }
        String trimmedJobName = jobName.trim();
        boolean paused = executeWithJobLock(trimmedJobName, () -> {
            if (!applyLocalPause(trimmedJobName)) {
                return false;
            }
            if (metadataRepository != null) {
                metadataRepository.updateStatus(trimmedJobName, JobStatus.PAUSED);
            }
            return true;
        });
        if (paused) {
            log.info("Paused local job [{}]", trimmedJobName);
            publishSyncEvent(LocalJobSyncMessage.ofPause(getSyncNodeId(), trimmedJobName));
        }
        return paused;
    }

    private boolean applyLocalPause(String jobName) {
        ScheduledJobTask task = taskMap.get(jobName);
        if (task == null) {
            return false;
        }
        cancelSchedule(task);
        task.setStatus(JobStatus.PAUSED);
        task.getDefinition().setStatus(JobStatus.PAUSED);
        task.getDefinition().setEnabled(false);
        return true;
    }

    /**
     * 恢复任务调度（更新本机调度、持久化元数据并向集群广播 RESUME）
     *
     * @param jobName 任务名称
     * @return 是否恢复成功
     */
    public boolean resume(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return false;
        }
        String trimmedJobName = jobName.trim();
        boolean resumed = executeWithJobLock(trimmedJobName, () -> {
            if (!applyLocalResume(trimmedJobName)) {
                return false;
            }
            if (metadataRepository != null) {
                metadataRepository.updateStatus(trimmedJobName, JobStatus.RUNNING);
            }
            return true;
        });
        if (resumed) {
            log.info("Resumed local job [{}]", trimmedJobName);
            publishSyncEvent(LocalJobSyncMessage.ofResume(getSyncNodeId(), trimmedJobName));
        }
        return resumed;
    }

    private boolean applyLocalResume(String jobName) {
        ScheduledJobTask task = taskMap.get(jobName);
        if (task == null) {
            return false;
        }
        if (task.getStatus() == JobStatus.PAUSED) {
            task.setStatus(JobStatus.RUNNING);
            task.getDefinition().setStatus(JobStatus.RUNNING);
            task.getDefinition().setEnabled(true);
            if (started.get() && taskScheduler != null) {
                scheduleTask(task);
            }
            return true;
        }
        return false;
    }

    /**
     * 立即手动触发执行一次
     *
     * @param jobName 任务名称
     * @param params  业务入参
     * @return 执行产物结果
     */
    public JobResult trigger(String jobName, Map<String, Object> params) {
        if (jobName == null || jobName.isBlank()) {
            return JobResult.failure("Job not found: " + jobName);
        }
        String trimmedJobName = jobName.trim();
        ScheduledJobTask task = taskMap.get(trimmedJobName);
        if (task == null) {
            return JobResult.failure("Job not found: " + trimmedJobName);
        }
        return task.triggerOnce(params);
    }

    /**
     * 异步手动触发执行一次（完整透传调用方四维上下文至受管 Worker 池；满队时同步抛出拒绝异常）
     *
     * @param jobName 任务名称
     * @param params  业务入参
     * @return 异步执行结果 Future
     */
    public CompletableFuture<JobResult> triggerAsync(String jobName, Map<String, Object> params) {
        if (jobName == null || jobName.isBlank()) {
            return CompletableFuture.completedFuture(JobResult.failure("Job not found: " + jobName));
        }
        String trimmedJobName = jobName.trim();
        ScheduledJobTask task = taskMap.get(trimmedJobName);
        if (task == null) {
            return CompletableFuture.completedFuture(JobResult.failure("Job not found: " + trimmedJobName));
        }
        return task.triggerOnceAsync(params);
    }

    /**
     * 动态修改 Cron 周期表达式（并向集群广播 UPDATE_CRON）
     *
     * @param jobName 任务名称
     * @param newCron 新的 Cron 表达式
     * @return 是否更新并重新调度成功
     */
    public boolean updateCron(String jobName, String newCron) {
        Assert.hasText(jobName, "jobName must not be empty");
        Assert.hasText(newCron, "newCron must not be empty");
        String trimmedJobName = jobName.trim();
        String trimmedCron = newCron.trim();
        // 先校验 Cron 语法合法性，再进入任务条带锁原子读取生效时区并完成重建
        CronExpression.parse(trimmedCron);
        boolean updated = executeWithJobLock(trimmedJobName, () -> {
            CronTrigger newTrigger = new CronTrigger(trimmedCron, resolveZoneForJob(trimmedJobName));
            boolean localApplied = applyLocalScheduleUpdate(trimmedJobName, newTrigger, def -> {
                def.setCron(trimmedCron);
                def.setFixedRate(null);
                def.setFixedDelay(null);
                def.setTriggerType(TriggerType.CRON);
            });
            if (!localApplied) {
                return false;
            }
            if (metadataRepository != null && !metadataRepository.updateCron(trimmedJobName, trimmedCron)) {
                log.debug("JobMetadataRepository returned false when persisting cron update for job [{}]", trimmedJobName);
            }
            return true;
        });
        if (updated) {
            log.info("Updated Cron expression for local job [{}] to [{}]", trimmedJobName, trimmedCron);
            publishSyncEvent(LocalJobSyncMessage.ofUpdateCron(getSyncNodeId(), trimmedJobName, trimmedCron));
        }
        return updated;
    }

    /**
     * 动态修改固定频率调度周期（并向集群广播 UPDATE_FIXED_RATE）
     *
     * @param jobName      任务名称
     * @param newFixedRate 新的固定频率时长
     * @return 是否更新并重新调度成功
     */
    public boolean updateFixedRate(String jobName, Duration newFixedRate) {
        Assert.hasText(jobName, "jobName must not be empty");
        Assert.notNull(newFixedRate, "newFixedRate must not be null");
        Assert.isTrue(!newFixedRate.isZero() && !newFixedRate.isNegative(), "newFixedRate must be positive");
        String trimmedJobName = jobName.trim();
        PeriodicTrigger newTrigger = new PeriodicTrigger(newFixedRate);
        newTrigger.setFixedRate(true);
        boolean updated = executeWithJobLock(trimmedJobName, () -> {
            boolean localApplied = applyLocalScheduleUpdate(trimmedJobName, newTrigger, def -> {
                def.setFixedRate(newFixedRate);
                def.setFixedDelay(null);
                def.setCron(null);
                def.setTriggerType(TriggerType.FIXED_RATE);
            });
            if (!localApplied) {
                return false;
            }
            if (metadataRepository != null && !metadataRepository.updateFixedRate(trimmedJobName, newFixedRate)) {
                log.debug("JobMetadataRepository returned false when persisting fixedRate update for job [{}]", trimmedJobName);
            }
            return true;
        });
        if (updated) {
            log.info("Updated fixedRate for local job [{}] to [{}]", trimmedJobName, newFixedRate);
            publishSyncEvent(LocalJobSyncMessage.ofUpdateFixedRate(getSyncNodeId(), trimmedJobName, newFixedRate));
        }
        return updated;
    }

    /**
     * 动态修改固定延迟调度周期（并向集群广播 UPDATE_FIXED_DELAY）
     *
     * @param jobName       任务名称
     * @param newFixedDelay 新的固定延迟时长
     * @return 是否更新并重新调度成功
     */
    public boolean updateFixedDelay(String jobName, Duration newFixedDelay) {
        Assert.hasText(jobName, "jobName must not be empty");
        Assert.notNull(newFixedDelay, "newFixedDelay must not be null");
        Assert.isTrue(!newFixedDelay.isZero() && !newFixedDelay.isNegative(), "newFixedDelay must be positive");
        String trimmedJobName = jobName.trim();
        PeriodicTrigger newTrigger = new PeriodicTrigger(newFixedDelay);
        newTrigger.setFixedRate(false);
        boolean updated = executeWithJobLock(trimmedJobName, () -> {
            boolean localApplied = applyLocalScheduleUpdate(trimmedJobName, newTrigger, def -> {
                def.setFixedDelay(newFixedDelay);
                def.setFixedRate(null);
                def.setCron(null);
                def.setTriggerType(TriggerType.FIXED_DELAY);
            });
            if (!localApplied) {
                return false;
            }
            if (metadataRepository != null && !metadataRepository.updateFixedDelay(trimmedJobName, newFixedDelay)) {
                log.debug("JobMetadataRepository returned false when persisting fixedDelay update for job [{}]", trimmedJobName);
            }
            return true;
        });
        if (updated) {
            log.info("Updated fixedDelay for local job [{}] to [{}]", trimmedJobName, newFixedDelay);
            publishSyncEvent(LocalJobSyncMessage.ofUpdateFixedDelay(getSyncNodeId(), trimmedJobName, newFixedDelay));
        }
        return updated;
    }

    private boolean applyLocalScheduleUpdate(String jobName, Trigger newTrigger,
                                             Consumer<JobDefinition> definitionUpdater) {
        ScheduledJobTask task = taskMap.get(jobName);
        if (task == null) {
            return false;
        }
        // 运行期热更新周期不再重新叠加启动期 initialDelay，使新调度周期立即生效
        cancelSchedule(task);
        definitionUpdater.accept(task.getDefinition());
        task.setTrigger(newTrigger);
        if (started.get() && task.getStatus() == JobStatus.RUNNING && taskScheduler != null) {
            scheduleTask(task, false);
        }
        return true;
    }

    /**
     * 协作式取消并主动中断指定任务的全部在途执行实例（开启集群同步时广播 INTERRUPT 瞬态指令至集群其余节点）
     *
     * @param jobName 任务名称
     * @return 本机成功中断在途实例或已向集群广播中断指令返回 true；任务不存在且无孤儿在途执行返回 false
     */
    public boolean interrupt(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return false;
        }
        String trimmedJobName = jobName.trim();
        boolean existsLocally = taskMap.containsKey(trimmedJobName);
        int localInterrupted = applyLocalInterrupt(trimmedJobName);
        boolean clusterSyncActive = clusterSyncProvider != null && clusterSyncProvider.isEnabled();
        if (clusterSyncActive && (existsLocally || localInterrupted > 0)) {
            publishSyncEvent(LocalJobSyncMessage.ofInterrupt(getSyncNodeId(), trimmedJobName));
            log.info("Dispatched local ({} active) and cluster INTERRUPT signal for job [{}]", localInterrupted, trimmedJobName);
            return true;
        }
        if (localInterrupted > 0) {
            log.info("Dispatched local INTERRUPT signal for job [{}] ({} active execution(s))", trimmedJobName, localInterrupted);
            return true;
        }
        return false;
    }

    private int applyLocalInterrupt(String jobName) {
        int cancelled = 0;
        ScheduledJobTask task = taskMap.get(jobName);
        if (task != null) {
            cancelled += task.cancelActiveExecutions(ScheduledJobTask.CANCEL_REASON_MANUAL_INTERRUPT, true);
        }
        for (ScheduledJobTask orphan : orphanActiveTasks) {
            if (jobName.equals(orphan.getDefinition().getJobName())) {
                cancelled += orphan.cancelActiveExecutions(ScheduledJobTask.CANCEL_REASON_MANUAL_INTERRUPT, true);
            }
        }
        return cancelled;
    }

    /**
     * 注销并移除任务（并向集群广播 REMOVE）
     *
     * @param jobName 任务名称
     * @return 是否注销成功
     */
    public boolean remove(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return false;
        }
        String trimmedJobName = jobName.trim();
        boolean removed = executeWithJobLock(trimmedJobName, () -> {
            if (!applyLocalRemove(trimmedJobName)) {
                return false;
            }
            if (metadataRepository != null) {
                metadataRepository.delete(trimmedJobName);
            }
            return true;
        });
        if (removed) {
            log.info("Removed local job [{}]", trimmedJobName);
            publishSyncEvent(LocalJobSyncMessage.ofRemove(getSyncNodeId(), trimmedJobName));
        }
        return removed;
    }

    private boolean applyLocalRemove(String jobName) {
        ScheduledJobTask task = taskMap.remove(jobName);
        if (task != null) {
            cancelSchedule(task);
            task.setStatus(JobStatus.STOPPED);
            if (task.isExecuting()) {
                orphanActiveTasks.add(task);
            }
            if (logStorageProvider instanceof InMemoryJobLogStorageProvider inMemoryLogStorage) {
                inMemoryLogStorage.removeJobLogs(jobName);
            }
            return true;
        }
        return false;
    }

    /**
     * 显式重载动态受管任务并向集群广播 {@code RELOAD(jobName)}
     *
     * @param jobName 任务名称
     * @return 是否成功重载（或同步下线）；未注册 {@link LocalJobDynamicReloadHandler} 时记录 WARN 并返回 false
     */
    public boolean reload(String jobName) {
        Assert.hasText(jobName, "jobName must not be empty");
        String trimmedJobName = jobName.trim();
        LocalJobDynamicReloadHandler reloadHandler = resolveDynamicReloadHandler();
        if (reloadHandler == null) {
            log.warn("Cannot reload local job [{}]: no LocalJobDynamicReloadHandler bean registered", trimmedJobName);
            return false;
        }

        boolean applied = executeWithJobLock(trimmedJobName, () -> {
            Optional<LocalJobRegistration> regOpt = reloadHandler.reload(trimmedJobName);
            if (regOpt != null && regOpt.isPresent()) {
                LocalJobRegistration reg = regOpt.get();
                JobDefinition defCopy = reg.getDefinition().copy();
                if (!trimmedJobName.equals(defCopy.getJobName())) {
                    throw new IllegalArgumentException(
                            "Reloaded JobDefinition jobName [" + defCopy.getJobName() + "] does not match requested [" + trimmedJobName + "]");
                }
                // 先实例化校验触发器语法（如 Cron 合法性），再落库并切换旧任务，保证异常原子性
                ScheduledJobTask newTask = new ScheduledJobTask(defCopy, reg.getHandler(), taskScheduler, workerExecutor,
                        logStorageProvider, clusterLockProvider, eventPublisher, tenantProvider, properties,
                        this::resolveInterceptors, this::resolveTimeoutFallbackHandler, lastLogCleanupEpochMs,
                        effectiveNodeId, Clock.systemUTC());
                if (metadataRepository != null) {
                    metadataRepository.save(defCopy);
                }
                applyLocalPutTask(trimmedJobName, newTask);
                return true;
            }
            boolean removedLocal = applyLocalRemove(trimmedJobName);
            boolean deletedRepo = metadataRepository != null && metadataRepository.delete(trimmedJobName);
            return removedLocal || deletedRepo;
        });

        if (applied) {
            log.info("Reloaded local job [{}] and broadcasting RELOAD event", trimmedJobName);
            publishSyncEvent(LocalJobSyncMessage.ofReload(getSyncNodeId(), trimmedJobName));
        }
        return applied;
    }

    private void applyLocalPutRegistration(String jobName, JobDefinition definition, JobHandler handler) {
        ScheduledJobTask newTask = new ScheduledJobTask(definition, handler, taskScheduler, workerExecutor,
                logStorageProvider, clusterLockProvider, eventPublisher, tenantProvider, properties,
                this::resolveInterceptors, this::resolveTimeoutFallbackHandler, lastLogCleanupEpochMs,
                effectiveNodeId, Clock.systemUTC());
        applyLocalPutTask(jobName, newTask);
    }

    private void applyLocalPutTask(String jobName, ScheduledJobTask newTask) {
        ScheduledJobTask oldTask = taskMap.get(jobName);
        if (oldTask != null) {
            cancelSchedule(oldTask);
            oldTask.setStatus(JobStatus.STOPPED);
            if (oldTask.isExecuting()) {
                orphanActiveTasks.add(oldTask);
            }
        }
        taskMap.put(jobName, newTask);
        if (started.get() && newTask.getStatus() == JobStatus.RUNNING && taskScheduler != null) {
            scheduleTask(newTask);
        }
    }

    void handleSyncMessage(LocalJobSyncMessage message) {
        if (message == null || message.getEventType() == null
                || message.getJobName() == null || message.getJobName().isBlank()) {
            publishClusterSyncEvent("RECEIVE", message != null ? message.getEventType() : null, "FAILED",
                    message != null ? message.getJobName() : null,
                    message != null ? message.getSourceNodeId() : null,
                    "Invalid sync message payload");
            return;
        }
        String jobName = message.getJobName().trim();
        LocalJobSyncEventType eventType = message.getEventType();
        String localNodeId = getSyncNodeId();
        if (localNodeId != null && localNodeId.equals(message.getSourceNodeId())) {
            publishClusterSyncEvent("RECEIVE", eventType, "IGNORED", jobName, message.getSourceNodeId(),
                    "Filtered self-originated sync message");
            return;
        }

        if (eventType == LocalJobSyncEventType.RELOAD) {
            handleRemoteReloadMessage(jobName, message);
            return;
        }

        // INTERRUPT 属于瞬态运行期止血指令：跳过 verifyFromRepository 回查且不污染元数据同步时间戳水位
        if (eventType == LocalJobSyncEventType.INTERRUPT) {
            handleRemoteInterruptMessage(jobName, message);
            return;
        }

        boolean verifyFromRepo = shouldVerifyFromRepository();
        try {
            String outcome = executeWithJobLock(jobName, () -> {
                if (verifyFromRepo) {
                    return applyRemoteSyncWithRepositoryVerification(jobName, message);
                }
                return applyRemoteSyncDirectly(jobName, message);
            });
            publishClusterSyncEvent("RECEIVE", eventType, outcome, jobName, message.getSourceNodeId(),
                    "Processed remote sync message");
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            log.error("Failed to handle cluster sync event [{}] for job [{}]: {}",
                    eventType, jobName, ex.getMessage(), ex);
            publishClusterSyncEvent("RECEIVE", eventType, "FAILED", jobName, message.getSourceNodeId(),
                    ex.getMessage());
        }
    }

    private void handleRemoteInterruptMessage(String jobName, LocalJobSyncMessage message) {
        long maxAgeMs = resolveInterruptMaxAgeMs();
        if (maxAgeMs > 0 && message.getEventTimestamp() > 0) {
            long ageMs = System.currentTimeMillis() - message.getEventTimestamp();
            if (ageMs > maxAgeMs) {
                log.warn("Ignored stale cluster INTERRUPT event for job [{}] (age={}ms > maxAge={}ms, source={})",
                        jobName, ageMs, maxAgeMs, message.getSourceNodeId());
                publishClusterSyncEvent("RECEIVE", LocalJobSyncEventType.INTERRUPT, "IGNORED", jobName,
                        message.getSourceNodeId(), "Ignored stale INTERRUPT message");
                return;
            }
        }
        try {
            int interrupted = applyLocalInterrupt(jobName);
            String outcome = interrupted > 0 ? "SUCCESS" : "IGNORED";
            publishClusterSyncEvent("RECEIVE", LocalJobSyncEventType.INTERRUPT, outcome, jobName,
                    message.getSourceNodeId(), interrupted > 0
                            ? "Interrupted " + interrupted + " local execution(s)"
                            : "No active local execution to interrupt");
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            log.error("Failed to handle remote INTERRUPT event for job [{}]: {}", jobName, ex.getMessage(), ex);
            publishClusterSyncEvent("RECEIVE", LocalJobSyncEventType.INTERRUPT, "FAILED", jobName,
                    message.getSourceNodeId(), ex.getMessage());
        }
    }

    private long resolveInterruptMaxAgeMs() {
        if (properties != null && properties.getClusterSync() != null
                && properties.getClusterSync().getInterruptMaxAge() != null) {
            Duration d = properties.getClusterSync().getInterruptMaxAge();
            return d.isNegative() ? 0L : d.toMillis();
        }
        return Duration.ofSeconds(60).toMillis();
    }

    private void handleRemoteReloadMessage(String jobName, LocalJobSyncMessage message) {
        LocalJobDynamicReloadHandler reloadHandler = resolveDynamicReloadHandler();
        if (reloadHandler == null) {
            log.warn("Received cluster RELOAD event for job [{}], but no LocalJobDynamicReloadHandler bean is registered; ignoring.",
                    jobName);
            publishClusterSyncEvent("RECEIVE", LocalJobSyncEventType.RELOAD, "IGNORED", jobName,
                    message.getSourceNodeId(), "No LocalJobDynamicReloadHandler registered");
            return;
        }
        try {
            String outcome = executeWithJobLock(jobName, () -> {
                if (!shouldVerifyFromRepository() && isStaleSyncMessage(jobName, message.getEventTimestamp())) {
                    return "IGNORED";
                }
                Optional<LocalJobRegistration> regOpt = reloadHandler.reload(jobName);
                if (regOpt != null && regOpt.isPresent()) {
                    LocalJobRegistration reg = regOpt.get();
                    JobDefinition defCopy = reg.getDefinition().copy();
                    if (!jobName.equals(defCopy.getJobName())) {
                        throw new IllegalArgumentException(
                                "Reloaded JobDefinition jobName [" + defCopy.getJobName() + "] does not match requested [" + jobName + "]");
                    }
                    applyLocalPutRegistration(jobName, defCopy, reg.getHandler());
                } else {
                    applyLocalRemove(jobName);
                }
                if (message.getEventTimestamp() > 0) {
                    lastAppliedSyncTimestampMap.put(jobName, message.getEventTimestamp());
                }
                return "SUCCESS";
            });
            publishClusterSyncEvent("RECEIVE", LocalJobSyncEventType.RELOAD, outcome, jobName,
                    message.getSourceNodeId(), "Processed remote RELOAD event");
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            log.error("Failed to handle remote RELOAD event for job [{}]: {}", jobName, ex.getMessage(), ex);
            publishClusterSyncEvent("RECEIVE", LocalJobSyncEventType.RELOAD, "FAILED", jobName,
                    message.getSourceNodeId(), ex.getMessage());
        }
    }

    private String applyRemoteSyncWithRepositoryVerification(String jobName, LocalJobSyncMessage message) {
        Optional<JobDefinition> latestOpt = metadataRepository.findByJobName(jobName);
        if (latestOpt.isEmpty()) {
            boolean removed = applyLocalRemove(jobName);
            log.info("Synced REMOVE for job [{}] from authoritative metadata repository (removed={})", jobName, removed);
            return removed ? "SUCCESS" : "IGNORED";
        }

        JobDefinition latest = latestOpt.get();
        ScheduledJobTask task = taskMap.get(jobName);
        if (task == null) {
            log.debug("Sync skipped for job [{}]: not registered on local node", jobName);
            return "IGNORED";
        }

        // 先在防御副本上合并并校验触发器语法（动态同步不重新叠加启动期 initialDelay），校验通过后再原子提交替换，防止脏数据破坏运行态
        JobDefinition candidate = task.getDefinition().copy();
        mergePersistedDefinition(candidate, latest);
        validateDefinitionConstraints(candidate);
        Trigger newTrigger = ScheduledJobTask.buildTrigger(candidate, getDefaultZoneId());
        if (newTrigger instanceof PeriodicTrigger periodic) {
            periodic.setInitialDelay(Duration.ZERO);
        }

        cancelSchedule(task);
        mergePersistedDefinition(task.getDefinition(), latest);
        task.setTrigger(newTrigger);
        task.setStatus(task.getDefinition().getStatus());
        if (started.get() && task.getStatus() == JobStatus.RUNNING && taskScheduler != null && newTrigger != null) {
            scheduleTask(task, false);
        }
        log.info("Synced job [{}] from authoritative metadata repository (status={}, trigger={})",
                jobName, task.getStatus(), task.getDefinition().getTriggerType());
        return "SUCCESS";
    }

    private String applyRemoteSyncDirectly(String jobName, LocalJobSyncMessage message) {
        if (isStaleSyncMessage(jobName, message.getEventTimestamp())) {
            log.debug("Ignored stale cluster sync event [{}] for job [{}] (eventTimestamp={})",
                    message.getEventType(), jobName, message.getEventTimestamp());
            return "IGNORED";
        }
        boolean applied;
        switch (message.getEventType()) {
            case PAUSE -> applied = applyLocalPause(jobName);
            case RESUME -> applied = applyLocalResume(jobName);
            case UPDATE_CRON -> {
                if (message.getCron() == null || message.getCron().isBlank()) {
                    return "FAILED";
                }
                String trimmedCron = message.getCron().trim();
                CronTrigger trigger = new CronTrigger(trimmedCron, resolveZoneForJob(jobName));
                applied = applyLocalScheduleUpdate(jobName, trigger, def -> {
                    def.setCron(trimmedCron);
                    def.setFixedRate(null);
                    def.setFixedDelay(null);
                    def.setTriggerType(TriggerType.CRON);
                });
            }
            case UPDATE_FIXED_RATE -> {
                Long rateMs = message.getFixedRateMillis();
                if (rateMs == null || rateMs <= 0) {
                    return "FAILED";
                }
                Duration rate = Duration.ofMillis(rateMs);
                PeriodicTrigger trigger = new PeriodicTrigger(rate);
                trigger.setFixedRate(true);
                applied = applyLocalScheduleUpdate(jobName, trigger, def -> {
                    def.setFixedRate(rate);
                    def.setFixedDelay(null);
                    def.setCron(null);
                    def.setTriggerType(TriggerType.FIXED_RATE);
                });
            }
            case UPDATE_FIXED_DELAY -> {
                Long delayMs = message.getFixedDelayMillis();
                if (delayMs == null || delayMs <= 0) {
                    return "FAILED";
                }
                Duration delay = Duration.ofMillis(delayMs);
                PeriodicTrigger trigger = new PeriodicTrigger(delay);
                trigger.setFixedRate(false);
                applied = applyLocalScheduleUpdate(jobName, trigger, def -> {
                    def.setFixedDelay(delay);
                    def.setFixedRate(null);
                    def.setCron(null);
                    def.setTriggerType(TriggerType.FIXED_DELAY);
                });
            }
            case REMOVE -> applied = applyLocalRemove(jobName);
            default -> applied = false;
        }
        if (message.getEventTimestamp() > 0 && (applied || !taskMap.containsKey(jobName))) {
            lastAppliedSyncTimestampMap.put(jobName, message.getEventTimestamp());
        }
        return applied ? "SUCCESS" : "IGNORED";
    }

    private boolean isStaleSyncMessage(String jobName, long eventTimestamp) {
        if (eventTimestamp <= 0) {
            return false;
        }
        Long lastTs = lastAppliedSyncTimestampMap.get(jobName);
        return lastTs != null && eventTimestamp < lastTs;
    }

    private boolean shouldVerifyFromRepository() {
        boolean verifyEnabled = properties == null
                || properties.getClusterSync() == null
                || properties.getClusterSync().isVerifyFromRepository();
        return verifyEnabled
                && metadataRepository != null
                && !(metadataRepository instanceof InMemoryJobMetadataRepository);
    }

    private String getSyncNodeId() {
        if (clusterSyncProvider != null && clusterSyncProvider.getNodeId() != null
                && !clusterSyncProvider.getNodeId().isBlank()) {
            return clusterSyncProvider.getNodeId();
        }
        return effectiveNodeId;
    }

    private long nextMonotonicSyncTimestamp() {
        while (true) {
            long last = lastPublishedSyncTimestamp.get();
            long candidate = Math.max(System.currentTimeMillis(), last + 1L);
            if (lastPublishedSyncTimestamp.compareAndSet(last, candidate)) {
                return candidate;
            }
        }
    }

    private void publishSyncEvent(LocalJobSyncMessage message) {
        if (clusterSyncProvider == null || !clusterSyncProvider.isEnabled() || message == null) {
            return;
        }
        message.setEventTimestamp(nextMonotonicSyncTimestamp());
        try {
            clusterSyncProvider.publish(message);
            publishClusterSyncEvent("PUBLISH", message.getEventType(), "SUCCESS",
                    message.getJobName(), message.getSourceNodeId(), "Broadcasted cluster sync event");
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            log.error("Failed to broadcast cluster sync event [{}] for job [{}] (Fail-Open: local state preserved): {}",
                    message.getEventType(), message.getJobName(), ex.getMessage(), ex);
            publishClusterSyncEvent("PUBLISH", message.getEventType(), "FAILED",
                    message.getJobName(), message.getSourceNodeId(), ex.getMessage());
        }
    }

    private void publishClusterSyncEvent(String direction, LocalJobSyncEventType eventType, String outcome,
                                         String jobName, String sourceNodeId, String detail) {
        if (eventPublisher == null) {
            return;
        }
        try {
            eventPublisher.publishEvent(new JobClusterSyncEvent(
                    this, direction, eventType, outcome, jobName, sourceNodeId, detail));
        } catch (Throwable ex) {
            rethrowIfFatalError(ex);
            log.warn("Failed to publish JobClusterSyncEvent: {}", ex.getMessage());
        }
    }

    /**
     * 判断指定任务是否存在于注册表中
     *
     * @param jobName 任务名称
     * @return 是否存在
     */
    public boolean exists(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return false;
        }
        return taskMap.containsKey(jobName.trim());
    }

    /**
     * 判断指定任务当前是否正在 Worker 线程池中处于活跃执行状态
     *
     * @param jobName 任务名称
     * @return 是否正在执行中
     */
    public boolean isExecuting(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return false;
        }
        ScheduledJobTask task = taskMap.get(jobName.trim());
        return task != null && task.isExecuting();
    }

    /**
     * 判断指定任务当前是否正持有集群互斥锁
     *
     * @param jobName 任务名称
     * @return 是否正持有集群互斥锁
     */
    public boolean isClusterLocked(String jobName) {
        if (jobName == null || jobName.isBlank() || clusterLockProvider == null) {
            return false;
        }
        return clusterLockProvider.isLocked(jobName.trim());
    }

    /**
     * 获取全局所有本地任务正在运行中的活跃并发执行总数
     *
     * @return 活跃并发执行总数
     */
    public int getActiveExecutionCount() {
        int count = 0;
        for (ScheduledJobTask task : taskMap.values()) {
            count += task.getActiveCount();
        }
        for (ScheduledJobTask orphan : orphanActiveTasks) {
            int orphanActive = orphan.getActiveCount();
            if (orphanActive > 0) {
                count += orphanActive;
            } else {
                orphanActiveTasks.remove(orphan);
            }
        }
        return count;
    }

    /**
     * 获取当前已注册受管任务总数
     *
     * @return 已注册任务总数
     */
    public int getRegisteredJobCount() {
        return taskMap.size();
    }

    /**
     * 获取单个任务信息视图
     *
     * @param jobName 任务名称
     * @return JobInfo 或 null
     */
    public JobInfo getJobInfo(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return null;
        }
        ScheduledJobTask task = taskMap.get(jobName.trim());
        return task != null ? task.toJobInfo() : null;
    }

    /**
     * 获取所有任务信息清单
     *
     * @return 任务清单列表
     */
    public List<JobInfo> listJobInfos() {
        List<JobInfo> list = new ArrayList<>(taskMap.size());
        for (ScheduledJobTask task : taskMap.values()) {
            list.add(task.toJobInfo());
        }
        return Collections.unmodifiableList(list);
    }

    /**
     * 获取所有任务包装器
     *
     * @return 任务 Map
     */
    public Map<String, ScheduledJobTask> getTaskMap() {
        return Collections.unmodifiableMap(taskMap);
    }

    /**
     * 查询指定任务最近的执行历史记录
     *
     * @param jobName 任务名称
     * @param limit   最大查询条数
     * @return 执行记录列表
     */
    public List<JobExecutionRecord> listRecentLogs(String jobName, int limit) {
        if (logStorageProvider == null) {
            return Collections.emptyList();
        }
        return logStorageProvider.listLogs(jobName, limit);
    }

    /**
     * 滚动清理超出保留时长的历史执行日志
     *
     * @param retentionDuration 最长保留时长
     * @return 实际清理的记录数
     */
    public int cleanExpiredLogs(Duration retentionDuration) {
        if (logStorageProvider == null) {
            return 0;
        }
        return logStorageProvider.cleanExpiredLogs(retentionDuration);
    }

    public JobMetadataRepository getMetadataRepository() {
        return metadataRepository;
    }

    public JobLogStorageProvider getLogStorageProvider() {
        return logStorageProvider;
    }

    public JobClusterLockProvider getClusterLockProvider() {
        return clusterLockProvider;
    }

    public LocalJobClusterSyncProvider getClusterSyncProvider() {
        return clusterSyncProvider;
    }

    public ZoneId getDefaultZoneId() {
        return JobIdentitySupport.resolveZoneId(null, properties != null ? properties.getZone() : null);
    }

    public String getEffectiveNamespace() {
        return effectiveNamespace;
    }

    public String getEffectiveNodeId() {
        return effectiveNodeId;
    }

    /**
     * 获取当前定时任务引擎节点的统一运行态不可变自省快照
     *
     * @return LocalJobRuntimeInfo
     */
    public LocalJobRuntimeInfo getRuntimeInfo() {
        boolean lockEnabled = properties == null
                || properties.getClusterLock() == null
                || properties.getClusterLock().isEnabled();
        String lockProviderName = (!lockEnabled || clusterLockProvider == null)
                ? "NONE"
                : clusterLockProvider.getProviderName();
        boolean lockAutoRenew = properties == null
                || properties.getClusterLock() == null
                || properties.getClusterLock().isAutoRenew();
        boolean syncEnabled = clusterSyncProvider != null && clusterSyncProvider.isEnabled();
        String syncProviderName = clusterSyncProvider != null ? clusterSyncProvider.getProviderName() : "NOOP";
        String syncTopic = clusterSyncProvider != null
                ? clusterSyncProvider.getTopic()
                : JobIdentitySupport.resolveNamespacedTopic(
                properties != null && properties.getClusterSync() != null ? properties.getClusterSync().getTopic() : null,
                JobIdentitySupport.DEFAULT_SYNC_TOPIC,
                effectiveNamespace);
        return LocalJobRuntimeInfo.builder()
                .nodeId(effectiveNodeId)
                .namespace(effectiveNamespace)
                .zone(getDefaultZoneId().getId())
                .clusterLockEnabled(lockEnabled)
                .clusterLockProvider(lockProviderName)
                .clusterLockAutoRenew(lockAutoRenew)
                .clusterSyncEnabled(syncEnabled)
                .clusterSyncProvider(syncProviderName)
                .clusterSyncTopic(syncTopic)
                .workerMode(workerMode)
                .activeExecutionCount(getActiveExecutionCount())
                .registeredJobCount(taskMap.size())
                .build();
    }

    private ZoneId resolveZoneForJob(String jobName) {
        ScheduledJobTask existing = taskMap.get(jobName);
        String jobZone = existing != null ? existing.getDefinition().getZone() : null;
        return JobIdentitySupport.resolveZoneId(jobZone, properties != null ? properties.getZone() : null);
    }

    public boolean isStarted() {
        return started.get();
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        this.eventPublisher = applicationEventPublisher;
    }

    public ApplicationEventPublisher getEventPublisher() {
        return eventPublisher;
    }

    @Override
    public void destroy() {
        log.info("Shutting down LocalJobRegistry (count: {})", taskMap.size());
        Duration awaitPeriod = (properties != null && properties.getShutdownAwaitTerminationPeriod() != null
                && !properties.getShutdownAwaitTerminationPeriod().isNegative())
                ? properties.getShutdownAwaitTerminationPeriod()
                : Duration.ofSeconds(30);
        stopAll(awaitPeriod);
        for (ScheduledJobTask task : taskMap.values()) {
            task.setStatus(JobStatus.STOPPED);
        }
        taskMap.clear();
        orphanActiveTasks.clear();
        lastAppliedSyncTimestampMap.clear();
    }

    private static void rethrowIfFatalError(Throwable t) {
        if (t instanceof VirtualMachineError || t instanceof LinkageError) {
            throw (Error) t;
        }
    }
}
