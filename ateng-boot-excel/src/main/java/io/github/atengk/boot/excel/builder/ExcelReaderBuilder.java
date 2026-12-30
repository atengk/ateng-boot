package io.github.atengk.boot.excel.builder;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.excel.enums.HeaderValidationStrategy;
import io.github.atengk.boot.excel.exception.ExcelCancelledException;
import io.github.atengk.boot.excel.listener.BatchValidationListener;
import io.github.atengk.boot.excel.listener.ExcelHeaderValidator;
import io.github.atengk.boot.excel.listener.RowValidator;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelMultiSheetResult;
import io.github.atengk.boot.excel.model.ExcelReadProgress;
import io.github.atengk.boot.excel.model.ExcelRowAware;
import io.github.atengk.boot.excel.model.ExcelRowData;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.ExcelReader;
import org.apache.fesod.sheet.FesodSheet;
import org.apache.fesod.sheet.context.AnalysisContext;
import org.apache.fesod.sheet.enums.CellExtraTypeEnum;
import org.apache.fesod.sheet.event.AnalysisEventListener;
import org.apache.fesod.sheet.metadata.CellExtra;
import org.apache.fesod.sheet.read.builder.ExcelReaderSheetBuilder;
import org.apache.fesod.sheet.read.listener.ReadListener;
import org.apache.fesod.sheet.read.metadata.ReadSheet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Excel 异构多工作表流式读取构建器
 * <p>
 * 支持在单次 I/O 流生命周期内为同一个工作簿编排多个不同工作表（Sheet）的读取契约，
 * 支持按 0-based 索引寻址或表名称寻址、绑定异构强类型数据模型、分批流式消费回调与全量聚合双模读取，
 * 并支持 JSR-303 行级校验、表头契约校验与跨表错误聚合。
 * 实现了 {@link AutoCloseable} 与 {@link Closeable}，确保在读取完成后绝对确定性地释放底层流句柄与临时文件。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-28
 */
public class ExcelReaderBuilder implements AutoCloseable, Closeable {

    private static final Logger log = LoggerFactory.getLogger(ExcelReaderBuilder.class);

    private final InputStream inputStream;
    private final List<SheetDefinition<?>> sheetDefinitions = new ArrayList<>();

    private int defaultBatchSize = 1000;
    private int maxRows = 100_000;
    private int maxTotalRows = 200_000;
    private int defaultHeadRowNumber = 1;
    private boolean autoCloseStream = true;
    private String password;
    private boolean defaultValidate = false;
    private boolean defaultFailFast = false;
    private HeaderValidationStrategy defaultHeaderStrategy = HeaderValidationStrategy.DISABLED;
    private int defaultMaxErrorRows = BatchValidationListener.DEFAULT_MAX_ERROR_ROWS;
    private Class<?>[] defaultValidationGroups;
    private boolean defaultCaptureConvertException = true;
    private Consumer<List<ExcelErrorRow>> streamingErrorConsumer;
    private int errorBatchSize = 0;
    private Consumer<ExcelReadProgress> progressConsumer;
    private int progressInterval = 0;
    private BooleanSupplier cancelledChecker;
    private final Set<CellExtraTypeEnum> extraReadTypes = EnumSet.noneOf(CellExtraTypeEnum.class);
    private Consumer<CellExtra> extraConsumer;
    private boolean autoFillMergedRegion = false;
    private boolean closed = false;
    private final List<AutoCloseable> cleanupResources = new ArrayList<>();

    /**
     * 基于输入流构造读取构建器
     *
     * @param inputStream 输入流（不可为空）
     */
    public ExcelReaderBuilder(InputStream inputStream) {
        Assert.notNull(inputStream, "InputStream 输入流不可为空");
        this.inputStream = inputStream;
    }

    /**
     * 基于输入流、默认分批大小与最大同步行数上限构造读取构建器
     *
     * @param inputStream      输入流（不可为空）
     * @param defaultBatchSize 默认分批大小
     * @param maxRows          单个 Sheet 最大同步读取行数限制（0 或负数表示无限制）
     */
    public ExcelReaderBuilder(InputStream inputStream, int defaultBatchSize, int maxRows) {
        Assert.notNull(inputStream, "InputStream 输入流不可为空");
        this.inputStream = inputStream;
        if (defaultBatchSize > 0) {
            this.defaultBatchSize = defaultBatchSize;
        }
        this.maxRows = maxRows;
    }

    /**
     * 配置流式分批读取时的默认批次大小
     *
     * @param batchSize 批次大小（必须大于 0）
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder defaultBatchSize(int batchSize) {
        Assert.isTrue(batchSize > 0, "batchSize 必须大于 0");
        this.defaultBatchSize = batchSize;
        return this;
    }

    /**
     * 配置单个 Sheet 聚合模式下的最大同步读取行数上限（熔断防 OOM）
     *
     * @param maxRows 最大允许行数（0 或负数表示不设上限）
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder maxRows(int maxRows) {
        this.maxRows = maxRows;
        return this;
    }

    /**
     * 配置全表累计聚合读取的最大总行数上限（熔断防 OOM）
     *
     * @param maxTotalRows 最大累计允许行数（0 或负数表示不设上限）
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder maxTotalRows(int maxTotalRows) {
        this.maxTotalRows = maxTotalRows;
        return this;
    }

    /**
     * 配置全局默认表头所占行数
     *
     * @param headRowNumber 表头行数（默认 1）
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder headRowNumber(int headRowNumber) {
        Assert.isTrue(headRowNumber >= 0, "headRowNumber 表头行数不可为负数");
        this.defaultHeadRowNumber = headRowNumber;
        return this;
    }

    /**
     * 配置读取完毕后是否自动闭合 InputStream 输入流
     *
     * @param autoCloseStream 是否自动闭合输入流（默认 true）
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder autoCloseStream(boolean autoCloseStream) {
        this.autoCloseStream = autoCloseStream;
        return this;
    }

    /**
     * 配置读取加密工作簿的访问密码
     *
     * @param password 工作簿密码
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder password(String password) {
        this.password = password;
        return this;
    }

    /**
     * 开启全工作簿默认 JSR-303 行级数据校验（默认按错误聚合模式收集跨表错误）
     *
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder validate() {
        this.defaultValidate = true;
        return this;
    }

    /**
     * 配置全工作簿默认是否开启 JSR-303 行级数据校验
     *
     * @param validate 是否开启校验（默认 false）
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder validate(boolean validate) {
        this.defaultValidate = validate;
        return this;
    }

    /**
     * 配置全工作簿默认校验模式是否为快速失败（fail-fast）
     *
     * @param failFast true 遇到首个错误行立即抛出 {@link io.github.atengk.boot.excel.exception.ExcelValidationException}；
     *                 false 聚合各 Sheet 校验错误不中断（默认 false）
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder failFast(boolean failFast) {
        this.defaultFailFast = failFast;
        return this;
    }

    /**
     * 配置全工作簿默认表头契约校验策略
     *
     * @param headerStrategy 表头校验策略（默认 {@link HeaderValidationStrategy#DISABLED}）
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder headerStrategy(HeaderValidationStrategy headerStrategy) {
        this.defaultHeaderStrategy = headerStrategy != null ? headerStrategy : HeaderValidationStrategy.DISABLED;
        return this;
    }

    /**
     * 配置开启行级校验时单个工作表允许聚合的最大错误行数阈值
     *
     * @param maxErrorRows 最大错误行数阈值（必须大于 0）
     * @return 当前构建器实例
     */
    public ExcelReaderBuilder maxErrorRows(int maxErrorRows) {
        Assert.isTrue(maxErrorRows > 0, "maxErrorRows 必须大于 0");
        this.defaultMaxErrorRows = maxErrorRows;
        return this;
    }

