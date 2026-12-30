package io.github.atengk.boot.excel.handler;

import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.write.handler.SheetWriteHandler;
import org.apache.fesod.sheet.write.handler.context.SheetWriteHandlerContext;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;

/**
 * 工作表表头自动筛选（AutoFilter）写入拦截器
 * <p>
 * 在工作表收尾（{@link #afterSheetDispose}）阶段自动按表头叶子行及实际列范围挂载原生 Excel 自动筛选下拉器，
 * 兼容动态列投影、多级表头及 SXSSFWorkbook 流式写入。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class AutoFilterSheetWriteHandler implements SheetWriteHandler, NotRepeatExecutor {

    private final Integer explicitFirstCol;
    private final Integer explicitLastCol;

    /**
     * 默认构造：自动覆盖表头全列
     */
    public AutoFilterSheetWriteHandler() {
        this(null, null);
    }

    /**
     * 显式指定筛选起止列索引（0-based，包含两端）
     *
     * @param firstCol 起始列索引
     * @param lastCol  结束列索引
     */
    public AutoFilterSheetWriteHandler(Integer firstCol, Integer lastCol) {
        if (firstCol != null && firstCol < 0) {
            throw new IllegalArgumentException("firstCol 不能为负数: " + firstCol);
        }
        if (lastCol != null && lastCol < 0) {
            throw new IllegalArgumentException("lastCol 不能为负数: " + lastCol);
        }
        if (firstCol != null && lastCol != null && lastCol < firstCol) {
            throw new IllegalArgumentException("lastCol (" + lastCol + ") 不能小于 firstCol (" + firstCol + ")");
        }
        this.explicitFirstCol = firstCol;
        this.explicitLastCol = lastCol;
    }

    @Override
    public String uniqueValue() {
        return "AtengAutoFilterSheetWriteHandler";
    }

    @Override
    public void afterSheetDispose(SheetWriteHandlerContext context) {
        if (context == null || context.getWriteSheetHolder() == null || context.getWriteSheetHolder().getSheet() == null) {
            return;
        }
        Sheet sheet = context.getWriteSheetHolder().getSheet();
        int headRowCount = 1;
        int detectedLastCol = -1;
        if (context.getWriteSheetHolder().getExcelWriteHeadProperty() != null) {
            headRowCount = Math.max(1, context.getWriteSheetHolder().getExcelWriteHeadProperty().getHeadRowNumber());
            if (context.getWriteSheetHolder().getExcelWriteHeadProperty().getHeadMap() != null) {
                for (Integer colIdx : context.getWriteSheetHolder().getExcelWriteHeadProperty().getHeadMap().keySet()) {
                    if (colIdx != null && colIdx > detectedLastCol) {
                        detectedLastCol = colIdx;
                    }
                }
            }
        }
        int filterRow = headRowCount - 1;
        if (detectedLastCol < 0 && sheet.getRow(filterRow) != null) {
            detectedLastCol = sheet.getRow(filterRow).getLastCellNum() - 1;
        }

        int firstCol = explicitFirstCol != null ? explicitFirstCol : 0;
        int lastCol = explicitLastCol != null ? explicitLastCol : detectedLastCol;
        if (lastCol < firstCol) {
            return;
        }
        int lastDataRow = Math.max(filterRow, sheet.getLastRowNum());
        sheet.setAutoFilter(new CellRangeAddress(filterRow, lastDataRow, firstCol, lastCol));
    }
}
