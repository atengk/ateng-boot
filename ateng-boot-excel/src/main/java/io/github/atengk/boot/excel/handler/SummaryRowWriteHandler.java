package io.github.atengk.boot.excel.handler;

import io.github.atengk.boot.excel.enums.SummaryAggregationType;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.metadata.Head;
import org.apache.fesod.sheet.write.handler.RowWriteHandler;
import org.apache.fesod.sheet.write.handler.SheetWriteHandler;
import org.apache.fesod.sheet.write.handler.context.RowWriteHandlerContext;
import org.apache.fesod.sheet.write.handler.context.SheetWriteHandlerContext;
import org.apache.fesod.sheet.write.metadata.holder.WriteSheetHolder;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellReference;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工作表页脚汇总行写入拦截器（双模式：原生 Excel 公式汇总 + 服务端静态值汇总）
 * <p>
 * 在流式写入过程中实时追踪每个 Sheet 的首尾数据物理行号，并在工作表收尾（{@link #afterSheetDispose}）时
 * 于末行之后追加统一样式（加粗、细边框、浅底纹）的汇总行：
 * <ul>
 *     <li>**公式汇总模式**：按列索引或字段名指定 {@link SummaryAggregationType}（SUM / AVERAGE / COUNT / MAX / MIN），
 *     自动生成精确数据区间公式（如 {@code SUM(D2:D101)}）并开启工作簿强制公式重算标记；</li>
 *     <li>**静态值汇总模式**：写入由服务端聚合好的精确汇总值（兼容海量流式导出，不依赖客户端重算，字符串自动受公式防注入保护）。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class SummaryRowWriteHandler implements RowWriteHandler, SheetWriteHandler, NotRepeatExecutor {

    public static final String DEFAULT_LABEL = "合计";

    private final String label;
    private final int labelColumnIndex;
    private final Map<Integer, SummaryAggregationType> formulaByColumnIndex;
    private final Map<String, SummaryAggregationType> formulaByFieldName;
    private final Map<Integer, Object> staticValuesByColumnIndex;
    private final Map<String, Object> staticValuesByFieldName;

    private final Map<Sheet, SheetBounds> sheetBoundsMap = new ConcurrentHashMap<>();

    public SummaryRowWriteHandler(String label,
                                  int labelColumnIndex,
                                  Map<Integer, SummaryAggregationType> formulaByColumnIndex,
                                  Map<String, SummaryAggregationType> formulaByFieldName,
                                  Map<Integer, Object> staticValuesByColumnIndex,
                                  Map<String, Object> staticValuesByFieldName) {
        this.label = (label != null && !label.isBlank()) ? label : DEFAULT_LABEL;
        this.labelColumnIndex = Math.max(0, labelColumnIndex);
        this.formulaByColumnIndex = formulaByColumnIndex != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(formulaByColumnIndex))
                : Collections.emptyMap();
        this.formulaByFieldName = formulaByFieldName != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(formulaByFieldName))
                : Collections.emptyMap();
        this.staticValuesByColumnIndex = staticValuesByColumnIndex != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(staticValuesByColumnIndex))
                : Collections.emptyMap();
        this.staticValuesByFieldName = staticValuesByFieldName != null
                ? Collections.unmodifiableMap(new LinkedHashMap<>(staticValuesByFieldName))
                : Collections.emptyMap();
    }

    @Override
    public String uniqueValue() {
        return "AtengSummaryRowWriteHandler";
    }

    @Override
    public void afterRowDispose(RowWriteHandlerContext context) {
        if (context == null || context.getRow() == null || context.getWriteSheetHolder() == null) {
            return;
        }
        Sheet sheet = context.getWriteSheetHolder().getSheet();
        if (sheet == null) {
            return;
        }
        SheetBounds bounds = sheetBoundsMap.computeIfAbsent(sheet, s -> new SheetBounds());
        int rowIdx = context.getRow().getRowNum();
        int lastCell = context.getRow().getLastCellNum() - 1;
        if (lastCell > bounds.maxColIndex) {
            bounds.maxColIndex = lastCell;
        }
        if (!Boolean.TRUE.equals(context.getHead())) {
            if (bounds.firstDataRow < 0 || rowIdx < bounds.firstDataRow) {
                bounds.firstDataRow = rowIdx;
            }
            if (rowIdx > bounds.lastDataRow) {
                bounds.lastDataRow = rowIdx;
            }
        } else if (rowIdx > bounds.lastHeadRow) {
            bounds.lastHeadRow = rowIdx;
        }
    }

    @Override
    public void afterSheetDispose(SheetWriteHandlerContext context) {
        if (context == null || context.getWriteSheetHolder() == null || context.getWriteSheetHolder().getSheet() == null) {
            return;
        }
        WriteSheetHolder sheetHolder = context.getWriteSheetHolder();
        Sheet sheet = sheetHolder.getSheet();
        SheetBounds bounds = sheetBoundsMap.remove(sheet);
        if (bounds == null) {
            return;
        }

        Map<String, Integer> fieldToCol = resolveRuntimeFieldColumns(sheetHolder);
        Map<Integer, SummaryAggregationType> effectiveFormulas = new LinkedHashMap<>(formulaByColumnIndex);
        for (Map.Entry<String, SummaryAggregationType> entry : formulaByFieldName.entrySet()) {
            Integer col = fieldToCol.get(entry.getKey());
            if (col != null && entry.getValue() != null) {
                effectiveFormulas.put(col, entry.getValue());
            }
        }
        Map<Integer, Object> effectiveStatics = new LinkedHashMap<>(staticValuesByColumnIndex);
        for (Map.Entry<String, Object> entry : staticValuesByFieldName.entrySet()) {
            Integer col = fieldToCol.get(entry.getKey());
            if (col != null) {
                effectiveStatics.put(col, entry.getValue());
            }
        }
        if (effectiveFormulas.isEmpty() && effectiveStatics.isEmpty()) {
            return;
        }

        int summaryRowIndex = (bounds.lastDataRow >= 0 ? bounds.lastDataRow : bounds.lastHeadRow) + 1;
        int totalCols = Math.max(bounds.maxColIndex, labelColumnIndex);
        for (Integer col : effectiveFormulas.keySet()) {
            totalCols = Math.max(totalCols, col);
        }
        for (Integer col : effectiveStatics.keySet()) {
            totalCols = Math.max(totalCols, col);
        }

        Workbook workbook = sheet.getWorkbook();
        CellStyle summaryStyle = createSummaryStyle(workbook);
        Row summaryRow = sheet.createRow(summaryRowIndex);

        for (int col = 0; col <= totalCols; col++) {
            Cell cell = summaryRow.createCell(col);
            cell.setCellStyle(summaryStyle);
        }

        // 1. 写入首列汇总标签（如未被数据列显式覆盖）
        if (!effectiveFormulas.containsKey(labelColumnIndex) && !effectiveStatics.containsKey(labelColumnIndex)) {
            summaryRow.getCell(labelColumnIndex).setCellValue(label);
        }

        // 2. 写入公式汇总单元格（无数据行时回退 0，避免生成非法区间公式）
        boolean wroteFormula = false;
        for (Map.Entry<Integer, SummaryAggregationType> entry : effectiveFormulas.entrySet()) {
            int col = entry.getKey();
            SummaryAggregationType agg = entry.getValue();
            if (col < 0 || agg == null) {
                continue;
            }
            Cell cell = summaryRow.getCell(col);
            if (bounds.firstDataRow >= 0 && bounds.lastDataRow >= bounds.firstDataRow) {
                String colLetter = CellReference.convertNumToColString(col);
                String formula = agg.getExcelFunction() + "("
                        + colLetter + (bounds.firstDataRow + 1)
                        + ":"
                        + colLetter + (bounds.lastDataRow + 1) + ")";
                cell.setCellFormula(formula);
                wroteFormula = true;
            } else {
                cell.setCellValue(0d);
            }
        }
        if (wroteFormula) {
            workbook.setForceFormulaRecalculation(true);
        }

        // 3. 写入静态汇总值单元格
        boolean formulaProtect = ExcelUtil.getSecurityProperties().isFormulaProtection();
        boolean includePipe = ExcelUtil.getSecurityProperties().isFormulaProtectionPipeChar();
        for (Map.Entry<Integer, Object> entry : effectiveStatics.entrySet()) {
            int col = entry.getKey();
            if (col < 0) {
                continue;
            }
            Cell cell = summaryRow.getCell(col);
            Object val = entry.getValue();
            if (val == null) {
                cell.setCellValue("");
            } else if (val instanceof BigDecimal bd) {
                cell.setCellValue(bd.doubleValue());
            } else if (val instanceof Number num) {
                cell.setCellValue(num.doubleValue());
            } else if (val instanceof Boolean bool) {
                cell.setCellValue(bool);
            } else {
                String text = String.valueOf(val);
                cell.setCellValue(formulaProtect ? ExcelSecurityUtil.escapeFormulaLeading(text, includePipe) : text);
            }
        }
    }

    private static Map<String, Integer> resolveRuntimeFieldColumns(WriteSheetHolder sheetHolder) {
        if (sheetHolder.getExcelWriteHeadProperty() == null
                || sheetHolder.getExcelWriteHeadProperty().getHeadMap() == null) {
            return Collections.emptyMap();
        }
        Map<String, Integer> result = new HashMap<>();
        for (Map.Entry<Integer, Head> entry : sheetHolder.getExcelWriteHeadProperty().getHeadMap().entrySet()) {
            if (entry.getValue() != null && entry.getValue().getFieldName() != null) {
                result.put(entry.getValue().getFieldName(), entry.getKey());
            }
        }
        return result;
    }

    private static CellStyle createSummaryStyle(Workbook workbook) {
        CellStyle style = workbook.createCellStyle();
        style.setVerticalAlignment(VerticalAlignment.CENTER);
        style.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        style.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        style.setBorderTop(BorderStyle.MEDIUM);
        style.setBorderBottom(BorderStyle.THIN);
        style.setBorderLeft(BorderStyle.THIN);
        style.setBorderRight(BorderStyle.THIN);

        Font font = workbook.createFont();
        font.setBold(true);
        font.setFontHeightInPoints((short) 10);
        style.setFont(font);
        return style;
    }

    private static final class SheetBounds {
        int lastHeadRow = 0;
        int firstDataRow = -1;
        int lastDataRow = -1;
        int maxColIndex = -1;
    }
}