    /**
     * 配置全局默认 JSR-303 分组校验接口数组（例如 {@code ValidationGroups.Create.class}）
     */
    public ExcelReaderBuilder validationGroups(Class<?>... groups) {
        this.defaultValidationGroups = (groups != null && groups.length > 0) ? Arrays.copyOf(groups, groups.length) : null;
        return this;
    }

    /**
     * 配置开启校验时是否捕获单元格类型转换异常并转译为结构化 {@link ExcelErrorRow}（默认 true）
     */
    public ExcelReaderBuilder captureConvertException(boolean captureConvertException) {
        this.defaultCaptureConvertException = captureConvertException;
        return this;
    }

    /**
     * 配置 O(batchSize) 流式错误分批消费者（避免海量错误行在内存中全量堆积）
     */
    public ExcelReaderBuilder streamingErrorConsumer(Consumer<List<ExcelErrorRow>> streamingErrorConsumer) {
        this.streamingErrorConsumer = streamingErrorConsumer;
        return this;
    }

    /**
     * 配置流式错误刷批大小（默认跟随 {@code defaultBatchSize}）
     */
    public ExcelReaderBuilder errorBatchSize(int errorBatchSize) {
        Assert.isTrue(errorBatchSize > 0, "errorBatchSize 必须大于 0");
        this.errorBatchSize = errorBatchSize;
        return this;
    }

    /**
     * 配置流式读取进度监听器
     */
    public ExcelReaderBuilder progressConsumer(Consumer<ExcelReadProgress> progressConsumer) {
        this.progressConsumer = progressConsumer;
        return this;
    }

    /**
     * 配置读取进度回调间隔行数
     */
    public ExcelReaderBuilder progressInterval(int progressInterval) {
        Assert.isTrue(progressInterval > 0, "progressInterval 必须大于 0");
        this.progressInterval = progressInterval;
        return this;
    }

    /**
     * 配置外部实时取消探针（同步联动 {@link Thread#isInterrupted()}）
     */
    public ExcelReaderBuilder cancelledChecker(BooleanSupplier cancelledChecker) {
        this.cancelledChecker = cancelledChecker;
        return this;
    }

    /**
     * 开启读取工作表附加元数据（合并单元格 {@code MERGE}、批注 {@code COMMENT}、超链接 {@code HYPERLINK}）
     */
    public ExcelReaderBuilder extraRead(CellExtraTypeEnum... extraTypes) {
        if (extraTypes != null) {
            for (CellExtraTypeEnum type : extraTypes) {
                if (type != null) {
                    this.extraReadTypes.add(type);
                }
            }
        }
        return this;
    }

    /**
     * 注册工作表附加元数据（合并单元格/批注/超链接）回调消费者
     */
    public ExcelReaderBuilder extraConsumer(Consumer<CellExtra> extraConsumer) {
        this.extraConsumer = extraConsumer;
        return this;
    }

    /**
     * 同步有界模式下开启合并单元格值自动向下填充（自动启用 {@code CellExtraTypeEnum.MERGE}；无界流式分批模式下将 Fail-Fast 拒绝）
     */
    public ExcelReaderBuilder autoFillMergedRegion(boolean autoFillMergedRegion) {
        this.autoFillMergedRegion = autoFillMergedRegion;
        if (autoFillMergedRegion) {
            this.extraReadTypes.add(CellExtraTypeEnum.MERGE);
        }
        return this;
    }

    /**
     * 按工作表索引注册强类型模型、行级物理行号分批消费回调（防 OOM 流式消费）
     */
    public <T> ExcelReaderBuilder sheetRows(int sheetNo, Class<T> clazz, int batchSize, Consumer<List<ExcelRowData<T>>> rowDataConsumer) {
        return sheetInternal(sheetNo, null, clazz, null, batchSize, null, rowDataConsumer, null, null, null, null, null);
    }

    /**
     * 按工作表名称注册强类型模型、行级物理行号分批消费回调（防 OOM 流式消费）
     */
    public <T> ExcelReaderBuilder sheetRows(String sheetName, Class<T> clazz, int batchSize, Consumer<List<ExcelRowData<T>>> rowDataConsumer) {
        return sheetInternal(null, sheetName, clazz, null, batchSize, null, rowDataConsumer, null, null, null, null, null);
    }

    /**
     * 按工作表索引注册强类型实体模型并挂载自定义行级业务校验器（自动启用校验）
     */
    public <T> ExcelReaderBuilder sheetWithRowValidator(int sheetNo, Class<T> clazz, RowValidator<T> rowValidator) {
        return sheetInternal(sheetNo, null, clazz, null, null, null, null, null, true, null, null, rowValidator);
    }

    /**
     * 按工作表名称注册强类型实体模型并挂载自定义行级业务校验器（自动启用校验）
     */
    public <T> ExcelReaderBuilder sheetWithRowValidator(String sheetName, Class<T> clazz, RowValidator<T> rowValidator) {
        return sheetInternal(null, sheetName, clazz, null, null, null, null, null, true, null, null, rowValidator);
    }

    // ==================== 聚合同步模式 Sheet 绑定 ====================

