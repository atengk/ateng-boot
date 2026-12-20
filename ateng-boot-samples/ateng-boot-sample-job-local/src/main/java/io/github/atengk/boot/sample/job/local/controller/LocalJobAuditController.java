package io.github.atengk.boot.sample.job.local.controller;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.job.local.model.JobExecutionRecord;
import io.github.atengk.boot.job.local.model.JobInfo;
import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import io.github.atengk.boot.job.local.util.DurationParser;
import io.github.atengk.boot.job.local.util.JobIdentitySupport;
import io.github.atengk.boot.sample.job.local.dto.CronPreviewRequest;
import io.github.atengk.boot.sample.job.local.vo.ClusterSyncStatusVO;
import io.github.atengk.boot.sample.job.local.vo.CronPreviewVO;
import io.github.atengk.boot.sample.job.local.vo.JobExecutionRecordVO;
import io.github.atengk.boot.sample.job.local.vo.JobInfoVO;
import io.github.atengk.boot.sample.job.local.vo.LocalJobRuntimeInfoVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;

/**
 * 单机定时任务状态巡检与审计回查控制器
 * <p>
 * 演示受管定时任务全量清单巡检、单任务运行详情查询、执行历史审计日志回查、
 * Cron 语法校验与未来时钟点预演、以及有界日志滚动清理防 OOM。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-11
 */
@Slf4j
@Validated
@RestController
@RequestMapping("/sample/job-local/audit")
@RequiredArgsConstructor
public class LocalJobAuditController {

    private final LocalJobTemplate localJobTemplate;
    private final ObjectProvider<LocalJobClusterSyncProvider> clusterSyncProviderHolder;

    /**
     * 巡检系统内所有受管定时任务运行清单
     *
     * @return 任务清单视图对象列表
     */
    @GetMapping("/jobs")
    public Result<List<JobInfoVO>> listJobs() {
        log.info("[LocalJobAuditController] 查询全量受管任务清单");
        List<JobInfo> jobs = localJobTemplate.listJobs();
        if (jobs == null || jobs.isEmpty()) {
            return Result.success(Collections.emptyList());
        }
        List<JobInfoVO> voList = jobs.stream().map(JobInfoVO::from).toList();
        return Result.success(voList);
    }

    /**
     * 查询指定定时任务的详细定义与运行状态
     *
     * @param jobName 任务标识名称
     * @return 任务详情视图对象
     */
    @GetMapping("/jobs/{jobName}")
    public Result<JobInfoVO> getJob(@PathVariable @NotBlank(message = "任务标识不能为空") String jobName) {
        log.info("[LocalJobAuditController] 查询单任务详情: jobName={}", jobName);
        JobInfo jobInfo = localJobTemplate.getJob(jobName);
        if (jobInfo == null) {
            return Result.failure("任务 [" + jobName + "] 不存在");
        }
        return Result.success(JobInfoVO.from(jobInfo));
    }

    /**
     * 探测指定任务的集群互斥锁当前是否处于持有（含最小持有窗口防时钟漂移）锁定状态
     *
     * @param jobName 任务标识名称
     * @return true 表示锁正处于锁定持有状态
     */
    @GetMapping("/jobs/{jobName}/lock-status")
    public Result<Boolean> getClusterLockStatus(@PathVariable @NotBlank(message = "任务标识不能为空") String jobName) {
        log.info("[LocalJobAuditController] 探测任务集群锁持有状态: jobName={}", jobName);
        boolean locked = localJobTemplate.isClusterLocked(jobName);
        return Result.success(locked);
    }

