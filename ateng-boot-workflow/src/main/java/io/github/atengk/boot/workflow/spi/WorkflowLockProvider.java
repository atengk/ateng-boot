package io.github.atengk.boot.workflow.spi;

import java.time.Duration;

/**
 * 面向流程实例并发状态保护的外置短锁 SPI
 * <p>
 * 必须严格包裹于数据库事务边界之外：获取实例短锁 -> 开启事务 -> 提交事务 -> 释放短锁。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public interface WorkflowLockProvider {

    /**
     * 尝试获取指定流程实例的互斥短锁
     *
     * @param tenantId    租户标识
     * @param instanceId  流程实例 ID
     * @param waitTimeout 等待获取锁的最大超时时间
     * @param leaseTime   锁最大防死锁租约时长
     * @return 锁持有句柄（获取超时或失败时抛出 WorkflowException）
     */
    WorkflowLockHandle tryLock(String tenantId, Long instanceId, Duration waitTimeout, Duration leaseTime);

    /**
     * 安全释放已持有的流程实例短锁
     *
     * @param handle 锁持有句柄
     */
    void unlock(WorkflowLockHandle handle);
}