    /**
     * 按工作表索引（0-based）注册强类型实体模型（聚合返回模式）
     *
     * @param sheetNo 工作表索引（从 0 开始）
     * @param clazz   目标实体类型 Class（不可为空）
     * @param <T>     实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz) {
        return sheet(sheetNo, null, clazz, null, null, null, null, null, null, null);
    }

    /**
     * 按工作表名称注册强类型实体模型（聚合返回模式）
     *
     * @param sheetName 工作表名称（不可为空）
     * @param clazz     目标实体类型 Class（不可为空）
     * @param <T>       实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz) {
        return sheet(null, sheetName, clazz, null, null, null, null, null, null, null);
    }

    /**
     * 按工作表索引与名称共同注册强类型实体模型（聚合返回模式）
     *
     * @param sheetNo   工作表索引（从 0 开始）
     * @param sheetName 工作表名称
     * @param clazz     目标实体类型 Class（不可为空）
     * @param <T>       实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, String sheetName, Class<T> clazz) {
        return sheet(sheetNo, sheetName, clazz, null, null, null, null, null, null, null);
    }

    /**
     * 按工作表索引注册强类型实体模型，并指定表头行数（聚合返回模式）
     *
     * @param sheetNo       工作表索引（从 0 开始）
     * @param clazz         目标实体类型 Class（不可为空）
     * @param headRowNumber 表头行数
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz, int headRowNumber) {
        return sheet(sheetNo, null, clazz, headRowNumber, null, null, null, null, null, null);
    }

    /**
     * 按工作表名称注册强类型实体模型，并指定表头行数（聚合返回模式）
     *
     * @param sheetName     工作表名称（不可为空）
     * @param clazz         目标实体类型 Class（不可为空）
     * @param headRowNumber 表头行数
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz, int headRowNumber) {
        return sheet(null, sheetName, clazz, headRowNumber, null, null, null, null, null, null);
    }

    /**
     * 按工作表索引注册强类型实体模型，并单独指定是否启用行级数据校验
     *
     * @param sheetNo  工作表索引（从 0 开始）
     * @param clazz    目标实体类型 Class（不可为空）
     * @param validate 是否开启行级校验
     * @param <T>      实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz, boolean validate) {
        return sheet(sheetNo, null, clazz, null, null, null, null, validate, null, null);
    }

    /**
     * 按工作表名称注册强类型实体模型，并单独指定是否启用行级数据校验
     *
     * @param sheetName 工作表名称（不可为空）
     * @param clazz     目标实体类型 Class（不可为空）
     * @param validate  是否开启行级校验
     * @param <T>       实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz, boolean validate) {
        return sheet(null, sheetName, clazz, null, null, null, null, validate, null, null);
    }

    /**
     * 按工作表索引与名称注册强类型实体模型，并单独指定是否启用行级数据校验
     *
     * @param sheetNo   工作表索引（从 0 开始）
     * @param sheetName 工作表名称
     * @param clazz     目标实体类型 Class（不可为空）
     * @param validate  是否开启行级校验
     * @param <T>       实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, String sheetName, Class<T> clazz, boolean validate) {
        return sheet(sheetNo, sheetName, clazz, null, null, null, null, validate, null, null);
    }

    /**
     * 按工作表索引注册强类型实体模型，并单独配置行级校验与快速失败模式
     *
     * @param sheetNo  工作表索引（从 0 开始）
     * @param clazz    目标实体类型 Class（不可为空）
     * @param validate 是否开启行级校验
     * @param failFast 是否快速失败
     * @param <T>      实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz, boolean validate, boolean failFast) {
        return sheet(sheetNo, null, clazz, null, null, null, null, validate, failFast, null);
    }

    /**
     * 按工作表名称注册强类型实体模型，并单独配置行级校验与快速失败模式
     *
     * @param sheetName 工作表名称（不可为空）
     * @param clazz     目标实体类型 Class（不可为空）
     * @param validate  是否开启行级校验
     * @param failFast  是否快速失败
     * @param <T>       实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz, boolean validate, boolean failFast) {
        return sheet(null, sheetName, clazz, null, null, null, null, validate, failFast, null);
    }

    /**
     * 按工作表索引注册强类型实体模型，并单独配置表头契约校验策略
     *
     * @param sheetNo        工作表索引（从 0 开始）
     * @param clazz          目标实体类型 Class（不可为空）
     * @param headerStrategy 表头契约校验策略
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz, HeaderValidationStrategy headerStrategy) {
        return sheet(sheetNo, null, clazz, null, null, null, null, null, null, headerStrategy);
    }

    /**
     * 按工作表名称注册强类型实体模型，并单独配置表头契约校验策略
     *
     * @param sheetName      工作表名称（不可为空）
     * @param clazz          目标实体类型 Class（不可为空）
     * @param headerStrategy 表头契约校验策略
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz, HeaderValidationStrategy headerStrategy) {
        return sheet(null, sheetName, clazz, null, null, null, null, null, null, headerStrategy);
    }

    /**
     * 按工作表索引注册强类型实体模型，并完整覆盖该表的行级校验、快速失败与表头校验策略
     *
     * @param sheetNo        工作表索引（从 0 开始）
     * @param clazz          目标实体类型 Class（不可为空）
     * @param validate       是否开启行级校验
     * @param failFast       是否快速失败
     * @param headerStrategy 表头契约校验策略
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz, boolean validate, boolean failFast, HeaderValidationStrategy headerStrategy) {
        return sheet(sheetNo, null, clazz, null, null, null, null, validate, failFast, headerStrategy);
    }

    /**
     * 按工作表名称注册强类型实体模型，并完整覆盖该表的行级校验、快速失败与表头校验策略
     *
     * @param sheetName      工作表名称（不可为空）
     * @param clazz          目标实体类型 Class（不可为空）
     * @param validate       是否开启行级校验
     * @param failFast       是否快速失败
     * @param headerStrategy 表头契约校验策略
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz, boolean validate, boolean failFast, HeaderValidationStrategy headerStrategy) {
        return sheet(null, sheetName, clazz, null, null, null, null, validate, failFast, headerStrategy);
    }

    // ==================== 流式分批消费模式 Sheet 绑定 ====================

    /**
     * 按工作表索引注册强类型实体模型与分批回调消费者（防 OOM 流式消费模式）
     *
     * @param sheetNo       工作表索引（从 0 开始）
     * @param clazz         目标实体类型 Class（不可为空）
     * @param batchSize     合法数据分批消费批次大小（大于 0）
     * @param batchConsumer 分批回调消费者
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz, int batchSize, Consumer<List<T>> batchConsumer) {
        return sheet(sheetNo, null, clazz, null, batchSize, batchConsumer, null, null, null, null);
    }

    /**
     * 按工作表名称注册强类型实体模型与分批回调消费者（防 OOM 流式消费模式）
     *
     * @param sheetName     工作表名称（不可为空）
     * @param clazz         目标实体类型 Class（不可为空）
     * @param batchSize     合法数据分批消费批次大小（大于 0）
     * @param batchConsumer 分批回调消费者
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz, int batchSize, Consumer<List<T>> batchConsumer) {
        return sheet(null, sheetName, clazz, null, batchSize, batchConsumer, null, null, null, null);
    }

    /**
     * 按工作表索引与名称注册强类型实体模型与分批回调消费者（防 OOM 流式消费模式）
     *
     * @param sheetNo       工作表索引（从 0 开始）
     * @param sheetName     工作表名称
     * @param clazz         目标实体类型 Class（不可为空）
     * @param batchSize     合法数据分批消费批次大小（大于 0）
     * @param batchConsumer 分批回调消费者
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, String sheetName, Class<T> clazz, int batchSize, Consumer<List<T>> batchConsumer) {
        return sheet(sheetNo, sheetName, clazz, null, batchSize, batchConsumer, null, null, null, null);
    }

    /**
     * 按工作表索引注册分批回调消费者（使用全局默认批次大小）
     *
     * @param sheetNo       工作表索引（从 0 开始）
     * @param clazz         目标实体类型 Class（不可为空）
     * @param batchConsumer 分批回调消费者
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz, Consumer<List<T>> batchConsumer) {
        return sheet(sheetNo, null, clazz, null, null, batchConsumer, null, null, null, null);
    }

    /**
     * 按工作表名称注册分批回调消费者（使用全局默认批次大小）
     *
     * @param sheetName     工作表名称（不可为空）
     * @param clazz         目标实体类型 Class（不可为空）
     * @param batchConsumer 分批回调消费者
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz, Consumer<List<T>> batchConsumer) {
        return sheet(null, sheetName, clazz, null, null, batchConsumer, null, null, null, null);
    }

    /**
     * 按工作表索引注册分批回调消费者，并指定是否开启行级数据校验
     *
     * @param sheetNo       工作表索引（从 0 开始）
     * @param clazz         目标实体类型 Class（不可为空）
     * @param batchConsumer 合法数据分批回调消费者
     * @param validate      是否开启行级校验
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz, Consumer<List<T>> batchConsumer, boolean validate) {
        return sheet(sheetNo, null, clazz, null, null, batchConsumer, null, validate, null, null);
    }

    /**
     * 按工作表名称注册分批回调消费者，并指定是否开启行级数据校验
     *
     * @param sheetName     工作表名称（不可为空）
     * @param clazz         目标实体类型 Class（不可为空）
     * @param batchConsumer 合法数据分批回调消费者
     * @param validate      是否开启行级校验
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz, Consumer<List<T>> batchConsumer, boolean validate) {
        return sheet(null, sheetName, clazz, null, null, batchConsumer, null, validate, null, null);
    }

    /**
     * 按工作表索引注册强类型实体模型、批次大小与分批回调消费者，并指定是否开启行级数据校验
     *
     * @param sheetNo       工作表索引（从 0 开始）
     * @param clazz         目标实体类型 Class（不可为空）
     * @param batchSize     合法数据分批消费批次大小（大于 0）
     * @param batchConsumer 合法数据分批回调消费者
     * @param validate      是否开启行级校验
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz, int batchSize, Consumer<List<T>> batchConsumer, boolean validate) {
        return sheet(sheetNo, null, clazz, null, batchSize, batchConsumer, null, validate, null, null);
    }

    /**
     * 按工作表名称注册强类型实体模型、批次大小与分批回调消费者，并指定是否开启行级数据校验
     *
     * @param sheetName     工作表名称（不可为空）
     * @param clazz         目标实体类型 Class（不可为空）
     * @param batchSize     合法数据分批消费批次大小（大于 0）
     * @param batchConsumer 合法数据分批回调消费者
     * @param validate      是否开启行级校验
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz, int batchSize, Consumer<List<T>> batchConsumer, boolean validate) {
        return sheet(null, sheetName, clazz, null, batchSize, batchConsumer, null, validate, null, null);
    }

    /**
     * 按工作表索引与名称注册强类型实体模型、批次大小与分批回调消费者，并指定是否开启行级数据校验
     *
     * @param sheetNo       工作表索引（从 0 开始）
     * @param sheetName     工作表名称
     * @param clazz         目标实体类型 Class（不可为空）
     * @param batchSize     合法数据分批消费批次大小（大于 0）
     * @param batchConsumer 合法数据分批回调消费者
     * @param validate      是否开启行级校验
     * @param <T>           实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, String sheetName, Class<T> clazz, int batchSize, Consumer<List<T>> batchConsumer, boolean validate) {
        return sheet(sheetNo, sheetName, clazz, null, batchSize, batchConsumer, null, validate, null, null);
    }

    /**
     * 按工作表索引注册强类型实体模型与流式分批回调消费者，并完整覆盖校验、快速失败与表头校验策略
     *
     * @param sheetNo        工作表索引（从 0 开始）
     * @param clazz          目标实体类型 Class（不可为空）
     * @param batchSize      合法数据分批消费批次大小（大于 0）
     * @param batchConsumer  合法数据分批回调消费者
     * @param validate       是否开启行级校验
     * @param failFast       是否快速失败
     * @param headerStrategy 表头契约校验策略
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo,
                                        Class<T> clazz,
                                        int batchSize,
                                        Consumer<List<T>> batchConsumer,
                                        boolean validate,
                                        boolean failFast,
                                        HeaderValidationStrategy headerStrategy) {
        return sheet(sheetNo, null, clazz, null, batchSize, batchConsumer, null, validate, failFast, headerStrategy);
    }

    /**
     * 按工作表名称注册强类型实体模型与流式分批回调消费者，并完整覆盖校验、快速失败与表头校验策略
     *
     * @param sheetName      工作表名称（不可为空）
     * @param clazz          目标实体类型 Class（不可为空）
     * @param batchSize      合法数据分批消费批次大小（大于 0）
     * @param batchConsumer  合法数据分批回调消费者
     * @param validate       是否开启行级校验
     * @param failFast       是否快速失败
     * @param headerStrategy 表头契约校验策略
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName,
                                        Class<T> clazz,
                                        int batchSize,
                                        Consumer<List<T>> batchConsumer,
                                        boolean validate,
                                        boolean failFast,
                                        HeaderValidationStrategy headerStrategy) {
        return sheet(null, sheetName, clazz, null, batchSize, batchConsumer, null, validate, failFast, headerStrategy);
    }

    // ==================== 自定义监听器模式 Sheet 绑定 ====================

    /**
     * 按工作表索引注册自定义 ReadListener
     *
     * @param sheetNo        工作表索引（从 0 开始）
     * @param clazz          目标实体类型 Class（不可为空）
     * @param customListener 自定义读取监听器
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(int sheetNo, Class<T> clazz, ReadListener<T> customListener) {
        return sheet(sheetNo, null, clazz, null, null, null, customListener, null, null, null);
    }

    /**
     * 按工作表名称注册自定义 ReadListener
     *
     * @param sheetName      工作表名称（不可为空）
     * @param clazz          目标实体类型 Class（不可为空）
     * @param customListener 自定义读取监听器
     * @param <T>            实体泛型
     * @return 当前构建器实例
     */
    public <T> ExcelReaderBuilder sheet(String sheetName, Class<T> clazz, ReadListener<T> customListener) {
        return sheet(null, sheetName, clazz, null, null, null, customListener, null, null, null);
    }

