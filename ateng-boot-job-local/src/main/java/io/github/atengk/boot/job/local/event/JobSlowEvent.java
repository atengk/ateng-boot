package io.github.atengk.boot.job.local.event;

import io.github.atengk.boot.job.local.enums.TriggerType;
import lombok.Getter;

import java.time.Duration;

/**
 * 软性慢任务预警领域事件
 * <p>
 * 当任务单次执行耗时达到配置的 {@code slowThreshold} 阈值时触发发布（默认由运行中非中断计时器实时触发，
 * 辅以执行结束兜底校验，单次调度严格至多发布一次），用于预警性能退化与慢任务治理，绝不强制中断业务线程。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Getter
public class JobSlowEvent extends JobEvent {

    /**
     * 触发慢任务预警时的已耗时（毫秒）
     */
    private final long elapsedMs;

    /**
     * 配置的软性慢任务预警阈值
     */
    private final Duration slowThreshold;

    /**
     * 是否在任务仍在运行期间由实时计时器触发（true: 运行中实时触发；false: 执行结束兜底触发）
     */
    private final boolean inFlight;

    public JobSlowEvent(Object source,
                        String jobName,
                        TriggerType triggerType,
                        String traceId,
                        long elapsedMs,
                        Duration slowThreshold,
                        boolean inFlight) {
        super(source, jobName, triggerType, traceId);
        this.elapsedMs = Math.max(0L, elapsedMs);
        this.slowThreshold = slowThreshold;
        this.inFlight = inFlight;
    }
}
