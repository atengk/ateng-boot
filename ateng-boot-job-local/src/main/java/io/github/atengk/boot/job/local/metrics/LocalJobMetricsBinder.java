package io.github.atengk.boot.job.local.metrics;

import io.github.atengk.boot.job.local.enums.ClusterLockFailurePolicy;
import io.github.atengk.boot.job.local.enums.DiscardReason;
import io.github.atengk.boot.job.local.enums.LocalJobSyncEventType;
import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.event.JobClusterLockErrorEvent;
import io.github.atengk.boot.job.local.event.JobClusterLockRenewFailedEvent;
import io.github.atengk.boot.job.local.event.JobClusterSyncEvent;
import io.github.atengk.boot.job.local.event.JobDiscardedEvent;
import io.github.atengk.boot.job.local.event.JobFailedEvent;
import io.github.atengk.boot.job.local.event.JobSlowEvent;
import io.github.atengk.boot.job.local.event.JobSuccessEvent;
import io.github.atengk.boot.job.local.event.JobTimeoutEvent;
import io.github.atengk.boot.job.local.registry.LocalJobRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.springframework.context.event.EventListener;

import java.util.concurrent.TimeUnit;

/**
 * 单机定时任务云原生 Micrometer 监控指标度量导出器
 * <p>
 * 监听任务生命周期与领域事件总线，将关键指标导出至 Prometheus / Grafana：
 * <ol>
 *   <li><b>执行延迟与状态度量 (Timer)</b>：{@code ateng.job.local.execution}，多维标签：{@code jobName}、{@code status} (SUCCESS/FAILED/TIMEOUT)、{@code triggerType}；</li>
 *   <li><b>丢弃与跳过度量 (Counter)</b>：{@code ateng.job.local.discarded}，多维标签：{@code jobName}、{@code triggerType}、{@code reason} (OVERLAPPING_DISCARD/CLUSTER_LOCKED)；</li>
 *   <li><b>活跃并发实例度量 (Gauge)</b>：{@code ateng.job.local.active}，实时透出当前系统活跃 Worker 线程执行中任务总数。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-11-01
 */
public class LocalJobMetricsBinder implements MeterBinder {

    public static final String METRIC_EXECUTION = "ateng.job.local.execution";
    public static final String METRIC_DISCARDED = "ateng.job.local.discarded";
    public static final String METRIC_ACTIVE = "ateng.job.local.active";
    public static final String METRIC_REGISTERED = "ateng.job.local.registered";
    public static final String METRIC_SLOW = "ateng.job.local.slow";
    public static final String METRIC_RETRY = "ateng.job.local.retry";
    public static final String METRIC_CLUSTER_LOCK_ERROR = "ateng.job.local.cluster.lock.error";
    public static final String METRIC_CLUSTER_LOCK_RENEW_FAILED = "ateng.job.local.cluster.lock.renew.failed";
    public static final String METRIC_CLUSTER_SYNC = "ateng.job.local.cluster.sync";

    public static final String STATUS_SUCCESS = "SUCCESS";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_TIMEOUT = "TIMEOUT";

    public static final String REASON_OVERLAPPING_DISCARD = "OVERLAPPING_DISCARD";
    public static final String REASON_CLUSTER_LOCKED = "CLUSTER_LOCKED";
    public static final String REASON_INTERCEPTOR_REJECTED = "INTERCEPTOR_REJECTED";
    public static final String REASON_WORKER_POOL_SATURATED = "WORKER_POOL_SATURATED";
    public static final String REASON_OTHER = "OTHER";

    private final LocalJobRegistry localJobRegistry;
    private volatile MeterRegistry meterRegistry;

    public LocalJobMetricsBinder(LocalJobRegistry localJobRegistry) {
        this(localJobRegistry, null);
    }

    public LocalJobMetricsBinder(LocalJobRegistry localJobRegistry, MeterRegistry meterRegistry) {
        this.localJobRegistry = localJobRegistry;
        if (meterRegistry != null) {
            bindTo(meterRegistry);
        }
    }

