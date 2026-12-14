package io.github.atengk.boot.excel.exception;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import lombok.Getter;
import org.springframework.util.Assert;

/**
 * Excel 流式导出或导入操作被外部取消探针或线程中断终止时抛出的统一受控异常
 * <p>
 * 固定绑定 {@link CommonResultCode#CONFLICT}（409）状态码，用于明确区分常规参数/数据校验失败（400）与系统内部错误（500），
 * 并携带取消时的操作阶段与已处理行数上下文。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public class ExcelCancelledException extends BusinessException {

    private static final long serialVersionUID = 1L;

    /**
     * 取消发生时的 Excel 操作阶段
     */
    public enum Operation {
        /**
         * 流式导出阶段
         */
        EXPORT,
        /**
         * 流式导入阶段
         */
        IMPORT
    }

    /**
     * 被取消的操作阶段（EXPORT 或 IMPORT）
     */
    private final Operation operation;

    /**
     * 触发取消前已成功处理的数据行数
     */
    private final long processedRows;

    /**
     * 使用默认语义消息构造取消异常
     *
     * @param operation     操作阶段（不可为空）
     * @param processedRows 已处理行数（负数将归一化为 0）
     */
    public ExcelCancelledException(Operation operation, long processedRows) {
        this(operation, processedRows, buildDefaultMessage(operation, processedRows), null);
    }

    /**
     * 使用自定义描述消息构造取消异常
     *
     * @param operation     操作阶段（不可为空）
     * @param processedRows 已处理行数（负数将归一化为 0）
     * @param message       自定义描述消息
     */
    public ExcelCancelledException(Operation operation, long processedRows, String message) {
        this(operation, processedRows, message, null);
    }

    /**
     * 使用自定义描述消息与原始根因构造取消异常
     *
     * @param operation     操作阶段（不可为空）
     * @param processedRows 已处理行数（负数将归一化为 0）
     * @param message       自定义描述消息
     * @param cause         原始根因异常
     */
    public ExcelCancelledException(Operation operation, long processedRows, String message, Throwable cause) {
        super(CommonResultCode.CONFLICT,
                (message != null && !message.isBlank()) ? message : buildDefaultMessage(operation, processedRows),
                cause);
        Assert.notNull(operation, "operation 取消操作阶段不可为空");
        this.operation = operation;
        this.processedRows = Math.max(0L, processedRows);
    }

    private static String buildDefaultMessage(Operation operation, long processedRows) {
        String action = (operation == Operation.IMPORT) ? "导入" : "导出";
        return String.format("Excel 流式%s任务已取消（已处理 %d 行）", action, Math.max(0L, processedRows));
    }
}
