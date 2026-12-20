package io.github.atengk.boot.sample.job.local.job;

import io.github.atengk.boot.job.local.annotation.LocalJob;
import io.github.atengk.boot.job.local.model.JobContext;
import io.github.atengk.boot.job.local.model.JobResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 纯手动补单重跑业务场景任务
 * <p>
 * 演示特性：{@code manual = true}（不配置周期表达式，启动后不会自动周期调度，仅接受管理接口/编码手动触发）、
 * 显式指定 {@code Asia/Shanghai} 时区以及 YAML {@code jobs.manualOrderBackfillJob.params} 默认参数与运行期入参的浅合并能力。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Component
public class ManualOrderBackfillScenarioJob {

    private static final Logger log = LoggerFactory.getLogger(ManualOrderBackfillScenarioJob.class);

    private final AtomicInteger executionCount = new AtomicInteger();

    /**
     * 执行手动历史订单补单重跑任务
     *
     * @param context 任务上下文
     * @return 任务执行结果
     */
    @LocalJob(
            name = "manualOrderBackfillJob",
            description = "纯手动历史订单补单重跑任务",
            manual = true,
            zone = "Asia/Shanghai",
            clusterLock = true
    )
    public JobResult executeBackfill(JobContext context) {
        int count = executionCount.incrementAndGet();
        Object bizDate = context.getParams().getOrDefault("bizDate", "TODAY");
        Object batchSize = context.getParams().getOrDefault("batchSize", 100);
        Object source = context.getParams().getOrDefault("source", "default");
        context.log("开始执行第 [" + count + "] 次手动补单重跑，bizDate=" + bizDate
                + ", batchSize=" + batchSize + ", source=" + source);
        log.info("manualOrderBackfillJob executed, bizDate={}, batchSize={}, source={}, traceId={}",
                bizDate, batchSize, source, context.getTraceId());
        return JobResult.success("补单重跑完成: bizDate=" + bizDate + ", batchSize=" + batchSize + ", source=" + source);
    }

    public int getExecutionCount() {
        return executionCount.get();
    }
}
