package io.github.atengk.boot.excel.builder;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.excel.annotation.ExcelTheme;
import io.github.atengk.boot.excel.enums.ExcelThemeEnum;
import io.github.atengk.boot.excel.enums.SummaryAggregationType;
import io.github.atengk.boot.excel.converter.SmartImageConverter;
import io.github.atengk.boot.excel.handler.AutoFilterSheetWriteHandler;
import io.github.atengk.boot.excel.handler.ColumnLockSheetWriteHandler;
import io.github.atengk.boot.excel.handler.DropdownSheetWriteHandler;
import io.github.atengk.boot.excel.handler.ExcelThemeWriteHandler;
import io.github.atengk.boot.excel.handler.FormulaProtectionCellWriteHandler;
import io.github.atengk.boot.excel.handler.FreezePaneSheetWriteHandler;
import io.github.atengk.boot.excel.handler.I18nHeadWriteHandler;
import io.github.atengk.boot.excel.handler.ImageRowHeightWriteHandler;
import io.github.atengk.boot.excel.handler.MergeCellWriteHandler;
import io.github.atengk.boot.excel.handler.PromptHeadWriteHandler;
import io.github.atengk.boot.excel.handler.SensitiveCellWriteHandler;
import io.github.atengk.boot.excel.handler.SmartAutoColumnWidthWriteHandler;
import io.github.atengk.boot.excel.handler.SummaryRowWriteHandler;
import io.github.atengk.boot.excel.handler.WatermarkSheetWriteHandler;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.streaming.SheetNameFormatter;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.excel.properties.ExcelStyleProperties;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelWatermarkUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.ExcelWriter;
import org.apache.fesod.sheet.FesodSheet;
import org.apache.fesod.sheet.write.builder.ExcelWriterSheetBuilder;
import org.apache.fesod.sheet.write.metadata.WriteSheet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;

