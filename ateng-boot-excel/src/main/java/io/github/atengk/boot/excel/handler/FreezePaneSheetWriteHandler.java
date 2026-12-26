package io.github.atengk.boot.excel.handler;

import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.write.handler.SheetWriteHandler;
import org.apache.fesod.sheet.write.handler.context.SheetWriteHandlerContext;
import org.apache.poi.ss.usermodel.Sheet;

/**
 * 工作表首行/多行及左侧列冻结窗格写入拦截器
 * <p>
 * 当 {@code rowSplit < 0} 时自动感知当前实体或动态表头的实际表头行数并冻结全部表头行，
 * 避免大数据报表滚动查看时丢失列标题。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class FreezePaneSheetWriteHandler implements SheetWriteHandler, NotRepeatExecutor {

    private final int colSplit;
    private final int rowSplit;

    /**
     * 默认构造：自动冻结全部表头行（不冻结列）
     */
    public FreezePaneSheetWriteHandler() {
        this(0, -1);
    }

    /**
     * 指定冻结列数与冻结行数
     *
     * @param colSplit 左侧冻结列数（{@code >= 0}）
     * @param rowSplit 顶部冻结行数（{@code < 0} 表示自动冻结完整表头行数）
     */
    public FreezePaneSheetWriteHandler(int colSplit, int rowSplit) {
        if (colSplit < 0) {
            throw new IllegalArgumentException("colSplit 不能为负数: " + colSplit);
        }
        this.colSplit = colSplit;
        this.rowSplit = rowSplit;
    }

    @Override
    public String uniqueValue() {
        return "AtengFreezePaneSheetWriteHandler";
    }

    @Override
    public void afterSheetCreate(SheetWriteHandlerContext context) {
        if (context == null || context.getWriteSheetHolder() == null || context.getWriteSheetHolder().getSheet() == null) {
            return;
        }
        Sheet sheet = context.getWriteSheetHolder().getSheet();
        int effectiveRowSplit = rowSplit;
        if (effectiveRowSplit < 0) {
            effectiveRowSplit = 1;
            if (context.getWriteSheetHolder().getExcelWriteHeadProperty() != null) {
                int headRows = context.getWriteSheetHolder().getExcelWriteHeadProperty().getHeadRowNumber();
                if (headRows > 0) {
                    effectiveRowSplit = headRows;
                }
            }
        }
        if (colSplit > 0 || effectiveRowSplit > 0) {
            sheet.createFreezePane(colSplit, effectiveRowSplit);
        }
    }

    public int getColSplit() {
        return colSplit;
    }

    public int getRowSplit() {
        return rowSplit;
    }
}
