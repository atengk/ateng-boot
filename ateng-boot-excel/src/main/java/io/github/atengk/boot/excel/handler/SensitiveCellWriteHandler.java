package io.github.atengk.boot.excel.handler;

import io.github.atengk.boot.core.enums.SensitiveType;
import io.github.atengk.boot.excel.annotation.ExcelSensitive;
import org.apache.fesod.sheet.enums.CellDataTypeEnum;
import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.metadata.data.WriteCellData;
import org.apache.fesod.sheet.metadata.property.ExcelContentProperty;
import org.apache.fesod.sheet.write.handler.CellWriteHandler;
import org.apache.fesod.sheet.write.handler.context.CellWriteHandlerContext;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * 敏感数据单元格写出拦截处理器
 * <p>
 * 拦截单元格数据转换完成事件（{@link #afterCellDataConverted}），
 * 自动识别字段上的 {@link ExcelSensitive} 或 Core {@code @FieldSensitive} 注解并在写出阶段动态掩码。
 * 显式声明 {@link #order()} = {@code 10000}，确保早于 {@link FormulaProtectionCellWriteHandler}（{@code 20000}）执行，
 * 使脱敏后的字符串同样受公式注入防线保护；源 Java 实体对象始终保持 100% 真实明文。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class SensitiveCellWriteHandler implements CellWriteHandler, NotRepeatExecutor {

    private static final ClassValue<Map<Field, SensitiveRule>> RULE_CACHE = new ClassValue<>() {
        @Override
        protected Map<Field, SensitiveRule> computeValue(Class<?> type) {
            Map<Field, SensitiveRule> map = new HashMap<>();
            Class<?> current = type;
            while (current != null && current != Object.class) {
                for (Field field : current.getDeclaredFields()) {
                    SensitiveRule rule = resolveRule(field);
                    if (rule != null) {
                        map.put(field, rule);
                    }
                }
                current = current.getSuperclass();
            }
            return Collections.unmodifiableMap(map);
        }
    };

    @Override
    public int order() {
        return 10000;
    }

    @Override
    public String uniqueValue() {
        return "AtengSensitiveCellWriteHandler";
    }

    @Override
    public void afterCellDataConverted(CellWriteHandlerContext context) {
        // 1. 过滤表头单元格，仅对数据单元格执行脱敏
        if (context == null || Boolean.TRUE.equals(context.getHead())) {
            return;
        }

        // 2. 提取当前单元格对应的 Java 字段与脱敏注解（ClassValue 无锁缓存）
        ExcelContentProperty contentProperty = context.getExcelContentProperty();
        if (contentProperty == null || contentProperty.getField() == null) {
            return;
        }

        Field field = contentProperty.getField();
        SensitiveRule rule = RULE_CACHE.get(field.getDeclaringClass()).get(field);
        if (rule == null) {
            return;
        }

        // 3. 提取单元格文本数据
        WriteCellData<?> cellData = context.getFirstCellData();
        if (cellData == null) {
            return;
        }

        String rawValue = cellData.getStringValue();
        if (rawValue == null && cellData.getNumberValue() != null) {
            rawValue = cellData.getNumberValue().toPlainString();
        }
        if (rawValue == null && context.getOriginalValue() != null) {
            rawValue = String.valueOf(context.getOriginalValue());
        }
        if (rawValue == null || rawValue.isEmpty()) {
            return;
        }

        // 4. 执行动态脱敏掩码转换，并清理原数值/日期/布尔残留字段确保统一按 STRING 写出
        String maskedValue = applyMask(field, rawValue);
        cellData.setType(CellDataTypeEnum.STRING);
        cellData.setStringValue(maskedValue);
        cellData.setNumberValue(null);
        cellData.setBooleanValue(null);
        cellData.setDateValue(null);
    }

    /**
     * 对指定字段的原始明文执行与 Excel 单元格一致的脱敏规则（供 CSV 流式导出同源复用）
     *
     * @param field    目标字段
     * @param rawValue 原始明文
     * @return 脱敏后的文本；未标注脱敏注解或入参为空时原样返回
     */
    public static String applyMask(Field field, String rawValue) {
        if (field == null || rawValue == null || rawValue.isEmpty()) {
            return rawValue;
        }
        SensitiveRule rule = RULE_CACHE.get(field.getDeclaringClass()).get(field);
        if (rule == null) {
            return rawValue;
        }
        return rule.type().mask(
                rawValue,
                rule.startInclude(),
                rule.endExclude(),
                rule.keepHead(),
                rule.keepTail(),
                rule.maskChar()
        );
    }

    private static SensitiveRule resolveRule(Field field) {
        // 1. 优先提取 ExcelSensitive 注解
        ExcelSensitive excelSensitive = field.getAnnotation(ExcelSensitive.class);
        if (excelSensitive != null) {
            SensitiveType targetType = excelSensitive.type();
            if (targetType == SensitiveType.CUSTOM && excelSensitive.value() != SensitiveType.CUSTOM) {
                targetType = excelSensitive.value();
            }
            if (targetType == SensitiveType.CUSTOM && (excelSensitive.keepHead() > 0 || excelSensitive.keepTail() > 0)) {
                targetType = SensitiveType.KEEP_HEAD_TAIL;
            }
            return new SensitiveRule(
                    targetType,
                    excelSensitive.startInclude(),
                    excelSensitive.endExclude(),
                    excelSensitive.keepHead(),
                    excelSensitive.keepTail(),
                    excelSensitive.maskChar()
            );
        }

        // 2. 回退提取 Core 模块通用的 FieldSensitive 注解
        io.github.atengk.boot.core.annotation.FieldSensitive fieldSensitive =
                field.getAnnotation(io.github.atengk.boot.core.annotation.FieldSensitive.class);
        if (fieldSensitive != null) {
            SensitiveType targetType = fieldSensitive.value();
            if (targetType == SensitiveType.CUSTOM && (fieldSensitive.keepHead() > 0 || fieldSensitive.keepTail() > 0)) {
                targetType = SensitiveType.KEEP_HEAD_TAIL;
            }
            return new SensitiveRule(
                    targetType,
                    fieldSensitive.startInclude(),
                    fieldSensitive.endExclude(),
                    fieldSensitive.keepHead(),
                    fieldSensitive.keepTail(),
                    fieldSensitive.maskChar()
            );
        }

        return null;
    }

    private record SensitiveRule(
            SensitiveType type,
            int startInclude,
            int endExclude,
            int keepHead,
            int keepTail,
            char maskChar
    ) {
    }
}
