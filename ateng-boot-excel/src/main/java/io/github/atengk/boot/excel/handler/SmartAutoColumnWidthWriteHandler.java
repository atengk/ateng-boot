package io.github.atengk.boot.excel.handler;

import org.apache.fesod.sheet.annotation.format.DateTimeFormat;
import org.apache.fesod.sheet.annotation.write.style.ColumnWidth;
import org.apache.fesod.sheet.enums.CellDataTypeEnum;
import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.metadata.Head;
import org.apache.fesod.sheet.metadata.data.WriteCellData;
import org.apache.fesod.sheet.write.metadata.holder.WriteSheetHolder;
import org.apache.fesod.sheet.write.style.column.AbstractColumnWidthStyleStrategy;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Sheet;
import org.springframework.util.CollectionUtils;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 智能自适应列宽处理器
 * <p>
 * 针对中文字符与英文字符进行精准加权计算（中文及全角字符计 2.0 字符宽，英文数字计 1.0 字符宽；多行换行文本按各段最大值测宽），
 * 尊重字段显式标注的 {@link ColumnWidth} 注解，按日期格式模板长度精准估算日期列宽，
 * 并内置安全内边距与 min/max 边界保护阈值，彻底避免短列表头截断与长数字显示为 {@code ###} 的问题。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
public class SmartAutoColumnWidthWriteHandler extends AbstractColumnWidthStyleStrategy implements NotRepeatExecutor {

    /**
     * 默认最小列宽（字符数）
     */
    public static final int DEFAULT_MIN_COLUMN_WIDTH = 12;

    /**
     * 默认最大列宽（字符数）
     */
    public static final int DEFAULT_MAX_COLUMN_WIDTH = 60;

    /**
     * 默认安全内边距（字符数）
     */
    public static final int DEFAULT_PADDING = 2;

    private static final int DEFAULT_DATE_WIDTH = 19;

    private final int minColumnWidth;
    private final int maxColumnWidth;
    private final int padding;

    /**
     * 按 Sheet 实例隔离的每列最大字符宽度缓存，彻底避免 sheetNo 为 null 时的跨 Sheet 冲突
     */
    private final Map<Sheet, Map<Integer, Integer>> sheetColumnWidthCache = new ConcurrentHashMap<>(8);

    public SmartAutoColumnWidthWriteHandler() {
        this(DEFAULT_MIN_COLUMN_WIDTH, DEFAULT_MAX_COLUMN_WIDTH, DEFAULT_PADDING);
    }

    public SmartAutoColumnWidthWriteHandler(int minColumnWidth, int maxColumnWidth) {
        this(minColumnWidth, maxColumnWidth, DEFAULT_PADDING);
    }

    public SmartAutoColumnWidthWriteHandler(int minColumnWidth, int maxColumnWidth, int padding) {
        this.minColumnWidth = Math.max(1, minColumnWidth);
        this.maxColumnWidth = Math.max(this.minColumnWidth, maxColumnWidth);
        this.padding = Math.max(0, padding);
    }

    @Override
    public String uniqueValue() {
        return "AtengSmartAutoColumnWidthWriteHandler";
    }

    @Override
    protected void setColumnWidth(WriteSheetHolder writeSheetHolder, List<WriteCellData<?>> cellDataList,
                                  Cell cell, Head head, Integer relativeRowIndex, Boolean isHead) {
        boolean needSetWidth = Boolean.TRUE.equals(isHead) || !CollectionUtils.isEmpty(cellDataList);
        if (!needSetWidth || cell == null || writeSheetHolder == null || writeSheetHolder.getSheet() == null) {
            return;
        }

        // 尊重实体字段显式声明的 @ColumnWidth，绝不强行覆写用户指定列宽
        if (hasExplicitColumnWidth(head)) {
            return;
        }

        Sheet sheet = writeSheetHolder.getSheet();
        Map<Integer, Integer> columnWidthMap = sheetColumnWidthCache.computeIfAbsent(sheet, k -> new ConcurrentHashMap<>(16));

        int calculatedWidth = computeDataWidth(cellDataList, cell, head, isHead);
        int finalWidth = Math.max(minColumnWidth, Math.min(calculatedWidth, maxColumnWidth));

        int colIndex = cell.getColumnIndex();
        Integer currentMaxWidth = columnWidthMap.get(colIndex);
        if (currentMaxWidth == null || finalWidth > currentMaxWidth) {
            columnWidthMap.put(colIndex, finalWidth);
            sheet.setColumnWidth(colIndex, finalWidth * 256);
        }
    }

    private static boolean hasExplicitColumnWidth(Head head) {
        if (head == null) {
            return false;
        }
        if (head.getColumnWidthProperty() != null && head.getColumnWidthProperty().getWidth() != null
                && head.getColumnWidthProperty().getWidth() >= 0) {
            return true;
        }
        Field field = head.getField();
        return field != null && field.isAnnotationPresent(ColumnWidth.class);
    }

    /**
     * 精确计算表头或单元格数据的可视宽度（字符数 + 安全内边距）
     */
    private int computeDataWidth(List<WriteCellData<?>> cellDataList, Cell cell, Head head, Boolean isHead) {
        if (Boolean.TRUE.equals(isHead)) {
            String headText = "";
            try {
                headText = (cell.getStringCellValue() != null) ? cell.getStringCellValue() : "";
            } catch (Exception ignored) {
            }
            return computeTextWidth(headText) + padding;
        }

        if (CollectionUtils.isEmpty(cellDataList)) {
            return minColumnWidth;
        }

        WriteCellData<?> cellData = cellDataList.get(0);
        if (cellData == null) {
            return minColumnWidth;
        }

        if (cellData.getFormulaData() != null && cellData.getFormulaData().getFormulaValue() != null) {
            return computeTextWidth(cellData.getFormulaData().getFormulaValue()) + padding;
        }
        CellDataTypeEnum type = cellData.getType();
        if (type == null) {
            return minColumnWidth;
        }

        return switch (type) {
            case STRING, DIRECT_STRING -> computeTextWidth(cellData.getStringValue()) + padding;
            case RICH_TEXT_STRING -> {
                String rich = cellData.getRichTextStringDataValue() != null
                        ? cellData.getRichTextStringDataValue().getTextString()
                        : "";
                yield computeTextWidth(rich) + padding;
            }
            case BOOLEAN -> computeTextWidth(cellData.getBooleanValue() != null ? cellData.getBooleanValue().toString() : "") + padding;
            case NUMBER -> computeTextWidth(cellData.getNumberValue() != null ? cellData.getNumberValue().toPlainString() : "") + padding;
            case DATE -> resolveDateWidth(head) + padding;
            default -> minColumnWidth;
        };
    }

    private static int resolveDateWidth(Head head) {
        if (head != null && head.getField() != null) {
            DateTimeFormat fmt = head.getField().getAnnotation(DateTimeFormat.class);
            if (fmt != null && fmt.value() != null && !fmt.value().isBlank()) {
                return Math.max(10, computeTextWidth(fmt.value()));
            }
        }
        return DEFAULT_DATE_WIDTH;
    }

    /**
     * 加权计算文本的可视字符宽度（支持多行换行文本取各段最大宽度）
     * 中文及全角字符计 2.0 字符宽，半角字符计 1.0 字符宽
     */
    public static int computeTextWidth(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        double maxLineWidth = 0.0;
        double currentLineWidth = 0.0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n') {
                if (currentLineWidth > maxLineWidth) {
                    maxLineWidth = currentLineWidth;
                }
                currentLineWidth = 0.0;
                continue;
            }
            if (c > 127) {
                currentLineWidth += 2.0;
            } else {
                currentLineWidth += 1.0;
            }
        }
        if (currentLineWidth > maxLineWidth) {
            maxLineWidth = currentLineWidth;
        }
        return (int) Math.ceil(maxLineWidth);
    }

    public int getMinColumnWidth() {
        return minColumnWidth;
    }

    public int getMaxColumnWidth() {
        return maxColumnWidth;
    }

    public int getPadding() {
        return padding;
    }
}
