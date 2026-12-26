package io.github.atengk.boot.excel.converter;

import io.github.atengk.boot.excel.annotation.ExcelDict;
import io.github.atengk.boot.excel.spi.DictProviderHolder;
import io.github.atengk.boot.excel.util.TypeConvertUtil;
import org.apache.fesod.sheet.converters.Converter;
import org.apache.fesod.sheet.enums.CellDataTypeEnum;
import org.apache.fesod.sheet.metadata.GlobalConfiguration;
import org.apache.fesod.sheet.metadata.data.ReadCellData;
import org.apache.fesod.sheet.metadata.data.WriteCellData;
import org.apache.fesod.sheet.metadata.property.ExcelContentProperty;

import java.lang.reflect.Field;

/**
 * 通用字典双向转义转换器
 * <p>
 * 配合 {@link ExcelDict} 注解与 {@code DictProvider} SPI，实现字典编码与中文标签的无缝互转。
 * 支持零配置自动装配以及 {@code @ExcelProperty(converter = ExcelDictConverter.class)} 显式配置，
 * 同时兼容文本（{@code STRING}）与数值（{@code NUMBER}）单元格读取。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class ExcelDictConverter implements Converter<Object> {

    private final CellDataTypeEnum boundExcelTypeKey;

    public ExcelDictConverter() {
        this(null);
    }

    public ExcelDictConverter(CellDataTypeEnum excelTypeKey) {
        this.boundExcelTypeKey = excelTypeKey;
    }

    @Override
    public Class<?> supportJavaTypeKey() {
        return Object.class;
    }

    @Override
    public CellDataTypeEnum supportExcelTypeKey() {
        return boundExcelTypeKey;
    }

    @Override
    public Object convertToJavaData(ReadCellData<?> cellData, ExcelContentProperty contentProperty, GlobalConfiguration globalConfiguration) {
        if (cellData == null) {
            return null;
        }
        String text = ExcelEnumConverter.extractCellText(cellData);
        if (text == null || text.trim().isEmpty()) {
            return null;
        }

        Field field = (contentProperty != null) ? contentProperty.getField() : null;
        if (field == null) {
            return text;
        }

        ExcelDict excelDict = field.getAnnotation(ExcelDict.class);
        String dictType = resolveDictType(excelDict);
        if (dictType.isEmpty()) {
            return TypeConvertUtil.convertStringToTargetType(text, field.getType());
        }

        return DictProviderHolder.toCode(dictType, text, field.getType(), excelDict.keepOriginalIfUnmapped());
    }

    @Override
    public WriteCellData<?> convertToExcelData(Object value, ExcelContentProperty contentProperty, GlobalConfiguration globalConfiguration) {
        if (value == null) {
            return new WriteCellData<>("");
        }

        Field field = (contentProperty != null) ? contentProperty.getField() : null;
        if (field == null) {
            return new WriteCellData<>(String.valueOf(value));
        }

        ExcelDict excelDict = field.getAnnotation(ExcelDict.class);
        String dictType = resolveDictType(excelDict);
        if (dictType.isEmpty()) {
            return new WriteCellData<>(String.valueOf(value));
        }

        String label = DictProviderHolder.toLabel(dictType, value, excelDict.keepOriginalIfUnmapped());
        return new WriteCellData<>(label != null ? label : "");
    }

    /**
     * 从 {@link ExcelDict} 注解解析有效字典类型编码
     *
     * @param excelDict 字典注解
     * @return 字典类型编码（未配置时返回空字符串）
     */
    public static String resolveDictType(ExcelDict excelDict) {
        if (excelDict == null) {
            return "";
        }
        if (!excelDict.value().isEmpty()) {
            return excelDict.value();
        }
        return excelDict.type() != null ? excelDict.type() : "";
    }
}
