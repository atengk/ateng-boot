package io.github.atengk.boot.excel.streaming;

import io.github.atengk.boot.excel.annotation.ExcelTheme;
import io.github.atengk.boot.excel.converter.EnumMappingCache;
import io.github.atengk.boot.excel.converter.ExcelEnumConverter;
import io.github.atengk.boot.excel.enums.ExcelThemeEnum;
import io.github.atengk.boot.excel.handler.ExcelThemeWriteHandler;
import io.github.atengk.boot.excel.handler.SmartAutoColumnWidthWriteHandler;
import io.github.atengk.boot.excel.properties.ExcelStyleProperties;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.enums.CellDataTypeEnum;
import org.apache.fesod.sheet.metadata.AbstractParameterBuilder;
import org.apache.fesod.sheet.write.builder.ExcelWriterSheetBuilder;

import java.util.Set;

/**
 * 流式写入模板包内公共样式解析与枚举转换器装配辅助类
 * <p>
 * 消除 {@link StreamingPageExportTemplate} 与 {@link StreamingFailSplitWriter} 之间的主题样式解析及枚举注册重复逻辑。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
final class StreamingWriteSupport {

    record StyleOptions(
            boolean styleDisabled,
            ExcelThemeEnum theme,
            Boolean zebraStripe,
            Boolean autoColumnWidth,
            Integer minColumnWidth,
            Integer maxColumnWidth,
            String fontName) {}

    private StreamingWriteSupport() {
    }

    static void applyStyle(ExcelWriterSheetBuilder sheetBuilder, Class<?> targetClass, StyleOptions options) {
        if (options == null || options.styleDisabled() || sheetBuilder == null) {
            return;
        }

        ExcelStyleProperties styleProps = ExcelUtil.getStyleProperties();
        ExcelTheme annotation = (targetClass != null) ? targetClass.getAnnotation(ExcelTheme.class) : null;

        if (annotation != null && !annotation.enabled() && options.theme() == null) {
            return;
        }
        if (annotation == null && !styleProps.isEnabled() && options.theme() == null) {
            return;
        }

        ExcelThemeEnum finalTheme;
        if (options.theme() != null) {
            finalTheme = options.theme();
        } else if (annotation != null) {
            if (!annotation.value().isBlank()) {
                finalTheme = ExcelThemeEnum.fromName(annotation.value());
            } else {
                finalTheme = annotation.theme();
            }
        } else {
            finalTheme = ExcelThemeEnum.fromName(styleProps.getTheme());
        }

        boolean finalZebra;
        if (options.zebraStripe() != null) {
            finalZebra = options.zebraStripe();
        } else if (annotation != null) {
            finalZebra = annotation.zebraStripe();
        } else {
            finalZebra = styleProps.isZebraStripe();
        }

        String finalFont;
        if (options.fontName() != null && !options.fontName().isBlank()) {
            finalFont = options.fontName();
        } else if (annotation != null && !annotation.fontName().isBlank()) {
            finalFont = annotation.fontName();
        } else {
            finalFont = styleProps.getFontName();
        }

        sheetBuilder.registerWriteHandler(new ExcelThemeWriteHandler(finalTheme, finalZebra, finalFont));

        boolean finalAutoWidth;
        if (options.autoColumnWidth() != null) {
            finalAutoWidth = options.autoColumnWidth();
        } else if (annotation != null) {
            finalAutoWidth = annotation.autoColumnWidth();
        } else {
            finalAutoWidth = styleProps.isAutoColumnWidth();
        }

        if (finalAutoWidth) {
            int finalMin = (options.minColumnWidth() != null) ? options.minColumnWidth()
                    : ((annotation != null && annotation.minColumnWidth() > 0) ? annotation.minColumnWidth() : styleProps.getMinColumnWidth());
            int finalMax = (options.maxColumnWidth() != null) ? options.maxColumnWidth()
                    : ((annotation != null && annotation.maxColumnWidth() > 0) ? annotation.maxColumnWidth() : styleProps.getMaxColumnWidth());
            int padding = (styleProps.getPaddingColumnWidth() > 0) ? styleProps.getPaddingColumnWidth() : SmartAutoColumnWidthWriteHandler.DEFAULT_PADDING;
            sheetBuilder.registerWriteHandler(new SmartAutoColumnWidthWriteHandler(finalMin, finalMax, padding));
        }
    }

    static void registerEnumConverters(AbstractParameterBuilder<?, ?> builder, Class<?> targetClass) {
        if (builder == null || targetClass == null) {
            return;
        }
        Set<Class<?>> enumClasses = EnumMappingCache.getEntityEnumClasses(targetClass);
        for (Class<?> enumClass : enumClasses) {
            builder.registerConverter(new ExcelEnumConverter(enumClass, null, null));
            builder.registerConverter(new ExcelEnumConverter(enumClass, null, CellDataTypeEnum.STRING));
        }
    }
}
