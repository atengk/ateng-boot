package io.github.atengk.boot.core.enums;

import io.github.atengk.boot.core.model.ThreadPoolStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 平台线程池任务饱和拒绝策略枚举
 * 映射 JDK 标准 ThreadPoolExecutor 饱和拒绝处理器与增强型告警诊断处理器，提供强类型配置与安全实例转换
 *
 * @author Ateng
 * @since 2026-10-22
 */
public enum AsyncRejectedPolicy {

    /**
     * 调用者运行策略（默认）：由提交任务的调用线程直接执行，形成天然背压（Backpressure），保障高并发下任务不丢失
     */
    CALLER_RUNS(new ThreadPoolExecutor.CallerRunsPolicy()),

    /**
     * 中止策略：抛出 RejectedExecutionException 异常快速失败
     */
    ABORT(new ThreadPoolExecutor.AbortPolicy()),

    /**
     * 静默丢弃策略：直接丢弃无法执行的任务，不抛出异常
     */
    DISCARD(new ThreadPoolExecutor.DiscardPolicy()),

    /**
     * 丢弃最老任务策略：丢弃阻塞队列头部的最早任务，随后重新尝试执行当前任务
     */
    DISCARD_OLDEST(new ThreadPoolExecutor.DiscardOldestPolicy()),

    /**
     * 告警并由调用者运行策略：输出包含排队深度与活跃度的 WARN 诊断日志后，由调用线程直接执行
     */
    WARN_CALLER_RUNS(new WarnCallerRunsPolicy()),

    /**
     * 告警并中止策略：输出包含排队深度与活跃度的 WARN 诊断日志后，抛出 RejectedExecutionException 快速失败
     */
    WARN_ABORT(new WarnAbortPolicy()),

    /**
     * 告警并丢弃策略：输出包含排队深度与活跃度的 WARN 诊断日志后丢弃当前任务
     */
    WARN_DISCARD(new WarnDiscardPolicy()),

    /**
     * 告警并丢弃最老任务策略：输出 WARN 诊断日志后丢弃队头最早任务并重新提交当前任务
     */
    WARN_DISCARD_OLDEST(new WarnDiscardOldestPolicy());

    private final RejectedExecutionHandler handler;

    AsyncRejectedPolicy(RejectedExecutionHandler handler) {
        this.handler = handler;
    }

    /**
     * 获取对应的 JDK 原生拒绝策略处理器实例
     *
     * @return JDK RejectedExecutionHandler 实例
     */
    public RejectedExecutionHandler getHandler() {
        return handler;
    }

    /**
     * 告警型调用者运行拒绝策略
     */
    public static class WarnCallerRunsPolicy implements RejectedExecutionHandler {
        private static final Logger log = LoggerFactory.getLogger(WarnCallerRunsPolicy.class);

        @Override
        public void rejectedExecution(Runnable r, ThreadPoolExecutor e) {
            ThreadPoolStatus status = e != null ? ThreadPoolStatus.of(e) : null;
            if (e == null || e.isShutdown()) {
                log.warn("ateng-boot: 异步线程池已关闭，拒绝任务并放弃执行 [status={}, task={}]", status, r);
                return;
            }
            log.warn("ateng-boot: 异步线程池任务饱和触发拒绝 [status={}, task={}]，降级由当前调用线程直接同步执行", status, r);
            if (r != null) {
                r.run();
            }
        }
    }

    /**
     * 告警型中止拒绝策略
     */
    public static class WarnAbortPolicy implements RejectedExecutionHandler {
        private static final Logger log = LoggerFactory.getLogger(WarnAbortPolicy.class);

        @Override
        public void rejectedExecution(Runnable r, ThreadPoolExecutor e) {
            ThreadPoolStatus status = e != null ? ThreadPoolStatus.of(e) : null;
            log.warn("ateng-boot: 异步线程池任务饱和触发拒绝 [status={}, task={}]，抛出异常快速失败", status, r);
            throw new RejectedExecutionException("Task " + String.valueOf(r) + " rejected from " + String.valueOf(e));
        }
    }

    /**
     * 告警型静默丢弃拒绝策略
     */
    public static class WarnDiscardPolicy implements RejectedExecutionHandler {
        private static final Logger log = LoggerFactory.getLogger(WarnDiscardPolicy.class);

        @Override
        public void rejectedExecution(Runnable r, ThreadPoolExecutor e) {
            ThreadPoolStatus status = e != null ? ThreadPoolStatus.of(e) : null;
            log.warn("ateng-boot: 异步线程池任务饱和触发拒绝 [status={}, task={}]，任务已被丢弃", status, r);
        }
    }

    /**
     * 告警型丢弃最老任务拒绝策略
     */
    public static class WarnDiscardOldestPolicy implements RejectedExecutionHandler {
        private static final Logger log = LoggerFactory.getLogger(WarnDiscardOldestPolicy.class);

        @Override
        public void rejectedExecution(Runnable r, ThreadPoolExecutor e) {
            ThreadPoolStatus status = e != null ? ThreadPoolStatus.of(e) : null;
            if (e == null || e.isShutdown()) {
                log.warn("ateng-boot: 异步线程池已关闭，放弃丢弃最老任务重试 [status={}, task={}]", status, r);
                return;
            }
            Runnable dropped = e.getQueue().poll();
            log.warn("ateng-boot: 异步线程池任务饱和触发拒绝 [status={}, droppedOldest={}, retryingTask={}]，已丢弃队头最老任务并重新提交",
                    status, dropped, r);
            if (r != null) {
                e.execute(r);
            }
        }
    }
}
