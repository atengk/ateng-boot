package io.github.atengk.boot.excel.handler;

import io.github.atengk.boot.excel.annotation.ExcelFormulaAllowed;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.properties.ExcelSecurityProperties;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.enums.CellDataTypeEnum;
import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.metadata.data.WriteCellData;
import org.apache.fesod.sheet.metadata.property.ExcelContentProperty;
import org.apache.fesod.sheet.write.handler.CellWriteHandler;
import org.apache.fesod.sheet.write.handler.context.CellWriteHandlerContext;

import java.lang.reflect.Field;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Excel 公式注入安全防御写入拦截处理器
 * <p>
 * 在单元格数据转换完成事件（{@link #afterCellDataConverted}）中（显式 {@link #order()} = {@code 20000}，
 * 晚于脱敏处理器 {@code 10000}、早于样式落盘处理器 {@code 50000}），自动识别潜在公式注入字符
 * （{@code =}, {@code +}, {@code -}, {@code @}, {@code \t}, {@code \r}, {@code \n}、前导空白+触发符及可选 {@code |}），
 * 默认在写出阶段前置单引号 {@code '} 转译为普通静态文本（CWE-1236 防御）。
 * 对标注有 {@link ExcelFormulaAllowed} 且属性为 true 的字段进行白名单豁免，保持实体数据内存真明文。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
public class FormulaProtectionCellWriteHandler implements CellWriteHandler, NotRepeatExecutor {

    private static final ClassValue<Set<Field>> FORMULA_ALLOWED_CACHE = new ClassValue<>() {
        @Override
        protected Set<Field> computeValue(Class<?> type) {
            Set<Field> allowed = new HashSet<>();
            Class<?> current = type;
            while (current != null && current != Object.class) {
                for (Field field : current.getDeclaredFields()) {
                    ExcelFormulaAllowed annotation = field.getAnnotation(ExcelFormulaAllowed.class);
                    if (annotation != null && annotation.value()) {
                        allowed.add(field);
                    }
                }
                current = current.getSuperclass();
            }
            return Collections.unmodifiableSet(allowed);
        }
    };

    @Override
    public int order() {
        return 20000;
    }

    @Override
    public String uniqueValue() {
        return "AtengFormulaProtectionCellWriteHandler";
    }

    /**
     * 判断指定字段是否标注了 {@link ExcelFormulaAllowed} 白名单豁免
     *
     * @param field 目标字段
     * @return 允许输出原始公式返回 true
     */
    public static boolean isFormulaAllowed(Field field) {
        if (field == null) {
            return false;
        }
        return FORMULA_ALLOWED_CACHE.get(field.getDeclaringClass()).contains(field);
    }

    @Override
    public void afterCellDataConverted(CellWriteHandlerContext context) {
        // 1. 过滤表头单元格与无效上下文
        if (context == null || Boolean.TRUE.equals(context.getHead())) {
            return;
        }

        // 2. 检查全局配置开关是否开启公式防护
        ExcelSecurityProperties security = ExcelUtil.getSecurityProperties();
        if (security == null || !security.isFormulaProtection()) {
            return;
        }
        boolean includePipe = security.isFormulaProtectionPipeChar();

        // 3. 检查字段是否标注了 @ExcelFormulaAllowed 白名单豁免
        ExcelContentProperty contentProperty = context.getExcelContentProperty();
        if (contentProperty != null && isFormulaAllowed(contentProperty.getField())) {
            return;
        }

        // 4. 提取写出单元格数据
        WriteCellData<?> cellData = context.getFirstCellData();
        if (cellData == null) {
            return;
        }

        // 5. 对 String 类型且符合公式特征的文本执行前置单引号转译
        if (cellData.getType() == CellDataTypeEnum.STRING) {
            String rawValue = cellData.getStringValue();
            if (rawValue != null && ExcelSecurityUtil.isFormulaLeading(rawValue, includePipe)
                    && !ExcelSecurityUtil.isAlreadyEscaped(rawValue, includePipe)) {
                cellData.setStringValue(ExcelSecurityUtil.escapeFormulaLeading(rawValue, includePipe));
                ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("formula");
            }
        } else if (cellData.getType() == null && context.getOriginalValue() instanceof String strVal) {
            if (ExcelSecurityUtil.isFormulaLeading(strVal, includePipe)
                    && !ExcelSecurityUtil.isAlreadyEscaped(strVal, includePipe)) {
                cellData.setType(CellDataTypeEnum.STRING);
                cellData.setStringValue(ExcelSecurityUtil.escapeFormulaLeading(strVal, includePipe));
                ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("formula");
            }
        }
    }
}