    /**
     * 回查指定定时任务的最近执行历史审计日志清单
     *
     * @param jobName 任务标识名称
     * @param limit   最大回查条数（默认 10）
     * @return 审计记录列表
     */
    @GetMapping("/jobs/{jobName}/logs")
    public Result<List<JobExecutionRecordVO>> listRecentLogs(
            @PathVariable @NotBlank(message = "任务标识不能为空") String jobName,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int limit) {
        log.info("[LocalJobAuditController] 回查任务执行日志: jobName={}, limit={}", jobName, limit);
        List<JobExecutionRecord> records = localJobTemplate.listRecentLogs(jobName, limit);
        if (records == null || records.isEmpty()) {
            return Result.success(Collections.emptyList());
        }
        List<JobExecutionRecordVO> voList = records.stream().map(JobExecutionRecordVO::from).toList();
        return Result.success(voList);
    }

    /**
     * 校验 Cron 表达式并预演未来指定次数的时钟触发时间点
     *
     * @param request Cron 预演请求
     * @return 预演结果视图对象
     */
    @PostMapping("/cron/preview")
    public Result<CronPreviewVO> previewCron(@Valid @RequestBody CronPreviewRequest request) {
        log.info("[LocalJobAuditController] 预演 Cron 表达式: cron={}, count={}, zone={}",
                request.getCron(), request.getCount(), request.getZone());
        ZoneId zoneId = null;
        String effectiveZone = null;
        if (request.getZone() != null && !request.getZone().isBlank()) {
            try {
                effectiveZone = JobIdentitySupport.normalizeAndValidateZone(request.getZone());
                zoneId = ZoneId.of(effectiveZone);
            } catch (IllegalArgumentException e) {
                throw new BusinessException(CommonResultCode.BAD_REQUEST,
                        "时区格式非法: " + request.getZone(), e);
            }
        }
        boolean valid = localJobTemplate.isValidCron(request.getCron());
        List<Instant> nextTimes = valid
                ? localJobTemplate.getNextExecutionTimes(request.getCron(), request.getCount(), null, zoneId)
                : Collections.emptyList();

        CronPreviewVO vo = CronPreviewVO.builder()
                .cron(request.getCron())
                .valid(valid)
                .zone(effectiveZone != null ? effectiveZone : localJobTemplate.getRuntimeInfo().getZone())
                .nextExecutionTimes(nextTimes)
                .build();
        return Result.success(vo);
    }

    /**
     * 查询当前定时任务引擎节点的统一运行态自省快照
     *
     * @return 节点运行态视图对象
     */
    @GetMapping("/runtime-info")
    public Result<LocalJobRuntimeInfoVO> getRuntimeInfo() {
        log.info("[LocalJobAuditController] 查询任务引擎节点统一运行态自省快照");
        return Result.success(LocalJobRuntimeInfoVO.from(localJobTemplate.getRuntimeInfo()));
    }

    /**
     * 查询当前集群动态同步运行态配置与本机节点标识
     *
     * @return 集群同步状态视图对象
     */
    @GetMapping("/cluster-sync")
    public Result<ClusterSyncStatusVO> getClusterSyncStatus() {
        log.info("[LocalJobAuditController] 查询集群动态同步运行态");
        LocalJobClusterSyncProvider provider = clusterSyncProviderHolder != null
                ? clusterSyncProviderHolder.getIfAvailable()
                : null;
        return Result.success(ClusterSyncStatusVO.from(provider));
    }

    /**
     * 滚动清理超出保留时长的历史审计记录
     *
     * @param retention 保留时长文本（默认 7d）
     * @return 实际清理的记录条数
     */
    @DeleteMapping("/logs/expired")
    public Result<Integer> cleanExpiredLogs(@RequestParam(defaultValue = "7d") String retention) {
        Duration duration;
        try {
            duration = DurationParser.parse(retention, Duration.ofDays(7));
            BusinessAssert.isTrue(duration != null && !duration.isNegative(), "保留时长必须大于等于 0");
        } catch (IllegalArgumentException e) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "保留时长格式非法: " + retention, e);
        }
        log.info("[LocalJobAuditController] 滚动清理过期审计日志: retention={}", duration);
        int cleaned = localJobTemplate.cleanExpiredLogs(duration);
        return Result.success(cleaned);
    }
}
