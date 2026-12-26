package io.github.atengk.boot.excel.handler;

import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.util.ExcelFeedbackUtil;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.write.handler.CellWriteHandler;
import org.apache.fesod.sheet.write.handler.RowWriteHandler;
import org.apache.fesod.sheet.write.handler.context.CellWriteHandlerContext;
import org.apache.fesod.sheet.write.handler.context.RowWriteHandlerContext;
import org.apache.poi.ss.usermodel.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 差错数据隔离导出拦截处理器
 * <p>
 * 支持全量导出（{@code ExcelUtil.exportFailedRows}）与抗 OOM 批感知流式导出（{@code StreamingFailSplitWriter}）双模式：
 * 在原有实体列末尾自动追加【失败原因】列（流式模式下可选追加【原始行号】列），
 * 并依托工作簿级样式克隆缓存对发生错误的单元格自动标红（浅粉红背景），且在流式模式下支持受控开关悬浮批注以防 POI 堆溢出。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
public class FailSplitRowWriteHandler implements RowWriteHandler, CellWriteHandler {

    public static final String ROW_INDEX_COLUMN_TITLE = "原始行号";
    public static final String ERROR_COLUMN_TITLE = "失败原因";

    /**
     * 流式分批写入单行错误上下文快照
     *
     * @param originalRowIndex      原始 Excel 1-based 物理行号（可为 null）
     * @param summary               行级聚合失败原因说明
     * @param cellErrorsByColIndex  按 0-based 实体列索引映射的单元格错误说明
     * @param cellErrorsByFieldName 按 Java 字段名映射的单元格错误说明（兼容列投影裁剪场景）
     */
    public record RowErrorContext(
            Integer originalRowIndex,
            String summary,
            Map<Integer, String> cellErrorsByColIndex,
            Map<String, String> cellErrorsByFieldName) {

        public RowErrorContext {
            cellErrorsByColIndex = (cellErrorsByColIndex != null) ? cellErrorsByColIndex : Collections.emptyMap();
            cellErrorsByFieldName = (cellErrorsByFieldName != null) ? cellErrorsByFieldName : Collections.emptyMap();
        }
    }

    private final boolean streamingMode;
    private final boolean enableCellComments;
    private final int maxCommentRows;
    private final boolean includeRowIndexColumn;
    private final boolean columnsProjected;
    private final boolean formulaProtectionEnabled;

    // 传统一次性全量模式状态
    private final Map<Integer, String> errorSummaryByRowIndex;
    private final Map<String, String> errorByRowAndCol;
    private final Map<String, String> errorByRowAndField;
    private final List<Integer> distinctRowIndices;

    // 流式分批刷新上下文（每次 write 前绑定，write 后清理，严守 O(batchSize) 恒定内存）
    private List<RowErrorContext> currentBatchContexts = Collections.emptyList();
    private int entityColumnCount = -1;
    private String lastCommentedSheetRowKey;
    private long commentedRowCount = 0L;

    private CellStyle errorHeadStyle;
    private CellStyle errorContentStyle;
    private CellStyle rowIndexContentStyle;
    private final Map<Workbook, Map<Short, CellStyle>> highlightedStyleCache = new ConcurrentHashMap<>();

    /**
     * 构造传统全量差错隔离导出拦截器（默认开启悬浮批注与仅追加【失败原因】列，100% 向后兼容）
     *
     * @param errorRows 校验失败错误明细列表
     */
    public FailSplitRowWriteHandler(List<ExcelErrorRow> errorRows) {
        this.streamingMode = false;
        this.enableCellComments = true;
        this.maxCommentRows = 0;
        this.includeRowIndexColumn = false;
        this.columnsProjected = false;
        this.formulaProtectionEnabled = ExcelUtil.getSecurityProperties().isFormulaProtection();

        this.errorSummaryByRowIndex = new HashMap<>();
        this.errorByRowAndCol = new HashMap<>();
        this.errorByRowAndField = new HashMap<>();
        Set<Integer> distinctSet = new LinkedHashSet<>();

        if (errorRows != null) {
            for (ExcelErrorRow err : errorRows) {
                if (err.getRowIndex() == null) {
                    continue;
                }
                int r = err.getRowIndex();
                distinctSet.add(r);
                // 1. 聚合整行错误提示
                String msg = err.getMessage() != null ? err.getMessage() : "校验失败";
                String colDesc = err.getColumnName() != null ? err.getColumnName() : err.getFieldName();
                String item = (colDesc != null && !colDesc.isBlank()) ? (colDesc + ": " + msg) : msg;

                errorSummaryByRowIndex.merge(r, item, (oldVal, newVal) -> oldVal + "；" + newVal);

                // 2. 映射单个单元格错误（同单元格命中多条校验约束时以分号聚合，避免后条覆盖前条）
                if (err.getColumnIndex() != null) {
                    errorByRowAndCol.merge(r + "_" + err.getColumnIndex(), msg, (oldVal, newVal) -> oldVal + "；" + newVal);
                }
                if (err.getFieldName() != null) {
                    errorByRowAndField.merge(r + "_" + err.getFieldName(), msg, (oldVal, newVal) -> oldVal + "；" + newVal);
                }
            }
        }
        this.distinctRowIndices = new ArrayList<>(distinctSet);
    }