    /**
     * 核心统一 Sheet 注册方法
     */
    private <T> ExcelReaderBuilder sheet(Integer sheetNo,
                                         String sheetName,
                                         Class<T> clazz,
                                         Integer headRowNumber,
                                         Integer batchSize,
                                         Consumer<List<T>> batchConsumer,
                                         ReadListener<T> customListener,
                                         Boolean validate,
                                         Boolean failFast,
                                         HeaderValidationStrategy headerStrategy) {
        return sheetInternal(sheetNo, sheetName, clazz, headRowNumber, batchSize,
                batchConsumer, null, customListener, validate, failFast, headerStrategy, null);
    }

    private <T> ExcelReaderBuilder sheetInternal(Integer sheetNo,
                                                 String sheetName,
                                                 Class<T> clazz,
                                                 Integer headRowNumber,
                                                 Integer batchSize,
                                                 Consumer<List<T>> batchConsumer,
                                                 Consumer<List<ExcelRowData<T>>> rowDataConsumer,
                                                 ReadListener<T> customListener,
                                                 Boolean validate,
                                                 Boolean failFast,
                                                 HeaderValidationStrategy headerStrategy,
                                                 RowValidator<T> rowValidator) {
        Assert.isTrue(sheetNo != null || (sheetName != null && !sheetName.isBlank()), "工作表索引 sheetNo 与工作表名称 sheetName 不可同时为空");
        if (sheetNo != null) {
            Assert.isTrue(sheetNo >= 0, "工作表索引 sheetNo 必须大于等于 0");
        }
        Assert.notNull(clazz, "读取的目标实体 Class 类型不可为空");
        if (batchSize != null) {
            Assert.isTrue(batchSize > 0, "batchSize 必须大于 0");
        }
        sheetDefinitions.add(new SheetDefinition<>(sheetNo, sheetName, clazz, headRowNumber, batchSize,
                batchConsumer, rowDataConsumer, customListener, validate, failFast, headerStrategy, rowValidator));
        return this;
    }

