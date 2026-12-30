package io.github.atengk.boot.job.local.alert;

import io.github.atengk.boot.notification.model.MarkdownMessage;
import io.github.atengk.boot.notification.template.NotificationTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 ateng-boot-notification 的群机器人（钉钉/企微/飞书）告警转发处理器
 *
 * @author Ateng
 * @since 2026-10-25
 */
public class NotificationJobAlertHandler implements JobAlertHandler {

    private static final Logger log = LoggerFactory.getLogger(NotificationJobAlertHandler.class);
    private static final int MAX_ERROR_SUMMARY_LENGTH = 1000;

    private final NotificationTemplate notificationTemplate;
    private final String channel;

    public NotificationJobAlertHandler(NotificationTemplate notificationTemplate, String channel) {
        this.notificationTemplate = notificationTemplate;
        this.channel = channel;
    }

    @Override
    public void handleAlert(JobAlertContext context) {
        if (context == null || notificationTemplate == null) {
            return;
        }

        String alertType = context.getAlertType() != null ? context.getAlertType() : JobAlertContext.ALERT_TYPE_FAILED;
        boolean isRecovery = JobAlertContext.ALERT_TYPE_RECOVERY.equalsIgnoreCase(alertType);
        boolean isSlow = JobAlertContext.ALERT_TYPE_SLOW.equalsIgnoreCase(alertType);
        boolean isLockRenewFailed = JobAlertContext.ALERT_TYPE_LOCK_RENEW_FAILED.equalsIgnoreCase(alertType);

        String safeJobName = sanitizeInlineCode(context.getJobName(), 200);
        String title;
        if (isRecovery) {
            title = "🟢 [定时任务恢复] " + safeJobName + " 已自愈恢复运行";
        } else if (isSlow) {
            title = "🟠 [定时任务慢预警] " + safeJobName + " " + alertType;
        } else if (isLockRenewFailed) {
            title = "🔴 [定时任务失锁告警] " + safeJobName + " " + alertType;
        } else {
            title = "⚠️ [定时任务告警] " + safeJobName + " " + alertType;
        }

        StringBuilder content = new StringBuilder();
        if (isRecovery) {
            content.append("### 🟢 定时任务自愈恢复通知\n\n");
            content.append("- **任务名称**：`").append(safeJobName).append("`\n");
            appendIdentityLines(content, context);
            content.append("- **自愈摘要**：").append(sanitizePlainText(context.getErrorMsg(), MAX_ERROR_SUMMARY_LENGTH)).append("\n");
            content.append("- **链路追踪**：`").append(sanitizeInlineCode(context.getTraceId(), 128)).append("`\n");
            content.append("- **恢复耗时**：").append(context.getDurationMs()).append(" ms\n");
            content.append("- **恢复时间**：").append(context.getTimestamp()).append("\n");
        } else {
            if (isSlow) {
                content.append("### 🟠 定时任务慢执行预警\n\n");
            } else if (isLockRenewFailed) {
                content.append("### 🔴 定时任务集群锁续期失败告警\n\n");
            } else {
                content.append("### 定时任务执行异常告警\n\n");
            }
            content.append("- **任务名称**：`").append(safeJobName).append("`\n");
            appendIdentityLines(content, context);
            content.append("- **告警类型**：`").append(sanitizeInlineCode(alertType, 64)).append("`\n");
            content.append("- **触发方式**：`").append(context.getTriggerType()).append("`\n");
            content.append("- **链路追踪**：`").append(sanitizeInlineCode(context.getTraceId(), 128)).append("`\n");
            content.append("- **执行耗时**：").append(context.getDurationMs()).append(" ms\n");
            content.append("- **重试次数**：").append(context.getRetryCount()).append("\n");
            String summary = context.getErrorMsg() != null
                    ? sanitizeInlineCode(context.getErrorMsg(), MAX_ERROR_SUMMARY_LENGTH)
                    : "N/A";
            content.append("- **错误摘要**：`").append(summary).append("`\n");
            content.append("- **告警时间**：").append(context.getTimestamp()).append("\n");
        }

        MarkdownMessage message = MarkdownMessage.of(title, content.toString());

        try {
            if (channel != null && !channel.isBlank()) {
                notificationTemplate.sendAsync(channel.trim(), message);
            } else {
                notificationTemplate.sendAsync(message);
            }
            log.info("Dispatched job alert notification for [{}] via NotificationTemplate", context.getJobName());
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.warn("Failed to dispatch job alert notification for [{}]: {}", context.getJobName(), ex.getMessage());
        }
    }

    private static void appendIdentityLines(StringBuilder content, JobAlertContext context) {
        if (context.getNamespace() != null && !context.getNamespace().isBlank()) {
            content.append("- **应用空间**：`").append(sanitizeInlineCode(context.getNamespace(), 128)).append("`\n");
        }
        if (context.getNodeId() != null && !context.getNodeId().isBlank()) {
            content.append("- **实例节点**：`").append(sanitizeInlineCode(context.getNodeId(), 128)).append("`\n");
        }
    }

    /**
     * 清洗用于 Markdown 行内代码块的文本：替换反引号与换行控制字符并截断超长文本，防止群机器人报文格式断裂或超限拒发
     */
    static String sanitizeInlineCode(String raw, int maxLength) {
        if (raw == null || raw.isEmpty()) {
            return "N/A";
        }
        String cleaned = raw.replace('\r', ' ')
                .replace('\n', ' ')
                .replace('`', '\'')
                .trim();
        if (cleaned.length() > maxLength) {
            return cleaned.substring(0, maxLength) + "...";
        }
        return cleaned;
    }

    private static String sanitizePlainText(String raw, int maxLength) {
        if (raw == null || raw.isEmpty()) {
            return "N/A";
        }
        String cleaned = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (cleaned.length() > maxLength) {
            return cleaned.substring(0, maxLength) + "...";
        }
        return cleaned;
    }
}
