package io.github.atengk.boot.excel.async;

import io.github.atengk.boot.core.autoconfigure.AsyncExecutorFactory;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.enums.AsyncExecutionMode;
import io.github.atengk.boot.core.enums.AsyncRejectedPolicy;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.properties.AsyncPoolProperties;
import io.github.atengk.boot.excel.enums.AsyncOwnerIsolation;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.properties.ExcelAsyncExportProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.env.Environment;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * 异步导出任务中心内部公共辅助工具
 * <p>
 * 统一收敛：
 * <ul>
 *     <li>Core {@link AsyncExecutorFactory} 受管平台/虚拟线程执行器与定时调度器的构建与优雅停机；</li>
 *     <li>多租户与操作人属主隔离校验（Fail-Closed）；</li>
 *     <li>任务终态判定、进度钳制与提交期四维属主元数据快照捕获。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-11-13
 */
final class AsyncExportTaskSupport {

    private static final Logger log = LoggerFactory.getLogger(AsyncExportTaskSupport.class);

    private AsyncExportTaskSupport() {
    }

    static boolean isTerminalStatus(ExportTaskStatus status) {
        return status == ExportTaskStatus.SUCCESS
                || status == ExportTaskStatus.FAILED
                || status == ExportTaskStatus.CANCELLED;
    }

    static int clampInProgressPercent(int progress) {
        return Math.max(0, Math.min(99, progress));
    }

    /**
     * 捕获任务提交时的用户、租户与链路追踪元数据快照
     */
    static OwnerSnapshot captureCurrentOwner() {
        String userId = normalizeOptional(UserContextHolder.getUserId());
        String tenantId = normalizeOptional(TenantContextHolder.getTenantId());
        String traceId = normalizeOptional(MDC.get("traceId"));
        return new OwnerSnapshot(userId, tenantId, traceId);
    }

    /**
     * 依据属主隔离策略校验当前调用方是否有权读取或取消指定任务（严格 Fail-Closed）
     */
    static void checkOwnerAccess(ExportTask task, AsyncOwnerIsolation isolation) {
        if (task == null || isolation == null || isolation == AsyncOwnerIsolation.NONE) {
            return;
        }
        String taskTenant = normalizeOptional(task.getTenantId());
        String currentTenant = normalizeOptional(TenantContextHolder.getTenantId());
        if (taskTenant == null || currentTenant == null || !Objects.equals(taskTenant, currentTenant)) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("owner_denied");
            throw new BusinessException(CommonResultCode.FORBIDDEN.getCode(),
                    "无权访问其他租户或缺失租户归属的异步导出任务 [" + task.getTaskId() + "]");
        }
        if (isolation == AsyncOwnerIsolation.USER_AND_TENANT) {
            String taskUser = normalizeOptional(task.getUserId());
            String currentUser = normalizeOptional(UserContextHolder.getUserId());
            if (taskUser == null || currentUser == null || !Objects.equals(taskUser, currentUser)) {
                ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("owner_denied");
                throw new BusinessException(CommonResultCode.FORBIDDEN.getCode(),
                        "无权访问其他用户或缺失用户归属的异步导出任务 [" + task.getTaskId() + "]");
            }
        }
    }

    /**
     * 依托 Core {@link AsyncExecutorFactory} 构建并初始化受管异步工作执行器（自动挂载四维上下文透传与虚拟线程自适应）
     */
    static AsyncTaskExecutor createManagedWorkerExecutor(String poolName,
                                                         ExcelAsyncExportProperties props,
                                                         Environment environment) {
        int core = Math.max(1, props.getCorePoolSize());
        int max = Math.max(core, props.getMaxPoolSize());
        int queueCap = Math.max(0, props.getQueueCapacity());

        AsyncPoolProperties pool = new AsyncPoolProperties();
        pool.setCorePoolSize(core);
        pool.setMaxPoolSize(max);
        pool.setQueueCapacity(queueCap);
        pool.setKeepAlive(Duration.ofSeconds(60));
        pool.setThreadNamePrefix(poolName);
        pool.setVirtualThreadNamePrefix("vt-" + poolName);
        pool.setMode(props.getExecutionMode() != null ? props.getExecutionMode() : AsyncExecutionMode.AUTO);
        pool.setRejectedPolicy(AsyncRejectedPolicy.ABORT);
        pool.setWaitForTasksToCompleteOnShutdown(true);
        pool.setAwaitTermination(Duration.ofSeconds(30));

        Executor created = AsyncExecutorFactory.createExecutor(poolName, pool, environment);
        if (created instanceof ThreadPoolTaskExecutor taskExecutor) {
            taskExecutor.initialize();
            return taskExecutor;
        }
        if (created instanceof AsyncTaskExecutor asyncTaskExecutor) {
            return asyncTaskExecutor;
        }
        throw new IllegalStateException("未预期的执行器类型: " + created.getClass().getName());
    }

    /**
     * 依托 Core {@link AsyncExecutorFactory} 构建并初始化受管定时调度器
     */
    static ThreadPoolTaskScheduler createManagedScheduler(String poolName, int poolSize) {
        ThreadPoolTaskScheduler scheduler = AsyncExecutorFactory.createScheduledExecutor(poolName, poolSize, Duration.ofSeconds(5));
        scheduler.initialize();
        return scheduler;
    }

    /**
     * 优雅关闭受管工作执行器
     */
    static void shutdownManagedExecutor(AsyncTaskExecutor executor) {
        if (executor == null) {
            return;
        }
        try {
            if (executor instanceof ThreadPoolTaskExecutor tpe) {
                tpe.shutdown();
            } else if (executor instanceof SimpleAsyncTaskExecutor sate) {
                sate.close();
            }
        } catch (Throwable ex) {
            log.warn("优雅关闭异步导出工作执行器异常: {}", ex.getMessage());
        }
    }

    /**
     * 优雅关闭受管定时调度器
     */
    static void shutdownManagedScheduler(ThreadPoolTaskScheduler scheduler) {
        if (scheduler == null) {
            return;
        }
        try {
            scheduler.shutdown();
        } catch (Throwable ex) {
            log.warn("优雅关闭异步导出定时调度器异常: {}", ex.getMessage());
        }
    }

    private static String normalizeOptional(String value) {
        return (value != null && !value.isBlank()) ? value.trim() : null;
    }

    record OwnerSnapshot(String userId, String tenantId, String traceId) {
    }
}
