package io.github.atengk.boot.excel.csv;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.excel.annotation.ExcelDict;
import io.github.atengk.boot.excel.annotation.ExcelEnum;
import io.github.atengk.boot.excel.converter.EnumMappingCache;
import io.github.atengk.boot.excel.converter.ExcelDictConverter;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.handler.FormulaProtectionCellWriteHandler;
import io.github.atengk.boot.excel.handler.I18nHeadWriteHandler;
import io.github.atengk.boot.excel.handler.SensitiveCellWriteHandler;
import io.github.atengk.boot.excel.listener.BatchValidationListener;
import io.github.atengk.boot.excel.listener.RowValidator;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelReadProgress;
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.model.ExcelRowData;
import io.github.atengk.boot.excel.properties.ExcelCsvProperties;
import io.github.atengk.boot.excel.properties.ExcelSecurityProperties;
import io.github.atengk.boot.excel.spi.DictProviderHolder;
import io.github.atengk.boot.excel.util.ExcelColumnMetadataResolver;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import io.github.atengk.boot.excel.util.TypeConvertUtil;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVPrinter;
import org.apache.commons.csv.CSVRecord;
import org.apache.fesod.sheet.annotation.format.DateTimeFormat;
import org.apache.fesod.sheet.annotation.format.NumberFormat;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.util.Assert;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PushbackInputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * 基于 Apache Commons CSV（随 Fesod 传递引入，零新依赖）的企业级 CSV 流式安全读写引擎
 * <p>
 * 彻底解决 Fesod 原生 CSV 默认使用宿主字符集、无 CWE-1236 公式注入防护及无法自定义分隔符分批流式写出的局限，
 * 100% 复用 {@code ateng-boot-excel} 既有实体注解体系：
 * <ul>
 *     <li>写端：支持默认 UTF-8 + BOM、自定义字符集/分隔符、动态列投影、{@code {i18n:...}} 多语言表头、
 *     {@code IBaseEnum}/{@code @ExcelEnum}/{@code @ExcelDict}、{@code @ExcelSensitive}、{@code @DateTimeFormat}/{@code @NumberFormat}、
 *     CWE-1236 公式注入防护（及 {@code @ExcelFormulaAllowed} 白名单）与真正的分批流式 {@link CsvStreamWriter}；</li>
 *     <li>读端：自动剥离 UTF-8 BOM、受上传容量上限与同步最大行数护栏保护、完整复用 {@link BatchValidationListener}
 *     （支持表头契约校验、类型转换异常捕获、JSR-303 分组校验、自定义 {@link RowValidator}、流式分批消费、熔断与取消探针）
 *     及对称公式反转译还原“内存真明文”。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public final class ExcelCsvEngine {

    private static final byte[] UTF8_BOM = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final DateTimeFormatter DEFAULT_DATE_TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DEFAULT_DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DEFAULT_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final I18nHeadWriteHandler I18N_TRANSLATOR = I18nHeadWriteHandler.unmodifiable();

    private ExcelCsvEngine() {
    }

    // ==================== 导出配置与写入引擎 ====================

    /**
     * CSV 导出可配置选项
     */
    public static final class CsvExportOptions {
        private Charset charset;
        private Boolean withBom;
        private Character delimiter;
        private Boolean formulaProtectionEnabled;
        private Locale locale;
        private Collection<String> includeColumns;
        private Collection<String> excludeColumns;
        private boolean includeHeader = true;

        public static CsvExportOptions defaults() {
            return new CsvExportOptions();
        }

        public CsvExportOptions charset(Charset charset) {
            this.charset = charset;
            return this;
        }

        public CsvExportOptions withBom(boolean withBom) {
            this.withBom = withBom;
            return this;
        }

        public CsvExportOptions delimiter(char delimiter) {
            if (delimiter == '\r' || delimiter == '\n') {
                throw new IllegalArgumentException("CSV 分隔符不能为换行符");
            }
            this.delimiter = delimiter;
            return this;
        }

        public CsvExportOptions formulaProtectionEnabled(boolean enabled) {
            this.formulaProtectionEnabled = enabled;
            return this;
        }

        public CsvExportOptions locale(Locale locale) {
            this.locale = locale;
            return this;
        }

        public CsvExportOptions includeColumns(Collection<String> includeColumns) {
            this.includeColumns = includeColumns;
            return this;
        }

        public CsvExportOptions excludeColumns(Collection<String> excludeColumns) {
            this.excludeColumns = excludeColumns;
            return this;
        }

        public CsvExportOptions includeHeader(boolean includeHeader) {
            this.includeHeader = includeHeader;
            return this;
        }

        Charset resolveCharset() {
            if (charset != null) {
                return charset;
            }
            ExcelCsvProperties props = ExcelUtil.getCsvProperties();
            return (props != null && props.getCharset() != null && !props.getCharset().isBlank())
                    ? Charset.forName(props.getCharset().trim())
                    : StandardCharsets.UTF_8;
        }

        boolean resolveWithBom() {
            if (withBom != null) {
                return withBom;
            }
            ExcelCsvProperties props = ExcelUtil.getCsvProperties();
            return props == null || props.isWithBom();
        }

        char resolveDelimiter() {
            if (delimiter != null) {
                return delimiter;
            }
            ExcelCsvProperties props = ExcelUtil.getCsvProperties();
            return (props != null && props.getDelimiter() != null && !props.getDelimiter().isEmpty())
                    ? props.getDelimiter().charAt(0)
                    : ',';
        }

        boolean resolveFormulaProtection() {
            if (formulaProtectionEnabled != null) {
                return formulaProtectionEnabled;
            }
            ExcelCsvProperties props = ExcelUtil.getCsvProperties();
            ExcelSecurityProperties sec = ExcelUtil.getSecurityProperties();
            boolean csvEnabled = props == null || props.isFormulaProtectionEnabled();
            boolean secEnabled = sec == null || sec.isFormulaProtection();
            return csvEnabled && secEnabled;
        }
    }

    /**
     * CSV 读取可配置选项
     */
    public static final class CsvReadOptions<T> {
        private Charset charset;
        private Character delimiter;
        private boolean hasHeader = true;
        private boolean validate = false;
        private boolean failFast = false;
        private HeaderValidationStrategy headerStrategy = HeaderValidationStrategy.DISABLED;
        private int batchSize = 1000;
        private int maxSyncRows = -1;
        private int maxErrorRows = BatchValidationListener.DEFAULT_MAX_ERROR_ROWS;
        private boolean captureConvertException = true;
        private Class<?>[] validationGroups;
        private RowValidator<T> rowValidator;
        private Consumer<List<T>> dataConsumer;
        private Consumer<List<ExcelRowData<T>>> rowDataConsumer;
        private Consumer<List<ExcelErrorRow>> streamingErrorConsumer;
        private Consumer<ExcelReadProgress> progressConsumer;
        private BooleanSupplier cancelledChecker;

        public static <T> CsvReadOptions<T> defaults() {
            return new CsvReadOptions<>();
        }

        public CsvReadOptions<T> charset(Charset charset) {
            this.charset = charset;
            return this;
        }

        public CsvReadOptions<T> delimiter(char delimiter) {
            if (delimiter == '\r' || delimiter == '\n') {
                throw new IllegalArgumentException("CSV 分隔符不能为换行符");
            }
            this.delimiter = delimiter;
            return this;
        }

        public CsvReadOptions<T> hasHeader(boolean hasHeader) {
            this.hasHeader = hasHeader;
            return this;
        }

        public CsvReadOptions<T> validate(boolean validate) {
            this.validate = validate;
            return this;
        }

        public CsvReadOptions<T> failFast(boolean failFast) {
            this.failFast = failFast;
            return this;
        }

        public CsvReadOptions<T> headerStrategy(HeaderValidationStrategy headerStrategy) {
            this.headerStrategy = headerStrategy != null ? headerStrategy : HeaderValidationStrategy.DISABLED;
            return this;
        }

        public CsvReadOptions<T> batchSize(int batchSize) {
            Assert.isTrue(batchSize > 0, "batchSize 必须大于 0");
            this.batchSize = batchSize;
            return this;
        }

        public CsvReadOptions<T> maxSyncRows(int maxSyncRows) {
            this.maxSyncRows = Math.max(0, maxSyncRows);
            return this;
        }

        public CsvReadOptions<T> maxErrorRows(int maxErrorRows) {
            Assert.isTrue(maxErrorRows > 0, "maxErrorRows 必须大于 0");
            this.maxErrorRows = maxErrorRows;
            return this;
        }

        public CsvReadOptions<T> captureConvertException(boolean captureConvertException) {
            this.captureConvertException = captureConvertException;
            return this;
        }

        public CsvReadOptions<T> validationGroups(Class<?>... groups) {
            this.validationGroups = groups;
            return this;
        }

        public CsvReadOptions<T> rowValidator(RowValidator<T> rowValidator) {
            this.rowValidator = rowValidator;
            return this;
        }

        public CsvReadOptions<T> dataConsumer(Consumer<List<T>> dataConsumer) {
            this.dataConsumer = dataConsumer;
            return this;
        }

        public CsvReadOptions<T> rowDataConsumer(Consumer<List<ExcelRowData<T>>> rowDataConsumer) {
            this.rowDataConsumer = rowDataConsumer;
            return this;
        }

        public CsvReadOptions<T> streamingErrorConsumer(Consumer<List<ExcelErrorRow>> streamingErrorConsumer) {
            this.streamingErrorConsumer = streamingErrorConsumer;
            return this;
        }

        public CsvReadOptions<T> progressConsumer(Consumer<ExcelReadProgress> progressConsumer) {
            this.progressConsumer = progressConsumer;
            return this;
        }

        public CsvReadOptions<T> cancelledChecker(BooleanSupplier cancelledChecker) {
            this.cancelledChecker = cancelledChecker;
            return this;
        }

        Charset resolveCharset() {
            if (charset != null) {
                return charset;
            }
            ExcelCsvProperties props = ExcelUtil.getCsvProperties();
            return (props != null && props.getCharset() != null && !props.getCharset().isBlank())
                    ? Charset.forName(props.getCharset().trim())
                    : StandardCharsets.UTF_8;
        }

        char resolveDelimiter() {
            if (delimiter != null) {
                return delimiter;
            }
            ExcelCsvProperties props = ExcelUtil.getCsvProperties();
            return (props != null && props.getDelimiter() != null && !props.getDelimiter().isEmpty())
                    ? props.getDelimiter().charAt(0)
                    : ',';
        }
    }

    /**
     * 流式分批 CSV 写入器（支持百万行分批写出，O(1) 堆内存占用）
     */
    public static final class CsvStreamWriter<T> implements Closeable, AutoCloseable {

        private final List<ExcelColumnMetadataResolver.ColumnMetadata> columns;
        private final CSVPrinter printer;
        private final boolean formulaProtection;
        private final boolean includePipe;
        private final long startNanos;
        private long exportedRows = 0L;
        private boolean closed = false;
        private boolean failed = false;

        private CsvStreamWriter(OutputStream outputStream, Class<T> clazz, CsvExportOptions options) throws IOException {
            CsvExportOptions effective = options != null ? options : CsvExportOptions.defaults();
            Charset charset = effective.resolveCharset();
            char delimiter = effective.resolveDelimiter();
            this.formulaProtection = effective.resolveFormulaProtection();
            this.includePipe = ExcelUtil.getSecurityProperties().isFormulaProtectionPipeChar();
            this.startNanos = System.nanoTime();

            List<String> projectedNames = ExcelUtil.resolveProjectedColumns(clazz, effective.includeColumns, effective.excludeColumns);
            if (projectedNames != null) {
                this.columns = ExcelColumnMetadataResolver.resolveProjectedColumns(clazz, projectedNames, null, true);
            } else {
                this.columns = ExcelColumnMetadataResolver.resolve(clazz).columns();
            }

            if (effective.resolveWithBom() && StandardCharsets.UTF_8.equals(charset)) {
                outputStream.write(UTF8_BOM);
            }
            CSVFormat format = CSVFormat.DEFAULT.builder().setDelimiter(delimiter).build();
            this.printer = new CSVPrinter(new OutputStreamWriter(outputStream, charset), format);

            if (effective.includeHeader) {
                writeHeaderRow(effective.locale);
            }
        }

        private void writeHeaderRow(Locale explicitLocale) throws IOException {
            Locale targetLocale = resolveLocale(explicitLocale);
            boolean i18nEnabled = ExcelUtil.getI18nProperties().isEnabled();
            List<String> headers = new ArrayList<>(columns.size());
            for (ExcelColumnMetadataResolver.ColumnMetadata col : columns) {
                String leaf = col.leafHeaderName();
                if (i18nEnabled && leaf != null && leaf.contains("{i18n:")) {
                    leaf = I18N_TRANSLATOR.translate(leaf, targetLocale);
                }
                headers.add(leaf != null ? leaf : "");
            }
            printer.printRecord(headers);
        }

        /**
         * 流式写入一个批次的数据实体并立即刷出缓冲区
         */
        public CsvStreamWriter<T> writeBatch(Collection<T> batch) {
            Assert.state(!closed, "CsvStreamWriter 已关闭，无法继续写入");
            if (batch == null || batch.isEmpty()) {
                return this;
            }
            try {
                List<String> rowValues = new ArrayList<>(columns.size());
                for (T item : batch) {
                    if (item == null) {
                        continue;
                    }
                    rowValues.clear();
                    for (ExcelColumnMetadataResolver.ColumnMetadata col : columns) {
                        rowValues.add(formatCellValue(col.field(), item, formulaProtection, includePipe));
                    }
                    printer.printRecord(rowValues);
                    exportedRows++;
                }
                printer.flush();
                return this;
            } catch (Throwable t) {
                this.failed = true;
                throw ExcelSecurityUtil.translateWriteException(t, "CSV 流式写入失败");
            }
        }

        public long getExportedRows() {
            return exportedRows;
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            try {
                printer.flush();
            } catch (IOException ex) {
                this.failed = true;
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                        "CSV 流式刷盘失败: " + ex.getMessage(), ex);
            } finally {
                ExcelMetricsRecorder metrics = ExcelMetricsRecorder.Holder.get();
                metrics.recordOperation("csv_export", failed ? "error" : "success",
                        Duration.ofNanos(System.nanoTime() - startNanos));
                if (exportedRows > 0) {
                    metrics.recordRows("csv_export", "exported", exportedRows);
                }
            }
        }
    }

    /**
     * 打开受管分批流式 CSV 写入器（配合 try-with-resources 使用）
     */
    public static <T> CsvStreamWriter<T> openWriter(OutputStream outputStream, Class<T> clazz, CsvExportOptions options) {
        Assert.notNull(outputStream, "OutputStream 目标输出流不可为空");
        Assert.notNull(clazz, "导出的实体 Class 不可为空");
        try {
            return new CsvStreamWriter<>(outputStream, clazz, options);
        } catch (Throwable t) {
            throw ExcelSecurityUtil.translateWriteException(t, "初始化 CSV 流式写入器失败");
        }
    }

    /**
     * 一次性流式导出实体列表至 CSV 输出流
     */
    public static <T> long export(OutputStream outputStream, Class<T> clazz, Collection<T> data, CsvExportOptions options) {
        try (CsvStreamWriter<T> writer = openWriter(outputStream, clazz, options)) {
            if (data != null && !data.isEmpty()) {
                writer.writeBatch(data);
            }
            return writer.getExportedRows();
        }
    }

    /**
     * 无实体动态表头导出至 CSV 输出流（支持 CWE-1236 公式防护与自定义分隔符/字符集/BOM）
     */
    public static long exportDynamic(OutputStream outputStream,
                                     List<String> headers,
                                     Collection<? extends Collection<?>> rows,
                                     CsvExportOptions options) {
        Assert.notNull(outputStream, "OutputStream 目标输出流不可为空");
        CsvExportOptions effective = options != null ? options : CsvExportOptions.defaults();
        Charset charset = effective.resolveCharset();
        char delimiter = effective.resolveDelimiter();
        boolean formulaProtect = effective.resolveFormulaProtection();
        boolean includePipe = ExcelUtil.getSecurityProperties().isFormulaProtectionPipeChar();
        long startNanos = System.nanoTime();
        long exportedRows = 0L;
        boolean failed = false;
        try {
            if (effective.resolveWithBom() && StandardCharsets.UTF_8.equals(charset)) {
                outputStream.write(UTF8_BOM);
            }
            CSVFormat format = CSVFormat.DEFAULT.builder().setDelimiter(delimiter).build();
            CSVPrinter printer = new CSVPrinter(new OutputStreamWriter(outputStream, charset), format);
            if (effective.includeHeader && headers != null && !headers.isEmpty()) {
                printer.printRecord(headers);
            }
            if (rows != null) {
                for (Collection<?> row : rows) {
                    if (row == null) {
                        continue;
                    }
                    List<String> cells = new ArrayList<>(row.size());
                    for (Object val : row) {
                        String text = val != null ? String.valueOf(val) : "";
                        if (formulaProtect && ExcelSecurityUtil.isFormulaLeading(text, includePipe)
                                && !ExcelSecurityUtil.isAlreadyEscaped(text, includePipe)) {
                            text = ExcelSecurityUtil.escapeFormulaLeading(text, includePipe);
                            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("formula");
                        }
                        cells.add(text);
                    }
                    printer.printRecord(cells);
                    exportedRows++;
                }
            }
            printer.flush();
            return exportedRows;
        } catch (Throwable t) {
            failed = true;
            throw ExcelSecurityUtil.translateWriteException(t, "动态 CSV 导出失败");
        } finally {
            ExcelMetricsRecorder metrics = ExcelMetricsRecorder.Holder.get();
            metrics.recordOperation("csv_export", failed ? "error" : "success",
                    Duration.ofNanos(System.nanoTime() - startNanos));
            if (exportedRows > 0) {
                metrics.recordRows("csv_export", "exported", exportedRows);
            }
        }
    }

    // ==================== 读取引擎 ====================

    /**
     * 流式读取 CSV 为强类型实体列表（或带 JSR-303 校验、表头校验、类型转换错误捕获的结构化结果）
     */
    public static <T> ExcelReadResult<T> read(InputStream inputStream, Class<T> clazz, CsvReadOptions<T> options) {
        Assert.notNull(inputStream, "InputStream 输入流不可为空");
        Assert.notNull(clazz, "读取目标实体 Class 不可为空");

        CsvReadOptions<T> effective = options != null ? options : CsvReadOptions.defaults();
        Charset charset = effective.resolveCharset();
        char delimiter = effective.resolveDelimiter();
        int effectiveMaxSyncRows = effective.maxSyncRows >= 0 ? effective.maxSyncRows : ExcelUtil.getMaxSyncRows();
        boolean unescapeFormula = ExcelUtil.getSecurityProperties().isFormulaProtection();
        boolean includePipe = ExcelUtil.getSecurityProperties().isFormulaProtectionPipeChar();
        long startNanos = System.nanoTime();
        String outcome = "success";

        BatchValidationListener.Builder<T> listenerBuilder = BatchValidationListener.builder(clazz)
                .batchSize(effective.batchSize)
                .failFast(effective.failFast)
                .maxErrorRows(effective.maxErrorRows)
                .maxSyncRows(effectiveMaxSyncRows)
                .headerStrategy(effective.headerStrategy)
                .captureConvertException(effective.captureConvertException);
        if (effective.validationGroups != null && effective.validationGroups.length > 0) {
            listenerBuilder.validationGroups(effective.validationGroups);
        }
        if (effective.rowValidator != null) {
            listenerBuilder.rowValidator(effective.rowValidator);
        }
        if (effective.dataConsumer != null) {
            listenerBuilder.dataConsumer(effective.dataConsumer);
        }
        if (effective.rowDataConsumer != null) {
            listenerBuilder.rowDataConsumer(effective.rowDataConsumer);
        }
        if (effective.streamingErrorConsumer != null) {
            listenerBuilder.streamingErrorConsumer(effective.streamingErrorConsumer);
        }
        if (effective.progressConsumer != null) {
            listenerBuilder.progressConsumer(effective.progressConsumer);
        }
        if (effective.cancelledChecker != null) {
            listenerBuilder.cancelledChecker(effective.cancelledChecker);
        }
        if (!effective.validate) {
            listenerBuilder.validator(null);
        }
        BatchValidationListener<T> listener = listenerBuilder.build();

        try {
            InputStream boundedStream = ExcelSecurityUtil.wrapUploadSizeLimit(inputStream);
            InputStream bomStripped = stripUtf8BomIfPresent(boundedStream, charset);
            CSVFormat format = CSVFormat.DEFAULT.builder()
                    .setDelimiter(delimiter)
                    .setIgnoreEmptyLines(true)
                    .setTrim(true)
                    .build();

            ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta = ExcelColumnMetadataResolver.resolve(clazz);
            Constructor<T> noArgCtor = clazz.getDeclaredConstructor();
            noArgCtor.setAccessible(true);

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(bomStripped, charset));
                 CSVParser parser = format.parse(reader)) {

                Map<Integer, ExcelColumnMetadataResolver.ColumnMetadata> columnBindings = null;
                int physicalRowNum = 0;

                for (CSVRecord record : parser) {
                    physicalRowNum++;
                    if (physicalRowNum == 1 && effective.hasHeader) {
                        Map<Integer, String> headMap = new LinkedHashMap<>();
                        for (int i = 0; i < record.size(); i++) {
                            headMap.put(i, record.get(i));
                        }
                        listener.validateDirectHeaderRow(headMap);
                        columnBindings = bindCsvHeaderColumns(headMap, entityMeta);
                        continue;
                    }

                    if (!listener.hasNext(null)) {
                        break;
                    }

                    if (columnBindings == null) {
                        columnBindings = bindDefaultColumns(entityMeta);
                    }

                    T bean = noArgCtor.newInstance();
                    boolean conversionFailed = false;
                    for (Map.Entry<Integer, ExcelColumnMetadataResolver.ColumnMetadata> entry : columnBindings.entrySet()) {
                        int colIdx = entry.getKey();
                        if (colIdx >= record.size()) {
                            continue;
                        }
                        ExcelColumnMetadataResolver.ColumnMetadata colMeta = entry.getValue();
                        String rawText = record.get(colIdx);
                        if (rawText == null || rawText.isEmpty()) {
                            continue;
                        }
                        if (unescapeFormula) {
                            rawText = ExcelSecurityUtil.unescapeFormulaLeading(rawText, includePipe);
                        }
                        try {
                            Object converted = convertCsvStringToFieldValue(rawText, colMeta.field());
                            if (converted != null) {
                                Field f = colMeta.field();
                                f.setAccessible(true);
                                f.set(bean, converted);
                            }
                        } catch (Exception convEx) {
                            conversionFailed = true;
                            if (!effective.captureConvertException) {
                                throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                                        "CSV 第 " + physicalRowNum + " 行列 [" + colMeta.leafHeaderName() + "] 类型转换失败: " + convEx.getMessage(), convEx);
                            }
                            listener.recordDirectConvertError(
                                    physicalRowNum,
                                    colIdx,
                                    colMeta.leafHeaderName(),
                                    colMeta.fieldName(),
                                    rawText,
                                    "列 [" + colMeta.leafHeaderName() + "] 数据格式转换失败，原始值 [" + rawText + "]：" + convEx.getMessage()
                            );
                            break;
                        }
                    }

                    if (!conversionFailed) {
                        listener.invokeDirect(physicalRowNum, bean);
                    }
                }
            }

            listener.doAfterAllAnalysed(null);
            return listener.toResult();
        } catch (io.github.atengk.boot.excel.exception.ExcelCancelledException cancelledEx) {
            outcome = "cancelled";
            throw cancelledEx;
        } catch (Throwable t) {
            outcome = "error";
            throw ExcelSecurityUtil.translateReadException(t, "CSV 流式解析失败");
        } finally {
            ExcelMetricsRecorder.Holder.get().recordOperation("csv_import", outcome,
                    Duration.ofNanos(System.nanoTime() - startNanos));
        }
    }

    // ==================== 内部字段转换与格式化辅助 ====================

    private static String formatCellValue(Field field, Object bean, boolean formulaProtection, boolean includePipe) throws IllegalAccessException {
        field.setAccessible(true);
        Object rawValue = field.get(bean);
        if (rawValue == null) {
            return "";
        }

        // 1. 枚举 / 字典双向转译（含 IBaseEnum 零反射直连）
        String formatted = null;
        Class<?> enumClass = EnumMappingCache.resolveEnumClass(field);
        if (enumClass != null && enumClass.isEnum()) {
            EnumMappingCache.EnumMeta meta = EnumMappingCache.getEnumMeta(enumClass, field.getAnnotation(ExcelEnum.class));
            if (meta != null) {
                formatted = meta.toText(rawValue);
            }
        } else if (field.isAnnotationPresent(ExcelDict.class)) {
            ExcelDict dict = field.getAnnotation(ExcelDict.class);
            String dictType = ExcelDictConverter.resolveDictType(dict);
            if (!dictType.isEmpty()) {
                formatted = DictProviderHolder.toLabel(dictType, rawValue, dict.keepOriginalIfUnmapped());
            }
        }

        // 2. 日期/数字格式注解处理
        if (formatted == null) {
            formatted = formatTemporalOrNumber(field, rawValue);
        }

        // 3. 脱敏掩码（不改写内存实体，严守“内存真明文”不变量）
        formatted = SensitiveCellWriteHandler.applyMask(field, formatted);

        // 4. CWE-1236 公式注入防护（尊重 @ExcelFormulaAllowed 白名单）
        if (formulaProtection && !FormulaProtectionCellWriteHandler.isFormulaAllowed(field)
                && ExcelSecurityUtil.isFormulaLeading(formatted, includePipe)
                && !ExcelSecurityUtil.isAlreadyEscaped(formatted, includePipe)) {
            formatted = ExcelSecurityUtil.escapeFormulaLeading(formatted, includePipe);
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("formula");
        }
        return formatted;
    }

    private static String formatTemporalOrNumber(Field field, Object rawValue) {
        DateTimeFormat dtFmt = field.getAnnotation(DateTimeFormat.class);
        String pattern = (dtFmt != null && dtFmt.value() != null && !dtFmt.value().isBlank()) ? dtFmt.value() : null;
        if (rawValue instanceof LocalDateTime ldt) {
            return ldt.format(pattern != null ? DateTimeFormatter.ofPattern(pattern) : DEFAULT_DATE_TIME_FMT);
        }
        if (rawValue instanceof LocalDate ld) {
            return ld.format(pattern != null ? DateTimeFormatter.ofPattern(pattern) : DEFAULT_DATE_FMT);
        }
        if (rawValue instanceof LocalTime lt) {
            return lt.format(pattern != null ? DateTimeFormatter.ofPattern(pattern) : DEFAULT_TIME_FMT);
        }
        if (rawValue instanceof Date date) {
            return new SimpleDateFormat(pattern != null ? pattern : "yyyy-MM-dd HH:mm:ss").format(date);
        }
        if (rawValue instanceof Number num) {
            NumberFormat numFmt = field.getAnnotation(NumberFormat.class);
            if (numFmt != null && numFmt.value() != null && !numFmt.value().isBlank()) {
                return new DecimalFormat(numFmt.value()).format(num);
            }
            if (rawValue instanceof BigDecimal bd) {
                return bd.toPlainString();
            }
        }
        return String.valueOf(rawValue);
    }

    private static Object convertCsvStringToFieldValue(String text, Field field) {
        Class<?> targetType = field.getType();
        // 1. 枚举字段或标注 @ExcelEnum
        Class<?> enumClass = EnumMappingCache.resolveEnumClass(field);
        if (enumClass != null && enumClass.isEnum()) {
            EnumMappingCache.EnumMeta meta = EnumMappingCache.getEnumMeta(enumClass, field.getAnnotation(ExcelEnum.class));
            if (meta != null) {
                if (targetType.isEnum()) {
                    Enum<?> match = meta.toEnum(text);
                    if (match != null) {
                        return match;
                    }
                    if (!meta.ignoreUnmapped()) {
                        throw new IllegalArgumentException("未找到匹配的枚举常量: [" + text + "]");
                    }
                    return null;
                }
                Object code = meta.toCode(text);
                if (code == null) {
                    if (!meta.ignoreUnmapped()) {
                        throw new IllegalArgumentException("未找到匹配的枚举编码: [" + text + "]");
                    }
                    code = text;
                }
                return TypeConvertUtil.convertStringToTargetType(String.valueOf(code), targetType);
            }
        }
        // 2. 字典字段
        ExcelDict excelDict = field.getAnnotation(ExcelDict.class);
        if (excelDict != null) {
            String dictType = ExcelDictConverter.resolveDictType(excelDict);
            if (!dictType.isEmpty()) {
                return DictProviderHolder.toCode(dictType, text, targetType, excelDict.keepOriginalIfUnmapped());
            }
        }
        // 3. Java Time & Date 类型支持
        DateTimeFormat dtFmt = field.getAnnotation(DateTimeFormat.class);
        String pattern = (dtFmt != null && dtFmt.value() != null && !dtFmt.value().isBlank()) ? dtFmt.value() : null;
        if (targetType == LocalDateTime.class) {
            return LocalDateTime.parse(text.trim(), pattern != null ? DateTimeFormatter.ofPattern(pattern) : DEFAULT_DATE_TIME_FMT);
        }
        if (targetType == LocalDate.class) {
            return LocalDate.parse(text.trim(), pattern != null ? DateTimeFormatter.ofPattern(pattern) : DEFAULT_DATE_FMT);
        }
        if (targetType == LocalTime.class) {
            return LocalTime.parse(text.trim(), pattern != null ? DateTimeFormatter.ofPattern(pattern) : DEFAULT_TIME_FMT);
        }
        if (targetType == Date.class) {
            try {
                return new SimpleDateFormat(pattern != null ? pattern : "yyyy-MM-dd HH:mm:ss").parse(text.trim());
            } catch (Exception ex) {
                throw new IllegalArgumentException("日期格式无法解析: " + text, ex);
            }
        }
        // 4. 基础标量与 BigDecimal 转换
        return TypeConvertUtil.convertStringToTargetType(text, targetType);
    }

    private static Map<Integer, ExcelColumnMetadataResolver.ColumnMetadata> bindCsvHeaderColumns(
            Map<Integer, String> headMap,
            ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta) {
        Map<String, ExcelColumnMetadataResolver.ColumnMetadata> byHeaderName = new HashMap<>();
        Locale locale = resolveLocale(null);
        boolean i18nEnabled = ExcelUtil.getI18nProperties().isEnabled();
        for (ExcelColumnMetadataResolver.ColumnMetadata col : entityMeta.columns()) {
            String leaf = col.leafHeaderName();
            if (leaf != null) {
                byHeaderName.put(leaf.trim(), col);
                if (i18nEnabled && leaf.contains("{i18n:")) {
                    String translated = I18N_TRANSLATOR.translate(leaf, locale);
                    if (translated != null) {
                        byHeaderName.put(translated.trim(), col);
                    }
                }
            }
            byHeaderName.putIfAbsent(col.fieldName(), col);
        }

        Map<Integer, ExcelColumnMetadataResolver.ColumnMetadata> bound = new LinkedHashMap<>();
        boolean matchedAnyByName = false;
        for (Map.Entry<Integer, String> entry : headMap.entrySet()) {
            String title = entry.getValue() != null ? entry.getValue().trim() : "";
            ExcelColumnMetadataResolver.ColumnMetadata col = byHeaderName.get(title);
            if (col != null) {
                bound.put(entry.getKey(), col);
                matchedAnyByName = true;
            }
        }
        return matchedAnyByName ? bound : bindDefaultColumns(entityMeta);
    }

    private static Map<Integer, ExcelColumnMetadataResolver.ColumnMetadata> bindDefaultColumns(
            ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta) {
        Map<Integer, ExcelColumnMetadataResolver.ColumnMetadata> bound = new LinkedHashMap<>();
        for (ExcelColumnMetadataResolver.ColumnMetadata col : entityMeta.columns()) {
            bound.put(col.columnIndex(), col);
        }
        return bound;
    }

    private static InputStream stripUtf8BomIfPresent(InputStream in, Charset charset) throws IOException {
        if (!StandardCharsets.UTF_8.equals(charset)) {
            return in;
        }
        PushbackInputStream pushback = new PushbackInputStream(in, 3);
        byte[] bom = new byte[3];
        int n = pushback.read(bom, 0, 3);
        if (n == 3 && bom[0] == UTF8_BOM[0] && bom[1] == UTF8_BOM[1] && bom[2] == UTF8_BOM[2]) {
            return pushback;
        }
        if (n > 0) {
            pushback.unread(bom, 0, n);
        }
        return pushback;
    }

    private static Locale resolveLocale(Locale explicitLocale) {
        if (explicitLocale != null) {
            return explicitLocale;
        }
        try {
            Locale ctxLocale = LocaleContextHolder.getLocale();
            if (ctxLocale != null) {
                return ctxLocale;
            }
        } catch (Throwable ignored) {
        }
        return Locale.getDefault();
    }
}
