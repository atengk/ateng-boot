package io.github.atengk.boot.job.local.actuator;

import io.github.atengk.boot.job.local.model.JobInfo;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.model.LocalJobRuntimeInfo;
import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import io.github.atengk.boot.job.local.util.DurationParser;
import io.github.atengk.boot.job.local.util.JobIdentitySupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.actuate.endpoint.annotation.ReadOperation;
import org.springframework.boot.actuate.endpoint.annotation.Selector;
import org.springframework.boot.actuate.endpoint.annotation.WriteOperation;
import org.springframework.lang.Nullable;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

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

    private static final Logger log = LoggerFactory.getLogger(LocalJobEndpoint.class);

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
     * <p>GET /actuator/localjobs?cron=0+0+2+*+*+?&count=5&zone=Asia/Shanghai</p>
     *
     * @param cron  可选待校验预演的 Cron 表达式
     * @param count 可选预演未来触发时钟点次数（默认 5）
     * @param zone  可选目标时区标识（如 Asia/Shanghai）
     * @return 任务清单摘要或 Cron 预演结果
     */
    @ReadOperation
    public Map<String, Object> listJobs(@Nullable String cron, @Nullable Integer count, @Nullable String zone) {
        Map<String, Object> response = new LinkedHashMap<>();
        if (cron != null && !cron.isBlank()) {
            boolean valid = jobTemplate.isValidCron(cron.trim());
            response.put("cron", cron.trim());
            ZoneId targetZone = null;
            if (zone != null && !zone.isBlank()) {
                try {
                    targetZone = ZoneId.of(zone.trim());
                } catch (Exception ex) {
                    response.put("valid", false);
                    response.put("zone", zone.trim());
                    response.put("message", "Invalid time zone ID: " + zone);
                    return response;
                }
            }
            response.put("valid", valid);
            if (targetZone != null) {
                response.put("zone", targetZone.getId());
            }
            if (valid) {
                int targetCount = (count != null && count > 0) ? Math.min(count, 100) : 5;
                response.put("nextExecutionTimes", jobTemplate.getNextExecutionTimes(
                        cron.trim(), targetCount, Instant.now(), targetZone));
            } else {
                response.put("message", "Invalid 6-part Cron expression: " + cron);
            }
            return response;
        }

        List<JobInfo> jobs = jobTemplate.listJobs();
        LocalJobRuntimeInfo runtimeInfo = jobTemplate.getRuntimeInfo();
        response.put("status", "UP");
        response.put("total", jobs.size());
        response.put("jobs", jobs);
        response.put("runtimeInfo", runtimeInfo);
        response.put("clusterSync", buildClusterSyncSummary(runtimeInfo));
        return response;
    }

    private Map<String, Object> buildClusterSyncSummary(LocalJobRuntimeInfo runtimeInfo) {
        Map<String, Object> summary = new LinkedHashMap<>();
        boolean syncEnabled = clusterSyncProvider != null
                ? clusterSyncProvider.isEnabled()
                : (runtimeInfo != null && runtimeInfo.isClusterSyncEnabled());
        String syncProvider = clusterSyncProvider != null
                ? clusterSyncProvider.getProviderName()
                : (runtimeInfo != null ? runtimeInfo.getClusterSyncProvider() : "NOOP");
        String syncTopic = clusterSyncProvider != null
                ? clusterSyncProvider.getTopic()
                : (runtimeInfo != null && runtimeInfo.getClusterSyncTopic() != null
                ? runtimeInfo.getClusterSyncTopic()
                : JobIdentitySupport.DEFAULT_SYNC_TOPIC);
        String syncNodeId = clusterSyncProvider != null
                ? clusterSyncProvider.getNodeId()
                : (runtimeInfo != null ? runtimeInfo.getNodeId() : null);
        summary.put("enabled", syncEnabled);
        summary.put("provider", syncProvider);
        summary.put("topic", syncTopic);
        summary.put("nodeId", syncNodeId);
        return summary;
    }

    /**
     * 兼容双参数重载
     */
    public Map<String, Object> listJobs(@Nullable String cron, @Nullable Integer count) {
        return listJobs(cron, count, null);
    }

    /**
     * 巡检所有受管定时任务清单便捷无参重载
     *
     * @return 任务清单摘要
     */
    public Map<String, Object> listJobs() {
        return listJobs(null, null, null);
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
            ZoneId jobZone = JobIdentitySupport.resolveZoneId(info.getZone(), null);
            response.put("nextExecutionTimes", jobTemplate.getNextExecutionTimes(
                    info.getCron(), 5, Instant.now(), jobZone));
        }
        response.put("recentLogs", jobTemplate.listRecentLogs(jobName.trim(), 10));
        return response;
    }

    private static final String SUPPORTED_ACTIONS =
            "trigger, triggerAsync, pause, resume, reload, interrupt, updateCron, updateFixedRate, updateFixedDelay";

    /**
     * 对指定任务执行动态运维操作
     * <p>POST /actuator/localjobs/{jobName}</p>
     * <p>
     * 兼容 Spring Boot Actuator HTTP Web 端点的扁平标量 JSON 入参约束（如 {@code {"action":"updateCron","cron":"0 0 3 * * ?"}}）
     * 以及编程式 {@code params} Map 传参。
     * </p>
     *
     * @param jobName    任务名称
     * @param action     操作指令：trigger / triggerAsync / pause / resume / reload / interrupt / updateCron / updateFixedRate / updateFixedDelay
     * @param params     可选附加业务参数（直调或无嵌套扩展参数）
     * @param cron       可选 Cron 表达式（供 {@code action=updateCron} 扁平 HTTP 传入）
     * @param fixedRate  可选固定频率文本（供 {@code action=updateFixedRate} 扁平 HTTP 传入，如 {@code 10s}）
     * @param fixedDelay 可选固定延迟文本（供 {@code action=updateFixedDelay} 扁平 HTTP 传入，如 {@code 15s}）
     * @return 结构化操作结果（自动拦截并封装业务/校验/超时异常，杜绝裸 HTTP 500）
     */
    @WriteOperation
    public Map<String, Object> executeAction(@Selector String jobName,
                                             String action,
                                             @Nullable Map<String, Object> params,
                                             @Nullable String cron,
                                             @Nullable String fixedRate,
                                             @Nullable String fixedDelay) {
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
            response.put("message", "Action must not be empty. Supported actions: " + SUPPORTED_ACTIONS);
            return response;
        }

        String normalizedAction = action.trim().toLowerCase();
        String normalizedJobName = jobName.trim();

        switch (normalizedAction) {
            case "trigger":
                try {
                    JobResult result = jobTemplate.trigger(normalizedJobName, params != null ? params : Collections.emptyMap());
                    response.put("success", result != null && result.isSuccess());
                    response.put("message", result != null ? result.getMessage() : "No result returned");
                    if (result != null && result.getData() != null) {
                        response.put("data", result.getData());
                    }
                } catch (RuntimeException ex) {
                    log.warn("Synchronous trigger via Actuator failed for job [{}]: {}", normalizedJobName, ex.getMessage());
                    response.put("success", false);
                    response.put("errorType", ex.getClass().getSimpleName());
                    response.put("message", ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
                }
                return response;

            case "triggerasync":
                if (!jobTemplate.exists(normalizedJobName)) {
                    response.put("success", false);
                    response.put("accepted", false);
                    response.put("message", "Job [" + normalizedJobName + "] not found");
                    return response;
                }
                try {
                    Instant triggerTime = Instant.now();
                    CompletableFuture<JobResult> future = jobTemplate.triggerAsync(
                            normalizedJobName, params != null ? params : Collections.emptyMap());
                    future.whenComplete((r, ex) -> {
                        if (ex != null) {
                            log.warn("Async triggered job [{}] via Actuator completed exceptionally: {}",
                                    normalizedJobName, ex.getMessage());
                        }
                    });
                    response.put("success", true);
                    response.put("accepted", true);
                    response.put("triggerTime", triggerTime);
                    response.put("message", "Job [" + normalizedJobName + "] accepted for asynchronous execution");
                } catch (RuntimeException ex) {
                    response.put("success", false);
                    response.put("accepted", false);
                    response.put("message", "Job [" + normalizedJobName + "] async trigger rejected: " + ex.getMessage());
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
                try {
                    boolean reloaded = jobTemplate.reload(normalizedJobName);
                    response.put("success", reloaded);
                    response.put("message", reloaded ? "Job [" + normalizedJobName + "] reloaded successfully"
                            : "Job [" + normalizedJobName + "] failed to reload or no LocalJobDynamicReloadHandler registered");
                } catch (RuntimeException ex) {
                    response.put("success", false);
                    response.put("errorType", ex.getClass().getSimpleName());
                    response.put("message", "Failed to reload job [" + normalizedJobName + "]: " + ex.getMessage());
                }
                return response;

            case "interrupt":
                try {
                    boolean interrupted = jobTemplate.interrupt(normalizedJobName);
                    response.put("success", interrupted);
                    response.put("message", interrupted
                            ? "Interrupt signal dispatched for job [" + normalizedJobName + "]"
                            : "Job [" + normalizedJobName + "] not found or has no active execution to interrupt");
                } catch (RuntimeException ex) {
                    response.put("success", false);
                    response.put("errorType", ex.getClass().getSimpleName());
                    response.put("message", "Failed to interrupt job [" + normalizedJobName + "]: " + ex.getMessage());
                }
                return response;

            case "updatecron":
                return handleUpdateCron(normalizedJobName, cron != null ? cron : extractStringParam(params, "cron"), response);

            case "updatefixedrate":
                return handleUpdateDuration(normalizedJobName,
                        fixedRate != null ? fixedRate : extractStringParam(params, "fixedRate"), "fixedRate", true, response);

            case "updatefixeddelay":
                return handleUpdateDuration(normalizedJobName,
                        fixedDelay != null ? fixedDelay : extractStringParam(params, "fixedDelay"), "fixedDelay", false, response);

            default:
                response.put("success", false);
                response.put("message", "Unsupported action: " + action + ". Supported actions: " + SUPPORTED_ACTIONS);
                return response;
        }
    }

    /**
     * 兼容 3 参数 Java 编程式调用重载
     *
     * @param jobName 任务名称
     * @param action  操作指令
     * @param params  附加操作参数
     * @return 结构化操作结果
     */
    public Map<String, Object> executeAction(String jobName, String action, @Nullable Map<String, Object> params) {
        return executeAction(jobName, action, params, null, null, null);
    }

    private Map<String, Object> handleUpdateCron(String jobName, @Nullable String cron, Map<String, Object> response) {
        if (cron == null || cron.isBlank()) {
            response.put("success", false);
            response.put("message", "Parameter [cron] is required for action [updateCron]");
            return response;
        }
        try {
            boolean updated = jobTemplate.updateCron(jobName, cron.trim());
            response.put("success", updated);
            response.put("cron", cron.trim());
            response.put("message", updated ? "Job [" + jobName + "] cron updated successfully"
                    : "Job [" + jobName + "] not found");
        } catch (RuntimeException ex) {
            response.put("success", false);
            response.put("errorType", ex.getClass().getSimpleName());
            response.put("message", "Failed to update cron for job [" + jobName + "]: " + ex.getMessage());
        }
        return response;
    }

    private Map<String, Object> handleUpdateDuration(String jobName, @Nullable String raw,
                                                     String paramKey, boolean fixedRate, Map<String, Object> response) {
        if (raw == null || raw.isBlank()) {
            response.put("success", false);
            response.put("message", "Parameter [" + paramKey + "] is required for action [" + (fixedRate ? "updateFixedRate" : "updateFixedDelay") + "]");
            return response;
        }
        try {
            Duration parsed = DurationParser.parse(raw.trim());
            if (parsed == null || parsed.isZero() || parsed.isNegative()) {
                response.put("success", false);
                response.put("message", "Parameter [" + paramKey + "] must be a positive duration: " + raw);
                return response;
            }
            boolean updated = fixedRate
                    ? jobTemplate.updateFixedRate(jobName, parsed)
                    : jobTemplate.updateFixedDelay(jobName, parsed);
            response.put("success", updated);
            response.put(paramKey, parsed.toString());
            response.put("message", updated ? "Job [" + jobName + "] " + paramKey + " updated successfully"
                    : "Job [" + jobName + "] not found");
        } catch (RuntimeException ex) {
            response.put("success", false);
            response.put("errorType", ex.getClass().getSimpleName());
            response.put("message", "Failed to update " + paramKey + " for job [" + jobName + "]: " + ex.getMessage());
        }
        return response;
    }

    private static String extractStringParam(@Nullable Map<String, Object> params, String key) {
        if (params == null || params.isEmpty()) {
            return null;
        }
        Object val = params.get(key);
        return val != null ? String.valueOf(val) : null;
    }
}
