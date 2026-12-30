package io.github.atengk.boot.excel.listener;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.ValidatorUtil;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.exception.ExcelCancelledException;
import io.github.atengk.boot.excel.exception.ExcelValidationException;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelReadProgress;
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.model.ExcelRowAware;
import io.github.atengk.boot.excel.model.ExcelRowData;
import io.github.atengk.boot.excel.util.ExcelColumnMetadataResolver;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.apache.fesod.sheet.context.AnalysisContext;
import org.apache.fesod.sheet.event.AnalysisEventListener;
import org.apache.fesod.sheet.exception.ExcelDataConvertException;
import org.apache.fesod.sheet.metadata.CellExtra;
import org.apache.fesod.sheet.metadata.data.CellData;
import org.apache.fesod.sheet.metadata.data.ReadCellData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;

import java.lang.reflect.Field;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Excel 行级数据校验与分批流式读取监听器
 * <p>
 * 基于 Jakarta Bean Validation (JSR-303/380，支持 {@code validationGroups} 分组校验)、自定义行级业务钩子
 * ({@link RowValidator}) 与单元格类型转换异常捕获 ({@link ExcelDataConvertException}) 逐行校验 Excel 数据，
 * 精确计算真实 1-based 物理行号与列信息，集成前置表头契约校验 ({@link ExcelHeaderValidator})、
 * 合并单元格/批注/超链接附加事件透传与错误行数熔断器 (Circuit Breaker)。
 * 兜底校验器直接复用 Core {@link ValidatorUtil#getValidator()}，零泄漏且自动感知活跃 Spring 容器。
 * </p>
 *
 * @param <T> 数据实体泛型
 * @author Ateng
 * @since 2026-10-16
 */
public class BatchValidationListener<T> extends AnalysisEventListener<T> {

    private static final Logger log = LoggerFactory.getLogger(BatchValidationListener.class);

    private static final int DEFAULT_BATCH_SIZE = 1000;
    public static final int DEFAULT_MAX_ERROR_ROWS = 500;
    private static final Class<?>[] EMPTY_GROUPS = new Class<?>[0];

    private final Validator validator;
    private final Class<T> targetClass;
    private final Class<?>[] validationGroups;
    private final RowValidator<T> rowValidator;
    private final boolean captureConvertException;
    private final int batchSize;
    private final int maxErrorRows;
    private final boolean unlimitedErrorRows;
    private final int maxSyncRows;
    private final boolean failFast;
    private final HeaderValidationStrategy headerStrategy;
    private final ExcelHeaderValidator<T> headerValidator;
    private final Consumer<List<T>> dataConsumer;
    private final Consumer<List<ExcelRowData<T>>> rowDataConsumer;
    private final Consumer<List<ExcelErrorRow>> errorConsumer;
    private final Consumer<List<ExcelErrorRow>> streamingErrorConsumer;
    private final int errorBatchSize;
    private final Consumer<ExcelReadProgress> progressConsumer;
    private final int progressInterval;
    private final BooleanSupplier cancelledChecker;
    private final Consumer<CellExtra> extraConsumer;
    private final boolean autoFillMergedRegion;

    private final List<T> validDataList = new ArrayList<>();
    private final List<ExcelRowData<T>> validRowRecords = new ArrayList<>();
    private final List<ExcelErrorRow> errorList = new ArrayList<>();
    private final List<CellExtra> collectedMergedRegions = new ArrayList<>();
    private final List<ExcelRowData<T>> pendingMergedRows = new ArrayList<>();
    private long totalReadRowCount = 0L;
    private long validRowCount = 0L;
    private long errorRowCountLong = 0L;
    private int bufferedErrorRows = 0;
    private long lastProgressReportedAtRow = 0L;
    private boolean progressEverReported = false;
    private Integer lastApproximateTotalRows;
    private AnalysisContext lastContext;
    private volatile boolean circuitBroken = false;
    private volatile boolean cancelled = false;
    private boolean finalFlushed = false;

    public BatchValidationListener(Class<T> targetClass) {
        this(targetClass, DEFAULT_BATCH_SIZE, false, DEFAULT_MAX_ERROR_ROWS, HeaderValidationStrategy.DISABLED, null, null, null);
    }

    public BatchValidationListener(Class<T> targetClass, boolean failFast) {
        this(targetClass, DEFAULT_BATCH_SIZE, failFast, DEFAULT_MAX_ERROR_ROWS, HeaderValidationStrategy.DISABLED, null, null, null);
    }

    public BatchValidationListener(Class<T> targetClass, HeaderValidationStrategy headerStrategy) {
        this(targetClass, DEFAULT_BATCH_SIZE, false, DEFAULT_MAX_ERROR_ROWS, headerStrategy, null, null, null);
    }

    public BatchValidationListener(Class<T> targetClass, HeaderValidationStrategy headerStrategy, int maxErrorRows) {
        this(targetClass, DEFAULT_BATCH_SIZE, false, maxErrorRows, headerStrategy, null, null, null);
    }

    public BatchValidationListener(Class<T> targetClass, Validator validator) {
        this(targetClass, DEFAULT_BATCH_SIZE, false, DEFAULT_MAX_ERROR_ROWS, HeaderValidationStrategy.DISABLED, null, null, validator);
    }

    public BatchValidationListener(Class<T> targetClass, Validator validator, boolean failFast) {
        this(targetClass, DEFAULT_BATCH_SIZE, failFast, DEFAULT_MAX_ERROR_ROWS, HeaderValidationStrategy.DISABLED, null, null, validator);
    }

    public BatchValidationListener(Class<T> targetClass, Validator validator, boolean failFast, int maxErrorRows) {
        this(targetClass, DEFAULT_BATCH_SIZE, failFast, maxErrorRows, HeaderValidationStrategy.DISABLED, null, null, validator);
    }

    public BatchValidationListener(Class<T> targetClass, int batchSize, boolean failFast,
                                   Consumer<List<T>> dataConsumer,
                                   Consumer<List<ExcelErrorRow>> errorConsumer,
                                   Validator customValidator) {
        this(targetClass, batchSize, failFast, DEFAULT_MAX_ERROR_ROWS, HeaderValidationStrategy.DISABLED, dataConsumer, errorConsumer, customValidator);
    }

    public BatchValidationListener(Class<T> targetClass, int batchSize, boolean failFast,
                                   int maxErrorRows, HeaderValidationStrategy headerStrategy,
                                   Consumer<List<T>> dataConsumer,
                                   Consumer<List<ExcelErrorRow>> errorConsumer,
                                   Validator customValidator) {
        this(targetClass, batchSize, failFast, maxErrorRows, 0, headerStrategy, dataConsumer, errorConsumer, customValidator);
    }

    public BatchValidationListener(Class<T> targetClass, int batchSize, boolean failFast,
                                   int maxErrorRows, int maxSyncRows, HeaderValidationStrategy headerStrategy,
                                   Consumer<List<T>> dataConsumer,
                                   Consumer<List<ExcelErrorRow>> errorConsumer,
                                   Validator customValidator) {
        this(targetClass, batchSize, failFast, maxErrorRows, false, maxSyncRows, headerStrategy,
                dataConsumer, null, errorConsumer, null, batchSize, null, batchSize, null, customValidator,
                EMPTY_GROUPS, null, true, null, false);
    }

    private BatchValidationListener(Class<T> targetClass,
                                    int batchSize,
                                    boolean failFast,
                                    int maxErrorRows,
                                    boolean unlimitedErrorRows,
                                    int maxSyncRows,
                                    HeaderValidationStrategy headerStrategy,
                                    Consumer<List<T>> dataConsumer,
                                    Consumer<List<ExcelRowData<T>>> rowDataConsumer,
                                    Consumer<List<ExcelErrorRow>> errorConsumer,
                                    Consumer<List<ExcelErrorRow>> streamingErrorConsumer,
                                    int errorBatchSize,
                                    Consumer<ExcelReadProgress> progressConsumer,
                                    int progressInterval,
                                    BooleanSupplier cancelledChecker,
                                    Validator customValidator,
                                    Class<?>[] validationGroups,
                                    RowValidator<T> rowValidator,
                                    boolean captureConvertException,
                                    Consumer<CellExtra> extraConsumer,
                                    boolean autoFillMergedRegion) {
        Assert.notNull(targetClass, "targetClass 读取目标实体类型不可为空");
        Assert.state(!(dataConsumer != null && rowDataConsumer != null),
                "dataConsumer 与 rowDataConsumer 互斥，不可同时配置");
        Assert.state(!(errorConsumer != null && streamingErrorConsumer != null),
                "errorConsumer 与 streamingErrorConsumer 互斥，不可同时配置");
        boolean streamingValidMode = (dataConsumer != null || rowDataConsumer != null);
        if (autoFillMergedRegion && streamingValidMode) {
            throw new IllegalArgumentException(
                    "autoFillMergedRegion(true) 仅支持同步有界读取模式（.xlsx 的 <mergeCells> 位于工作表 XML 尾部，无法在无界流式分批消费前预先回填）");
        }
        this.targetClass = targetClass;
        this.batchSize = batchSize > 0 ? batchSize : DEFAULT_BATCH_SIZE;
        this.unlimitedErrorRows = unlimitedErrorRows;
        this.maxErrorRows = maxErrorRows > 0 ? maxErrorRows : DEFAULT_MAX_ERROR_ROWS;
        this.maxSyncRows = Math.max(0, maxSyncRows);
        this.failFast = failFast;
        this.headerStrategy = headerStrategy != null ? headerStrategy : HeaderValidationStrategy.DISABLED;
        this.headerValidator = (this.headerStrategy != HeaderValidationStrategy.DISABLED)
                ? new ExcelHeaderValidator<>(targetClass, this.headerStrategy)
                : null;
        this.dataConsumer = dataConsumer;
        this.rowDataConsumer = rowDataConsumer;
        this.errorConsumer = errorConsumer;
        this.streamingErrorConsumer = streamingErrorConsumer;
        this.errorBatchSize = errorBatchSize > 0 ? errorBatchSize : this.batchSize;
        this.progressConsumer = progressConsumer;
        this.progressInterval = progressInterval > 0 ? progressInterval : this.batchSize;
        this.cancelledChecker = cancelledChecker;
        this.validator = customValidator != null ? customValidator : resolveDefaultValidator();
        this.validationGroups = (validationGroups != null && validationGroups.length > 0)
                ? Arrays.copyOf(validationGroups, validationGroups.length)
                : EMPTY_GROUPS;
        this.rowValidator = rowValidator;
        this.captureConvertException = captureConvertException;
        this.extraConsumer = extraConsumer;
        this.autoFillMergedRegion = autoFillMergedRegion;
    }

    /**
     * 创建支持物理行号回调、流式错误消费、分组校验、自定义行校验器、转换异常捕获与取消探针的构建器
     */
    public static <T> Builder<T> builder(Class<T> targetClass) {
        return new Builder<>(targetClass);
    }

    @Override
    public void invokeHeadMap(Map<Integer, String> headMap, AnalysisContext context) {
        this.lastContext = context;
        checkCancelled();
        if (headerValidator != null) {
            headerValidator.invokeHeadMap(headMap, context);
        }
    }

    @Override
    public boolean hasNext(AnalysisContext context) {
        this.lastContext = context;
        checkCancelled();
        return !circuitBroken;
    }

    @Override
    public void onException(Exception exception, AnalysisContext context) throws Exception {
        this.lastContext = context;
        checkCancelled();
        if (exception instanceof BusinessException || exception instanceof ExcelCancelledException) {
            throw exception;
        }
        ExcelDataConvertException convertEx = findConvertException(exception);
        if (!captureConvertException || convertEx == null) {
            throw exception;
        }

        // 捕获单元格类型转换/严格枚举解析异常并转译为标准结构化 ExcelErrorRow
        totalReadRowCount++;
        updateApproximateTotalRows(context);
        enforceSyncRowLimit();

        int rowIndex = convertEx.getRowIndex() != null
                ? convertEx.getRowIndex() + 1
                : resolvePhysicalRowIndex(context);
        Integer colIndex = convertEx.getColumnIndex();
        ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta = ExcelColumnMetadataResolver.resolve(targetClass);
        ExcelColumnMetadataResolver.ColumnMetadata colMeta = resolveColumnMetadata(convertEx, entityMeta, colIndex);
        String fieldName = colMeta != null ? colMeta.fieldName() : null;
        String columnName = colMeta != null ? colMeta.leafHeaderName() : (colIndex != null ? "第" + (colIndex + 1) + "列" : "未知列");
        Object invalidValue = extractRawCellValue(convertEx.getCellData());
        String detailMessage = buildConvertErrorMessage(convertEx, columnName, invalidValue);

        ExcelErrorRow errorRow = ExcelErrorRow.builder()
                .rowIndex(rowIndex)
                .columnIndex(colIndex != null ? colIndex : (colMeta != null ? colMeta.columnIndex() : null))
                .columnName(columnName)
                .fieldName(fieldName)
                .invalidValue(invalidValue)
                .message(detailMessage)
                .rowData(null)
                .build();

        ExcelMetricsRecorder.Holder.get().recordValidationEvent("convert_error");
        handleRowErrors(rowIndex, Collections.singletonList(errorRow), context);
    }

    @Override
    public void invoke(T data, AnalysisContext context) {
        this.lastContext = context;
        checkCancelled();
        if (circuitBroken || data == null) {
            return;
        }

        // 0. 同步全量聚合模式安全行数上限防卫
        totalReadRowCount++;
        updateApproximateTotalRows(context);
        enforceSyncRowLimit();

        // 1. 获取当前物理行号（1-based）
        int rowIndex = resolvePhysicalRowIndex(context);
        if (data instanceof ExcelRowAware rowAware) {
            rowAware.setRowIndex(rowIndex);
        }

        // 若启用了同步模式合并单元格向下自动回填，先暂存原始行，待收尾完成合并区域填充后再统一执行 JSR-303 与业务校验
        if (autoFillMergedRegion) {
            pendingMergedRows.add(new ExcelRowData<>(rowIndex, data));
            return;
        }

        validateAndDispatchRow(rowIndex, data, context);
    }

    @Override
    public void extra(CellExtra extra, AnalysisContext context) {
        this.lastContext = context;
        if (extra == null) {
            return;
        }
        if (autoFillMergedRegion && extra.getType() == org.apache.fesod.sheet.enums.CellExtraTypeEnum.MERGE) {
            collectedMergedRegions.add(extra);
        }
        if (extraConsumer != null) {
            extraConsumer.accept(extra);
        }
    }

    @Override
    public void doAfterAllAnalysed(AnalysisContext context) {
        this.lastContext = context;
        checkCancelled();
        flushFinalState(context);
    }

    /**
     * 供直接单行驱动场景（如 CSV 引擎）按相同校验管线录入已解析实体行
     */
    public void invokeDirect(int physicalRowIndex, T data) {
        checkCancelled();
        if (circuitBroken || data == null) {
            return;
        }
        totalReadRowCount++;
        enforceSyncRowLimit();
        if (data instanceof ExcelRowAware rowAware) {
            rowAware.setRowIndex(physicalRowIndex);
        }
        validateAndDispatchRow(physicalRowIndex, data, null);
    }

    private void validateAndDispatchRow(int rowIndex, T data, AnalysisContext context) {
        // 执行 JSR-303 规则校验（支持可选 validationGroups）
        Set<ConstraintViolation<T>> violations = validator != null
                ? validator.validate(data, validationGroups)
                : Collections.emptySet();

        List<ExcelErrorRow> currentErrors = null;
        if (!violations.isEmpty()) {
            ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta = ExcelColumnMetadataResolver.resolve(targetClass);
            currentErrors = new ArrayList<>(violations.size());
            for (ConstraintViolation<T> violation : violations) {
                String propertyName = violation.getPropertyPath().toString();
                ExcelColumnMetadataResolver.ColumnMetadata meta = entityMeta.getColumnByFieldName(propertyName);
                currentErrors.add(ExcelErrorRow.builder()
                        .rowIndex(rowIndex)
                        .columnIndex(meta != null ? meta.columnIndex() : null)
                        .columnName(meta != null ? meta.leafHeaderName() : propertyName)
                        .fieldName(propertyName)
                        .invalidValue(violation.getInvalidValue())
                        .message(violation.getMessage())
                        .rowData(data)
                        .build());
            }
            ExcelMetricsRecorder.Holder.get().recordValidationEvent("jsr303");
        }

        // 若配置了自定义行级业务校验钩子，追加执行业务规则校验
        if (rowValidator != null) {
            ExcelRowData<T> rowRecord = new ExcelRowData<>(rowIndex, data);
            List<ExcelErrorRow> customErrors = new ArrayList<>();
            rowValidator.validate(rowRecord, err -> {
                if (err != null) {
                    customErrors.add(normalizeCustomError(err, rowIndex, data));
                }
            });
            if (!customErrors.isEmpty()) {
                if (currentErrors == null) {
                    currentErrors = customErrors;
                } else {
                    currentErrors.addAll(customErrors);
                }
                ExcelMetricsRecorder.Holder.get().recordValidationEvent("row_validator");
            }
        }

        if (currentErrors == null || currentErrors.isEmpty()) {
            acceptValidRow(rowIndex, data, context);
        } else {
            handleRowErrors(rowIndex, currentErrors, context);
        }
    }

    /**
     * 供直接单行驱动场景（如 CSV 引擎）上报单元格转换失败错误
     */
    public void recordDirectConvertError(int physicalRowIndex,
                                         Integer columnIndex,
                                         String columnName,
                                         String fieldName,
                                         Object invalidValue,
                                         String message) {
        checkCancelled();
        if (circuitBroken) {
            return;
        }
        totalReadRowCount++;
        enforceSyncRowLimit();
        ExcelMetricsRecorder.Holder.get().recordValidationEvent("convert_error");
        ExcelErrorRow errorRow = ExcelErrorRow.builder()
                .rowIndex(physicalRowIndex)
                .columnIndex(columnIndex)
                .columnName(columnName)
                .fieldName(fieldName)
                .invalidValue(invalidValue)
                .message(message)
                .rowData(null)
                .build();
        handleRowErrors(physicalRowIndex, Collections.singletonList(errorRow), null);
    }

    /**
     * 供直接单行驱动场景（如 CSV 引擎）校验表头行
     */
    public void validateDirectHeaderRow(Map<Integer, String> headMap) {
        checkCancelled();
        if (headerValidator != null) {
            headerValidator.invokeHeadMap(headMap, null);
        }
    }

    /**
     * 当触发错误行数熔断且 Fesod 跳过 {@link #doAfterAllAnalysed(AnalysisContext)} 时，幂等执行末批合法数据、剩余错误与最终进度刷出
     */
    public void flushIfCircuitBroken() {
        if (circuitBroken && !cancelled) {
            flushFinalState(lastContext);
        }
    }

    private void enforceSyncRowLimit() {
        boolean streamingValidMode = (dataConsumer != null || rowDataConsumer != null);
        if (!streamingValidMode && maxSyncRows > 0 && totalReadRowCount > maxSyncRows) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                    "Excel 数据行数超出同步读取安全上限（" + maxSyncRows + " 行），当前已读取 " + totalReadRowCount + " 行，请改用 readBatchWithValidation / readBatchRowsWithValidation 进行分批流式消费以防内存溢出");
        }
    }

    private void acceptValidRow(int rowIndex, T data, AnalysisContext context) {
        validRowCount++;
        if (rowDataConsumer != null) {
            validRowRecords.add(new ExcelRowData<>(rowIndex, data));
            if (validRowRecords.size() >= batchSize) {
                rowDataConsumer.accept(new ArrayList<>(validRowRecords));
                validRowRecords.clear();
            }
        } else if (dataConsumer != null) {
            validDataList.add(data);
            if (validDataList.size() >= batchSize) {
                dataConsumer.accept(new ArrayList<>(validDataList));
                validDataList.clear();
            }
        } else {
            validDataList.add(data);
            validRowRecords.add(new ExcelRowData<>(rowIndex, data));
        }
        notifyProgressIfNeeded(context);
    }

    private void handleRowErrors(int rowIndex, List<ExcelErrorRow> currentErrors, AnalysisContext context) {
        if (failFast) {
            throw new ExcelValidationException("Excel 第 " + rowIndex + " 行数据校验失败 (fail-fast)", currentErrors);
        }

        errorRowCountLong++;
        errorList.addAll(currentErrors);
        bufferedErrorRows++;

        if (streamingErrorConsumer != null && bufferedErrorRows >= errorBatchSize) {
            streamingErrorConsumer.accept(new ArrayList<>(errorList));
            errorList.clear();
            bufferedErrorRows = 0;
        }

        notifyProgressIfNeeded(context);

        if (!unlimitedErrorRows && errorRowCountLong >= maxErrorRows) {
            this.circuitBroken = true;
            ExcelMetricsRecorder.Holder.get().recordValidationEvent("circuit_broken");
            log.warn("Excel 导入错误行数达到或超出熔断阈值 [errorRowCount={}, maxErrorRows={}]，触发紧急熔断阻断后续解析", errorRowCountLong, maxErrorRows);
            flushFinalState(context);
        }
    }

    private ExcelErrorRow normalizeCustomError(ExcelErrorRow raw, int rowIndex, T data) {
        ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta = ExcelColumnMetadataResolver.resolve(targetClass);
        ExcelColumnMetadataResolver.ColumnMetadata meta = raw.getFieldName() != null
                ? entityMeta.getColumnByFieldName(raw.getFieldName())
                : null;
        return ExcelErrorRow.builder()
                .rowIndex(raw.getRowIndex() != null ? raw.getRowIndex() : rowIndex)
                .columnIndex(raw.getColumnIndex() != null ? raw.getColumnIndex() : (meta != null ? meta.columnIndex() : null))
                .columnName(raw.getColumnName() != null ? raw.getColumnName() : (meta != null ? meta.leafHeaderName() : raw.getFieldName()))
                .fieldName(raw.getFieldName())
                .invalidValue(raw.getInvalidValue())
                .message(raw.getMessage() != null ? raw.getMessage() : "业务规则校验失败")
                .rowData(raw.getRowData() != null ? raw.getRowData() : data)
                .build();
    }

    private void flushFinalState(AnalysisContext context) {
        if (finalFlushed || cancelled) {
            return;
        }
        finalFlushed = true;

        // 1. 表头校验收尾防卫
        if (headerValidator != null) {
            headerValidator.doAfterAllAnalysed(context);
        }

        // 2. 同步有界模式下，若启用合并单元格自动向下填充，先原地回填全部暂存行再执行 JSR-303 与自定义业务校验，
        // 避免带 @NotBlank/@NotNull 注解的合并列在回填前被误判为校验错误
        if (autoFillMergedRegion && !pendingMergedRows.isEmpty()) {
            if (!collectedMergedRegions.isEmpty()) {
                applyMergedRegionFill(targetClass, pendingMergedRows, collectedMergedRegions);
            }
            for (ExcelRowData<T> pending : pendingMergedRows) {
                if (circuitBroken) {
                    break;
                }
                validateAndDispatchRow(pending.rowIndex(), pending.data(), context);
            }
            pendingMergedRows.clear();
        }

        // 3. 消费剩余未满批的合法数据
        if (rowDataConsumer != null && !validRowRecords.isEmpty()) {
            rowDataConsumer.accept(new ArrayList<>(validRowRecords));
            validRowRecords.clear();
        } else if (dataConsumer != null && !validDataList.isEmpty()) {
            dataConsumer.accept(new ArrayList<>(validDataList));
            validDataList.clear();
        }

        // 4. 消费剩余未满批或全量聚合的错误信息
        if (streamingErrorConsumer != null && !errorList.isEmpty()) {
            streamingErrorConsumer.accept(new ArrayList<>(errorList));
            errorList.clear();
            bufferedErrorRows = 0;
        } else if (errorConsumer != null && !errorList.isEmpty()) {
            errorConsumer.accept(Collections.unmodifiableList(errorList));
        }

        // 5. 完结兜底上报最终进度快照与指标
        if (progressConsumer != null && (!progressEverReported || lastProgressReportedAtRow < totalReadRowCount)) {
            emitProgress(context);
        }
        ExcelMetricsRecorder metrics = ExcelMetricsRecorder.Holder.get();
        if (validRowCount > 0) {
            metrics.recordRows("import", "valid", validRowCount);
        }
        if (errorRowCountLong > 0) {
            metrics.recordRows("import", "error", errorRowCountLong);
        }
    }

    /**
     * 基于 Fesod 采集到的 {@link CellExtra} 合并单元格区间，将合并区首行主值回填至后续各行实体对应字段
     */
    public static <T> void applyMergedRegionFill(Class<T> targetClass,
                                                 List<ExcelRowData<T>> rowRecords,
                                                 List<CellExtra> mergedRegions) {
        if (targetClass == null || rowRecords == null || rowRecords.isEmpty()
                || mergedRegions == null || mergedRegions.isEmpty()) {
            return;
        }
        ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta = ExcelColumnMetadataResolver.resolve(targetClass);
        Map<Integer, Field> colToField = new HashMap<>(entityMeta.columns().size() * 2);
        for (ExcelColumnMetadataResolver.ColumnMetadata col : entityMeta.columns()) {
            colToField.put(col.columnIndex(), col.field());
        }
        // 建立 0-based Excel 行号 -> 实体实例索引（ExcelRowData.rowIndex 为 1-based）
        Map<Integer, T> rowIndexToBean = new HashMap<>(rowRecords.size() * 2);
        for (ExcelRowData<T> record : rowRecords) {
            if (record != null && record.data() != null) {
                rowIndexToBean.put(record.rowIndex() - 1, record.data());
            }
        }

        for (CellExtra region : mergedRegions) {
            Integer firstRow = region.getFirstRowIndex();
            Integer lastRow = region.getLastRowIndex();
            Integer firstCol = region.getFirstColumnIndex();
            Integer lastCol = region.getLastColumnIndex();
            if (firstRow == null || lastRow == null || firstCol == null || lastCol == null) {
                continue;
            }
            if (lastRow <= firstRow && lastCol <= firstCol) {
                continue;
            }
            T anchorBean = rowIndexToBean.get(firstRow);
            if (anchorBean == null) {
                continue;
            }
            Field anchorField = colToField.get(firstCol);
            if (anchorField == null) {
                continue;
            }
            try {
                anchorField.setAccessible(true);
                Object anchorVal = anchorField.get(anchorBean);
                if (anchorVal == null) {
                    continue;
                }
                for (int r = firstRow; r <= lastRow; r++) {
                    T targetBean = rowIndexToBean.get(r);
                    if (targetBean == null) {
                        continue;
                    }
                    for (int c = firstCol; c <= lastCol; c++) {
                        if (r == firstRow && c == firstCol) {
                            continue;
                        }
                        Field targetField = colToField.get(c);
                        if (targetField != null && targetField.getType().isAssignableFrom(anchorVal.getClass())) {
                            targetField.setAccessible(true);
                            if (targetField.get(targetBean) == null) {
                                targetField.set(targetBean, anchorVal);
                            }
                        }
                    }
                }
            } catch (Exception ex) {
                log.debug("合并单元格向下自动填充字段失败 [row={}..{}, col={}..{}]: {}",
                        firstRow, lastRow, firstCol, lastCol, ex.getMessage());
            }
        }
    }

    private static ExcelDataConvertException findConvertException(Throwable ex) {
        Throwable cursor = ex;
        for (int depth = 0; cursor != null && depth < 16; depth++) {
            if (cursor instanceof ExcelDataConvertException convertEx) {
                return convertEx;
            }
            cursor = cursor.getCause();
        }
        return null;
    }

    private static ExcelColumnMetadataResolver.ColumnMetadata resolveColumnMetadata(
            ExcelDataConvertException convertEx,
            ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta,
            Integer colIndex) {
        if (convertEx.getExcelContentProperty() != null && convertEx.getExcelContentProperty().getField() != null) {
            String name = convertEx.getExcelContentProperty().getField().getName();
            ExcelColumnMetadataResolver.ColumnMetadata byName = entityMeta.getColumnByFieldName(name);
            if (byName != null) {
                return byName;
            }
        }
        if (colIndex != null) {
            for (ExcelColumnMetadataResolver.ColumnMetadata col : entityMeta.columns()) {
                if (col.columnIndex() == colIndex) {
                    return col;
                }
            }
        }
        return null;
    }

    private static Object extractRawCellValue(CellData<?> cellData) {
        if (cellData == null) {
            return null;
        }
        if (cellData.getStringValue() != null) {
            return cellData.getStringValue();
        }
        if (cellData.getNumberValue() != null) {
            return cellData.getNumberValue();
        }
        if (cellData.getBooleanValue() != null) {
            return cellData.getBooleanValue();
        }
        return cellData.getData();
    }

    private static String buildConvertErrorMessage(ExcelDataConvertException ex, String columnName, Object invalidValue) {
        Throwable cause = ex.getCause();
        String reason = (cause != null && cause.getMessage() != null && !cause.getMessage().isBlank())
                ? cause.getMessage()
                : (ex.getMessage() != null ? ex.getMessage() : "格式无法转换");
        if (invalidValue != null) {
            return "列 [" + columnName + "] 数据格式转换失败，原始值 [" + invalidValue + "]：" + reason;
        }
        return "列 [" + columnName + "] 数据格式转换失败：" + reason;
    }

    private void checkCancelled() {
        if (cancelled) {
            throw new ExcelCancelledException(ExcelCancelledException.Operation.IMPORT, totalReadRowCount);
        }
        if ((cancelledChecker != null && cancelledChecker.getAsBoolean())
                || Thread.currentThread().isInterrupted()) {
            this.cancelled = true;
            discardPendingBuffers();
            throw new ExcelCancelledException(ExcelCancelledException.Operation.IMPORT, totalReadRowCount);
        }
    }

    private void discardPendingBuffers() {
        validDataList.clear();
        validRowRecords.clear();
        errorList.clear();
        collectedMergedRegions.clear();
        bufferedErrorRows = 0;
    }

    private void updateApproximateTotalRows(AnalysisContext context) {
        if (context != null && context.readSheetHolder() != null) {
            Integer approx = context.readSheetHolder().getApproximateTotalRowNumber();
            if (approx != null && approx >= 0) {
                this.lastApproximateTotalRows = approx;
            }
        }
    }

    private void notifyProgressIfNeeded(AnalysisContext context) {
        if (progressConsumer == null) {
            return;
        }
        if (totalReadRowCount - lastProgressReportedAtRow >= progressInterval) {
            emitProgress(context);
        }
    }

    private void emitProgress(AnalysisContext context) {
        updateApproximateTotalRows(context);
        lastProgressReportedAtRow = totalReadRowCount;
        progressEverReported = true;
        progressConsumer.accept(new ExcelReadProgress(
                totalReadRowCount,
                validRowCount,
                errorRowCountLong,
                lastApproximateTotalRows
        ));
    }

    public List<T> getValidDataList() {
        return Collections.unmodifiableList(validDataList);
    }

    public List<ExcelRowData<T>> getValidRowRecords() {
        return Collections.unmodifiableList(validRowRecords);
    }

    public List<ExcelErrorRow> getErrorList() {
        return Collections.unmodifiableList(errorList);
    }

    public boolean hasErrors() {
        return errorRowCountLong > 0L || !errorList.isEmpty();
    }

    public int getErrorRowCount() {
        return (int) Math.min(Integer.MAX_VALUE, errorRowCountLong);
    }

    public boolean isCircuitBroken() {
        return circuitBroken;
    }

    public int getMaxErrorRows() {
        return maxErrorRows;
    }

    public int getMaxSyncRows() {
        return maxSyncRows;
    }

    public int getTotalReadRows() {
        return (int) Math.min(Integer.MAX_VALUE, totalReadRowCount);
    }

    public long getTotalReadRowCount() {
        return totalReadRowCount;
    }

    public long getValidRowCount() {
        return validRowCount;
    }

    public long getErrorRowCountLong() {
        return errorRowCountLong;
    }

    public boolean isCancelled() {
        return cancelled;
    }

    public HeaderValidationStrategy getHeaderStrategy() {
        return headerStrategy;
    }

    public static int resolvePhysicalRowIndex(AnalysisContext context) {
        return (context != null && context.readRowHolder() != null)
                ? context.readRowHolder().getRowIndex() + 1
                : 1;
    }

    public ExcelReadResult<T> toResult() {
        return ExcelReadResult.<T>builder()
                .data(new ArrayList<>(validDataList))
                .rowRecords(new ArrayList<>(validRowRecords))
                .errors(new ArrayList<>(errorList))
                .circuitBroken(circuitBroken)
                .build();
    }

    private static Validator resolveDefaultValidator() {
        try {
            return ValidatorUtil.getValidator();
        } catch (Throwable ex) {
            log.warn("未能初始化默认 Validator，JSR-303 行级校验将降级跳过: {}", ex.getMessage());
            return null;
        }
    }

    /**
     * 流式行级校验监听器 Fluent 构建器
     */
    public static final class Builder<T> {

        private final Class<T> targetClass;
        private int batchSize = DEFAULT_BATCH_SIZE;
        private int maxErrorRows = DEFAULT_MAX_ERROR_ROWS;
        private boolean maxErrorRowsExplicitlySet = false;
        private boolean unlimitedErrorRows = false;
        private int maxSyncRows = 0;
        private boolean failFast = false;
        private HeaderValidationStrategy headerStrategy = HeaderValidationStrategy.DISABLED;
        private Consumer<List<T>> dataConsumer;
        private Consumer<List<ExcelRowData<T>>> rowDataConsumer;
        private Consumer<List<ExcelErrorRow>> errorConsumer;
        private Consumer<List<ExcelErrorRow>> streamingErrorConsumer;
        private int errorBatchSize = 0;
        private Consumer<ExcelReadProgress> progressConsumer;
        private int progressInterval = 0;
        private BooleanSupplier cancelledChecker;
        private Validator validator;
        private Class<?>[] validationGroups = EMPTY_GROUPS;
        private RowValidator<T> rowValidator;
        private boolean captureConvertException = true;
        private Consumer<CellExtra> extraConsumer;
        private boolean autoFillMergedRegion = false;

        private Builder(Class<T> targetClass) {
            Assert.notNull(targetClass, "targetClass 读取目标实体类型不可为空");
            this.targetClass = targetClass;
        }

        public Builder<T> batchSize(int batchSize) {
            Assert.isTrue(batchSize > 0, "batchSize 必须大于 0");
            this.batchSize = batchSize;
            return this;
        }

        public Builder<T> maxErrorRows(int maxErrorRows) {
            Assert.isTrue(maxErrorRows > 0, "maxErrorRows 必须大于 0；如需关闭错误行数熔断请调用 unlimitedErrorRows()");
            this.maxErrorRows = maxErrorRows;
            this.maxErrorRowsExplicitlySet = true;
            this.unlimitedErrorRows = false;
            return this;
        }

        public Builder<T> unlimitedErrorRows() {
            this.unlimitedErrorRows = true;
            return this;
        }

        public Builder<T> maxSyncRows(int maxSyncRows) {
            this.maxSyncRows = Math.max(0, maxSyncRows);
            return this;
        }

        public Builder<T> failFast(boolean failFast) {
            this.failFast = failFast;
            return this;
        }

        public Builder<T> headerStrategy(HeaderValidationStrategy headerStrategy) {
            this.headerStrategy = (headerStrategy != null) ? headerStrategy : HeaderValidationStrategy.DISABLED;
            return this;
        }

        public Builder<T> dataConsumer(Consumer<List<T>> dataConsumer) {
            this.dataConsumer = dataConsumer;
            return this;
        }

        public Builder<T> rowDataConsumer(Consumer<List<ExcelRowData<T>>> rowDataConsumer) {
            this.rowDataConsumer = rowDataConsumer;
            return this;
        }

        public Builder<T> errorConsumer(Consumer<List<ExcelErrorRow>> errorConsumer) {
            this.errorConsumer = errorConsumer;
            return this;
        }

        public Builder<T> streamingErrorConsumer(Consumer<List<ExcelErrorRow>> streamingErrorConsumer) {
            this.streamingErrorConsumer = streamingErrorConsumer;
            return this;
        }

        public Builder<T> errorBatchSize(int errorBatchSize) {
            Assert.isTrue(errorBatchSize > 0, "errorBatchSize 必须大于 0");
            this.errorBatchSize = errorBatchSize;
            return this;
        }

        public Builder<T> progressConsumer(Consumer<ExcelReadProgress> progressConsumer) {
            this.progressConsumer = progressConsumer;
            return this;
        }

        public Builder<T> progressInterval(int progressInterval) {
            Assert.isTrue(progressInterval > 0, "progressInterval 必须大于 0");
            this.progressInterval = progressInterval;
            return this;
        }

        public Builder<T> cancelledChecker(BooleanSupplier cancelledChecker) {
            this.cancelledChecker = cancelledChecker;
            return this;
        }

        public Builder<T> validator(Validator validator) {
            this.validator = validator;
            return this;
        }

        /**
         * 配置 JSR-303 分组校验接口数组（例如 {@code ValidationGroups.Create.class}，ADR-0027）
         */
        public Builder<T> validationGroups(Class<?>... groups) {
            this.validationGroups = (groups != null && groups.length > 0) ? Arrays.copyOf(groups, groups.length) : EMPTY_GROUPS;
            return this;
        }

        /**
         * 配置自定义行级业务规则校验钩子（用于跨字段关联与文件内重复判重）
         */
        public Builder<T> rowValidator(RowValidator<T> rowValidator) {
            this.rowValidator = rowValidator;
            return this;
        }

        /**
         * 配置是否捕获单元格类型转换异常并转译为 {@link ExcelErrorRow}（默认 true）
         */
        public Builder<T> captureConvertException(boolean captureConvertException) {
            this.captureConvertException = captureConvertException;
            return this;
        }

        /**
         * 配置附加单元格元数据（批注 / 超链接 / 合并单元格）回调消费者
         */
        public Builder<T> extraConsumer(Consumer<CellExtra> extraConsumer) {
            this.extraConsumer = extraConsumer;
            return this;
        }

        /**
         * 配置同步有界模式下是否自动将合并单元格首行值向下填充至合并区其余行（仅同步有界模式可用）
         */
        public Builder<T> autoFillMergedRegion(boolean autoFillMergedRegion) {
            this.autoFillMergedRegion = autoFillMergedRegion;
            return this;
        }

        public BatchValidationListener<T> build() {
            Assert.state(!(dataConsumer != null && rowDataConsumer != null),
                    "dataConsumer 与 rowDataConsumer 互斥，不可同时配置");
            Assert.state(!(errorConsumer != null && streamingErrorConsumer != null),
                    "errorConsumer 与 streamingErrorConsumer 互斥，不可同时配置");

            boolean effectiveUnlimited = this.unlimitedErrorRows
                    || (this.streamingErrorConsumer != null && !this.maxErrorRowsExplicitlySet);
            int effectiveErrorBatchSize = (this.errorBatchSize > 0) ? this.errorBatchSize : this.batchSize;
            int effectiveProgressInterval = (this.progressInterval > 0) ? this.progressInterval : this.batchSize;

            return new BatchValidationListener<>(
                    targetClass,
                    batchSize,
                    failFast,
                    maxErrorRows,
                    effectiveUnlimited,
                    maxSyncRows,
                    headerStrategy,
                    dataConsumer,
                    rowDataConsumer,
                    errorConsumer,
                    streamingErrorConsumer,
                    effectiveErrorBatchSize,
                    progressConsumer,
                    effectiveProgressInterval,
                    cancelledChecker,
                    validator,
                    validationGroups,
                    rowValidator,
                    captureConvertException,
                    extraConsumer,
                    autoFillMergedRegion
            );
        }
    }
}
