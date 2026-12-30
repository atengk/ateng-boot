package io.github.atengk.boot.excel.async;

import io.github.atengk.boot.excel.exception.ExcelCancelledException;

/**
 * 异步导出任务执行上下文
 * <p>
 * 随 {@link ContextualExportTaskExecutor} 注入至后台导出逻辑中，彻底消除调用方手工维护
 * {@code AtomicReference<String> taskId} 与忙等自旋的脆弱模式：
 * <ul>
 *     <li>随时读取当前 {@link #getTaskId()} 与 {@link #getTaskName()}；</li>
 *     <li>实时上报 {@link #updateProgress(int)}（自动钳制于 0 ~ 99）；</li>
 *     <li>随时感知本地或跨节点取消信号（{@link #isCancelled()} / {@link #checkCancelled()}），安全中止长耗时游标导出；</li>
 *     <li>访问任务提交时捕获的属主与链路追踪元数据（{@link #getUserId()}、{@link #getTenantId()}、{@link #getTraceId()}）。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public interface ExportTaskContext {

    /**
     * 获取当前异步导出任务的全局唯一 ID
     */
    String getTaskId();

    /**
     * 获取当前异步导出任务的业务名称
     */
    String getTaskName();

    /**
     * 更新任务执行进度百分比（自动钳制在 0 ~ 99 区间，任务落盘完成后由框架置为 100）
     *
     * @param progress 进度百分比
     */
    void updateProgress(int progress);

    /**
     * 检查当前任务是否已被取消或当前工作线程是否已被中断
     *
     * @return true 表示任务已取消，执行器应尽快安全退出
     */
    boolean isCancelled();

    /**
     * 取消检查点：若任务已被取消或线程已中断，立即抛出 {@link ExcelCancelledException} 中止后续导出
     */
    default void checkCancelled() {
        if (isCancelled()) {
            throw new ExcelCancelledException(ExcelCancelledException.Operation.EXPORT, 0L,
                    "异步导出任务 [" + getTaskId() + "] 已被取消，终止导出");
        }
    }

    /**
     * 获取提交该任务时捕获的用户 ID（可能为 null）
     */
    String getUserId();

    /**
     * 获取提交该任务时捕获的租户 ID（可能为 null）
     */
    String getTenantId();

    /**
     * 获取提交该任务时捕获的链路追踪 traceId（可能为 null）
     */
    String getTraceId();
}
