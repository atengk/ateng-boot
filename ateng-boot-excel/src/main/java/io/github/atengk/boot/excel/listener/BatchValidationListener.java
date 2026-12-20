package io.github.atengk.boot.excel.listener;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.SpringUtil;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.exception.ExcelCancelledException;
import io.github.atengk.boot.excel.exception.ExcelValidationException;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelReadProgress;
import io.github.atengk.boot.excel.model.ExcelReadResult;
import io.github.atengk.boot.excel.model.ExcelRowAware;
import io.github.atengk.boot.excel.model.ExcelRowData;
import io.github.atengk.boot.excel.util.ExcelColumnMetadataResolver;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.apache.fesod.sheet.context.AnalysisContext;
import org.apache.fesod.sheet.event.AnalysisEventListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.util.Assert;

import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Excel 行级数据校验与分批流式读取监听器
 * <p>
 * 基于 Jakarta Bean Validation (JSR-303/380) 规范逐行校验读取到的 Excel 数据实体，
 * 精确计算真实物理行号与列信息，集成前置表头契约校验 ({@link ExcelHeaderValidator})
 * 与错误行数熔断器 (Circuit Breaker)，支持错误聚合、快速失败与超限熔断。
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

    /**
     * 默认校验器懒加载互斥锁（虚拟线程友好，防 Carrier Pinning）
     */
    private static final ReentrantLock VALIDATOR_INIT_LOCK = new ReentrantLock();

    /**
     * 纯 JSR-303 兜底校验器单例（仅缓存与 Spring 容器生命周期无关的默认实例，惰性初始化）
     */
    private static volatile Validator fallbackValidator;

    private final Validator validator;
    private final Class<T> targetClass;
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

    private final List<T> validDataList = new ArrayList<>();
    private final List<ExcelRowData<T>> validRowRecords = new ArrayList<>();
    private final List<ExcelErrorRow> errorList = new ArrayList<>();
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

    /**
     * 构造默认错误聚合模式监听器（关闭表头校验，默认 500 行错误熔断）
     *
     * @param targetClass 读取映射的目标实体 Class（不可为空）
     */
    public BatchValidationListener(Class<T> targetClass) {
        this(targetClass, DEFAULT_BATCH_SIZE, false, DEFAULT_MAX_ERROR_ROWS, HeaderValidationStrategy.DISABLED, null, null, null);
    }

    /**
     * 构造支持指定 failFast 模式的监听器
     *
     * @param targetClass 读取映射的目标实体 Class（不可为空）
     * @param failFast    是否快速失败（true: 遇到第一个错误立即抛出异常中断；false: 聚合错误行）
     */
    public BatchValidationListener(Class<T> targetClass, boolean failFast) {
        this(targetClass, DEFAULT_BATCH_SIZE, failFast, DEFAULT_MAX_ERROR_ROWS, HeaderValidationStrategy.DISABLED, null, null, null);
    }

    /**
     * 构造指定表头校验策略的监听器
     *
     * @param targetClass    读取映射的目标实体 Class（不可为空）
     * @param headerStrategy 表头契约校验策略
     */
    public BatchValidationListener(Class<T> targetClass, HeaderValidationStrategy headerStrategy) {
        this(targetClass, DEFAULT_BATCH_SIZE, false, DEFAULT_MAX_ERROR_ROWS, headerStrategy, null, null, null);
    }

    /**
     * 构造指定表头校验策略与错误熔断阈值的监听器
     *
     * @param targetClass    读取映射的目标实体 Class（不可为空）
     * @param headerStrategy 表头契约校验策略
     * @param maxErrorRows   错误行数熔断阈值
     */
    public BatchValidationListener(Class<T> targetClass, HeaderValidationStrategy headerStrategy, int maxErrorRows) {
        this(targetClass, DEFAULT_BATCH_SIZE, false, maxErrorRows, headerStrategy, null, null, null);
    }

    /**
     * 构造支持注入 Validator 的监听器
     *
     * @param targetClass 读取映射的目标实体 Class（不可为空）
     * @param validator   自定义 Validator 校验器
     */
    public BatchValidationListener(Class<T> targetClass, Validator validator) {
        this(targetClass, DEFAULT_BATCH_SIZE, false, DEFAULT_MAX_ERROR_ROWS, HeaderValidationStrategy.DISABLED, null, null, validator);
    }

    /**
     * 构造支持注入 Validator 与指定 failFast 模式的监听器
     *
     * @param targetClass 读取映射的目标实体 Class（不可为空）
     * @param validator   自定义 Validator 校验器
     * @param failFast    是否快速失败
     */
    public BatchValidationListener(Class<T> targetClass, Validator validator, boolean failFast) {
        this(targetClass, DEFAULT_BATCH_SIZE, failFast, DEFAULT_MAX_ERROR_ROWS, HeaderValidationStrategy.DISABLED, null, null, validator);
    }

    /**
     * 构造支持注入 Validator、指定 failFast 模式与错误熔断阈值的监听器
     *
     * @param targetClass  读取映射的目标实体 Class（不可为空）
     * @param validator    自定义 Validator 校验器
     * @param failFast     是否快速失败
     * @param maxErrorRows 错误行数熔断阈值
     */
    public BatchValidationListener(Class<T> targetClass, Validator validator, boolean failFast, int maxErrorRows) {
        this(targetClass, DEFAULT_BATCH_SIZE, failFast, maxErrorRows, HeaderValidationStrategy.DISABLED, null, null, validator);
    }

    /**
     * 构造分批校验监听器
     *
     * @param targetClass     读取映射的目标实体 Class（不可为空）
     * @param batchSize       合法数据分批消费大小（大于 0）
     * @param failFast        是否快速失败（true: 首错即抛中断；false: 聚合错误）
     * @param dataConsumer    合法数据分批消费者（可为 null）
     * @param errorConsumer   聚合错误消费者（可为 null）
     * @param customValidator 自定义 Validator（为 null 时使用默认校验器单例）
     */
    public BatchValidationListener(Class<T> targetClass, int batchSize, boolean failFast,
                                   Consumer<List<T>> dataConsumer,
                                   Consumer<List<ExcelErrorRow>> errorConsumer,
                                   Validator customValidator) {
        this(targetClass, batchSize, failFast, DEFAULT_MAX_ERROR_ROWS, HeaderValidationStrategy.DISABLED, dataConsumer, errorConsumer, customValidator);
    }

    /**
     * 构造全功能分批校验监听器
     *
     * @param targetClass     读取映射的目标实体 Class（不可为空）
     * @param batchSize       合法数据分批消费大小（大于 0）
     * @param failFast        是否快速失败（true: 首错即抛中断；false: 聚合错误）
     * @param maxErrorRows    最大允许错误行数阈值（达到后触发熔断终止解析）
     * @param headerStrategy  表头契约校验策略（为 null 时默认 DISABLED）
     * @param dataConsumer    合法数据分批消费者（可为 null）
     * @param errorConsumer   聚合错误消费者（可为 null）
     * @param customValidator 自定义 Validator（为 null 时使用默认校验器单例）
     */
    public BatchValidationListener(Class<T> targetClass, int batchSize, boolean failFast,
                                   int maxErrorRows, HeaderValidationStrategy headerStrategy,
                                   Consumer<List<T>> dataConsumer,
                                   Consumer<List<ExcelErrorRow>> errorConsumer,
                                   Validator customValidator) {
        this(targetClass, batchSize, failFast, maxErrorRows, 0, headerStrategy, dataConsumer, errorConsumer, customValidator);
    }

    /**
     * 构造支持同步安全行数上限的全功能分批校验监听器
     *
     * @param targetClass     读取映射的目标实体 Class（不可为空）
     * @param batchSize       合法数据分批消费大小（大于 0）
     * @param failFast        是否快速失败（true: 首错即抛中断；false: 聚合错误）
     * @param maxErrorRows    最大允许错误行数阈值（达到后触发熔断终止解析）
     * @param maxSyncRows     同步全量聚合模式下的最大允许读取行数上限（<= 0 表示不限制，仅在 dataConsumer 为空时生效）
     * @param headerStrategy  表头契约校验策略（为 null 时默认 DISABLED）
     * @param dataConsumer    合法数据分批消费者（可为 null）
     * @param errorConsumer   聚合错误消费者（可为 null）
     * @param customValidator 自定义 Validator（为 null 时使用默认校验器单例）
     */
    public BatchValidationListener(Class<T> targetClass, int batchSize, boolean failFast,
                                   int maxErrorRows, int maxSyncRows, HeaderValidationStrategy headerStrategy,
                                   Consumer<List<T>> dataConsumer,
                                   Consumer<List<ExcelErrorRow>> errorConsumer,
                                   Validator customValidator) {
        this(targetClass, batchSize, failFast, maxErrorRows, false, maxSyncRows, headerStrategy,
                dataConsumer, null, errorConsumer, null, batchSize, null, batchSize, null, customValidator);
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
                                    Validator customValidator) {
        Assert.notNull(targetClass, "targetClass 读取目标实体类型不可为空");
        Assert.state(!(dataConsumer != null && rowDataConsumer != null),
                "dataConsumer 与 rowDataConsumer 互斥，不可同时配置");
        Assert.state(!(errorConsumer != null && streamingErrorConsumer != null),
                "errorConsumer 与 streamingErrorConsumer 互斥，不可同时配置");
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
    }

    /**
     * 创建支持 1-based 物理行号回调、流式错误消费、进度监听与实时取消探针的监听器构建器
     *
     * @param targetClass 读取映射的目标实体 Class（不可为空）
     * @param <T>         数据实体泛型
     * @return Fluent 构建器实例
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
    public void invoke(T data, AnalysisContext context) {
        this.lastContext = context;
        checkCancelled();
        if (circuitBroken || data == null) {
            return;
        }

        // 0. 同步全量聚合模式安全行数上限防卫（流式消费 dataConsumer / rowDataConsumer 任一启用时不限制）
        totalReadRowCount++;
        updateApproximateTotalRows(context);
        boolean streamingValidMode = (dataConsumer != null || rowDataConsumer != null);
        if (!streamingValidMode && maxSyncRows > 0 && totalReadRowCount > maxSyncRows) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                    "Excel 数据行数超出同步读取安全上限（" + maxSyncRows + " 行），当前已读取 " + totalReadRowCount + " 行，请改用 readBatchWithValidation / readBatchRowsWithValidation 进行分批流式消费以防内存溢出");
        }

        // 1. 获取当前物理行号（从 1 开始，如表头占 1 行则首行数据为 2；多级表头及跳过空行均由 Fesod 原生行号精确对齐）
        int rowIndex = resolvePhysicalRowIndex(context);
        if (data instanceof ExcelRowAware rowAware) {
            rowAware.setRowIndex(rowIndex);
        }

        // 2. 执行 JSR-303 规则校验
        Set<ConstraintViolation<T>> violations = validator != null
                ? validator.validate(data)
                : Collections.emptySet();

        if (violations.isEmpty()) {
            // 校验通过：按流式物理行号视图、流式纯实体或同步全量模式分别收集/消费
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
            return;
        }

        // 3. 校验失败：解析结构化错误行信息
        ExcelColumnMetadataResolver.EntityColumnMetadata entityMeta = ExcelColumnMetadataResolver.resolve(targetClass);
        List<ExcelErrorRow> currentErrors = new ArrayList<>();

        for (ConstraintViolation<T> violation : violations) {
            String propertyName = violation.getPropertyPath().toString();
            ExcelColumnMetadataResolver.ColumnMetadata meta = entityMeta.getColumnByFieldName(propertyName);

            ExcelErrorRow errorRow = ExcelErrorRow.builder()
                    .rowIndex(rowIndex)
                    .columnIndex(meta != null ? meta.columnIndex() : null)
                    .columnName(meta != null ? meta.leafHeaderName() : propertyName)
                    .fieldName(propertyName)
                    .invalidValue(violation.getInvalidValue())
                    .message(violation.getMessage())
                    .rowData(data)
                    .build();

            currentErrors.add(errorRow);
        }

        // 4. 模式分支判断
        if (failFast) {
            // 快速失败：立即中断读取并抛出异常
            throw new ExcelValidationException("Excel 第 " + rowIndex + " 行数据校验失败 (fail-fast)", currentErrors);
        }

        // 错误聚合或流式错误消费模式：累计错误并按需触发分批刷出与熔断阈值探测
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
            log.warn("Excel 导入错误行数达到或超出熔断阈值 [errorRowCount={}, maxErrorRows={}]，触发紧急熔断阻断后续解析", errorRowCountLong, maxErrorRows);
            flushFinalState(context);
        }
    }

    @Override
    public void doAfterAllAnalysed(AnalysisContext context) {
        this.lastContext = context;
        checkCancelled();
        flushFinalState(context);
    }

    /**
     * 当触发错误行数熔断且 Fesod 跳过 {@link #doAfterAllAnalysed(AnalysisContext)} 时，幂等执行末批合法数据、剩余错误与最终进度刷出
     */
    public void flushIfCircuitBroken() {
        if (circuitBroken && !cancelled) {
            flushFinalState(lastContext);
        }
    }

    private void flushFinalState(AnalysisContext context) {
        if (finalFlushed || cancelled) {
            return;
        }
        finalFlushed = true;

        // 1. 若存在表头校验器，做收尾契约防卫
        if (headerValidator != null) {
            headerValidator.doAfterAllAnalysed(context);
        }

        // 2. 消费剩余未满批的合法数据
        if (rowDataConsumer != null && !validRowRecords.isEmpty()) {
            rowDataConsumer.accept(new ArrayList<>(validRowRecords));
            validRowRecords.clear();
        } else if (dataConsumer != null && !validDataList.isEmpty()) {
            dataConsumer.accept(new ArrayList<>(validDataList));
            validDataList.clear();
        }

        // 3. 消费剩余未满批或全量聚合的错误信息
        if (streamingErrorConsumer != null && !errorList.isEmpty()) {
            streamingErrorConsumer.accept(new ArrayList<>(errorList));
            errorList.clear();
            bufferedErrorRows = 0;
        } else if (errorConsumer != null && !errorList.isEmpty()) {
            errorConsumer.accept(Collections.unmodifiableList(errorList));
        }

        // 4. 完结兜底上报最终进度快照
        if (progressConsumer != null && (!progressEverReported || lastProgressReportedAtRow < totalReadRowCount)) {
            emitProgress(context);
        }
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

    /**
     * 获取解析成功的合法数据列表
     */
    public List<T> getValidDataList() {
        return Collections.unmodifiableList(validDataList);
    }

    /**
     * 获取携带 1-based 物理行号的合法数据只读记录视图列表
     *
     * @return {@link ExcelRowData} 只读列表
     */
    public List<ExcelRowData<T>> getValidRowRecords() {
        return Collections.unmodifiableList(validRowRecords);
    }

    /**
     * 获取解析失败的全部结构化错误行集合
     */
    public List<ExcelErrorRow> getErrorList() {
        return Collections.unmodifiableList(errorList);
    }

    /**
     * 是否存在校验错误（兼容终态聚合与流式已刷出清缓冲场景）
     *
     * @return true 若存在至少一条错误
     */
    public boolean hasErrors() {
        return errorRowCountLong > 0L || !errorList.isEmpty();
    }

    /**
     * 获取当前校验失败的物理错误行数
     *
     * @return 错误行数计数
     */
    public int getErrorRowCount() {
        return (int) Math.min(Integer.MAX_VALUE, errorRowCountLong);
    }

    /**
     * 是否触发了错误行数熔断
     *
     * @return true 若达到 maxErrorRows 阈值已熔断
     */
    public boolean isCircuitBroken() {
        return circuitBroken;
    }

    /**
     * 获取当前生效的错误行熔断阈值
     */
    public int getMaxErrorRows() {
        return maxErrorRows;
    }

    /**
     * 获取当前生效的同步全量读取安全行数上限
     *
     * @return 安全行数上限（<= 0 表示不限制）
     */
    public int getMaxSyncRows() {
        return maxSyncRows;
    }

    /**
     * 获取累计解析的非空数据行总数
     *
     * @return 非空数据行总数
     */
    public int getTotalReadRows() {
        return (int) Math.min(Integer.MAX_VALUE, totalReadRowCount);
    }

    /**
     * 获取累计解析的非空数据行总数（长整型）
     *
     * @return 非空数据行总数
     */
    public long getTotalReadRowCount() {
        return totalReadRowCount;
    }

    /**
     * 获取累计通过校验的合法行数
     *
     * @return 合法行数
     */
    public long getValidRowCount() {
        return validRowCount;
    }

    /**
     * 获取累计校验失败的物理错误行数（长整型）
     *
     * @return 物理错误行数
     */
    public long getErrorRowCountLong() {
        return errorRowCountLong;
    }

    /**
     * 是否因取消探针或线程中断终止读取
     *
     * @return true 若已取消
     */
    public boolean isCancelled() {
        return cancelled;
    }

    /**
     * 获取当前表头契约校验策略
     */
    public HeaderValidationStrategy getHeaderStrategy() {
        return headerStrategy;
    }

    /**
     * 解析当前解析上下文对应的 1-based Excel 物理行号
     *
     * @param context Apache Fesod 解析上下文
     * @return 1-based 物理行号（上下文缺失时保底返回 1）
     */
    public static int resolvePhysicalRowIndex(AnalysisContext context) {
        return (context != null && context.readRowHolder() != null)
                ? context.readRowHolder().getRowIndex() + 1
                : 1;
    }

    /**
     * 将当前校验解析状态转换为只读的 ExcelReadResult 复合对象
     *
     * @return 结构化读取与校验结果
     */
    public ExcelReadResult<T> toResult() {
        return ExcelReadResult.<T>builder()
                .data(new ArrayList<>(validDataList))
                .rowRecords(new ArrayList<>(validRowRecords))
                .errors(new ArrayList<>(errorList))
                .circuitBroken(circuitBroken)
                .build();
    }

    private static Validator resolveDefaultValidator() {
        // 1. 优先尝试从当前活跃 Spring 容器动态获取受管 Validator Bean（禁止静态缓存，防止上下文切换或销毁后持有失效 BeanFactory）
        try {
            if (SpringUtil.isInitialized()) {
                ApplicationContext context = SpringUtil.getApplicationContext();
                if (!(context instanceof ConfigurableApplicationContext configurable) || configurable.isActive()) {
                    Validator springValidator = context.getBean(Validator.class);
                    if (springValidator != null) {
                        return springValidator;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Spring 上下文未就绪、已关闭或未注册 Validator，降级到纯 JSR-303 兜底校验器
        }

        // 2. 降级使用静态缓存的纯 JSR-303 兜底校验器
        return getOrCreateFallbackValidator();
    }

    private static Validator getOrCreateFallbackValidator() {
        if (fallbackValidator == null) {
            VALIDATOR_INIT_LOCK.lock();
            try {
                if (fallbackValidator == null) {
                    fallbackValidator = initFallbackValidator();
                }
            } finally {
                if (VALIDATOR_INIT_LOCK.isHeldByCurrentThread()) {
                    VALIDATOR_INIT_LOCK.unlock();
                }
            }
        }
        return fallbackValidator;
    }

    private static Validator initFallbackValidator() {
        try {
            ValidatorFactory factory = Validation.buildDefaultValidatorFactory();
            return factory.getValidator();
        } catch (Exception ex) {
            try {
                // 降级使用零 EL 依赖的 ParameterMessageInterpolator
                Class<?> interpolatorClass = Class.forName("org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator");
                Object interpolator = interpolatorClass.getDeclaredConstructor().newInstance();
                ValidatorFactory factory = Validation.byDefaultProvider()
                        .configure()
                        .messageInterpolator((jakarta.validation.MessageInterpolator) interpolator)
                        .buildValidatorFactory();
                return factory.getValidator();
            } catch (Throwable innerEx) {
                log.warn("未能初始化默认 Validator，JSR-303 行级校验将降级跳过: {}", ex.getMessage());
                return null;
            }
        }
    }

    /**
     * 流式行级校验监听器 Fluent 构建器
     * <p>
     * 统一配置无侵入 1-based 物理行号回调（{@code rowDataConsumer}）、O(batchSize) 流式错误消费（{@code streamingErrorConsumer}）、
     * 节流读取进度快照（{@code progressConsumer}）与实时取消探针（{@code cancelledChecker}）。
     * </p>
     *
     * @param <T> 数据实体泛型
     * @author Ateng
     * @since 2026-12-14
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

        private Builder(Class<T> targetClass) {
            Assert.notNull(targetClass, "targetClass 读取目标实体类型不可为空");
            this.targetClass = targetClass;
        }

        /**
         * 设置合法数据分批消费大小（必须大于 0，默认 1000）
         */
        public Builder<T> batchSize(int batchSize) {
            Assert.isTrue(batchSize > 0, "batchSize 必须大于 0");
            this.batchSize = batchSize;
            return this;
        }

        /**
         * 设置最大允许错误行数熔断阈值（必须大于 0；如需关闭熔断请调用 {@link #unlimitedErrorRows()}）
         */
        public Builder<T> maxErrorRows(int maxErrorRows) {
            Assert.isTrue(maxErrorRows > 0, "maxErrorRows 必须大于 0；如需关闭错误行数熔断请调用 unlimitedErrorRows()");
            this.maxErrorRows = maxErrorRows;
            this.maxErrorRowsExplicitlySet = true;
            this.unlimitedErrorRows = false;
            return this;
        }

        /**
         * 显式关闭错误行数熔断限制（适用于配合 {@link #streamingErrorConsumer(Consumer)} 全量流式落盘纠错文件的场景）
         */
        public Builder<T> unlimitedErrorRows() {
            this.unlimitedErrorRows = true;
            return this;
        }

        /**
         * 设置同步全量聚合模式的最大允许读取行数上限（<= 0 表示不限制，仅在未设置流式消费回调时生效）
         */
        public Builder<T> maxSyncRows(int maxSyncRows) {
            this.maxSyncRows = Math.max(0, maxSyncRows);
            return this;
        }

        /**
         * 设置是否遇到首个校验错误立即抛出 {@link ExcelValidationException}
         */
        public Builder<T> failFast(boolean failFast) {
            this.failFast = failFast;
            return this;
        }

        /**
         * 设置前置表头契约校验策略
         */
        public Builder<T> headerStrategy(HeaderValidationStrategy headerStrategy) {
            this.headerStrategy = (headerStrategy != null) ? headerStrategy : HeaderValidationStrategy.DISABLED;
            return this;
        }

        /**
         * 设置纯实体分批消费者（与 {@link #rowDataConsumer(Consumer)} 互斥）
         */
        public Builder<T> dataConsumer(Consumer<List<T>> dataConsumer) {
            this.dataConsumer = dataConsumer;
            return this;
        }

        /**
         * 设置携带 1-based 物理行号的合法记录分批消费者（与 {@link #dataConsumer(Consumer)} 互斥，无需 DTO 实现 {@link ExcelRowAware}）
         */
        public Builder<T> rowDataConsumer(Consumer<List<ExcelRowData<T>>> rowDataConsumer) {
            this.rowDataConsumer = rowDataConsumer;
            return this;
        }

        /**
         * 设置终态全量错误聚合消费者（仅在解析完结时一次性回调，与 {@link #streamingErrorConsumer(Consumer)} 互斥）
         */
        public Builder<T> errorConsumer(Consumer<List<ExcelErrorRow>> errorConsumer) {
            this.errorConsumer = errorConsumer;
            return this;
        }

        /**
         * 设置 O(batchSize) 流式分批错误消费者（每累计满 {@link #errorBatchSize(int)} 个错误行立即回调并释放内存；
         * 未显式调用 {@link #maxErrorRows(int)} 时默认不限错误行数）
         */
        public Builder<T> streamingErrorConsumer(Consumer<List<ExcelErrorRow>> streamingErrorConsumer) {
            this.streamingErrorConsumer = streamingErrorConsumer;
            return this;
        }

        /**
         * 设置流式错误刷批大小（默认跟随 {@link #batchSize(int)}）
         */
        public Builder<T> errorBatchSize(int errorBatchSize) {
            Assert.isTrue(errorBatchSize > 0, "errorBatchSize 必须大于 0");
            this.errorBatchSize = errorBatchSize;
            return this;
        }

        /**
         * 设置读取进度快照监听器（默认按 {@link #batchSize(int)} 节流触发并在完结时兜底上报）
         */
        public Builder<T> progressConsumer(Consumer<ExcelReadProgress> progressConsumer) {
            this.progressConsumer = progressConsumer;
            return this;
        }

        /**
         * 设置读取进度回调的行数间隔（默认跟随 {@link #batchSize(int)}）
         */
        public Builder<T> progressInterval(int progressInterval) {
            Assert.isTrue(progressInterval > 0, "progressInterval 必须大于 0");
            this.progressInterval = progressInterval;
            return this;
        }

        /**
         * 设置外部取消探针（同步联动 {@link Thread#isInterrupted()}；触发取消时立即中断读取并抛出 {@link ExcelCancelledException}）
         */
        public Builder<T> cancelledChecker(BooleanSupplier cancelledChecker) {
            this.cancelledChecker = cancelledChecker;
            return this;
        }

        /**
         * 设置自定义 Jakarta {@link Validator}
         */
        public Builder<T> validator(Validator validator) {
            this.validator = validator;
            return this;
        }

        /**
         * 构建流式行级校验监听器实例
         *
         * @return {@link BatchValidationListener}
         */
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
                    validator
            );
        }
    }
}