    @Override
    public void bindTo(MeterRegistry registry) {
        if (registry == null) {
            return;
        }
        this.meterRegistry = registry;

        if (localJobRegistry != null) {
            Gauge.builder(METRIC_ACTIVE, localJobRegistry, LocalJobRegistry::getActiveExecutionCount)
                    .description("Current active worker executions across local jobs")
                    .register(registry);
            Gauge.builder(METRIC_REGISTERED, localJobRegistry, LocalJobRegistry::getRegisteredJobCount)
                    .description("Total number of registered local jobs")
                    .register(registry);
        }
    }

    /**
     * 监听任务执行成功事件并记录执行耗时
     *
     * @param event 成功事件
     */
    @EventListener
    public void onJobSuccess(JobSuccessEvent event) {
        if (event != null) {
            recordExecution(event.getJobName(), STATUS_SUCCESS, event.getTriggerType(), event.getDurationMs());
            recordRetries(event.getJobName(), event.getTriggerType(), event.getRetryCount());
        }
    }

    /**
     * 监听任务执行失败事件并记录失败耗时与计数
     *
     * @param event 失败事件
     */
    @EventListener
    public void onJobFailed(JobFailedEvent event) {
        if (event != null) {
            recordExecution(event.getJobName(), STATUS_FAILED, event.getTriggerType(), event.getDurationMs());
            recordRetries(event.getJobName(), event.getTriggerType(), event.getRetryCount());
        }
    }

    /**
     * 监听任务执行硬超时熔断事件并记录超时耗时与计数
     *
     * @param event 超时事件
     */
    @EventListener
    public void onJobTimeout(JobTimeoutEvent event) {
        if (event != null) {
            recordExecution(event.getJobName(), STATUS_TIMEOUT, event.getTriggerType(), event.getDurationMs());
            recordRetries(event.getJobName(), event.getTriggerType(), event.getRetryCount());
        }
    }

    /**
     * 监听软性慢任务预警事件并累加低基数慢任务计数器
     *
     * @param event 慢任务预警事件
     */
    @EventListener
    public void onJobSlow(JobSlowEvent event) {
        if (meterRegistry == null || event == null) {
            return;
        }
        String jobName = event.getJobName() != null ? event.getJobName() : "UNKNOWN";
        String triggerType = event.getTriggerType() != null ? event.getTriggerType().name() : "UNKNOWN";
        Counter.builder(METRIC_SLOW)
                .tag("jobName", jobName)
                .tag("triggerType", triggerType)
                .description("Count of local job executions exceeding soft slow threshold")
                .register(meterRegistry)
                .increment();
    }

    /**
     * 监听任务跳过/丢弃事件并记录跳过计数器
     *
     * @param event 丢弃事件
     */
    @EventListener
    public void onJobDiscarded(JobDiscardedEvent event) {
        if (meterRegistry == null || event == null) {
            return;
        }
        String jobName = event.getJobName() != null ? event.getJobName() : "UNKNOWN";
        String triggerType = event.getTriggerType() != null ? event.getTriggerType().name() : "UNKNOWN";
        String reason = event.getDiscardReason() != null
                ? event.getDiscardReason().name()
                : resolveDiscardReason(event.getReason());

        Counter.builder(METRIC_DISCARDED)
                .tag("jobName", jobName)
                .tag("triggerType", triggerType)
                .tag("reason", reason)
                .description("Count of discarded or skipped local job executions")
                .register(meterRegistry)
                .increment();
    }

