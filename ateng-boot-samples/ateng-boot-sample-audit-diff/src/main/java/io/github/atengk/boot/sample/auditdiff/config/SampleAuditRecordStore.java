package io.github.atengk.boot.sample.auditdiff.config;

import io.github.atengk.boot.auditdiff.event.AuditDiffRecordedEvent;
import io.github.atengk.boot.auditdiff.model.AuditDiffRecord;
import io.github.atengk.boot.auditdiff.spi.AuditDiffStorageProvider;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import org.slf4j.MDC;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 内存可观测审计存储与领域事件统计组件
 * 同时捕获异步存储线程内的四维上下文透传快照，用于离线端到端验证事务后异步分发行为
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Component
public class SampleAuditRecordStore implements AuditDiffStorageProvider {

    private final CopyOnWriteArrayList<AuditDiffRecord> records = new CopyOnWriteArrayList<>();
    private final AtomicInteger eventCount = new AtomicInteger(0);
    private final AtomicReference<String> lastAsyncTraceId = new AtomicReference<>();
    private final AtomicReference<String> lastAsyncTenantId = new AtomicReference<>();
    private final AtomicReference<String> lastAsyncUserId = new AtomicReference<>();
    private final ReentrantLock signalLock = new ReentrantLock();
    private final Condition recordArrived = signalLock.newCondition();

    @Override
    public void store(AuditDiffRecord record) {
        if (record == null) {
            return;
        }
        lastAsyncTraceId.set(MDC.get(MessageContextPropagator.MDC_TRACE_ID_KEY));
        lastAsyncTenantId.set(TenantContextHolder.getTenantId());
        lastAsyncUserId.set(UserContextHolder.getUserId());
        records.add(record);
        signalAll();
    }

    /**
     * 统计事务提交后旁路发布的审计领域事件次数
     *
     * @param event 审计记录已分发事件
     */
    @EventListener(AuditDiffRecordedEvent.class)
    public void onAuditDiffRecorded(AuditDiffRecordedEvent event) {
        if (event != null) {
            eventCount.incrementAndGet();
            signalAll();
        }
    }

    /**
     * 获取当前累计存储的不可变审计记录快照列表
     *
     * @return 不可变记录列表
     */
    public List<AuditDiffRecord> getRecords() {
        return Collections.unmodifiableList(List.copyOf(records));
    }

    /**
     * 获取最新一条已落盘的审计记录
     *
     * @return 最新记录，尚无记录时返回 null
     */
    public AuditDiffRecord getLatestRecord() {
        List<AuditDiffRecord> snapshot = List.copyOf(records);
        return snapshot.isEmpty() ? null : snapshot.get(snapshot.size() - 1);
    }

    /**
     * 获取当前累计记录条数
     *
     * @return 记录数
     */
    public int getStoredCount() {
        return records.size();
    }

    /**
     * 获取当前累计捕获的领域事件次数
     *
     * @return 事件计数
     */
    public int getEventCount() {
        return eventCount.get();
    }

    /**
     * 获取最近一次异步消费线程内透传还原的 MDC TraceId
     *
     * @return 异步线程 TraceId
     */
    public String getLastAsyncTraceId() {
        return lastAsyncTraceId.get();
    }

    /**
     * 获取最近一次异步消费线程内透传还原的租户标识
     *
     * @return 异步线程租户标识
     */
    public String getLastAsyncTenantId() {
        return lastAsyncTenantId.get();
    }

    /**
     * 获取最近一次异步消费线程内透传还原的操作人标识
     *
     * @return 异步线程操作人标识
     */
    public String getLastAsyncUserId() {
        return lastAsyncUserId.get();
    }

    /**
     * 等待异步存储与领域事件均达到目标数量（使用可中断 ReentrantLock 条件等待，适配虚拟线程运行时）
     *
     * @param expectedStored 目标存储条数
     * @param expectedEvents 目标事件次数
     * @param timeoutMillis  最大等待毫秒数
     * @return true 表示在超时前达到目标数量
     * @throws InterruptedException 线程等待被中断时抛出
     */
    public boolean awaitCounts(int expectedStored, int expectedEvents, long timeoutMillis) throws InterruptedException {
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, timeoutMillis));
        signalLock.lock();
        try {
            while (records.size() < expectedStored || eventCount.get() < expectedEvents) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0L) {
                    return false;
                }
                recordArrived.awaitNanos(remainingNanos);
            }
            return true;
        } finally {
            if (signalLock.isHeldByCurrentThread()) {
                signalLock.unlock();
            }
        }
    }

    /**
     * 清空内存审计快照与统计计数器
     */
    public void clear() {
        records.clear();
        eventCount.set(0);
        lastAsyncTraceId.set(null);
        lastAsyncTenantId.set(null);
        lastAsyncUserId.set(null);
    }

    private void signalAll() {
        signalLock.lock();
        try {
            recordArrived.signalAll();
        } finally {
            if (signalLock.isHeldByCurrentThread()) {
                signalLock.unlock();
            }
        }
    }
}
