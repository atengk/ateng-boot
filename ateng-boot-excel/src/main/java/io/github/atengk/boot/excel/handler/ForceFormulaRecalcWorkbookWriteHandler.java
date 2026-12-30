package io.github.atengk.boot.excel.handler;

import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.write.handler.WorkbookWriteHandler;
import org.apache.fesod.sheet.write.handler.context.WorkbookWriteHandlerContext;
import org.apache.poi.ss.usermodel.Workbook;

/**
 * 工作簿强制公式重算标记写入拦截器
 * <p>
 * 解决 Apache Fesod 模板填充（{@code Fill}）或写入原生公式后，Excel / WPS / LibreOffice 打开时显示模板旧缓存公式值的问题，
 * 在工作簿收尾阶段（{@link #afterWorkbookDispose}）自动调用 {@link Workbook#setForceFormulaRecalculation(boolean)}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class ForceFormulaRecalcWorkbookWriteHandler implements WorkbookWriteHandler, NotRepeatExecutor {

    public static final ForceFormulaRecalcWorkbookWriteHandler INSTANCE = new ForceFormulaRecalcWorkbookWriteHandler();

    @Override
    public String uniqueValue() {
        return "AtengForceFormulaRecalcWorkbookWriteHandler";
    }

    @Override
    public void afterWorkbookDispose(WorkbookWriteHandlerContext context) {
        if (context == null || context.getWriteWorkbookHolder() == null) {
            return;
        }
        Workbook workbook = context.getWriteWorkbookHolder().getWorkbook();
        if (workbook != null) {
            workbook.setForceFormulaRecalculation(true);
        }
    }
}