import java.io.Closeable;
import java.io.OutputStream;
import java.time.Duration;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Excel 链式 Fluent 构建器
 * <p>
 * 支持多 Sheet 连续编排、混合无实体动态表头与实体类导出、整工作簿 AES-256 密码加密、自动注入企业级拦截器与安全资源释放。
 * 实现了 {@link AutoCloseable} 与 {@link Closeable}，天然支持 try-with-resources 安全编程。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class ExcelBuilder implements AutoCloseable, Closeable {

    private static final Logger log = LoggerFactory.getLogger(ExcelBuilder.class);

    private final OutputStream outputStream;
    private final BiConsumer<ExcelWriterSheetBuilder, Class<?>> sheetConfigurator;
    private final I18nHeadWriteHandler i18nHeadWriteHandler = new I18nHeadWriteHandler();
    private ExcelWriter excelWriter;
    private ExcelSecurityUtil.TempPlainBuffer tempPlainBuffer;
    private String encryptPassword;
    private int currentSheetNo = 0;
    private boolean finished = false;
    private boolean hasWriteFailure = false;
    private final long startNanos = System.nanoTime();
    private long totalWrittenRows = 0L;

    // 链式自定义样式与视图状态（单 Sheet 生效后重置）
    private ExcelThemeEnum theme;
    private Boolean zebraStripe;
    private Boolean autoColumnWidth;
    private Integer minColumnWidth;
    private Integer maxColumnWidth;
    private String fontName;
    private boolean styleDisabled = false;
    private String watermarkText;
    private double watermarkAngle = ExcelWatermarkUtil.DEFAULT_ANGLE;
    private String protectionPassword;
    private boolean freezePaneEnabled = false;
    private int freezeColSplit = 0;
    private int freezeRowSplit = -1;
    private boolean autoFilterEnabled = false;
    private Integer autoFilterFirstCol;
    private Integer autoFilterLastCol;
    private String summaryLabel = SummaryRowWriteHandler.DEFAULT_LABEL;
    private int summaryLabelColIndex = 0;
    private Map<Integer, SummaryAggregationType> summaryFormulaByCol;
    private Map<String, SummaryAggregationType> summaryFormulaByField;
    private Map<Integer, Object> summaryStaticByCol;
    private Map<String, Object> summaryStaticByField;

    // 动态列投影状态
    private Collection<String> includeColumnFieldNames;
    private Collection<String> excludeColumnFieldNames;

    /**
     * 基于输出流构造 Fluent 构建器
     *
     * @param outputStream 目标输出流（不可为空）
     */
    public ExcelBuilder(OutputStream outputStream) {
        this(outputStream, null);
    }

    /**
     * 基于输出流与 Sheet 配置回调构造 Fluent 构建器（延迟构建底层 ExcelWriter，支持在写入前链式配置 {@link #encrypt(String)} 等工作簿选项）
     *
     * @param outputStream      目标输出流（不可为空）
     * @param sheetConfigurator 实体 Sheet 级配置回调（如枚举转换器与下拉验证注入）
     */
    public ExcelBuilder(OutputStream outputStream, BiConsumer<ExcelWriterSheetBuilder, Class<?>> sheetConfigurator) {
        Assert.notNull(outputStream, "OutputStream 目标输出流不可为空");
        this.outputStream = outputStream;
        this.sheetConfigurator = sheetConfigurator;
    }

    /**
     * 设置整工作簿 AES-256 加密访问密码（必须在首次写入 Sheet 或调用 finish 前设置）
     *
     * @param password 访问密码（为空或 null 时不启用整工作簿加密）
     * @return 当前构建器实例
     */
    public ExcelBuilder encrypt(String password) {
        Assert.state(this.excelWriter == null && !this.finished, "encrypt(password) 必须在写入工作表或 finish 之前调用");
        this.encryptPassword = password;
        return this;
    }

    /**
     * 流式指定导出的国际化语言环境
     *
     * @param locale 国际化语言环境
     * @return 当前构建器实例
     */
    public ExcelBuilder locale(Locale locale) {
        this.i18nHeadWriteHandler.setLocale(locale);
        return this;
    }

    /**
     * 流式指定后续 Sheet 的模版主题
     *
     * @param theme 模版主题枚举
     * @return 当前构建器实例
     */
    public ExcelBuilder theme(ExcelThemeEnum theme) {
        this.theme = theme;
        return this;
    }

    /**
     * 流式指定后续 Sheet 是否开启斑马纹交替渲染
     *
     * @param zebraStripe 是否开启斑马纹
     * @return 当前构建器实例
     */
    public ExcelBuilder zebraStripe(boolean zebraStripe) {
        this.zebraStripe = zebraStripe;
        return this;
    }

    /**
     * 流式指定后续 Sheet 是否开启智能自适应列宽
     *
     * @param autoColumnWidth 是否开启自适应列宽
     * @return 当前构建器实例
     */
    public ExcelBuilder autoColumnWidth(boolean autoColumnWidth) {
        this.autoColumnWidth = autoColumnWidth;
        return this;
    }

    /**
     * 流式指定后续 Sheet 智能自适应列宽的最小与最大字符阈值
     *
     * @param minWidth 最小列宽字符数
     * @param maxWidth 最大列宽字符数
     * @return 当前构建器实例
     */
    public ExcelBuilder autoColumnWidth(int minWidth, int maxWidth) {
        this.autoColumnWidth = true;
        this.minColumnWidth = minWidth;
        this.maxColumnWidth = maxWidth;
        return this;
    }

    /**
     * 流式指定后续 Sheet 的全局字体名称
     *
     * @param fontName 字体名称（如 "微软雅黑"）
     * @return 当前构建器实例
     */
    public ExcelBuilder fontName(String fontName) {
        this.fontName = fontName;
        return this;
    }

    /**
     * 针对当前构建器彻底停用企业级样式体系
     *
     * @return 当前构建器实例
     */
    public ExcelBuilder disableStyle() {
        this.styleDisabled = true;
        return this;
    }

    /**
     * 流式指定后续 Sheet 的防拍照半透明暗水印文本
     *
     * @param watermarkText 水印文本内容
     * @return 当前构建器实例
     */
    public ExcelBuilder watermark(String watermarkText) {
        this.watermarkText = watermarkText;
        return this;
    }

    /**
     * 流式指定后续 Sheet 的水印旋转倾斜角度（度数，默认 -30.0）
     *
     * @param angle 倾斜角度
     * @return 当前构建器实例
     */
    public ExcelBuilder watermarkAngle(double angle) {
        Assert.isTrue(Double.isFinite(angle), "水印倾斜角度必须为有限数值");
        this.watermarkAngle = angle;
        return this;
    }

    /**
     * 流式指定后续 Sheet 的只读锁定保护密码
     *
     * @param protectionPassword 只读锁定保护密码
     * @return 当前构建器实例
     */
    public ExcelBuilder protect(String protectionPassword) {
        this.protectionPassword = protectionPassword;
        return this;
    }

    /**
     * 自动冻结后续 Sheet 的完整表头行（默认不冻结列）
     *
     * @return 当前构建器实例
     */
    public ExcelBuilder freezePane() {
        return freezePane(0, -1);
    }

    /**
     * 冻结后续 Sheet 的指定左侧列数与顶部行数
     *
     * @param colSplit 左侧冻结列数（>= 0）
     * @param rowSplit 顶部冻结行数（{@code < 0} 表示自动冻结全部表头行）
     * @return 当前构建器实例
     */
    public ExcelBuilder freezePane(int colSplit, int rowSplit) {
        Assert.isTrue(colSplit >= 0, "colSplit 不能为负数");
        this.freezePaneEnabled = true;
        this.freezeColSplit = colSplit;
        this.freezeRowSplit = rowSplit;
        return this;
    }

    /**
     * 为后续 Sheet 自动开启表头全列自动筛选（AutoFilter）
     *
     * @return 当前构建器实例
     */
    public ExcelBuilder autoFilter() {
        this.autoFilterEnabled = true;
        this.autoFilterFirstCol = null;
        this.autoFilterLastCol = null;
        return this;
    }

    /**
     * 为后续 Sheet 指定起止列范围开启表头自动筛选（AutoFilter）
     *
     * @param firstCol 起始列索引（0-based）
     * @param lastCol  结束列索引（0-based）
     * @return 当前构建器实例
     */
    public ExcelBuilder autoFilter(int firstCol, int lastCol) {
        Assert.isTrue(firstCol >= 0 && lastCol >= firstCol, "自动筛选起止列范围非法");
        this.autoFilterEnabled = true;
        this.autoFilterFirstCol = firstCol;
        this.autoFilterLastCol = lastCol;
        return this;
    }

    /**
     * 自定义后续 Sheet 页脚汇总行的首列标题文案（默认 "合计"）
     */
    public ExcelBuilder summaryLabel(String label) {
        return summaryLabel(label, 0);
    }

    /**
     * 自定义后续 Sheet 页脚汇总行的标题文案与所在列索引
     */
    public ExcelBuilder summaryLabel(String label, int labelColIndex) {
        Assert.isTrue(labelColIndex >= 0, "labelColIndex 不能为负数");
        this.summaryLabel = (label != null && !label.isBlank()) ? label : SummaryRowWriteHandler.DEFAULT_LABEL;
        this.summaryLabelColIndex = labelColIndex;
        return this;
    }

    /**
     * 为后续 Sheet 指定列索引挂载页脚原生 Excel 汇总公式（自动开启工作簿公式重算）
     */
    public ExcelBuilder summaryFormula(int columnIndex, SummaryAggregationType aggregationType) {
        Assert.isTrue(columnIndex >= 0, "columnIndex 不能为负数");
        Assert.notNull(aggregationType, "aggregationType 不可为空");
        if (this.summaryFormulaByCol == null) {
            this.summaryFormulaByCol = new LinkedHashMap<>();
        }
        this.summaryFormulaByCol.put(columnIndex, aggregationType);
        return this;
    }

    /**
     * 为后续 Sheet 指定实体字段名挂载页脚原生 Excel 汇总公式（兼容动态列投影，自动开启公式重算）
     */
    public ExcelBuilder summaryFormula(String fieldName, SummaryAggregationType aggregationType) {
        Assert.hasText(fieldName, "fieldName 不可为空");
        Assert.notNull(aggregationType, "aggregationType 不可为空");
        if (this.summaryFormulaByField == null) {
            this.summaryFormulaByField = new LinkedHashMap<>();
        }
        this.summaryFormulaByField.put(fieldName, aggregationType);
        return this;
    }

    /**
     * 为后续 Sheet 指定列索引写入服务端预计算的静态汇总值
     */
    public ExcelBuilder summaryValue(int columnIndex, Object value) {
        Assert.isTrue(columnIndex >= 0, "columnIndex 不能为负数");
        if (this.summaryStaticByCol == null) {
            this.summaryStaticByCol = new LinkedHashMap<>();
        }
        this.summaryStaticByCol.put(columnIndex, value);
        return this;
    }

    /**
     * 为后续 Sheet 指定实体字段名写入服务端预计算的静态汇总值（兼容动态列投影）
     */
    public ExcelBuilder summaryValue(String fieldName, Object value) {
        Assert.hasText(fieldName, "fieldName 不可为空");
        if (this.summaryStaticByField == null) {
            this.summaryStaticByField = new LinkedHashMap<>();
        }
        this.summaryStaticByField.put(fieldName, value);
        return this;
    }

    /**
     * 流式指定后续 Sheet 仅包含指定的字段列（白名单投影）
     *
     * @param columnFieldNames 包含的字段名称集合（为空或 null 则不限制）
     * @return 当前构建器实例
     */
    public ExcelBuilder includeColumns(Collection<String> columnFieldNames) {
        this.includeColumnFieldNames = columnFieldNames;
        return this;
    }

    /**
     * 流式指定后续 Sheet 排除指定的字段列（黑名单过滤）
     *
     * @param columnFieldNames 排除的字段名称集合（为空或 null 则不限制）
     * @return 当前构建器实例
     */
    public ExcelBuilder excludeColumns(Collection<String> columnFieldNames) {
        this.excludeColumnFieldNames = columnFieldNames;
        return this;
    }

    /**
     * 写入一个强类型实体模型 Sheet（自动递增 Sheet 编号）
     *
     * @param sheetName 工作表名称
     * @param headClass 实体模型 Class
     * @param data      待写入数据集合（为 null 或空时依然输出表头空表）
     * @param <T>       实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelBuilder sheet(String sheetName, Class<T> headClass, Collection<T> data) {
        return sheet(currentSheetNo++, sheetName, headClass, data, null, null);
    }

    /**
     * 写入一个强类型实体模型 Sheet（自动递增 Sheet 编号），并指定包含的列
     *
     * @param sheetName      工作表名称
     * @param headClass      实体模型 Class
     * @param data           待写入数据集合
     * @param includeColumns 包含的属性字段名称集合（为空或 null 则回退使用构建器全局配置）
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelBuilder sheet(String sheetName, Class<T> headClass, Collection<T> data, Collection<String> includeColumns) {
        return sheet(currentSheetNo++, sheetName, headClass, data, includeColumns, null);
    }

    /**
     * 写入一个强类型实体模型 Sheet（自动递增 Sheet 编号），并指定包含与排除的列
     *
     * @param sheetName      工作表名称
     * @param headClass      实体模型 Class
     * @param data           待写入数据集合
     * @param includeColumns 包含的属性字段名称集合（为空或 null 则回退使用构建器全局配置）
     * @param excludeColumns 排除的属性字段名称集合（为空或 null 则回退使用构建器全局配置）
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelBuilder sheet(String sheetName, Class<T> headClass, Collection<T> data,
                                  Collection<String> includeColumns, Collection<String> excludeColumns) {
        return sheet(currentSheetNo++, sheetName, headClass, data, includeColumns, excludeColumns);
    }

    /**
     * 写入一个指定编号的强类型实体模型 Sheet
     *
     * @param sheetNo   Sheet 编号（0-based）
     * @param sheetName 工作表名称
     * @param headClass 实体模型 Class
     * @param data      待写入数据集合（为 null 或空时依然输出表头空表）
     * @param <T>       实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelBuilder sheet(Integer sheetNo, String sheetName, Class<T> headClass, Collection<T> data) {
        return sheet(sheetNo, sheetName, headClass, data, null, null);
    }

    /**
     * 写入一个指定编号的强类型实体模型 Sheet，并指定包含与排除的列
     *
     * @param sheetNo        Sheet 编号（0-based）
     * @param sheetName      工作表名称
     * @param headClass      实体模型 Class
     * @param data           待写入数据集合（为 null 或空时依然输出表头空表）
     * @param includeColumns 包含的属性字段名称集合（为空或 null 则回退使用构建器全局配置）
     * @param excludeColumns 排除的属性字段名称集合（为空或 null 则回退使用构建器全局配置）
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelBuilder sheet(Integer sheetNo, String sheetName, Class<T> headClass, Collection<T> data,
                                  Collection<String> includeColumns, Collection<String> excludeColumns) {
        try {
            Assert.state(!finished, "ExcelBuilder 已关闭，无法继续写入工作表");
            Assert.notNull(headClass, "headClass 实体类型不可为空");
            ExcelWriter writer = ensureExcelWriter();
            String safeSheetName = (sheetName != null && !sheetName.isBlank()) ? SheetNameFormatter.sanitize(sheetName) : null;
            ExcelWriterSheetBuilder sheetBuilder = FesodSheet.writerSheet(sheetNo, safeSheetName).head(headClass);
            Collection<String> includes = (includeColumns != null) ? includeColumns : this.includeColumnFieldNames;
            Collection<String> excludes = (excludeColumns != null) ? excludeColumns : this.excludeColumnFieldNames;
            List<String> projectedColumns = ExcelUtil.resolveProjectedColumns(headClass, includes, excludes);
            if (projectedColumns != null) {
                sheetBuilder.includeColumnFieldNames(projectedColumns);
                sheetBuilder.orderByIncludeColumn(true);
            }
            if ((this.watermarkText != null && !this.watermarkText.isBlank()) || (this.protectionPassword != null && !this.protectionPassword.isBlank())) {
                sheetBuilder.registerWriteHandler(new WatermarkSheetWriteHandler(this.watermarkText, this.protectionPassword, this.watermarkAngle));
            }
            if (ColumnLockSheetWriteHandler.hasColumnLock(headClass)) {
                sheetBuilder.registerWriteHandler(new ColumnLockSheetWriteHandler(headClass, this.protectionPassword));
            }
            if (ImageRowHeightWriteHandler.hasExcelImage(headClass)) {
                sheetBuilder.registerWriteHandler(new ImageRowHeightWriteHandler(headClass));
                sheetBuilder.registerConverter(new SmartImageConverter());
            }
            if (sheetConfigurator != null) {
                sheetConfigurator.accept(sheetBuilder, headClass);
            }
            applySheetEnhancements(sheetBuilder);
            applyStyle(sheetBuilder, headClass);
            WriteSheet writeSheet = sheetBuilder.build();
            Collection<T> writeData = (data != null) ? data : Collections.emptyList();
            writer.write(writeData, writeSheet);
            this.totalWrittenRows += writeData.size();
            resetSheetStyle();
            return this;
        } catch (Throwable t) {
            this.hasWriteFailure = true;
            throw ExcelSecurityUtil.translateWriteException(t, "写入 Excel 工作表失败");
        }
    }

    /**
     * 写入一个无实体动态表头 Sheet（自动递增 Sheet 编号）
     *
     * @param sheetName 工作表名称
     * @param headList  动态表头定义（支持 {@code List<String>} 或 {@code List<List<String>>}）
     * @param dataList  动态行数据（支持 {@code List<List<?>>} 或 {@code List<Map<String, ?>>}）
     * @return 当前构建器实例
     */
    public ExcelBuilder sheetDynamic(String sheetName, List<?> headList, List<?> dataList) {
        return sheetDynamic(currentSheetNo++, sheetName, headList, dataList);
    }

    /**
     * 写入一个指定编号的无实体动态表头 Sheet
     *
     * @param sheetNo   Sheet 编号（0-based）
     * @param sheetName 工作表名称
     * @param headList  动态表头定义
     * @param dataList  动态行数据
     * @return 当前构建器实例
     */
    public ExcelBuilder sheetDynamic(Integer sheetNo, String sheetName, List<?> headList, List<?> dataList) {
        try {
            Assert.state(!finished, "ExcelBuilder 已关闭，无法继续写入工作表");
            ExcelWriter writer = ensureExcelWriter();
            List<List<String>> fesodHead = ExcelUtil.normalizeHead(headList);
            List<?> normalizedData = ExcelUtil.normalizeData(dataList, headList);
            String safeSheetName = (sheetName != null && !sheetName.isBlank()) ? SheetNameFormatter.sanitize(sheetName) : null;
            ExcelWriterSheetBuilder sheetBuilder = FesodSheet.writerSheet(sheetNo, safeSheetName).head(fesodHead);
            if ((this.watermarkText != null && !this.watermarkText.isBlank()) || (this.protectionPassword != null && !this.protectionPassword.isBlank())) {
                sheetBuilder.registerWriteHandler(new WatermarkSheetWriteHandler(this.watermarkText, this.protectionPassword, this.watermarkAngle));
            }
            applySheetEnhancements(sheetBuilder);
            applyStyle(sheetBuilder, null);
            WriteSheet writeSheet = sheetBuilder.build();
            Collection<?> writeData = (normalizedData != null) ? (Collection<?>) normalizedData : Collections.emptyList();
            writer.write(writeData, writeSheet);
            this.totalWrittenRows += writeData.size();
            resetSheetStyle();
            return this;
        } catch (Throwable t) {
            this.hasWriteFailure = true;
            throw ExcelSecurityUtil.translateWriteException(t, "写入 Excel 工作表失败");
        }
    }

    private void applySheetEnhancements(ExcelWriterSheetBuilder sheetBuilder) {
        if (this.freezePaneEnabled) {
            sheetBuilder.registerWriteHandler(new FreezePaneSheetWriteHandler(this.freezeColSplit, this.freezeRowSplit));
        }
        if (this.autoFilterEnabled) {
            sheetBuilder.registerWriteHandler(new AutoFilterSheetWriteHandler(this.autoFilterFirstCol, this.autoFilterLastCol));
        }
        boolean hasSummary = (summaryFormulaByCol != null && !summaryFormulaByCol.isEmpty())
                || (summaryFormulaByField != null && !summaryFormulaByField.isEmpty())
                || (summaryStaticByCol != null && !summaryStaticByCol.isEmpty())
                || (summaryStaticByField != null && !summaryStaticByField.isEmpty());
        if (hasSummary) {
            sheetBuilder.registerWriteHandler(new SummaryRowWriteHandler(
                    summaryLabel,
                    summaryLabelColIndex,
                    summaryFormulaByCol,
                    summaryFormulaByField,
                    summaryStaticByCol,
                    summaryStaticByField));
        }
    }

    private void resetSheetStyle() {
        this.theme = null;
        this.zebraStripe = null;
        this.autoColumnWidth = null;
        this.minColumnWidth = null;
        this.maxColumnWidth = null;
        this.fontName = null;
        this.watermarkText = null;
        this.watermarkAngle = ExcelWatermarkUtil.DEFAULT_ANGLE;
        this.protectionPassword = null;
        this.freezePaneEnabled = false;
        this.freezeColSplit = 0;
        this.freezeRowSplit = -1;
        this.autoFilterEnabled = false;
        this.autoFilterFirstCol = null;
        this.autoFilterLastCol = null;
        this.summaryLabel = SummaryRowWriteHandler.DEFAULT_LABEL;
        this.summaryLabelColIndex = 0;
        this.summaryFormulaByCol = null;
        this.summaryFormulaByField = null;
        this.summaryStaticByCol = null;
        this.summaryStaticByField = null;
        this.includeColumnFieldNames = null;
        this.excludeColumnFieldNames = null;
    }

    private void applyStyle(ExcelWriterSheetBuilder sheetBuilder, Class<?> headClass) {
        if (styleDisabled) {
            return;
        }

        ExcelStyleProperties styleProps = ExcelUtil.getStyleProperties();
        ExcelTheme annotation = (headClass != null) ? headClass.getAnnotation(ExcelTheme.class) : null;

        if (annotation != null && !annotation.enabled() && this.theme == null) {
            return;
        }
        if (annotation == null && !styleProps.isEnabled() && this.theme == null) {
            return;
        }

        ExcelThemeEnum finalTheme;
        if (this.theme != null) {
            finalTheme = this.theme;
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
        if (this.zebraStripe != null) {
            finalZebra = this.zebraStripe;
        } else if (annotation != null) {
            finalZebra = annotation.zebraStripe();
        } else {
            finalZebra = styleProps.isZebraStripe();
        }

        String finalFont;
        if (this.fontName != null && !this.fontName.isBlank()) {
            finalFont = this.fontName;
        } else if (annotation != null && !annotation.fontName().isBlank()) {
            finalFont = annotation.fontName();
        } else {
            finalFont = styleProps.getFontName();
        }

        sheetBuilder.registerWriteHandler(new ExcelThemeWriteHandler(finalTheme, finalZebra, finalFont));

        boolean finalAutoWidth;
        if (this.autoColumnWidth != null) {
            finalAutoWidth = this.autoColumnWidth;
        } else if (annotation != null) {
            finalAutoWidth = annotation.autoColumnWidth();
        } else {
            finalAutoWidth = styleProps.isAutoColumnWidth();
        }

        if (finalAutoWidth) {
            int minW = (this.minColumnWidth != null) ? this.minColumnWidth
                    : ((annotation != null && annotation.minColumnWidth() > 0) ? annotation.minColumnWidth() : styleProps.getMinColumnWidth());
            int maxW = (this.maxColumnWidth != null) ? this.maxColumnWidth
                    : ((annotation != null && annotation.maxColumnWidth() > 0) ? annotation.maxColumnWidth() : styleProps.getMaxColumnWidth());
            int padding = (styleProps.getPaddingColumnWidth() > 0) ? styleProps.getPaddingColumnWidth() : SmartAutoColumnWidthWriteHandler.DEFAULT_PADDING;
            sheetBuilder.registerWriteHandler(new SmartAutoColumnWidthWriteHandler(minW, maxW, padding));
        }
    }

    private ExcelWriter ensureExcelWriter() {
        if (this.excelWriter != null) {
            return this.excelWriter;
        }
        OutputStream targetOut = this.outputStream;
        boolean encrypted = (this.encryptPassword != null && !this.encryptPassword.isBlank());
        if (encrypted) {
            this.tempPlainBuffer = ExcelSecurityUtil.openTempPlainBuffer(
                    this.outputStream, this.encryptPassword, "ateng-excel-builder-plain-");
            targetOut = this.tempPlainBuffer.targetOutputStream();
        }
        try {
            this.excelWriter = FesodSheet.write(targetOut)
                    .registerWriteHandler(this.i18nHeadWriteHandler)
                    .registerWriteHandler(new SensitiveCellWriteHandler())
                    .registerWriteHandler(new PromptHeadWriteHandler())
                    .registerWriteHandler(new MergeCellWriteHandler())
                    .registerWriteHandler(new FormulaProtectionCellWriteHandler())
                    .build();
            return this.excelWriter;
        } catch (RuntimeException ex) {
            cleanupTempResources();
            if (ex instanceof BusinessException be) {
                throw be;
            }
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "初始化 ExcelBuilder 写入引擎失败: " + ex.getMessage(), ex);
        }
    }

    private void cleanupTempResources() {
        if (this.tempPlainBuffer != null) {
            this.tempPlainBuffer.close();
            this.tempPlainBuffer = null;
        }
    }

    /**
     * 刷新缓冲区并释放所有写出资源（如配置了加密密码则同步执行 AES-256 整工作簿加密并在 finally 中销毁临时文件）
     */
    public void finish() {
        if (!finished) {
            try {
                if (!hasWriteFailure) {
                    ensureExcelWriter();
                }
                ExcelSecurityUtil.finishWriterWithOptionalEncryption(
                        this.excelWriter,
                        this.tempPlainBuffer,
                        this.hasWriteFailure,
                        "ExcelBuilder 刷盘写出工作簿失败");
            } finally {
                finished = true;
                cleanupTempResources();
                ExcelMetricsRecorder metrics = ExcelMetricsRecorder.Holder.get();
                metrics.recordOperation("export", hasWriteFailure ? "error" : "success",
                        Duration.ofNanos(System.nanoTime() - startNanos));
                if (!hasWriteFailure && totalWrittenRows > 0) {
                    metrics.recordRows("export", "exported", totalWrittenRows);
                }
            }
        }
    }

    @Override
    public void close() {
        finish();
    }

    /**
     * 基于页码流式分页导出（代理 {@link ExcelUtil#exportStreaming}）
     *
     * @param <T>          数据实体类型
     * @param outputStream 目标输出流
     * @param clazz        实体类型 Class
     * @param pageLoader   分页数据拉取函数
     * @return 实际导出行数
     */
    public static <T> long exportStreaming(OutputStream outputStream, Class<T> clazz, Function<Integer, PageResult<T>> pageLoader) {
        return ExcelUtil.exportStreaming(outputStream, clazz, pageLoader);
    }

    /**
     * 基于游标流式分页导出（代理 {@link ExcelUtil#exportStreamingByCursor}）
     *
     * @param <T>             数据实体类型
     * @param <K>             游标类型
     * @param outputStream    目标输出流
     * @param clazz           实体类型 Class
     * @param initialCursor   初始游标值
     * @param pageSize        每页批次步长
     * @param cursorLoader    游标拉取函数
     * @param cursorExtractor 游标提取器
     * @return 实际导出行数
     */
    public static <T, K> long exportStreamingByCursor(
            OutputStream outputStream,
            Class<T> clazz,
            K initialCursor,
            int pageSize,
            BiFunction<K, Integer, List<T>> cursorLoader,
            Function<T, K> cursorExtractor) {
        return ExcelUtil.exportStreamingByCursor(outputStream, clazz, initialCursor, pageSize, cursorLoader, cursorExtractor);
    }
}
