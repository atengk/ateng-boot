package io.github.atengk.boot.sample.job.local.handler;

import io.github.atengk.boot.job.local.enums.TriggerType;
import io.github.atengk.boot.job.local.model.JobDefinition;
import io.github.atengk.boot.job.local.model.JobResult;
import io.github.atengk.boot.job.local.sync.LocalJobDynamicReloadHandler;
import io.github.atengk.boot.job.local.sync.LocalJobRegistration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 动态报表任务按需重建处理器示例
 * <p>
 * 演示实现 {@link LocalJobDynamicReloadHandler} SPI，响应显式 {@code reload(jobName)}
 * 或跨节点 {@code RELOAD} 广播事件，从动态规则源重新装配目标任务定义与执行器；
 * 当任务规则被标记为下线（{@code active=false}）或未纳管时返回 {@link Optional#empty()}，触发各节点安全注销。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Component
public class SampleDynamicReportReloadHandler implements LocalJobDynamicReloadHandler {

    private static final Logger log = LoggerFactory.getLogger(SampleDynamicReportReloadHandler.class);

    public static final String DYNAMIC_SALES_REPORT_JOB = "dynamicSalesReportJob";
    public static final String DEFAULT_CRON = "0 0/15 * * * ?";

    private final Map<String, DynamicJobRule> ruleStore = new ConcurrentHashMap<>();
    private final AtomicInteger executionCounter = new AtomicInteger(0);

    public SampleDynamicReportReloadHandler() {
        resetDefaults();
    }

    @Override
    public Optional<LocalJobRegistration> reload(String jobName) {
        if (jobName == null || jobName.isBlank()) {
            return Optional.empty();
        }
        DynamicJobRule rule = ruleStore.get(jobName.trim());
        if (rule == null || !rule.active()) {
            log.info("[SampleDynamicReportReloadHandler] 任务 [{}] 已下线或未配置动态规则，返回 empty 触发注销", jobName);
            return Optional.empty();
        }

        String currentCron = rule.cron();
        JobDefinition definition = JobDefinition.builder()
                .jobName(jobName.trim())
                .triggerType(TriggerType.CRON)
                .cron(currentCron)
                .description("动态销售报表聚合与邮件投递任务")
                .build();

        return Optional.of(LocalJobRegistration.of(definition, ctx -> {
            int round = executionCounter.incrementAndGet();
            ctx.log("动态报表任务 [" + ctx.getJobName() + "] 开始生成报表，生效 Cron=" + currentCron + "，第 " + round + " 次执行");
            log.info("Executed dynamic sales report job [{}], cron={}, round={}",
                    ctx.getJobName(), currentCron, round);
            return JobResult.success("动态销售报表生成成功（Cron=" + currentCron + ", 轮次=" + round + "）");
        }));
    }

    /**
     * 更新动态任务模拟规则（用于演示周期调整与跨节点下线）
     *
     * @param jobName 任务名称
     * @param cron    Cron 表达式
     * @param active  是否处于上线激活状态
     */
    public void updateRule(String jobName, String cron, boolean active) {
        if (jobName != null && !jobName.isBlank()) {
            ruleStore.put(jobName.trim(), new DynamicJobRule(cron, active));
        }
    }

    /**
     * 重置为默认演示规则，保证多轮体验与单测间状态干净隔离
     */
    public void resetDefaults() {
        ruleStore.clear();
        ruleStore.put(DYNAMIC_SALES_REPORT_JOB, new DynamicJobRule(DEFAULT_CRON, true));
        executionCounter.set(0);
    }

    private record DynamicJobRule(String cron, boolean active) {
    }
}
