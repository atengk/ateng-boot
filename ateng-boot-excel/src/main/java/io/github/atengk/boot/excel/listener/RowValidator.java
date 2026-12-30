package io.github.atengk.boot.excel.listener;

import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelRowData;

import java.util.function.Consumer;

/**
 * Excel 导入行级自定义业务校验钩子
 * <p>
 * 在单行 JSR-303 注解校验通过（或并行执行）后触发，用于承载跨字段关联校验（如 {@code startDate <= endDate}）、
 * 文件内唯一性判重（如工号/邮箱重复）等复杂业务规则，并通过 {@code errorCollector} 产出标准 {@link ExcelErrorRow}
 * 统一汇入错误聚合、流式错误消费、错误行数熔断与可视化批注反馈闭环。
 * </p>
 *
 * @param <T> 行数据实体泛型
 * @author Ateng
 * @since 2026-12-26
 */
@FunctionalInterface
public interface RowValidator<T> {

    /**
     * 对单行解析结果执行自定义业务规则校验
     *
     * @param rowData        携带 1-based 物理行号与实体数据的只读视图
     * @param errorCollector 错误收集器（每调用一次 {@code accept} 即记录一条单元格/行级错误，缺失 {@code rowIndex}/{@code rowData} 时由监听器自动补全）
     */
    void validate(ExcelRowData<T> rowData, Consumer<ExcelErrorRow> errorCollector);
}
