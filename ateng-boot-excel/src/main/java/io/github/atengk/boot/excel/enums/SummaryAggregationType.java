package io.github.atengk.boot.excel.enums;

/**
 * Excel 页脚汇总行原生公式聚合类型枚举
 * <p>
 * 配合 {@code ExcelBuilder.summaryFormula(...)} 在数据区末尾自动生成动态范围 Excel 公式（如 {@code SUM(D2:D101)}），
 * 并自动开启工作簿强制公式重算标记。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public enum SummaryAggregationType {

    /**
     * 求和（{@code SUM}）
     */
    SUM("SUM"),

    /**
     * 平均值（{@code AVERAGE}）
     */
    AVERAGE("AVERAGE"),

    /**
     * 数值计数（{@code COUNT}）
     */
    COUNT("COUNT"),

    /**
     * 最大值（{@code MAX}）
     */
    MAX("MAX"),

    /**
     * 最小值（{@code MIN}）
     */
    MIN("MIN");

    private final String excelFunction;

    SummaryAggregationType(String excelFunction) {
        this.excelFunction = excelFunction;
    }

    /**
     * 获取对应的 Excel 标准函数名
     *
     * @return Excel 函数名（大写）
     */
    public String getExcelFunction() {
        return excelFunction;
    }
}
