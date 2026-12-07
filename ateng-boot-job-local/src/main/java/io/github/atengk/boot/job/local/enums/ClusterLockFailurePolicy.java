package io.github.atengk.boot.job.local.enums;

/**
 * 集群互斥锁底层存储异常容错策略枚举
 *
 * @author Ateng
 * @since 2026-12-07
 */
public enum ClusterLockFailurePolicy {

    /**
     * 安全失败闭环（默认）：锁存储异常时跳过本次业务执行防重复跑批，记录错误状态并发布失败告警事件
     */
    FAIL_CLOSED,

    /**
     * 容错放行：锁存储异常时记录 ERROR 日志并累加故障指标，随后放行本次本地任务执行
     */
    FAIL_OPEN
}