    // ==================== 执行读取与资源清理 ====================

    /**
     * 触发多工作表读取任务，并在执行完毕后自动闭合输入流与底层 Fesod 资源
     *
     * @return 多工作表聚合读取结果容器
     */
    public ExcelMultiSheetResult read() {
        try {
            return doRead();
        } finally {
            close();
        }
    }

    /**
     * 同步读取别名，内部调用 {@link #read()}
     *
     * @return 多工作表聚合读取结果容器
     */
    public ExcelMultiSheetResult readSync() {
        return read();
    }

    /**
     * 执行底层多工作表读取编排
     *
     * @return 多工作表聚合读取结果容器
     */
    public ExcelMultiSheetResult doRead() {
        Assert.notNull(inputStream, "InputStream 输入流不可为空");
        Assert.state(!sheetDefinitions.isEmpty(), "至少需要配置一个目标 Sheet 的读取规则");
        Assert.state(!closed, "当前 ExcelReaderBuilder 已关闭，不可重复执行读取操作");

        long startNanos = System.nanoTime();
        String outcome = "success";
        ExcelMultiSheetResult result = new ExcelMultiSheetResult();
        AtomicInteger totalRowsCounter = new AtomicInteger(0);
        List<ReadSheet> readSheets = new ArrayList<>(sheetDefinitions.size());
        List<Runnable> postReadFlushers = new ArrayList<>();

        for (SheetDefinition<?> def : sheetDefinitions) {
            readSheets.add(buildFesodReadSheet(def, result, totalRowsCounter, postReadFlushers));
        }

        InputStream effectiveStream = ExcelSecurityUtil.decryptIfEncrypted(this.inputStream, this.password, cleanupResources::add);
        var fesodReaderBuilder = FesodSheet.read(effectiveStream);
        // decryptIfEncrypted 已完成 OOXML (.xlsx) 与 BIFF8 (.xls) 的透明解密，无需再向 Fesod 重复传递 password
        for (CellExtraTypeEnum extraType : extraReadTypes) {
            fesodReaderBuilder.extraRead(extraType);
        }
        fesodReaderBuilder.autoCloseStream(false);
        ExcelReader fesodReader = fesodReaderBuilder.build();

        try {
            // 校验工作簿实际 Sheet 数量不超过安全上限
            List<ReadSheet> actualSheets = fesodReader.excelExecutor().sheetList();
            if (actualSheets != null) {
                ExcelSecurityUtil.validateSheetCount(actualSheets.size());
            }

            fesodReader.read(readSheets);
            // 兜底刷新：当某 Sheet 触发 maxErrorRows 熔断导致 Fesod 提前停止且跳过 doAfterAllAnalysed 时，仍确保数据、错误与熔断态落盘
            for (Runnable flusher : postReadFlushers) {
                flusher.run();
            }
        } catch (ExcelCancelledException cancelledEx) {
            outcome = "cancelled";
            throw cancelledEx;
        } catch (Throwable e) {
            outcome = "error";
            BusinessException unwrapped = unwrapBusinessException(e);
            if (unwrapped != null) {
                throw unwrapped;
            }
            throw ExcelSecurityUtil.translateReadException(e, "Excel 多工作表流式解析失败");
        } finally {
            try {
                fesodReader.finish();
            } finally {
                releaseTempCleanupResources();
                ExcelMetricsRecorder.Holder.get().recordOperation("import", outcome,
                        Duration.ofNanos(System.nanoTime() - startNanos));
            }
        }

        return result;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private ReadSheet buildFesodReadSheet(SheetDefinition<?> def,
                                          ExcelMultiSheetResult result,
                                          AtomicInteger totalRowsCounter,
                                          List<Runnable> postReadFlushers) {
        ExcelReaderSheetBuilder sheetBuilder;
        if (def.sheetNo != null && def.sheetName != null) {
            sheetBuilder = FesodSheet.readSheet(def.sheetNo, def.sheetName);
        } else if (def.sheetNo != null) {
            sheetBuilder = FesodSheet.readSheet(def.sheetNo);
        } else {
            sheetBuilder = FesodSheet.readSheet(def.sheetName);
        }

        sheetBuilder.head(def.clazz);
        int headRows = (def.headRowNumber != null) ? def.headRowNumber : this.defaultHeadRowNumber;
        sheetBuilder.headRowNumber(headRows);

        // 注入枚举转换器与公式注入保护转换器
        ExcelUtil.registerEnumConverters(sheetBuilder, def.clazz);

        boolean effectiveValidate = def.validate != null ? def.validate : this.defaultValidate;
        boolean effectiveFailFast = def.failFast != null ? def.failFast : this.defaultFailFast;
        HeaderValidationStrategy effectiveHeaderStrategy = def.headerStrategy != null
                ? def.headerStrategy
                : this.defaultHeaderStrategy;
        boolean streamingMode = (def.batchConsumer != null || def.rowDataConsumer != null);
        if (this.autoFillMergedRegion && streamingMode) {
            throw new IllegalArgumentException(
                    "autoFillMergedRegion(true) 仅支持同步有界读取模式（.xlsx 的 <mergeCells> 位于工作表 XML 尾部，无法在无界流式分批消费前预先回填）");
        }

        // 注册监听器
        if (def.customListener != null) {
            if (effectiveHeaderStrategy != HeaderValidationStrategy.DISABLED) {
                sheetBuilder.registerReadListener(new ExcelHeaderValidator(def.clazz, effectiveHeaderStrategy, false));
            }
            sheetBuilder.registerReadListener(def.customListener);
        } else if (effectiveValidate || def.rowValidator != null) {
            int batch = (def.batchSize != null && def.batchSize > 0) ? def.batchSize : this.defaultBatchSize;
            AbstractValidatedListener validatedListener;
            if (streamingMode) {
                validatedListener = new ValidatedStreamingBatchListener(
                        def, result, batch, effectiveFailFast, this.defaultMaxErrorRows, effectiveHeaderStrategy,
                        this.defaultValidationGroups, this.defaultCaptureConvertException,
                        this.streamingErrorConsumer, this.errorBatchSize,
                        this.progressConsumer, this.progressInterval, this.cancelledChecker, this.extraConsumer);
            } else {
                validatedListener = new ValidatedAggregatedListener(
                        def, result, batch, effectiveFailFast, this.defaultMaxErrorRows, effectiveHeaderStrategy,
                        this.defaultValidationGroups, this.defaultCaptureConvertException,
                        this.streamingErrorConsumer, this.errorBatchSize,
                        this.progressConsumer, this.progressInterval, this.cancelledChecker,
                        this.extraConsumer, this.autoFillMergedRegion,
                        this.maxRows, this.maxTotalRows, totalRowsCounter);
            }
            sheetBuilder.registerReadListener(validatedListener);
            postReadFlushers.add(validatedListener::flushIfNeeded);
        } else {
            if (effectiveHeaderStrategy != HeaderValidationStrategy.DISABLED) {
                sheetBuilder.registerReadListener(new ExcelHeaderValidator(def.clazz, effectiveHeaderStrategy, false));
            }
            if (streamingMode) {
                int batch = (def.batchSize != null && def.batchSize > 0) ? def.batchSize : this.defaultBatchSize;
                sheetBuilder.registerReadListener(new StreamingBatchListener(
                        def, result, batch, def.batchConsumer, def.rowDataConsumer,
                        this.cancelledChecker, this.extraConsumer));
            } else {
                sheetBuilder.registerReadListener(new AggregatedListener(
                        def, result, this.maxRows, this.maxTotalRows, totalRowsCounter,
                        this.cancelledChecker, this.extraConsumer, this.autoFillMergedRegion));
            }
        }

        return sheetBuilder.build();
    }

    private static BusinessException unwrapBusinessException(Throwable throwable) {
        Throwable cursor = throwable;
        for (int depth = 0; cursor != null && depth < 16; depth++) {
            if (cursor instanceof BusinessException be) {
                return be;
            }
            cursor = cursor.getCause();
        }
        return null;
    }

    private void releaseTempCleanupResources() {
        for (AutoCloseable res : cleanupResources) {
            try {
                res.close();
            } catch (Exception ex) {
                log.debug("释放 ExcelReaderBuilder 临时解密资源失败: {}", ex.getMessage());
            }
        }
        cleanupResources.clear();
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            releaseTempCleanupResources();
            if (autoCloseStream && inputStream != null) {
                try {
                    inputStream.close();
                } catch (IOException ex) {
                    log.debug("关闭 ExcelReaderBuilder 输入流失败: {}", ex.getMessage());
                }
            }
        }
    }

