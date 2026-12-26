package io.github.atengk.boot.excel.handler;

import io.github.atengk.boot.core.util.SpringUtil;
import io.github.atengk.boot.excel.annotation.DropdownProvider;
import io.github.atengk.boot.excel.annotation.ExcelDropdown;
import io.github.atengk.boot.excel.annotation.ExcelEnum;
import io.github.atengk.boot.excel.converter.EnumMappingCache;
import io.github.atengk.boot.excel.util.ExcelColumnMetadataResolver;
import org.apache.fesod.sheet.event.NotRepeatExecutor;
import org.apache.fesod.sheet.metadata.Head;
import org.apache.fesod.sheet.write.handler.SheetWriteHandler;
import org.apache.fesod.sheet.write.handler.context.SheetWriteHandlerContext;
import org.apache.fesod.sheet.write.metadata.holder.WriteSheetHolder;
import org.apache.poi.hssf.usermodel.HSSFSheet;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Field;
import java.util.*;

/**
 * 模板下拉数据约束写入处理器
 * <p>
 * 拦截工作表创建后阶段（{@link #afterSheetCreate}），根据实体字段上的 {@link ExcelDropdown} 注解，
 * 自动向目标列注册 Apache POI 的 {@link DataValidation} 原生下拉列表：
 * <ul>
 *     <li>动态感知运行期列投影（{@code includeColumns} / {@code excludeColumns}），按实际字段名精确对齐投影后的物理列索引；</li>
 *     <li>支持静态数组、动态 {@link DropdownProvider}（Spring Bean 优先）、以及直接从 {@link ExcelDropdown#enumClass()} 或字段关联 {@link ExcelEnum}/枚举类型自动派生选项；</li>
 *     <li>兼容多级表头自动顺延起始行与 {@code .xls}（HSSF）下拉箭头反向语义；</li>
 *     <li>超长序列（> 200 字符或含逗号）自动切换隐藏字典工作表与命名区域引用，突破 Excel 255 字符上限。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class DropdownSheetWriteHandler implements SheetWriteHandler, NotRepeatExecutor {

    private static final Logger log = LoggerFactory.getLogger(DropdownSheetWriteHandler.class);

    /**
     * 隐藏字典工作表名称
     */
    public static final String HIDDEN_DICT_SHEET_NAME = "_ateng_dropdown_dict";

    /**
     * 内联序列长度安全上限（低于 Excel 255 字符硬限制预留引号与分隔符余量）
     */
    private static final int INLINE_LIST_LENGTH_LIMIT = 200;

    private static final ClassValue<DropdownClassMeta> DROPDOWN_META_CACHE = new ClassValue<>() {
        @Override
        protected DropdownClassMeta computeValue(Class<?> type) {
            ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta = ExcelColumnMetadataResolver.resolve(type);
            List<DropdownMeta> list = new ArrayList<>();
            for (ExcelColumnMetadataResolver.ColumnMetadata col : entityMeta.columns()) {
                Field field = col.field();
                ExcelDropdown dropdown = field.getAnnotation(ExcelDropdown.class);
                if (dropdown != null) {
                    Class<?> resolvedEnum = resolveDropdownEnumClass(dropdown, field);
                    ExcelEnum excelEnum = field.getAnnotation(ExcelEnum.class);
                    list.add(new DropdownMeta(
                            col.fieldName(),
                            col.columnIndex(),
                            dropdown.firstRow(),
                            dropdown.lastRow(),
                            dropdown.value(),
                            dropdown.source(),
                            resolvedEnum,
                            excelEnum
                    ));
                }
            }
            return new DropdownClassMeta(entityMeta.maxHeadDepth(), Collections.unmodifiableList(list));
        }
    };

    private final Class<?> targetClass;

    public DropdownSheetWriteHandler(Class<?> targetClass) {
        this.targetClass = targetClass;
    }

    @Override
    public String uniqueValue() {
        return "AtengDropdownSheetWriteHandler:" + (targetClass != null ? targetClass.getName() : "null");
    }

    /**
     * 判断目标实体类是否存在 {@link ExcelDropdown} 注解字段
     *
     * @param clazz 目标实体类
     * @return 存在有效下拉注解返回 true
     */
    public static boolean hasDropdown(Class<?> clazz) {
        return clazz != null && !DROPDOWN_META_CACHE.get(clazz).metas().isEmpty();
    }

    @Override
    public void afterSheetCreate(SheetWriteHandlerContext context) {
        if (targetClass == null || context == null || context.getWriteSheetHolder() == null) {
            return;
        }

        WriteSheetHolder sheetHolder = context.getWriteSheetHolder();
        Sheet sheet = sheetHolder.getSheet();
        if (sheet == null) {
            return;
        }

        DropdownClassMeta classMeta = DROPDOWN_META_CACHE.get(targetClass);
        if (classMeta.metas().isEmpty()) {
            return;
        }

        // 解析运行期实际列投影映射 (fieldName -> projectedColumnIndex)，兼容 include/exclude 列裁剪与重排
        Map<String, Integer> runtimeFieldColumns = resolveRuntimeFieldColumns(sheetHolder);
        int runtimeHeadRows = resolveHeadRowDepth(sheetHolder, classMeta.maxHeadDepth());

        Workbook workbook = (context.getWriteWorkbookHolder() != null && context.getWriteWorkbookHolder().getWorkbook() != null)
                ? context.getWriteWorkbookHolder().getWorkbook()
                : sheet.getWorkbook();
        DataValidationHelper helper = sheet.getDataValidationHelper();
        boolean isHssf = sheet instanceof HSSFSheet;

        for (DropdownMeta meta : classMeta.metas()) {
            Integer targetCol = resolveTargetColumnIndex(meta, runtimeFieldColumns);
            if (targetCol == null || targetCol < 0) {
                continue;
            }

            String[] options = meta.resolveOptions();
            if (options == null || options.length == 0) {
                continue;
            }

            int effectiveFirstRow = (meta.firstRow() <= 1 && runtimeHeadRows > 1)
                    ? runtimeHeadRows
                    : Math.max(0, meta.firstRow());
            int effectiveLastRow = Math.max(effectiveFirstRow, meta.lastRow());

            CellRangeAddressList addressList = new CellRangeAddressList(
                    effectiveFirstRow, effectiveLastRow, targetCol, targetCol
            );

            DataValidationConstraint constraint;
            if (workbook != null && requiresHiddenDictionarySheet(options)) {
                constraint = createHiddenDictionaryConstraint(workbook, sheet, helper, targetCol, options);
            } else {
                constraint = helper.createExplicitListConstraint(options);
            }

            DataValidation validation = helper.createValidation(constraint, addressList);
            // XSSF/SXSSF 中 setSuppressDropDownArrow(true) 显示下拉箭头；HSSF (.xls) 语义相反，需设为 false 才显示箭头
            validation.setSuppressDropDownArrow(!isHssf);
            validation.setShowErrorBox(true);
            validation.createErrorBox("输入不合法", "请从下拉列表中选择有效选项");

            sheet.addValidationData(validation);
        }
    }

    private static Map<String, Integer> resolveRuntimeFieldColumns(WriteSheetHolder sheetHolder) {
        if (sheetHolder.getExcelWriteHeadProperty() == null
                || sheetHolder.getExcelWriteHeadProperty().getHeadMap() == null
                || sheetHolder.getExcelWriteHeadProperty().getHeadMap().isEmpty()) {
            return Collections.emptyMap();
        }
        Map<Integer, Head> headMap = sheetHolder.getExcelWriteHeadProperty().getHeadMap();
        Map<String, Integer> fieldToCol = new HashMap<>(headMap.size() * 2);
        for (Map.Entry<Integer, Head> entry : headMap.entrySet()) {
            Head head = entry.getValue();
            if (head != null && head.getFieldName() != null) {
                fieldToCol.put(head.getFieldName(), entry.getKey());
            }
        }
        return fieldToCol;
    }

    private static int resolveHeadRowDepth(WriteSheetHolder sheetHolder, int fallbackDepth) {
        if (sheetHolder.getExcelWriteHeadProperty() != null) {
            int depth = sheetHolder.getExcelWriteHeadProperty().getHeadRowNumber();
            if (depth > 0) {
                return depth;
            }
        }
        return Math.max(1, fallbackDepth);
    }

    private static Integer resolveTargetColumnIndex(DropdownMeta meta, Map<String, Integer> runtimeFieldColumns) {
        if (!runtimeFieldColumns.isEmpty()) {
            // 运行期已裁剪该列时返回 null 跳过注册，避免污染相邻列
            return runtimeFieldColumns.get(meta.fieldName());
        }
        return meta.declaredColumnIndex();
    }

    private static Class<?> resolveDropdownEnumClass(ExcelDropdown dropdown, Field field) {
        if (dropdown.enumClass() != null && dropdown.enumClass() != ExcelEnum.VoidEnum.class) {
            return dropdown.enumClass();
        }
        return EnumMappingCache.resolveEnumClass(field);
    }

    private static boolean requiresHiddenDictionarySheet(String[] options) {
        int totalLength = 0;
        for (int i = 0; i < options.length; i++) {
            String opt = options[i] != null ? options[i] : "";
            if (opt.indexOf(',') >= 0) {
                return true;
            }
            totalLength += opt.length() + (i > 0 ? 1 : 0);
            if (totalLength > INLINE_LIST_LENGTH_LIMIT) {
                return true;
            }
        }
        return false;
    }

    private static DataValidationConstraint createHiddenDictionaryConstraint(Workbook workbook,
                                                                           Sheet targetSheet,
                                                                           DataValidationHelper helper,
                                                                           int columnIndex,
                                                                           String[] options) {
        Sheet dictSheet = workbook.getSheet(HIDDEN_DICT_SHEET_NAME);
        if (dictSheet == null) {
            dictSheet = workbook.createSheet(HIDDEN_DICT_SHEET_NAME);
        }
        int dictIndex = workbook.getSheetIndex(dictSheet);
        workbook.setSheetHidden(dictIndex, true);

        // 在字典表 Column A 单调追加非重叠行区，兼容 SXSSFWorkbook 流式窗口不回写已刷盘行
        int lastRowNum = dictSheet.getLastRowNum();
        int startRow = (lastRowNum < 0 || (dictSheet.getPhysicalNumberOfRows() == 0 && lastRowNum == 0)) ? 0 : lastRowNum + 1;

        for (int i = 0; i < options.length; i++) {
            Row row = dictSheet.createRow(startRow + i);
            Cell cell = row.createCell(0);
            cell.setCellValue(options[i] != null ? options[i] : "");
        }

        int firstExcelRow = startRow + 1;
        int lastExcelRow = startRow + options.length;
        String refersTo = "'" + HIDDEN_DICT_SHEET_NAME + "'!$A$" + firstExcelRow + ":$A$" + lastExcelRow;

        int sheetIdx = Math.max(0, workbook.getSheetIndex(targetSheet));
        String baseName = "_ateng_dd_s" + sheetIdx + "_c" + columnIndex + "_r" + firstExcelRow;
        String uniqueName = baseName;
        int suffix = 1;
        while (workbook.getName(uniqueName) != null) {
            uniqueName = baseName + "_" + (suffix++);
        }

        Name namedRange = workbook.createName();
        namedRange.setNameName(uniqueName);
        namedRange.setRefersToFormula(refersTo);

        return helper.createFormulaListConstraint(uniqueName);
    }

    private record DropdownClassMeta(int maxHeadDepth, List<DropdownMeta> metas) {
    }

    private record DropdownMeta(
            String fieldName,
            int declaredColumnIndex,
            int firstRow,
            int lastRow,
            String[] staticOptions,
            Class<? extends DropdownProvider> providerClass,
            Class<?> enumClass,
            ExcelEnum excelEnum
    ) {
        public String[] resolveOptions() {
            if (staticOptions != null && staticOptions.length > 0) {
                return staticOptions;
            }
            if (providerClass != null && !DropdownProvider.Default.class.equals(providerClass)) {
                DropdownProvider provider = resolveProviderBeanOrNew(providerClass);
                if (provider != null) {
                    return provider.getOptions();
                }
            }
            if (enumClass != null && enumClass.isEnum()) {
                return EnumMappingCache.getDisplayLabels(enumClass, excelEnum);
            }
            return new String[0];
        }

        private static DropdownProvider resolveProviderBeanOrNew(Class<? extends DropdownProvider> providerClass) {
            if (SpringUtil.isInitialized()) {
                try {
                    DropdownProvider bean = SpringUtil.getBean(providerClass);
                    if (bean != null) {
                        return bean;
                    }
                } catch (Exception ex) {
                    log.debug("未在 Spring 容器中找到 DropdownProvider Bean [{}], 回退无参构造反射: {}",
                            providerClass.getName(), ex.getMessage());
                }
            }
            try {
                return providerClass.getDeclaredConstructor().newInstance();
            } catch (Exception ex) {
                log.warn("无法实例化 DropdownProvider: {}, 原因: {}", providerClass.getName(), ex.getMessage());
                return null;
            }
        }
    }
}