    /**
     * 监听集群互斥锁存储异常事件并累加低基数故障计数器（覆盖 FAIL_CLOSED 与 FAIL_OPEN）
     *
     * @param event 集群锁存储异常事件
     */
    @EventListener
    public void onJobClusterLockError(JobClusterLockErrorEvent event) {
        if (meterRegistry == null || event == null) {
            return;
        }
        String jobName = event.getJobName() != null ? event.getJobName() : "UNKNOWN";
        String policy = event.getPolicy() != null
                ? event.getPolicy().name()
                : ClusterLockFailurePolicy.FAIL_CLOSED.name();

        Counter.builder(METRIC_CLUSTER_LOCK_ERROR)
                .tag("jobName", jobName)
                .tag("policy", policy)
                .description("Count of cluster lock storage errors")
                .register(meterRegistry)
                .increment();
    }

    /**
     * 监听集群互斥锁看门狗续期失败事件并累加低基数故障计数器
     *
     * @param event 集群锁续期失败事件
     */
    @EventListener
    public void onJobClusterLockRenewFailed(JobClusterLockRenewFailedEvent event) {
        if (meterRegistry == null || event == null) {
            return;
        }
        String jobName = event.getJobName() != null ? event.getJobName() : "UNKNOWN";
        Counter.builder(METRIC_CLUSTER_LOCK_RENEW_FAILED)
                .tag("jobName", jobName)
                .description("Count of cluster lock auto-renew failures")
                .register(meterRegistry)
                .increment();
    }

    /**
     * 监听轻量集群动态同步事件并累加低基数同步计数器
     *
     * @param event 集群同步观测事件
     */
    @EventListener
    public void onJobClusterSync(JobClusterSyncEvent event) {
        if (meterRegistry == null || event == null) {
            return;
        }
        String direction = event.getDirection() != null ? event.getDirection() : "UNKNOWN";
        String eventType = event.getEventType() != null ? event.getEventType().name() : "UNKNOWN";
        String outcome = event.getOutcome() != null ? event.getOutcome() : "UNKNOWN";

        Counter.builder(METRIC_CLUSTER_SYNC)
                .tag("direction", direction)
                .tag("eventType", eventType)
                .tag("outcome", outcome)
                .description("Count of lightweight cluster job sync events")
                .register(meterRegistry)
                .increment();
    }

    private void recordExecution(String jobName, String status, TriggerType triggerType, long durationMs) {
        if (meterRegistry == null) {
            return;
        }
        String triggerName = triggerType != null ? triggerType.name() : "UNKNOWN";
        Timer.builder(METRIC_EXECUTION)
                .tag("jobName", jobName != null ? jobName : "UNKNOWN")
                .tag("status", status)
                .tag("triggerType", triggerName)
                .description("Local job execution duration and counts")
                .register(meterRegistry)
                .record(Math.max(0, durationMs), TimeUnit.MILLISECONDS);
    }

    private void recordRetries(String jobName, TriggerType triggerType, int retryCount) {
        if (meterRegistry == null || retryCount <= 0) {
            return;
        }
        String triggerName = triggerType != null ? triggerType.name() : "UNKNOWN";
        Counter.builder(METRIC_RETRY)
                .tag("jobName", jobName != null ? jobName : "UNKNOWN")
                .tag("triggerType", triggerName)
                .description("Count of local job retry attempts")
                .register(meterRegistry)
                .increment(retryCount);
    }

    /**
     * 将自由文本丢弃原因严格收敛至低基数白名单枚举，杜绝异常堆栈或动态文案导致时序库基数爆炸
     */
    private String resolveDiscardReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return REASON_OTHER;
        }
        String lower = reason.toLowerCase();
        if (lower.contains("cluster lock")) {
            return REASON_CLUSTER_LOCKED;
        }
        if (lower.contains("discard")) {
            return REASON_OVERLAPPING_DISCARD;
        }
        if (lower.contains("interceptor")) {
            return REASON_INTERCEPTOR_REJECTED;
        }
        if (lower.contains("worker") || lower.contains("saturated") || lower.contains("rejected")) {
            return REASON_WORKER_POOL_SATURATED;
        }
        return REASON_OTHER;
    }

    public MeterRegistry getMeterRegistry() {
        return meterRegistry;
    }
}