    /**
     * 构造抗 OOM 流式批感知差错隔离导出拦截器
     *
     * @param enableCellComments    是否开启单元格悬浮批注（流式大批量建议关闭以防 POI 堆内存溢出）
     * @param maxCommentRows        最大允许挂载批注的失败行数上限（{@code <= 0} 且开启批注时不限）
     * @param includeRowIndexColumn 是否在实体列末尾额外追加【原始行号】列
     */
    public FailSplitRowWriteHandler(boolean enableCellComments, int maxCommentRows, boolean includeRowIndexColumn) {
        this(enableCellComments, maxCommentRows, includeRowIndexColumn, false);
    }

    /**
     * 构造支持动态列投影感知的抗 OOM 流式批感知差错隔离导出拦截器
     *
     * @param enableCellComments    是否开启单元格悬浮批注
     * @param maxCommentRows        最大允许挂载批注的失败行数上限（{@code <= 0} 且开启批注时不限）
     * @param includeRowIndexColumn 是否在实体列末尾额外追加【原始行号】列
     * @param columnsProjected      是否启用了实体动态列投影裁剪
     */
    public FailSplitRowWriteHandler(boolean enableCellComments,
                                    int maxCommentRows,
                                    boolean includeRowIndexColumn,
                                    boolean columnsProjected) {
        this(enableCellComments, maxCommentRows, includeRowIndexColumn, columnsProjected,
                ExcelUtil.getSecurityProperties().isFormulaProtection());
    }

    /**
     * 构造支持动态列投影与公式防注入配置的流式批感知差错隔离导出拦截器
     *
     * @param enableCellComments       是否开启单元格悬浮批注
     * @param maxCommentRows           最大允许挂载批注的失败行数上限（{@code <= 0} 且开启批注时不限）
     * @param includeRowIndexColumn    是否在实体列末尾额外追加【原始行号】列
     * @param columnsProjected         是否启用了实体动态列投影裁剪
     * @param formulaProtectionEnabled 是否对【失败原因】文本启用公式注入转译防护
     */
    public FailSplitRowWriteHandler(boolean enableCellComments,
                                    int maxCommentRows,
                                    boolean includeRowIndexColumn,
                                    boolean columnsProjected,
                                    boolean formulaProtectionEnabled) {
        this.streamingMode = true;
        this.enableCellComments = enableCellComments || maxCommentRows > 0;
        this.maxCommentRows = Math.max(0, maxCommentRows);
        this.includeRowIndexColumn = includeRowIndexColumn;
        this.columnsProjected = columnsProjected;
        this.formulaProtectionEnabled = formulaProtectionEnabled;

        this.errorSummaryByRowIndex = Collections.emptyMap();
        this.errorByRowAndCol = Collections.emptyMap();
        this.errorByRowAndField = Collections.emptyMap();
        this.distinctRowIndices = Collections.emptyList();
    }

    /**
     * 在执行单次 {@code excelWriter.write(subData, writeSheet)} 前绑定当前子批错误上下文
     *
     * @param batchContexts 与本次写入子批行一一对应的错误上下文列表
     */
    public void prepareBatch(List<RowErrorContext> batchContexts) {
        this.currentBatchContexts = (batchContexts != null) ? batchContexts : Collections.emptyList();
    }

    /**
     * 在单次写入结束后立即清空当前批错误上下文，释放堆内存引用
     */
    public void clearBatch() {
        this.currentBatchContexts = Collections.emptyList();
    }

