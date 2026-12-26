package io.github.atengk.boot.job.local.alert;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于受管日志框架的告警兜底处理器
 *
 * @author Ateng
 * @since 2026-10-25
 */
public class LoggingJobAlertHandler implements JobAlertHandler {

    private static final Logger log = LoggerFactory.getLogger(LoggingJobAlertHandler.class);

    @Override
    public void handleAlert(JobAlertContext context) {
        if (context == null) {
            return;
        }
        if (JobAlertContext.ALERT_TYPE_RECOVERY.equalsIgnoreCase(context.getAlertType())) {
            log.info("[JOB_ALERT_RECOVERY] Local Job [{}] RECOVERED! Node: [{}], Trigger: [{}], TraceId: [{}], Duration: [{}ms], Detail: [{}]",
                    context.getJobName(),
                    context.getNodeId(),
                    context.getTriggerType(),
                    context.getTraceId(),
                    context.getDurationMs(),
                    context.getErrorMsg());
            return;
        }
        if (JobAlertContext.ALERT_TYPE_SLOW.equalsIgnoreCase(context.getAlertType())) {
            log.warn("[JOB_ALERT_SLOW] Local Job [{}] SLOW! Node: [{}], Trigger: [{}], TraceId: [{}], Elapsed: [{}ms], Detail: [{}]",
                    context.getJobName(),
                    context.getNodeId(),
                    context.getTriggerType(),
                    context.getTraceId(),
                    context.getDurationMs(),
                    context.getErrorMsg());
            return;
        }
        log.error("[JOB_ALERT] [{}] Local Job [{}] {}! Node: [{}], Trigger: [{}], TraceId: [{}], Duration: [{}ms], Retries: [{}], Error: [{}]",
                context.getAlertType(),
                context.getJobName(),
                JobAlertContext.ALERT_TYPE_TIMEOUT.equals(context.getAlertType())
                        ? "TIMED OUT"
                        : (JobAlertContext.ALERT_TYPE_LOCK_RENEW_FAILED.equals(context.getAlertType()) ? "LOCK RENEW FAILED" : "FAILED"),
                context.getNodeId(),
                context.getTriggerType(),
                context.getTraceId(),
                context.getDurationMs(),
                context.getRetryCount(),
                context.getErrorMsg(),
                context.getThrowable());
    }
}
