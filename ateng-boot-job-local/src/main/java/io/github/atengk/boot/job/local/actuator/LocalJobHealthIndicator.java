package io.github.atengk.boot.job.local.actuator;

import io.github.atengk.boot.job.local.enums.ClusterLockFailurePolicy;
import io.github.atengk.boot.job.local.enums.JobStatus;
import io.github.atengk.boot.job.local.lifecycle.LocalJobLifecycleManager;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.model.JobInfo;
import io.github.atengk.boot.job.local.model.LocalJobRuntimeInfo;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.registry.LocalJobRegistry;
import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.core.task.AsyncTaskExecutor;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 单机定时任务与轻量集群调度云原生健康探针
 * <p>
 * 暴露于 Spring Boot Actuator {@code /actuator/health} 端点下，遵循非阻塞、单调时钟缓存防击穿（{@link ReentrantLock}）
 * 与故障分级判定原则：
 * <ul>
 *   <li>模块显式禁用时上报 {@code UP (DISABLED)}；</li>
 *   <li>生命周期已停止或停机排空期上报 {@code OUT_OF_SERVICE}（附实时活跃执行数）；</li>
 *   <li>当启用外部集群互斥锁（Redis / JDBC）或 Redis 集群同步且开启 {@code probe-dependencies} 时，
 *       在有界超时内执行轻量无副作用探活：锁存储不可达按 {@link ClusterLockFailurePolicy} 判定（{@code FAIL_CLOSED -> DOWN}，
 *       {@code FAIL_OPEN -> UP(degraded=true)}）；集群同步不可达按 Fail-Open 上报 {@code UP(degraded=true)}；</li>
 *   <li>单机 {@code LOCAL} 锁与 {@code NOOP} 同步模式下零外部 I/O 探活，实时透出任务态势与 Worker 模式。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class LocalJobHealthIndicator implements HealthIndicator {

    private static final Logger log = LoggerFactory.getLogger(LocalJobHealthIndicator.class);
    private static final long DEFAULT_CACHE_TTL_NANOS = Duration.ofSeconds(10).toNanos();
    private static final long DEFAULT_PROBE_TIMEOUT_MS = 1000L;

    private final JobLocalProperties properties;
    private final LocalJobRegistry registry;
    private final LocalJobLifecycleManager lifecycleManager;
    private final JobClusterLockProvider clusterLockProvider;
    private final LocalJobClusterSyncProvider clusterSyncProvider;
    private final AsyncTaskExecutor probeExecutor;

    private final ReentrantLock cacheLock = new ReentrantLock();
    private volatile CachedDependencyProbe cachedProbe;

    public LocalJobHealthIndicator(JobLocalProperties properties,
                                   LocalJobRegistry registry,
                                   LocalJobLifecycleManager lifecycleManager,
                                   JobClusterLockProvider clusterLockProvider,
                                   LocalJobClusterSyncProvider clusterSyncProvider,
                                   AsyncTaskExecutor probeExecutor) {
        this.properties = properties != null ? properties : new JobLocalProperties();
        this.registry = registry;
        this.lifecycleManager = lifecycleManager;
        this.clusterLockProvider = clusterLockProvider;
        this.clusterSyncProvider = clusterSyncProvider;
        this.probeExecutor = probeExecutor;
    }

    @Override
    public Health health() {
        if (!properties.isEnabled()) {
            return Health.up()
                    .withDetail("state", "DISABLED")
                    .withDetail("message", "ateng-boot-job-local 调度引擎已显式禁用")
                    .build();
        }

        if (registry == null) {
            return Health.down()
                    .withDetail("state", "NOT_INITIALIZED")
                    .withDetail("message", "LocalJobRegistry 未初始化")
                    .build();
        }

        LocalJobRuntimeInfo runtimeInfo = registry.getRuntimeInfo();
        List<JobInfo> jobs = registry.listJobInfos();
        int totalJobs = jobs.size();
        int runningJobs = 0;
        int pausedJobs = 0;
        for (JobInfo info : jobs) {
            if (info.getStatus() == JobStatus.RUNNING) {
                runningJobs++;
            } else if (info.getStatus() == JobStatus.PAUSED) {
                pausedJobs++;
            }
        }
        int activeExecutions = registry.getActiveExecutionCount();
        boolean engineRunning = lifecycleManager == null || lifecycleManager.isRunning();

        if (!engineRunning) {
            return populateCommonDetails(Health.outOfService(), runtimeInfo, totalJobs, runningJobs, pausedJobs, activeExecutions)
                    .withDetail("state", activeExecutions > 0 ? "DRAINING" : "STOPPED")
                    .withDetail("engineRunning", false)
                    .build();
        }

        JobLocalProperties.HealthProperties healthProps = properties.getHealth() != null
                ? properties.getHealth()
                : new JobLocalProperties.HealthProperties();
        boolean needLockProbe = healthProps.isProbeDependencies() && isExternalClusterLock();
        boolean needSyncProbe = healthProps.isProbeDependencies()
                && clusterSyncProvider != null && clusterSyncProvider.isEnabled();

        if (!needLockProbe && !needSyncProbe) {
            return populateCommonDetails(Health.up(), runtimeInfo, totalJobs, runningJobs, pausedJobs, activeExecutions)
                    .withDetail("state", "RUNNING")
                    .withDetail("engineRunning", true)
                    .withDetail("degraded", false)
                    .build();
        }

        ProbeResolution resolution = resolveDependencyProbe(needLockProbe, needSyncProbe, healthProps);
        DependencyProbeResult probe = resolution.result();

        ClusterLockFailurePolicy failurePolicy = (properties.getClusterLock() != null
                && properties.getClusterLock().getFailurePolicy() != null)
                ? properties.getClusterLock().getFailurePolicy()
                : ClusterLockFailurePolicy.FAIL_CLOSED;

        boolean lockDown = needLockProbe && !probe.lockHealthy();
        boolean syncDown = needSyncProbe && !probe.syncHealthy();
        boolean isDown = lockDown && failurePolicy == ClusterLockFailurePolicy.FAIL_CLOSED;
        boolean degraded = !isDown && (lockDown || syncDown);

        Health.Builder builder = isDown ? Health.down() : Health.up();
        populateCommonDetails(builder, runtimeInfo, totalJobs, runningJobs, pausedJobs, activeExecutions)
                .withDetail("state", isDown ? "LOCK_UNAVAILABLE" : (degraded ? "DEGRADED" : "RUNNING"))
                .withDetail("engineRunning", true)
                .withDetail("degraded", degraded)
                .withDetail("clusterLockHealthy", !needLockProbe || probe.lockHealthy())
                .withDetail("clusterSyncHealthy", !needSyncProbe || probe.syncHealthy())
                .withDetail("clusterLockFailurePolicy", failurePolicy.name())
                .withDetail("probeCacheHit", resolution.cacheHit());
        return builder.build();
    }

    private Health.Builder populateCommonDetails(Health.Builder builder,
                                                 LocalJobRuntimeInfo runtimeInfo,
                                                 int totalJobs,
                                                 int runningJobs,
                                                 int pausedJobs,
                                                 int activeExecutions) {
        if (runtimeInfo != null) {
            builder.withDetail("namespace", runtimeInfo.getNamespace())
                    .withDetail("nodeId", runtimeInfo.getNodeId())
                    .withDetail("zone", runtimeInfo.getZone())
                    .withDetail("workerMode", runtimeInfo.getWorkerMode())
                    .withDetail("clusterLockProvider", runtimeInfo.getClusterLockProvider())
                    .withDetail("clusterSyncEnabled", runtimeInfo.isClusterSyncEnabled())
                    .withDetail("clusterSyncProvider", runtimeInfo.getClusterSyncProvider());
        }
        return builder.withDetail("registeredJobs", totalJobs)
                .withDetail("runningJobs", runningJobs)
                .withDetail("pausedJobs", pausedJobs)
                .withDetail("activeExecutions", activeExecutions);
    }

    private boolean isExternalClusterLock() {
        if (clusterLockProvider == null) {
            return false;
        }
        String providerName = clusterLockProvider.getProviderName();
        return providerName != null && !"LOCAL".equalsIgnoreCase(providerName.trim());
    }

    private ProbeResolution resolveDependencyProbe(boolean needLockProbe,
                                                   boolean needSyncProbe,
                                                   JobLocalProperties.HealthProperties healthProps) {
        long cacheTtlNanos = resolveCacheTtlNanos(healthProps);
        long probeTimeoutMs = resolveProbeTimeoutMs(healthProps);
        if (cacheTtlNanos <= 0L) {
            cachedProbe = null;
            return new ProbeResolution(executeProbe(needLockProbe, needSyncProbe, probeTimeoutMs), false);
        }

        long nowNanos = System.nanoTime();
        CachedDependencyProbe current = cachedProbe;
        if (current != null && (nowNanos - current.sampledAtNanos()) < cacheTtlNanos) {
            return new ProbeResolution(current.result(), true);
        }

        cacheLock.lock();
        try {
            long lockedNow = System.nanoTime();
            CachedDependencyProbe doubleChecked = cachedProbe;
            if (doubleChecked != null && (lockedNow - doubleChecked.sampledAtNanos()) < cacheTtlNanos) {
                return new ProbeResolution(doubleChecked.result(), true);
            }
            DependencyProbeResult fresh = executeProbe(needLockProbe, needSyncProbe, probeTimeoutMs);
            cachedProbe = new CachedDependencyProbe(fresh, System.nanoTime());
            return new ProbeResolution(fresh, false);
        } finally {
            if (cacheLock.isHeldByCurrentThread()) {
                cacheLock.unlock();
            }
        }
    }

    private DependencyProbeResult executeProbe(boolean needLockProbe, boolean needSyncProbe, long timeoutMs) {
        boolean lockHealthy = !needLockProbe || runBoundedCheck(() -> clusterLockProvider.checkHealth(), timeoutMs, "clusterLock");
        boolean syncHealthy = !needSyncProbe || runBoundedCheck(() -> clusterSyncProvider.checkHealth(), timeoutMs, "clusterSync");
        return new DependencyProbeResult(lockHealthy, syncHealthy);
    }

    private boolean runBoundedCheck(java.util.function.BooleanSupplier check, long timeoutMs, String targetName) {
        if (probeExecutor == null) {
            try {
                return check.getAsBoolean();
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                    throw (Error) ex;
                }
                log.debug("Health probe for [{}] failed: {}", targetName, ex.getMessage());
                return false;
            }
        }
        CompletableFuture<Boolean> future;
        try {
            future = CompletableFuture.supplyAsync(check::getAsBoolean, probeExecutor);
        } catch (Throwable submitEx) {
            if (submitEx instanceof VirtualMachineError || submitEx instanceof LinkageError) {
                throw (Error) submitEx;
            }
            log.debug("Failed to submit async health probe for [{}]: {}", targetName, submitEx.getMessage());
            return false;
        }
        try {
            Boolean result = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            return Boolean.TRUE.equals(result);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            future.cancel(true);
            return false;
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            future.cancel(true);
            log.debug("Health probe for [{}] timed out or failed within {} ms: {}", targetName, timeoutMs, ex.getMessage());
            return false;
        }
    }

    private static long resolveCacheTtlNanos(JobLocalProperties.HealthProperties props) {
        if (props == null || props.getCacheTtl() == null) {
            return DEFAULT_CACHE_TTL_NANOS;
        }
        Duration ttl = props.getCacheTtl();
        return (ttl.isZero() || ttl.isNegative()) ? 0L : ttl.toNanos();
    }

    private static long resolveProbeTimeoutMs(JobLocalProperties.HealthProperties props) {
        if (props == null || props.getProbeTimeout() == null) {
            return DEFAULT_PROBE_TIMEOUT_MS;
        }
        Duration timeout = props.getProbeTimeout();
        if (timeout.isZero() || timeout.isNegative()) {
            return DEFAULT_PROBE_TIMEOUT_MS;
        }
        return Math.max(50L, timeout.toMillis());
    }

    /**
     * 清理健康探针缓存（便于测试或状态重置）
     */
    public void invalidateCache() {
        cachedProbe = null;
    }

    private record DependencyProbeResult(boolean lockHealthy, boolean syncHealthy) {
    }

    private record CachedDependencyProbe(DependencyProbeResult result, long sampledAtNanos) {
    }

    private record ProbeResolution(DependencyProbeResult result, boolean cacheHit) {
    }
}
