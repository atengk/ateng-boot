package io.github.atengk.boot.workflow.spi;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 基于虚拟线程安全分段 ReentrantLock 的本地单机短锁实现（无 Redis 默认降级兜底）
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class LocalWorkflowLockProvider implements WorkflowLockProvider {

    private static final int STRIPE_COUNT = 256;
    private final ReentrantLock[] stripes = new ReentrantLock[STRIPE_COUNT];

    public LocalWorkflowLockProvider() {
        for (int i = 0; i < STRIPE_COUNT; i++) {
            stripes[i] = new ReentrantLock();
        }
    }

    @Override
    public WorkflowLockHandle tryLock(String tenantId, Long instanceId, Duration waitTimeout, Duration leaseTime) {
        Objects.requireNonNull(instanceId, "instanceId 不能为空");
        String safeTenant = tenantId == null ? "" : tenantId;
        String lockKey = safeTenant + ":" + instanceId;
        int stripeIndex = Math.floorMod(lockKey.hashCode(), STRIPE_COUNT);
        ReentrantLock lock = stripes[stripeIndex];
        long timeoutMillis = waitTimeout == null ? 0L : Math.max(0L, waitTimeout.toMillis());
        try {
            boolean acquired = timeoutMillis == 0L
                    ? lock.tryLock()
                    : lock.tryLock(timeoutMillis, TimeUnit.MILLISECONDS);
            if (!acquired) {
                throw new WorkflowException(WorkflowResultCode.LOCK_ACQUIRE_FAILED,
                        "获取流程实例本地并发锁超时: instanceId=" + instanceId);
            }
            return new WorkflowLockHandle(lockKey, IdUtil.fastSimpleUUID(), stripeIndex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new WorkflowException(WorkflowResultCode.LOCK_ACQUIRE_FAILED,
                    "等待流程实例本地并发锁被中断: instanceId=" + instanceId, ex);
        }
    }

    @Override
    public void unlock(WorkflowLockHandle handle) {
        if (handle == null) {
            return;
        }
        int idx = handle.getStripeIndex();
        if (idx >= 0 && idx < STRIPE_COUNT) {
            ReentrantLock lock = stripes[idx];
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}
