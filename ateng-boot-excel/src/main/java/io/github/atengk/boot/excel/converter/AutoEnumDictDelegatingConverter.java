package io.github.atengk.boot.excel.converter;

import io.github.atengk.boot.excel.annotation.ExcelDict;
import io.github.atengk.boot.excel.annotation.ExcelEnum;
import io.github.atengk.boot.excel.annotation.ExcelImage;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.converters.Converter;
import org.apache.fesod.sheet.converters.ConverterKeyBuild;
import org.apache.fesod.sheet.converters.DefaultConverterLoader;
import org.apache.fesod.sheet.enums.CellDataTypeEnum;
import org.apache.fesod.sheet.metadata.GlobalConfiguration;
import org.apache.fesod.sheet.metadata.data.ReadCellData;
import org.apache.fesod.sheet.metadata.data.WriteCellData;
import org.apache.fesod.sheet.metadata.property.ExcelContentProperty;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * 零样板标量字段 {@link ExcelEnum} / {@link ExcelDict} 自动双向委托转换器
 * <p>
 * 仅在目标实体类确实包含标注了 {@link ExcelEnum} 或 {@link ExcelDict} 的基础标量字段
 * （{@code String} / {@code Integer} / {@code Long} / {@code Short} / {@code Byte}）时按需注册，
 * 彻底免除手工编写 {@code @ExcelProperty(converter = ExcelEnumConverter.class / ExcelDictConverter.class)} 的样板代码：
 * <ul>
 *     <li>标注了 {@link ExcelEnum} 的字段自动委托至 {@link ExcelEnumConverter}；</li>
 *     <li>标注了 {@link ExcelDict} 的字段自动委托至 {@link ExcelDictConverter}；</li>
 *     <li>标注了 {@link ExcelImage} 的 {@code String} 字段在写出时自动委托至 {@link SmartImageConverter}；</li>
 *     <li>其余普通同类字段 100% 透明委托至 Fesod 原生默认转换器（{@code String} 读取同时保留公式反转译防线），零行为变更。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class AutoEnumDictDelegatingConverter implements Converter<Object> {

    private static final ExcelEnumConverter ENUM_CONVERTER = new ExcelEnumConverter();
    private static final ExcelDictConverter DICT_CONVERTER = new ExcelDictConverter();
    private static final SmartImageConverter IMAGE_CONVERTER = new SmartImageConverter();

    private final Class<?> javaType;
    private final CellDataTypeEnum excelTypeKey;
    private final boolean readMode;

    /**
     * 构造按需自动委托转换器
     *
     * @param javaType     装箱后的基础标量 Java 类型
     * @param excelTypeKey 单元格类型 Key（写端传 {@code null}，读端传 {@code STRING} 或 {@code NUMBER}）
     * @param readMode     true 表示读端，false 表示写端
     */
    public AutoEnumDictDelegatingConverter(Class<?> javaType, CellDataTypeEnum excelTypeKey, boolean readMode) {
        this.javaType = javaType;
        this.excelTypeKey = excelTypeKey;
        this.readMode = readMode;
    }

    @Override
    public Class<?> supportJavaTypeKey() {
        return javaType;
    }

    @Override
    public CellDataTypeEnum supportExcelTypeKey() {
        return excelTypeKey;
    }

    @Override
    public Object convertToJavaData(ReadCellData<?> cellData,
                                    ExcelContentProperty contentProperty,
                                    GlobalConfiguration globalConfiguration) throws Exception {
        Field field = (contentProperty != null) ? contentProperty.getField() : null;
        if (field != null) {
            if (field.isAnnotationPresent(ExcelEnum.class)) {
                return ENUM_CONVERTER.convertToJavaData(cellData, contentProperty, globalConfiguration);
            }
            if (field.isAnnotationPresent(ExcelDict.class)) {
                return DICT_CONVERTER.convertToJavaData(cellData, contentProperty, globalConfiguration);
            }
        }
        // 非枚举/字典普通 String 字段：保持公式注入对称反转译语义
        if (javaType == String.class && excelTypeKey == CellDataTypeEnum.STRING) {
            if (cellData == null) {
                return null;
            }
            String value = cellData.getStringValue();
            if (value == null) {
                return null;
            }
            if (ExcelUtil.getSecurityProperties().isFormulaProtection()) {
                return ExcelSecurityUtil.unescapeFormulaLeading(
                        value, ExcelUtil.getSecurityProperties().isFormulaProtectionPipeChar());
            }
            return value;
        }
        // 透明委托至 Fesod 原生默认读转换器
        Map<ConverterKeyBuild.ConverterKey, Converter<?>> defaults = DefaultConverterLoader.loadAllConverter();
        Converter<?> fallback = defaults.get(ConverterKeyBuild.buildKey(javaType, cellData != null ? cellData.getType() : excelTypeKey));
        if (fallback != null) {
            return fallback.convertToJavaData(cellData, contentProperty, globalConfiguration);
        }
        return null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public WriteCellData<?> convertToExcelData(Object value,
                                               ExcelContentProperty contentProperty,
                                               GlobalConfiguration globalConfiguration) throws Exception {
        Field field = (contentProperty != null) ? contentProperty.getField() : null;
        if (field != null) {
            if (field.isAnnotationPresent(ExcelEnum.class)) {
                return ENUM_CONVERTER.convertToExcelData(value, contentProperty, globalConfiguration);
            }
            if (field.isAnnotationPresent(ExcelDict.class)) {
                return DICT_CONVERTER.convertToExcelData(value, contentProperty, globalConfiguration);
            }
            if (javaType == String.class && field.isAnnotationPresent(ExcelImage.class) && value instanceof String strVal) {
                return IMAGE_CONVERTER.convertToExcelData(strVal, contentProperty, globalConfiguration);
            }
        }
        // 透明委托至 Fesod 原生默认写转换器
        Map<ConverterKeyBuild.ConverterKey, Converter<?>> defaults = DefaultConverterLoader.loadDefaultWriteConverter();
        Converter<Object> fallback = (Converter<Object>) defaults.get(ConverterKeyBuild.buildKey(javaType, excelTypeKey));
        if (fallback != null) {
            return fallback.convertToExcelData(value, contentProperty, globalConfiguration);
        }
        return value != null ? new WriteCellData<>(String.valueOf(value)) : new WriteCellData<>(CellDataTypeEnum.EMPTY);
    }

    public boolean isReadMode() {
        return readMode;
    }
}