    @Override
    public int order() {
        // 确保在 Fesod 默认 FillStyleCellWriteHandler (order = 50000) 之后执行，以便无损克隆已生效的数字/日期与对齐样式
        return 60000;
    }

    @Override
    public void afterRowDispose(RowWriteHandlerContext context) {
        if (context == null || context.getRow() == null) {
            return;
        }

        Row row = context.getRow();
        Workbook workbook = row.getSheet().getWorkbook();
        boolean isHead = Boolean.TRUE.equals(context.getHead());

        if (isHead) {
            int detectedCols = Math.max(0, (int) row.getLastCellNum());
            if (entityColumnCount < 0) {
                entityColumnCount = detectedCols;
            }
            int baseCol = entityColumnCount;
            ensureHeadStyle(workbook, row, baseCol);

            int headRowCount = (context.getWriteSheetHolder() != null
                    && context.getWriteSheetHolder().getExcelWriteHeadProperty() != null)
                    ? Math.max(1, context.getWriteSheetHolder().getExcelWriteHeadProperty().getHeadRowNumber())
                    : 1;
            int currentHeadRow = context.getRelativeRowIndex() != null ? context.getRelativeRowIndex() : row.getRowNum();
            boolean isFirstHeadRow = (currentHeadRow == 0);
            boolean isLastHeadRow = (currentHeadRow == headRowCount - 1);

            int colOffset = 0;
            if (includeRowIndexColumn) {
                Cell rowIndexHeadCell = row.createCell(baseCol + colOffset);
                if (isFirstHeadRow) {
                    rowIndexHeadCell.setCellValue(ROW_INDEX_COLUMN_TITLE);
                }
                rowIndexHeadCell.setCellStyle(errorHeadStyle);
                if (headRowCount > 1 && isLastHeadRow) {
                    row.getSheet().addMergedRegionUnsafe(new org.apache.poi.ss.util.CellRangeAddress(
                            row.getRowNum() - (headRowCount - 1), row.getRowNum(), baseCol + colOffset, baseCol + colOffset));
                }
                colOffset++;
            }

            Cell errorHeadCell = row.createCell(baseCol + colOffset);
            if (isFirstHeadRow) {
                errorHeadCell.setCellValue(ERROR_COLUMN_TITLE);
            }
            errorHeadCell.setCellStyle(errorHeadStyle);
            if (headRowCount > 1 && isLastHeadRow) {
                row.getSheet().addMergedRegionUnsafe(new org.apache.poi.ss.util.CellRangeAddress(
                        row.getRowNum() - (headRowCount - 1), row.getRowNum(), baseCol + colOffset, baseCol + colOffset));
            }
            return;
        }

        int baseCol = (entityColumnCount >= 0) ? entityColumnCount : Math.max(0, (int) row.getLastCellNum());
        ensureContentStyles(workbook, row, baseCol);

        Integer relativeRowIndex = context.getRelativeRowIndex();
        int colOffset = 0;
        if (includeRowIndexColumn) {
            Integer originalRowIdx = findOriginalRowIndex(relativeRowIndex);
            Cell rowIndexCell = row.createCell(baseCol + colOffset);
            if (originalRowIdx != null) {
                rowIndexCell.setCellValue(originalRowIdx);
            } else {
                rowIndexCell.setCellValue("");
            }
            rowIndexCell.setCellStyle(rowIndexContentStyle);
            colOffset++;
        }

        String summary = streamingMode
                ? findStreamingSummary(relativeRowIndex)
                : findErrorSummary(context.getRowIndex(), relativeRowIndex);
        String safeSummary = formatSafeErrorSummary(summary);

        Cell errorCell = row.createCell(baseCol + colOffset);
        errorCell.setCellValue(safeSummary);
        errorCell.setCellStyle(errorContentStyle);
    }

