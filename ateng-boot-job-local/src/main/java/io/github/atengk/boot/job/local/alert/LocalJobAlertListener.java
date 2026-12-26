package io.github.atengk.boot.job.local.alert;

import io.github.atengk.boot.job.local.event.JobClusterLockRenewFailedEvent;
import io.github.atengk.boot.job.local.event.JobFailedEvent;
import io.github.atengk.boot.job.local.event.JobSlowEvent;
import io.github.atengk.boot.job.local.event.JobSuccessEvent;
import io.github.atengk.boot.job.local.event.JobTimeoutEvent;
import org.springframework.context.event.EventListener;

/**
 * 任务异常事件与自愈恢复告警监听分发器
 *
 * @author Ateng
 * @since 2026-10-25
 */
public class LocalJobAlertListener {

    private final JobAlertHandler alertHandler;
    private final AntiStormJobAlertAggregator antiStormAggregator;
    private final String namespace;
    private final String nodeId;
    private final boolean slowAlertEnabled;

    public LocalJobAlertListener(JobAlertHandler alertHandler) {
        this(alertHandler, null, null, null, true);
    }

    public LocalJobAlertListener(JobAlertHandler alertHandler, AntiStormJobAlertAggregator antiStormAggregator) {
        this(alertHandler, antiStormAggregator, null, null, true);
    }

    public LocalJobAlertListener(JobAlertHandler alertHandler,
                                 AntiStormJobAlertAggregator antiStormAggregator,
                                 String namespace,
                                 String nodeId,
                                 boolean slowAlertEnabled) {
        this.alertHandler = alertHandler;
        this.antiStormAggregator = antiStormAggregator;
        this.namespace = namespace;
        this.nodeId = nodeId;
        this.slowAlertEnabled = slowAlertEnabled;
    }

    /**
     * 监听任务执行失败事件
     *
     * @param event 失败事件
     */
    @EventListener
    public void onJobFailed(JobFailedEvent event) {
        if (event == null) {
            return;
        }
        dispatchAlert(toAlertContext(event));
    }

    /**
     * 监听任务执行硬超时熔断事件
     *
     * @param event 超时事件
     */
    @EventListener
    public void onJobTimeout(JobTimeoutEvent event) {
        if (event == null) {
            return;
        }
        dispatchAlert(toAlertContext(event));
    }

    /**
     * 监听集群互斥锁看门狗续期失败事件
     *
     * @param event 续期失败事件
     */
    @EventListener
    public void onClusterLockRenewFailed(JobClusterLockRenewFailedEvent event) {
        if (event == null) {
            return;
        }
        dispatchAlert(toAlertContext(event));
    }

    /**
     * 监听软性慢任务预警事件（受 {@code ateng.boot.job.local.alert.slow-alert-enabled} 控制）
     *
     * @param event 慢任务预警事件
     */
    @EventListener
    public void onJobSlow(JobSlowEvent event) {
        if (event == null || !slowAlertEnabled) {
            return;
        }
        dispatchAlert(toAlertContext(event));
    }

    /**
     * 监听任务执行成功事件（检测并触发故障自愈闭环通知）
     *
     * @param event 成功事件
     */
    @EventListener
    public void onJobSuccess(JobSuccessEvent event) {
        if (event == null) {
            return;
        }
        if (antiStormAggregator != null) {
            antiStormAggregator.handleSuccess(
                    event.getJobName(),
                    event.getTriggerType(),
                    event.getTraceId(),
                    event.getDurationMs(),
                    namespace,
                    nodeId
            );
        }
    }

    private void dispatchAlert(JobAlertContext context) {
        if (antiStormAggregator != null) {
            antiStormAggregator.handleAlert(context);
        } else if (alertHandler != null) {
            alertHandler.handleAlert(context);
        }
    }

    private JobAlertContext toAlertContext(JobFailedEvent event) {
        return JobAlertContext.builder()
                .jobName(event.getJobName())
                .namespace(namespace)
                .nodeId(nodeId)
                .triggerType(event.getTriggerType())
                .traceId(event.getTraceId())
                .alertType(JobAlertContext.ALERT_TYPE_FAILED)
                .durationMs(event.getDurationMs())
                .retryCount(event.getRetryCount())
                .errorMsg(event.getErrorMsg())
                .throwable(event.getThrowable())
                .timestamp(event.getEventTime())
                .build();
    }

    private JobAlertContext toAlertContext(JobTimeoutEvent event) {
        return JobAlertContext.builder()
                .jobName(event.getJobName())
                .namespace(namespace)
                .nodeId(nodeId)
                .triggerType(event.getTriggerType())
                .traceId(event.getTraceId())
                .alertType(JobAlertContext.ALERT_TYPE_TIMEOUT)
                .durationMs(event.getDurationMs())
                .retryCount(event.getRetryCount())
                .errorMsg("Job execution timed out after " + event.getTimeout())
                .timestamp(event.getEventTime())
                .build();
    }

    private JobAlertContext toAlertContext(JobClusterLockRenewFailedEvent event) {
        String effectiveNode = (event.getNodeId() != null && !event.getNodeId().isBlank()) ? event.getNodeId() : nodeId;
        String detail = (event.getErrorMsg() != null && !event.getErrorMsg().isBlank())
                ? event.getErrorMsg()
                : "Cluster lock auto-renew failed (lock may have expired or been taken over)";
        return JobAlertContext.builder()
                .jobName(event.getJobName())
                .namespace(namespace)
                .nodeId(effectiveNode)
                .triggerType(event.getTriggerType())
                .traceId(event.getTraceId())
                .alertType(JobAlertContext.ALERT_TYPE_LOCK_RENEW_FAILED)
                .durationMs(0L)
                .retryCount(0)
                .errorMsg(detail)
                .throwable(event.getCause())
                .timestamp(event.getEventTime())
                .build();
    }

    private JobAlertContext toAlertContext(JobSlowEvent event) {
        String phase = event.isInFlight() ? "仍在执行中" : "执行结束";
        String detail = "任务耗时已达 " + event.getElapsedMs() + " ms（超过软性慢预警阈值 " + event.getSlowThreshold() + "，" + phase + "）";
        return JobAlertContext.builder()
                .jobName(event.getJobName())
                .namespace(namespace)
                .nodeId(nodeId)
                .triggerType(event.getTriggerType())
                .traceId(event.getTraceId())
                .alertType(JobAlertContext.ALERT_TYPE_SLOW)
                .durationMs(event.getElapsedMs())
                .retryCount(0)
                .errorMsg(detail)
                .timestamp(event.getEventTime())
                .build();
    }
}
