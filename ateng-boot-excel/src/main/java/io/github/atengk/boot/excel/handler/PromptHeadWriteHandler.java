package io.github.atengk.boot.excel.handler;

import io.github.atengk.boot.excel.annotation.ExcelPrompt;
import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.metadata.property.ExcelContentProperty;
import org.apache.fesod.sheet.write.handler.CellWriteHandler;
import org.apache.fesod.sheet.write.handler.context.CellWriteHandlerContext;
import org.apache.poi.ss.usermodel.*;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * 模板输入提示与表头批注写入处理器
 * <p>
 * 拦截表头单元格渲染事件，自动识别字段上的 {@link ExcelPrompt} 注解，
 * 仅在表头叶子行单元格嵌入悬浮批注（Comment），避免多级表头重复挂载批注引发 POI 异常；
 * 基于 {@link ClassValue} 缓存类字段注解映射，零 ClassLoader 泄漏。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class PromptHeadWriteHandler implements CellWriteHandler, NotRepeatExecutor {

    private static final String DEFAULT_COMMENT_AUTHOR = "系统规范";
    private static final int DEFAULT_COMMENT_WIDTH_COLS = 3;
    private static final int DEFAULT_COMMENT_HEIGHT_ROWS = 2;

    private static final ClassValue<Map<Field, ExcelPrompt>> PROMPT_CACHE = new ClassValue<>() {
        @Override
        protected Map<Field, ExcelPrompt> computeValue(Class<?> type) {
            Map<Field, ExcelPrompt> map = new HashMap<>();
            Class<?> current = type;
            while (current != null && current != Object.class) {
                for (Field field : current.getDeclaredFields()) {
                    ExcelPrompt prompt = field.getAnnotation(ExcelPrompt.class);
                    if (prompt != null) {
                        map.put(field, prompt);
                    }
                }
                current = current.getSuperclass();
            }
            return Collections.unmodifiableMap(map);
        }
    };

    @Override
    public String uniqueValue() {
        return "AtengPromptHeadWriteHandler";
    }

    @Override
    public void afterCellDispose(CellWriteHandlerContext context) {
        // 1. 仅对表头单元格执行处理
        if (context == null || !Boolean.TRUE.equals(context.getHead())) {
            return;
        }

        if (context.getWriteSheetHolder() == null) {
            return;
        }

        ExcelContentProperty contentProperty = context.getExcelContentProperty();
        if (contentProperty == null || contentProperty.getField() == null) {
            return;
        }

        Field field = contentProperty.getField();
        ExcelPrompt prompt = PROMPT_CACHE.get(field.getDeclaringClass()).get(field);
        if (prompt == null) {
            return;
        }

        Cell cell = context.getCell();
        Sheet sheet = context.getWriteSheetHolder().getSheet();
        if (cell == null || sheet == null) {
            return;
        }

        // 2. 多级表头场景仅在最后一行叶子表头挂载批注，避免父级合并表头重复挂批注冲突
        int headRowCount = resolveHeadRowCount(context);
        int relativeRowIndex = context.getRelativeRowIndex() != null ? context.getRelativeRowIndex() : cell.getRowIndex();
        if (headRowCount > 1 && relativeRowIndex < headRowCount - 1) {
            return;
        }

        // 若该单元格已存在批注先移除再重建，防御 POI 重复批注异常
        if (cell.getCellComment() != null) {
            cell.removeCellComment();
        }

        // 3. 表头嵌入悬浮批注（Comment）
        Workbook workbook = sheet.getWorkbook();
        CreationHelper factory = workbook.getCreationHelper();
        Drawing<?> drawing = sheet.getDrawingPatriarch() != null
                ? sheet.getDrawingPatriarch()
                : sheet.createDrawingPatriarch();

        int col = cell.getColumnIndex();
        int row = cell.getRowIndex();

        ClientAnchor anchor = factory.createClientAnchor();
        anchor.setCol1(col);
        anchor.setCol2(col + DEFAULT_COMMENT_WIDTH_COLS);
        anchor.setRow1(row);
        anchor.setRow2(row + DEFAULT_COMMENT_HEIGHT_ROWS);

        Comment comment = drawing.createCellComment(anchor);
        String commentText = (prompt.title() != null && !prompt.title().isBlank())
                ? "[" + prompt.title() + "]\n" + prompt.value()
                : prompt.value();
        comment.setString(factory.createRichTextString(commentText));
        comment.setAuthor(DEFAULT_COMMENT_AUTHOR);
        cell.setCellComment(comment);
    }

    private static int resolveHeadRowCount(CellWriteHandlerContext context) {
        if (context.getWriteSheetHolder() != null
                && context.getWriteSheetHolder().getExcelWriteHeadProperty() != null) {
            return Math.max(1, context.getWriteSheetHolder().getExcelWriteHeadProperty().getHeadRowNumber());
        }
        return 1;
    }
}