    @Override
    public void afterCellDispose(CellWriteHandlerContext context) {
        if (context == null || context.getCell() == null || Boolean.TRUE.equals(context.getHead())) {
            return;
        }

        Cell cell = context.getCell();
        int colIndex = cell.getColumnIndex();
        String errorMsg = streamingMode
                ? findStreamingCellError(context.getRelativeRowIndex(), colIndex, context.getHeadData())
                : findCellError(context.getRowIndex(), context.getRelativeRowIndex(), colIndex, context.getHeadData());

        if (errorMsg != null) {
            Workbook workbook = cell.getSheet().getWorkbook();
            Map<Short, CellStyle> wbStyleCache = highlightedStyleCache.computeIfAbsent(workbook, wb -> new ConcurrentHashMap<>());
            CellStyle clonedHighlightStyle = ExcelFeedbackUtil.getOrCreateErrorHighlightStyle(
                    workbook, cell.getCellStyle(), wbStyleCache
            );
            cell.setCellStyle(clonedHighlightStyle);

            if (shouldAttachComment(cell)) {
                attachCellComment(cell, errorMsg);
            }
        }
    }

    private boolean shouldAttachComment(Cell cell) {
        if (!enableCellComments) {
            return false;
        }
        if (maxCommentRows <= 0) {
            return true;
        }
        String key = cell.getSheet().getSheetName() + "#" + cell.getRowIndex();
        if (!key.equals(lastCommentedSheetRowKey)) {
            if (commentedRowCount >= maxCommentRows) {
                return false;
            }
            lastCommentedSheetRowKey = key;
            commentedRowCount++;
        }
        return true;
    }

    private void ensureHeadStyle(Workbook workbook, Row row, int baseCol) {
        if (errorHeadStyle != null) {
            return;
        }
        errorHeadStyle = workbook.createCellStyle();
        if (baseCol > 0 && row.getCell(baseCol - 1) != null) {
            errorHeadStyle.cloneStyleFrom(row.getCell(baseCol - 1).getCellStyle());
        } else {
            errorHeadStyle.setAlignment(HorizontalAlignment.CENTER);
            errorHeadStyle.setVerticalAlignment(VerticalAlignment.CENTER);
            applyThinBorders(errorHeadStyle);
            Font font = workbook.createFont();
            font.setFontName("微软雅黑");
            font.setBold(true);
            errorHeadStyle.setFont(font);
        }
    }

    private void ensureContentStyles(Workbook workbook, Row row, int baseCol) {
        if (errorContentStyle == null) {
            errorContentStyle = workbook.createCellStyle();
            Cell templateCell = findNonErrorTemplateCell(row, baseCol);
            if (templateCell != null && templateCell.getCellStyle() != null) {
                errorContentStyle.cloneStyleFrom(templateCell.getCellStyle());
                if (errorContentStyle.getFillForegroundColor() == IndexedColors.ROSE.getIndex()) {
                    errorContentStyle.setFillPattern(FillPatternType.NO_FILL);
                    errorContentStyle.setFillForegroundColor(IndexedColors.AUTOMATIC.getIndex());
                }
            } else {
                errorContentStyle.setVerticalAlignment(VerticalAlignment.CENTER);
                applyThinBorders(errorContentStyle);
            }
        }
        if (includeRowIndexColumn && rowIndexContentStyle == null) {
            rowIndexContentStyle = workbook.createCellStyle();
            rowIndexContentStyle.cloneStyleFrom(errorContentStyle);
            rowIndexContentStyle.setAlignment(HorizontalAlignment.CENTER);
        }
    }

    private Cell findNonErrorTemplateCell(Row row, int baseCol) {
        for (int i = baseCol - 1; i >= 0; i--) {
            Cell candidate = row.getCell(i);
            if (candidate != null && candidate.getCellStyle() != null
                    && candidate.getCellStyle().getFillForegroundColor() != IndexedColors.ROSE.getIndex()) {
                return candidate;
            }
        }
        return (baseCol > 0) ? row.getCell(baseCol - 1) : null;
    }

