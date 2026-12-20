package io.github.atengk.boot.job.local.event;

import io.github.atengk.boot.job.local.enums.ClusterLockFailurePolicy;
import io.github.atengk.boot.job.local.enums.TriggerType;
import lombok.Getter;

/**
 * 集群互斥锁底层存储异常事件
 * <p>
 * 当 {@code JobClusterLockProvider.tryLock} 因 Redis 连接异常、超时或驱动不可用失败时发布，
 * 用于驱动 Micrometer 故障指标计数与运行期异常观测。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-07
 */
@Getter
public class JobClusterLockErrorEvent extends JobEvent {

    /**
     * 当前生效的集群锁异常容错策略
     */
    private final ClusterLockFailurePolicy policy;

    /**
     * 底层锁存储异常原因
     */
    private final Throwable cause;

    /**
     * 错误摘要信息
     */
    private final String errorMsg;

    public JobClusterLockErrorEvent(Object source, String jobName, TriggerType triggerType, String traceId,
                                    ClusterLockFailurePolicy policy, Throwable cause, String errorMsg) {
        super(source, jobName, triggerType, traceId);
        this.policy = policy != null ? policy : ClusterLockFailurePolicy.FAIL_CLOSED;
        this.cause = cause;
        this.errorMsg = errorMsg;
    }
}
