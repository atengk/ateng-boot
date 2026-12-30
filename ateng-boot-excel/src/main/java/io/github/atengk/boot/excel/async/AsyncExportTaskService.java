package io.github.atengk.boot.excel.async;

import java.time.Duration;

/**
 * 异步海量 Excel 导出任务中心服务 SPI
 * <p>
 * 提供解耦 HTTP 短连接、后台异步排队、生成大报表文件、进度状态查询与过期文件清理的核心契约。
 * 默认装配单机受管线程池内存实现 {@link InMemoryAsyncExportTaskService}，并允许应用无缝扩展为分布式 Redis/MQ/OSS 实现。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
public interface AsyncExportTaskService {

    /**
     * 提交一个异步导出任务
     *
     * @param taskName 任务名称或业务描述（不可为空）
     * @param executor 具体的 Excel 写出执行逻辑
     * @return 任务唯一 ID
     */
    String submit(String taskName, ExportTaskExecutor executor);

    /**
     * 提交一个上下文感知的异步导出任务（推荐：原生注入 {@link ExportTaskContext}，直接支持进度上报与取消感知）
     *
     * @param taskName 任务名称或业务描述（不可为空）
     * @param executor 上下文感知的 Excel/CSV 写出执行逻辑
     * @return 任务唯一 ID
     */
    default String submit(String taskName, ContextualExportTaskExecutor executor) {
        if (executor == null) {
            throw new IllegalArgumentException("ContextualExportTaskExecutor 不可为空");
        }
        return submit(taskName, (ExportTaskExecutor) out -> executor.execute(out, new ExportTaskContext() {
            @Override
            public String getTaskId() {
                return null;
            }

            @Override
            public String getTaskName() {
                return taskName;
            }

            @Override
            public void updateProgress(int progress) {
            }

            @Override
            public boolean isCancelled() {
                return Thread.currentThread().isInterrupted();
            }

            @Override
            public String getUserId() {
                return null;
            }

            @Override
            public String getTenantId() {
                return null;
            }

            @Override
            public String getTraceId() {
                return null;
            }
        }));
    }

    /**
     * 根据任务 ID 获取任务当前执行状态与详情
     *
     * @param taskId 任务唯一 ID
     * @return 导出任务详情，若未查到则返回 null
     */
    ExportTask getTask(String taskId);

    /**
     * 取消指定的异步导出任务
     *
     * @param taskId 任务唯一 ID
     * @return true 若取消成功
     */
    boolean cancel(String taskId);

    /**
     * 实时更新异步导出任务的执行进度百分比
     * <p>
     * 运行期进度自动钳制于 {@code 0 ~ 99} 区间，任务最终完成并产出文件时置为 {@code 100}。
     * </p>
     *
     * @param taskId   任务唯一 ID
     * @param progress 进度百分比（内部自动钳制在 0 ~ 99）
     */
    default void updateProgress(String taskId, int progress) {
    }

    /**
     * 清理已过期的导出任务记录与本地临时文件
     *
     * @param retention 临时文件最长存活保留时间
     */
    void cleanExpiredTasks(Duration retention);
}
