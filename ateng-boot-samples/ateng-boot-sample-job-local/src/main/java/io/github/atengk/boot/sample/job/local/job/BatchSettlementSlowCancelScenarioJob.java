package io.github.atengk.boot.sample.job.local.job;

import io.github.atengk.boot.job.local.annotation.LocalJob;
import io.github.atengk.boot.job.local.model.JobContext;
import io.github.atengk.boot.job.local.model.JobResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 商户周期批量清算场景任务（演示慢任务软预警与协作式优雅中止）
 * <p>
 * 演示特性：
 * <ul>
 *     <li>{@code slowThreshold = "120ms"} 软慢任务预警：单次执行超过 120ms 时仅发布 {@code JobSlowEvent}
 *         与 {@code SLOW} 告警而不强行打断正在进行的清算事务；</li>
 *     <li>{@code context.log(format, args)} SLF4J 占位符结构化日志采集；</li>
 *     <li>{@code context.isCancelled()} / {@code context.getCancelReason()} 协作式取消检查：响应运维主动
 *         {@code interrupt(jobName)} 或停机排空信号，安全回滚当前批次并落 {@code CANCELLED} 终态而不触发故障误报。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Component
public class BatchSettlementSlowCancelScenarioJob {

    private static final Logger log = LoggerFactory.getLogger(BatchSettlementSlowCancelScenarioJob.class);

    private final AtomicInteger completedBatchCount = new AtomicInteger(0);
    private final AtomicReference<String> lastCancelReason = new AtomicReference<>();

    /**
     * 执行商户批量清算任务
     *
     * @param context 任务执行上下文
     * @return 批量清算结果
     * @throws InterruptedException 线程等待阶段响应中断
     */
    @LocalJob(
            name = "batchSettlementSlowCancelJob",
            description = "商户周期批量清算与慢任务软预警及协作式中止任务",
            manual = true,
            slowThreshold = "120ms",
            timeout = "30s",
            maxRetries = 0
    )
    public JobResult executeBatchSettlement(JobContext context) throws InterruptedException {
        int batchCount = parseIntParam(context.getParams().get("batchCount"), 4);
        long stepDelayMs = parseLongParam(context.getParams().get("stepDelayMs"), 20L);
        completedBatchCount.set(0);
        lastCancelReason.set(null);

        context.log("开始执行商户周期批量清算: 总批次数={}, 单批耗时={}ms, attempt={}",
                batchCount, stepDelayMs, context.getAttempt());

        for (int i = 1; i <= batchCount; i++) {
            // 1. 协作式取消检查：响应运维主动 interrupt 或优雅停机信号
            if (context.isCancelled()) {
                String reason = context.getCancelReason();
                lastCancelReason.set(reason);
                context.log("检测到协作式中止信号 (reason={})，已安全停在第 {}/{} 批", reason, i - 1, batchCount);
                log.warn("batchSettlementSlowCancelJob cooperatively stopped at batch {}/{}, reason={}",
                        i - 1, batchCount, reason);
                return JobResult.failure("协作式中止清算: 已完成 " + (i - 1) + "/" + batchCount + " 批, reason=" + reason);
            }

            if (stepDelayMs > 0) {
                try {
                    Thread.sleep(stepDelayMs);
                } catch (InterruptedException ie) {
                    if (context.isCancelled()) {
                        String reason = context.getCancelReason();
                        lastCancelReason.set(reason);
                        context.log("等待批次期间收到协作式中止信号 (reason={})，已完成 {}/{} 批", reason, i - 1, batchCount);
                    }
                    throw ie;
                }
            }

            completedBatchCount.incrementAndGet();
            context.log("清算第 {}/{} 批商户交易流水完成", i, batchCount);
        }

        log.info("batchSettlementSlowCancelJob finished cleanly, batches={}, traceId={}",
                batchCount, context.getTraceId());
        return JobResult.success("商户批量清算完成，共处理 " + batchCount + " 个批次");
    }

    public int getCompletedBatchCount() {
        return completedBatchCount.get();
    }

    public String getLastCancelReason() {
        return lastCancelReason.get();
    }

    public void resetState() {
        completedBatchCount.set(0);
        lastCancelReason.set(null);
    }

    private int parseIntParam(Object raw, int defaultVal) {
        if (raw == null) {
            return defaultVal;
        }
        try {
            int val = Integer.parseInt(String.valueOf(raw));
            return val > 0 ? val : defaultVal;
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    private long parseLongParam(Object raw, long defaultVal) {
        if (raw == null) {
            return defaultVal;
        }
        try {
            long val = Long.parseLong(String.valueOf(raw));
            return val >= 0 ? val : defaultVal;
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }
}
