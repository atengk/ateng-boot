package io.github.atengk.boot.job.local.actuator;

import io.github.atengk.boot.job.local.model.JobInfo;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.lang.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单机定时任务 Actuator 生产级运维管控端点
 * <p>
 * 暴露路径：{@code /actuator/localjobs}
 * 支持巡检全部任务清单、单个任务详情与执行历史审计日志、以及动态立即触发、暂停与恢复。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-25
 */
@Endpoint(id = "localjobs")
public class LocalJobEndpoint {

    private final LocalJobTemplate jobTemplate;
    private final LocalJobClusterSyncProvider clusterSyncProvider;

    public LocalJobEndpoint(LocalJobTemplate jobTemplate) {
        this(jobTemplate, null);
    }

    public LocalJobEndpoint(LocalJobTemplate jobTemplate, @Nullable LocalJobClusterSyncProvider clusterSyncProvider) {
        this.jobTemplate = jobTemplate;
        this.clusterSyncProvider = clusterSyncProvider;
    }

    /**
     * 巡检所有受管定时任务清单或预演校验 Cron 触发时序
     * <p>GET /actuator/localjobs</p>
     * <p>GET /actuator/localjobs?cron=0+0+2+*+*+?&count=5</p>
     *
     * @param cron  可选待校验预演的 Cron 表达式
     * @param count 可选预演未来触发时钟点次数（默认 5）
     * @return 任务清单摘要或 Cron 预演结果
     */
    @ReadOperation
    public Map<String, Object> listJobs(@Nullable String cron, @Nullable Integer count) {
        Map<String, Object> response = new LinkedHashMap<>();
        if (cron != null && !cron.isBlank()) {
            boolean valid = jobTemplate.isValidCron(cron.trim());
            response.put("cron", cron.trim());
            response.put("valid", valid);
            if (valid) {
                int targetCount = (count != null && count > 0) ? Math.min(count, 100) : 5;
                response.put("nextExecutionTimes", jobTemplate.getNextExecutionTimes(cron.trim(), targetCount));
            } else {
                response.put("message", "Invalid 6-part Cron expression: " + cron);
            }
            return response;
        }

        List<JobInfo> jobs = jobTemplate.listJobs();
        response.put("status", "UP");
        response.put("total", jobs.size());
        response.put("jobs", jobs);
        response.put("clusterSync", buildClusterSyncSummary());
        return response;
    }

    private Map<String, Object> buildClusterSyncSummary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("enabled", clusterSyncProvider != null && clusterSyncProvider.isEnabled());
        summary.put("provider", clusterSyncProvider != null ? clusterSyncProvider.getProviderName() : "NOOP");
        summary.put("topic", clusterSyncProvider != null ? clusterSyncProvider.getTopic() : "ateng:job:local:sync");
        summary.put("nodeId", clusterSyncProvider != null ? clusterSyncProvider.getNodeId() : null);
        return summary;
    }

    /**
     * 巡检所有受管定时任务清单便捷无参重载
     *
     * @return 任务清单摘要
     */
    public Map<String, Object> listJobs() {
        return listJobs(null, null);
    }

    /**
     * 查询指定任务详情与最近执行历史日志
     * <p>GET /actuator/localjobs/{jobName}</p>
     *
     * @param jobName 任务标识
     * @return 任务详情与历史日志
     */
    @ReadOperation
    public Map<String, Object> getJob(@Selector String jobName) {
        Map<String, Object> response = new LinkedHashMap<>();
        if (jobName == null || jobName.isBlank()) {
            response.put("status", "BAD_REQUEST");
            response.put("message", "jobName must not be empty");
            return response;
        }

        JobInfo info = jobTemplate.getJob(jobName.trim());
        if (info == null) {
            response.put("status", "NOT_FOUND");
            response.put("message", "Job [" + jobName.trim() + "] not found");
            return response;
        }

        response.put("status", "OK");
        response.put("job", info);
        response.put("isExecuting", jobTemplate.isExecuting(jobName.trim()));
        if (info.getCron() != null && !info.getCron().isBlank() && jobTemplate.isValidCron(info.getCron())) {
            response.put("nextExecutionTimes", jobTemplate.getNextExecutionTimes(info.getCron(), 5));
        }
        response.put("recentLogs", jobTemplate.listRecentLogs(jobName.trim(), 10));
        return response;
    }

    /**
     * 对指定任务执行动态运维操作
     * <p>POST /actuator/localjobs/{jobName}</p>
     *
     * @param jobName 任务名称
     * @param action  操作指令：trigger (立即触发) / pause (暂停) / resume (恢复)
     * @param params  当 action 为 trigger 时支持传入自定义业务参数
     * @return 操作结果
     */
    @WriteOperation
    public Map<String, Object> executeAction(@Selector String jobName, String action, @Nullable Map<String, Object> params) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jobName", jobName);
        response.put("action", action);

        if (jobName == null || jobName.isBlank()) {
            response.put("success", false);
            response.put("message", "jobName must not be empty");
            return response;
        }

        if (action == null || action.isBlank()) {
            response.put("success", false);
            response.put("message", "Action must not be empty. Supported actions: trigger, pause, resume, reload");
            return response;
        }

        String normalizedAction = action.trim().toLowerCase();
        String normalizedJobName = jobName.trim();

        switch (normalizedAction) {
            case "trigger":
                JobResult result = jobTemplate.trigger(normalizedJobName, params != null ? params : Collections.emptyMap());
                response.put("success", result.isSuccess());
                response.put("message", result.getMessage());
                if (result.getData() != null) {
                    response.put("data", result.getData());
                }
                return response;

            case "pause":
                boolean paused = jobTemplate.pause(normalizedJobName);
                response.put("success", paused);
                response.put("message", paused ? "Job [" + normalizedJobName + "] paused successfully"
                        : "Job [" + normalizedJobName + "] not found or failed to pause");
                return response;

            case "resume":
                boolean resumed = jobTemplate.resume(normalizedJobName);
                response.put("success", resumed);
                response.put("message", resumed ? "Job [" + normalizedJobName + "] resumed successfully"
                        : "Job [" + normalizedJobName + "] not found or failed to resume");
                return response;

            case "reload":
                boolean reloaded = jobTemplate.reload(normalizedJobName);
                response.put("success", reloaded);
                response.put("message", reloaded ? "Job [" + normalizedJobName + "] reloaded successfully"
                        : "Job [" + normalizedJobName + "] failed to reload or no LocalJobDynamicReloadHandler registered");
                return response;

            default:
                response.put("success", false);
                response.put("message", "Unsupported action: " + action + ". Supported actions: trigger, pause, resume, reload");
                return response;
        }
    }
}
