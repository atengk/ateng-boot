package io.github.atengk.boot.excel.async;

import java.io.OutputStream;

/**
 * 上下文感知的异步导出任务执行回调接口
 * <p>
 * 在提供目标 {@link OutputStream} 的同时注入 {@link ExportTaskContext}，
 * 使业务导出代码可直接调用 {@code ctx.updateProgress(pct)} 与 {@code ctx.checkCancelled()}，
 * 无需通过外部变量回传 {@code taskId}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@FunctionalInterface
public interface ContextualExportTaskExecutor {

    /**
     * 执行具体的 Excel/CSV 流式生成写出
     *
     * @param outputStream 目标文件输出流
     * @param context      任务运行时上下文（支持进度上报与取消感知）
     * @throws Exception 写出过程中的业务或 IO 异常
     */
    void execute(OutputStream outputStream, ExportTaskContext context) throws Exception;
}
