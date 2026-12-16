package io.github.atengk.boot.job.local.event;

import io.github.atengk.boot.job.local.enums.TriggerType;
import lombok.Getter;

/**
 * 集群互斥锁自动续期失败领域事件
 * <p>
 * 当长耗时任务在持锁运行期间触发看门狗自动续期失败（返回 false 或发生存储异常）时发布，
 * 用于驱动日志审计、Micrometer 故障指标计数与可选中断响应。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Getter
public class JobClusterLockRenewFailedEvent extends JobEvent {

    /**
     * 当前调度实例节点标识
     */
    private final String nodeId;

    /**
     * 续期失败异常原因（若仅返回 false 无底层异常则为 null）
     */
    private final Throwable cause;

    /**
     * 续期失败摘要信息
     */
    private final String errorMsg;

    public JobClusterLockRenewFailedEvent(Object source, String jobName, TriggerType triggerType, String traceId,
                                          String nodeId, Throwable cause, String errorMsg) {
        super(source, jobName, triggerType, traceId);
        this.nodeId = nodeId;
        this.cause = cause;
        this.errorMsg = errorMsg;
    }
}