    // ==================== 内部组件定义 ====================

    private record SheetDefinition<T>(
            Integer sheetNo,
            String sheetName,
            Class<T> clazz,
            Integer headRowNumber,
            Integer batchSize,
            Consumer<List<T>> batchConsumer,
            Consumer<List<ExcelRowData<T>>> rowDataConsumer,
            ReadListener<T> customListener,
            Boolean validate,
            Boolean failFast,
            HeaderValidationStrategy headerStrategy,
            RowValidator<T> rowValidator
    ) {}

    private record SheetKeys(Set<Integer> sheetNos, Set<String> sheetNames) {}

    private static SheetKeys resolveSheetKeys(SheetDefinition<?> definition, AnalysisContext context) {
        Integer actualNo = (context != null && context.readSheetHolder() != null)
                ? context.readSheetHolder().getSheetNo()
                : definition.sheetNo;
        String actualName = (context != null && context.readSheetHolder() != null)
                ? context.readSheetHolder().getSheetName()
                : definition.sheetName;

        Set<Integer> sheetNos = new LinkedHashSet<>();
        if (actualNo != null) {
            sheetNos.add(actualNo);
        }
        if (definition.sheetNo != null) {
            sheetNos.add(definition.sheetNo);
        }

        Set<String> sheetNames = new LinkedHashSet<>();
        if (actualName != null && !actualName.isBlank()) {
            sheetNames.add(actualName);
        }
        if (definition.sheetName != null && !definition.sheetName.isBlank()) {
            sheetNames.add(definition.sheetName);
        }
        return new SheetKeys(sheetNos, sheetNames);
    }