    private static void applyThinBorders(CellStyle style) {
        style.setBorderTop(BorderStyle.THIN);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);
    }

    private String formatSafeErrorSummary(String summary) {
        if (summary == null) {
            return "";
        }
        if (formulaProtectionEnabled) {
            return ExcelSecurityUtil.escapeFormulaLeading(summary,
                    ExcelUtil.getSecurityProperties().isFormulaProtectionPipeChar());
        }
        return summary;
    }

    private Integer findOriginalRowIndex(Integer relativeRowIndex) {
        if (!streamingMode || relativeRowIndex == null || relativeRowIndex < 0 || relativeRowIndex >= currentBatchContexts.size()) {
            return null;
        }
        return currentBatchContexts.get(relativeRowIndex).originalRowIndex();
    }

    private String findStreamingSummary(Integer relativeRowIndex) {
        if (relativeRowIndex == null || relativeRowIndex < 0 || relativeRowIndex >= currentBatchContexts.size()) {
            return null;
        }
        return currentBatchContexts.get(relativeRowIndex).summary();
    }

    private String findStreamingCellError(Integer relativeRowIndex, int colIndex, org.apache.fesod.sheet.metadata.Head headData) {
        if (relativeRowIndex == null || relativeRowIndex < 0 || relativeRowIndex >= currentBatchContexts.size()) {
            return null;
        }
        RowErrorContext ctx = currentBatchContexts.get(relativeRowIndex);
        if (headData != null && headData.getFieldName() != null) {
            String msg = ctx.cellErrorsByFieldName().get(headData.getFieldName());
            if (msg != null) {
                return msg;
            }
        }
        if (!columnsProjected || headData == null || headData.getFieldName() == null) {
            return ctx.cellErrorsByColIndex().get(colIndex);
        }
        return null;
    }

    private String findErrorSummary(Integer physicalRowIndex, Integer relativeRowIndex) {
        // 优先按 relativeRowIndex 映射到去重后的原始错误行号（用于差错隔离纠错清单导出）
        if (relativeRowIndex != null && relativeRowIndex < distinctRowIndices.size()) {
            int originalRow = distinctRowIndices.get(relativeRowIndex);
            if (errorSummaryByRowIndex.containsKey(originalRow)) {
                return errorSummaryByRowIndex.get(originalRow);
            }
        }
        // 兜底：按物理行号匹配
        if (physicalRowIndex != null && errorSummaryByRowIndex.containsKey(physicalRowIndex)) {
            return errorSummaryByRowIndex.get(physicalRowIndex);
        }
        if (physicalRowIndex != null && errorSummaryByRowIndex.containsKey(physicalRowIndex + 1)) {
            return errorSummaryByRowIndex.get(physicalRowIndex + 1);
        }
        return null;
    }

    private String findCellError(Integer physicalRowIndex, Integer relativeRowIndex, int colIndex, org.apache.fesod.sheet.metadata.Head headData) {
        // 1. 优先按 relativeRowIndex 映射到原始行号
        if (relativeRowIndex != null && relativeRowIndex < distinctRowIndices.size()) {
            int originalRow = distinctRowIndices.get(relativeRowIndex);
            String msg = errorByRowAndCol.get(originalRow + "_" + colIndex);
            if (msg != null) return msg;
            if (headData != null && headData.getFieldName() != null) {
                msg = errorByRowAndField.get(originalRow + "_" + headData.getFieldName());
                if (msg != null) return msg;
            }
        }
        // 2. 兜底：按行列索引检查
        if (physicalRowIndex != null) {
            String msg = errorByRowAndCol.get(physicalRowIndex + "_" + colIndex);
            if (msg != null) return msg;
            msg = errorByRowAndCol.get((physicalRowIndex + 1) + "_" + colIndex);
            if (msg != null) return msg;
        }
        // 3. 兜底：按字段名检查
        if (headData != null && headData.getFieldName() != null && physicalRowIndex != null) {
            String fieldName = headData.getFieldName();
            String msg = errorByRowAndField.get(physicalRowIndex + "_" + fieldName);
            if (msg != null) return msg;
            msg = errorByRowAndField.get((physicalRowIndex + 1) + "_" + fieldName);
            if (msg != null) return msg;
        }
        return null;
    }

    private void attachCellComment(Cell cell, String commentText) {
        try {
            Sheet sheet = cell.getSheet();
            Drawing<?> drawing = sheet.getDrawingPatriarch();
            if (drawing == null) {
                drawing = sheet.createDrawingPatriarch();
            }
            CreationHelper factory = sheet.getWorkbook().getCreationHelper();
            ClientAnchor anchor = factory.createClientAnchor();
            anchor.setCol1(cell.getColumnIndex());
            anchor.setCol2(cell.getColumnIndex() + 2);
            anchor.setRow1(cell.getRowIndex());
            anchor.setRow2(cell.getRowIndex() + 2);

            if (cell.getCellComment() != null) {
                cell.removeCellComment();
            }
            Comment comment = drawing.createCellComment(anchor);
            comment.setString(factory.createRichTextString(commentText));
            comment.setAuthor("System");
            cell.setCellComment(comment);
        } catch (Exception ignored) {
            // 忽略批注挂载异常，保障数据正常写出
        }
    }
}
