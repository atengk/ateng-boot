package io.github.atengk.boot.workflow.spi;

import lombok.Value;

/**
 * 流程实例并发协调短锁持有句柄
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Value
public class WorkflowLockHandle {

    /**
     * 锁目标逻辑键
     */
    String lockKey;

    /**
     * 锁属主令牌（防误释放）
     */
    String ownerToken;

    /**
     * 分段桶索引（本地锁场景使用）
     */
    int stripeIndex;
}
