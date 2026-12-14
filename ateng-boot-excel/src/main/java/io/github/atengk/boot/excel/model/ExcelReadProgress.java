package io.github.atengk.boot.excel.model;

import java.io.Serial;
import java.io.Serializable;

/**
 * 流式导入解析进度不可变快照
 * <p>
 * 封装当前已解析的数据行总数、通过校验的合法行数、校验失败行数以及可选的工作表估算总行数，
 * 用于在十万级大数据集导入过程中按可控步长上报实时进度。
 * </p>
 *
 * @param totalReadRows        累计已解析的非空数据行总数（含合法行与校验失败行）
 * @param validRowCount        累计通过校验的合法行数
 * @param errorRowCount        累计校验失败的物理错误行数
 * @param approximateTotalRows Apache Fesod 估算的工作表总行数（可能含表头，无法获取时为 null）
 * @author Ateng
 * @since 2026-12-14
 */
public record ExcelReadProgress(
        long totalReadRows,
        long validRowCount,
        long errorRowCount,
        Integer approximateTotalRows) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    public ExcelReadProgress {
        if (totalReadRows < 0L) {
            throw new IllegalArgumentException("totalReadRows 不能为负数: " + totalReadRows);
        }
        if (validRowCount < 0L) {
            throw new IllegalArgumentException("validRowCount 不能为负数: " + validRowCount);
        }
        if (errorRowCount < 0L) {
            throw new IllegalArgumentException("errorRowCount 不能为负数: " + errorRowCount);
        }
        if (approximateTotalRows != null && approximateTotalRows < 0) {
            approximateTotalRows = null;
        }
    }
}