    private static void enforceRowLimits(SheetDefinition<?> definition,
                                         AnalysisContext context,
                                         int currentSheetRows,
                                         int maxRows,
                                         int maxTotalRows,
                                         AtomicInteger totalRowsCounter) {
        if (maxRows > 0 && currentSheetRows >= maxRows) {
            String desc = resolveSheetDescription(definition, context);
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                    "Excel " + desc + " 数据行数超出同步读取安全上限（" + maxRows + " 行），请改用流式分批回调消费以防内存溢出");
        }
        if (maxTotalRows > 0 && totalRowsCounter.incrementAndGet() > maxTotalRows) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST.getCode(),
                    "Excel 多工作表累计数据行数超出同步读取安全上限（" + maxTotalRows + " 行），当前已解析 " + totalRowsCounter.get() + " 行，请使用分批流式消费回调以防内存溢出");
        }
    }

    private static String resolveSheetDescription(SheetDefinition<?> definition, AnalysisContext context) {
        if (definition.sheetName != null) {
            return "工作表 [" + definition.sheetName + "]";
        }
        if (context != null && context.readSheetHolder() != null && context.readSheetHolder().getSheetName() != null) {
            return "工作表 [" + context.readSheetHolder().getSheetName() + "]";
        }
        int no = (definition.sheetNo != null)
                ? definition.sheetNo
                : (context != null && context.readSheetHolder() != null ? context.readSheetHolder().getSheetNo() : 0);
        return "工作表 (序号: " + no + ")";
    }

    private static class AggregatedListener<T> implements ReadListener<T> {
        private final SheetDefinition<T> definition;
        private final ExcelMultiSheetResult result;
        private final int maxRows;
        private final int maxTotalRows;
        private final AtomicInteger totalRowsCounter;
        private final BooleanSupplier cancelledChecker;
        private final Consumer<CellExtra> extraConsumer;
        private final boolean autoFillMergedRegion;
        private final List<T> dataList = new ArrayList<>();
        private final List<ExcelRowData<T>> rowRecords = new ArrayList<>();
        private final List<CellExtra> mergedRegions = new ArrayList<>();
        private int currentSheetRows = 0;

        AggregatedListener(SheetDefinition<T> definition,
                           ExcelMultiSheetResult result,
                           int maxRows,
                           int maxTotalRows,
                           AtomicInteger totalRowsCounter,
                           BooleanSupplier cancelledChecker,
                           Consumer<CellExtra> extraConsumer,
                           boolean autoFillMergedRegion) {
            this.definition = definition;
            this.result = result;
            this.maxRows = maxRows;
            this.maxTotalRows = maxTotalRows;
            this.totalRowsCounter = totalRowsCounter;
            this.cancelledChecker = cancelledChecker;
            this.extraConsumer = extraConsumer;
            this.autoFillMergedRegion = autoFillMergedRegion;
        }

        @Override
        public void invoke(T data, AnalysisContext context) {
            if ((cancelledChecker != null && cancelledChecker.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
                throw new ExcelCancelledException(ExcelCancelledException.Operation.IMPORT, currentSheetRows);
            }
            if (data == null) {
                return;
            }
            enforceRowLimits(definition, context, currentSheetRows, maxRows, maxTotalRows, totalRowsCounter);
            int rowIndex = BatchValidationListener.resolvePhysicalRowIndex(context);
            if (data instanceof ExcelRowAware rowAware) {
                rowAware.setRowIndex(rowIndex);
            }
            dataList.add(data);
            rowRecords.add(new ExcelRowData<>(rowIndex, data));
            currentSheetRows++;
        }

        @Override
        public void extra(CellExtra extra, AnalysisContext context) {
            if (extra == null) {
                return;
            }
            if (autoFillMergedRegion && extra.getType() == CellExtraTypeEnum.MERGE) {
                mergedRegions.add(extra);
            }
            if (extraConsumer != null) {
                extraConsumer.accept(extra);
            }
        }

        @Override
        public void doAfterAllAnalysed(AnalysisContext context) {
            if (autoFillMergedRegion && !mergedRegions.isEmpty() && !rowRecords.isEmpty()) {
                BatchValidationListener.applyMergedRegionFill(definition.clazz(), rowRecords, mergedRegions);
            }
            SheetKeys keys = resolveSheetKeys(definition, context);
            result.recordSheetData(this.dataList, keys.sheetNos(), keys.sheetNames());
            result.recordSheetRowRecords(this.rowRecords, keys.sheetNos(), keys.sheetNames());
        }
    }

    private static class StreamingBatchListener<T> implements ReadListener<T> {
        private final SheetDefinition<T> definition;
        private final ExcelMultiSheetResult result;
        private final int batchSize;
        private final Consumer<List<T>> batchConsumer;
        private final Consumer<List<ExcelRowData<T>>> rowDataConsumer;
        private final BooleanSupplier cancelledChecker;
        private final Consumer<CellExtra> extraConsumer;
        private final List<T> buffer;
        private final List<ExcelRowData<T>> rowBuffer;
        private int rowCount = 0;

        StreamingBatchListener(SheetDefinition<T> definition,
                               ExcelMultiSheetResult result,
                               int batchSize,
                               Consumer<List<T>> batchConsumer,
                               Consumer<List<ExcelRowData<T>>> rowDataConsumer,
                               BooleanSupplier cancelledChecker,
                               Consumer<CellExtra> extraConsumer) {
            this.definition = definition;
            this.result = result;
            this.batchSize = batchSize;
            this.batchConsumer = batchConsumer;
            this.rowDataConsumer = rowDataConsumer;
            this.cancelledChecker = cancelledChecker;
            this.extraConsumer = extraConsumer;
            this.buffer = batchConsumer != null ? new ArrayList<>(batchSize) : null;
            this.rowBuffer = rowDataConsumer != null ? new ArrayList<>(batchSize) : null;
        }

        @Override
        public void invoke(T data, AnalysisContext context) {
            if ((cancelledChecker != null && cancelledChecker.getAsBoolean()) || Thread.currentThread().isInterrupted()) {
                throw new ExcelCancelledException(ExcelCancelledException.Operation.IMPORT, rowCount);
            }
            if (data == null) {
                return;
            }
            int rowIndex = BatchValidationListener.resolvePhysicalRowIndex(context);
            if (data instanceof ExcelRowAware rowAware) {
                rowAware.setRowIndex(rowIndex);
            }
            rowCount++;
            if (rowDataConsumer != null) {
                rowBuffer.add(new ExcelRowData<>(rowIndex, data));
                if (rowBuffer.size() >= batchSize) {
                    rowDataConsumer.accept(new ArrayList<>(rowBuffer));
                    rowBuffer.clear();
                }
            } else if (batchConsumer != null) {
                buffer.add(data);
                if (buffer.size() >= batchSize) {
                    batchConsumer.accept(new ArrayList<>(buffer));
                    buffer.clear();
                }
            }
        }

        @Override
        public void extra(CellExtra extra, AnalysisContext context) {
            if (extra != null && extraConsumer != null) {
                extraConsumer.accept(extra);
            }
        }

        @Override
        public void doAfterAllAnalysed(AnalysisContext context) {
            if (rowDataConsumer != null && !rowBuffer.isEmpty()) {
                rowDataConsumer.accept(new ArrayList<>(rowBuffer));
                rowBuffer.clear();
            } else if (batchConsumer != null && !buffer.isEmpty()) {
                batchConsumer.accept(new ArrayList<>(buffer));
                buffer.clear();
            }
            SheetKeys keys = resolveSheetKeys(definition, context);
            result.recordStreamedRowCount(this.rowCount, keys.sheetNos(), keys.sheetNames());
        }
    }

    private abstract static class AbstractValidatedListener<T> extends AnalysisEventListener<T> {
        protected final SheetDefinition<T> definition;
        protected final ExcelMultiSheetResult result;
        protected final BatchValidationListener<T> delegate;
        private AnalysisContext lastContext;
        private boolean flushedToResult = false;

        AbstractValidatedListener(SheetDefinition<T> definition,
                                  ExcelMultiSheetResult result,
                                  BatchValidationListener<T> delegate) {
            this.definition = definition;
            this.result = result;
            this.delegate = delegate;
        }

        @Override
        public void invokeHeadMap(Map<Integer, String> headMap, AnalysisContext context) {
            this.lastContext = context;
            delegate.invokeHeadMap(headMap, context);
        }

        @Override
        public boolean hasNext(AnalysisContext context) {
            return delegate.hasNext(context);
        }

        @Override
        public void onException(Exception exception, AnalysisContext context) throws Exception {
            this.lastContext = context;
            delegate.onException(exception, context);
        }

        @Override
        public void extra(CellExtra extra, AnalysisContext context) {
            this.lastContext = context;
            delegate.extra(extra, context);
        }

        @Override
        public final void invoke(T data, AnalysisContext context) {
            this.lastContext = context;
            handleRow(data, context);
        }

        @Override
        public void doAfterAllAnalysed(AnalysisContext context) {
            this.lastContext = context;
            flushToResult(context);
        }

        final void flushIfNeeded() {
            flushToResult(lastContext);
        }

        private void flushToResult(AnalysisContext context) {
            if (flushedToResult) {
                return;
            }
            flushedToResult = true;
            delegate.doAfterAllAnalysed(context);
            SheetKeys keys = resolveSheetKeys(definition, context);
            recordValidatedResult(keys);
            result.recordSheetErrors(delegate.getErrorList(), keys.sheetNos(), keys.sheetNames());
            result.markCircuitBroken(delegate.isCircuitBroken());
        }

        protected abstract void handleRow(T data, AnalysisContext context);

        protected abstract void recordValidatedResult(SheetKeys keys);
    }

    private static <T> BatchValidationListener<T> createSheetBatchListener(
            SheetDefinition<T> definition,
            int batchSize,
            boolean failFast,
            int maxErrorRows,
            HeaderValidationStrategy headerStrategy,
            Class<?>[] validationGroups,
            boolean captureConvertException,
            Consumer<List<T>> dataConsumer,
            Consumer<List<ExcelRowData<T>>> rowDataConsumer,
            Consumer<List<ExcelErrorRow>> streamingErrorConsumer,
            int errorBatchSize,
            Consumer<ExcelReadProgress> progressConsumer,
            int progressInterval,
            BooleanSupplier cancelledChecker,
            Consumer<CellExtra> extraConsumer,
            boolean autoFillMergedRegion) {
        BatchValidationListener.Builder<T> builder = BatchValidationListener.builder(definition.clazz())
                .batchSize(batchSize)
                .failFast(failFast)
                .maxErrorRows(maxErrorRows)
                .headerStrategy(headerStrategy)
                .captureConvertException(captureConvertException)
                .autoFillMergedRegion(autoFillMergedRegion);
        if (validationGroups != null && validationGroups.length > 0) {
            builder.validationGroups(validationGroups);
        }
        if (definition.rowValidator() != null) {
            builder.rowValidator(definition.rowValidator());
        }
        if (dataConsumer != null) {
            builder.dataConsumer(dataConsumer);
        }
        if (rowDataConsumer != null) {
            builder.rowDataConsumer(rowDataConsumer);
        }
        if (streamingErrorConsumer != null) {
            builder.streamingErrorConsumer(streamingErrorConsumer);
            if (errorBatchSize > 0) {
                builder.errorBatchSize(errorBatchSize);
            }
        }
        if (progressConsumer != null) {
            builder.progressConsumer(progressConsumer);
            if (progressInterval > 0) {
                builder.progressInterval(progressInterval);
            }
        }
        if (cancelledChecker != null) {
            builder.cancelledChecker(cancelledChecker);
        }
        if (extraConsumer != null) {
            builder.extraConsumer(extraConsumer);
        }
        return builder.build();
    }

    private static class ValidatedAggregatedListener<T> extends AbstractValidatedListener<T> {
        private final int maxRows;
        private final int maxTotalRows;
        private final AtomicInteger totalRowsCounter;
        private int currentSheetRows = 0;

        ValidatedAggregatedListener(SheetDefinition<T> definition,
                                    ExcelMultiSheetResult result,
                                    int batchSize,
                                    boolean failFast,
                                    int maxErrorRows,
                                    HeaderValidationStrategy headerStrategy,
                                    Class<?>[] validationGroups,
                                    boolean captureConvertException,
                                    Consumer<List<ExcelErrorRow>> streamingErrorConsumer,
                                    int errorBatchSize,
                                    Consumer<ExcelReadProgress> progressConsumer,
                                    int progressInterval,
                                    BooleanSupplier cancelledChecker,
                                    Consumer<CellExtra> extraConsumer,
                                    boolean autoFillMergedRegion,
                                    int maxRows,
                                    int maxTotalRows,
                                    AtomicInteger totalRowsCounter) {
            super(definition, result, createSheetBatchListener(
                    definition, batchSize, failFast, maxErrorRows, headerStrategy,
                    validationGroups, captureConvertException,
                    null, null, streamingErrorConsumer, errorBatchSize,
                    progressConsumer, progressInterval, cancelledChecker, extraConsumer, autoFillMergedRegion));
            this.maxRows = maxRows;
            this.maxTotalRows = maxTotalRows;
            this.totalRowsCounter = totalRowsCounter;
        }

        @Override
        protected void handleRow(T data, AnalysisContext context) {
            if (data == null || !delegate.hasNext(context)) {
                return;
            }
            enforceRowLimits(definition, context, currentSheetRows, maxRows, maxTotalRows, totalRowsCounter);
            currentSheetRows++;
            delegate.invoke(data, context);
        }

        @Override
        protected void recordValidatedResult(SheetKeys keys) {
            result.recordSheetData(delegate.getValidDataList(), keys.sheetNos(), keys.sheetNames());
            result.recordSheetRowRecords(delegate.getValidRowRecords(), keys.sheetNos(), keys.sheetNames());
        }
    }

    private static class ValidatedStreamingBatchListener<T> extends AbstractValidatedListener<T> {
        private final AtomicInteger streamedValidRows;

        ValidatedStreamingBatchListener(SheetDefinition<T> definition,
                                        ExcelMultiSheetResult result,
                                        int batchSize,
                                        boolean failFast,
                                        int maxErrorRows,
                                        HeaderValidationStrategy headerStrategy,
                                        Class<?>[] validationGroups,
                                        boolean captureConvertException,
                                        Consumer<List<ExcelErrorRow>> streamingErrorConsumer,
                                        int errorBatchSize,
                                        Consumer<ExcelReadProgress> progressConsumer,
                                        int progressInterval,
                                        BooleanSupplier cancelledChecker,
                                        Consumer<CellExtra> extraConsumer) {
            this(definition, result, batchSize, failFast, maxErrorRows, headerStrategy,
                    validationGroups, captureConvertException, streamingErrorConsumer, errorBatchSize,
                    progressConsumer, progressInterval, cancelledChecker, extraConsumer, new AtomicInteger(0));
        }

        private ValidatedStreamingBatchListener(SheetDefinition<T> definition,
                                                ExcelMultiSheetResult result,
                                                int batchSize,
                                                boolean failFast,
                                                int maxErrorRows,
                                                HeaderValidationStrategy headerStrategy,
                                                Class<?>[] validationGroups,
                                                boolean captureConvertException,
                                                Consumer<List<ExcelErrorRow>> streamingErrorConsumer,
                                                int errorBatchSize,
                                                Consumer<ExcelReadProgress> progressConsumer,
                                                int progressInterval,
                                                BooleanSupplier cancelledChecker,
                                                Consumer<CellExtra> extraConsumer,
                                                AtomicInteger streamedValidRows) {
            super(definition, result, createSheetBatchListener(
                    definition,
                    batchSize,
                    failFast,
                    maxErrorRows,
                    headerStrategy,
                    validationGroups,
                    captureConvertException,
                    definition.batchConsumer() != null ? batch -> {
                        if (batch != null && !batch.isEmpty()) {
                            streamedValidRows.addAndGet(batch.size());
                            definition.batchConsumer().accept(batch);
                        }
                    } : null,
                    definition.rowDataConsumer() != null ? batch -> {
                        if (batch != null && !batch.isEmpty()) {
                            streamedValidRows.addAndGet(batch.size());
                            definition.rowDataConsumer().accept(batch);
                        }
                    } : null,
                    streamingErrorConsumer,
                    errorBatchSize,
                    progressConsumer,
                    progressInterval,
                    cancelledChecker,
                    extraConsumer,
                    false));
            this.streamedValidRows = streamedValidRows;
        }

        @Override
        protected void handleRow(T data, AnalysisContext context) {
            delegate.invoke(data, context);
        }

        @Override
        protected void recordValidatedResult(SheetKeys keys) {
            result.recordStreamedRowCount(streamedValidRows.get(), keys.sheetNos(), keys.sheetNames());
        }
    }
}
