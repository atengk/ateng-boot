package io.github.atengk.boot.excel.streaming;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.excel.async.AsyncExportTaskService;
import io.github.atengk.boot.excel.converter.SmartImageConverter;
import io.github.atengk.boot.excel.enums.ExcelThemeEnum;
import io.github.atengk.boot.excel.exception.ExcelCancelledException;
import io.github.atengk.boot.excel.handler.*;
import io.github.atengk.boot.excel.util.ExcelSecurityUtil;
import io.github.atengk.boot.excel.util.ExcelUtil;
import org.apache.fesod.sheet.ExcelWriter;
import org.apache.fesod.sheet.FesodSheet;
import org.apache.fesod.sheet.write.builder.ExcelWriterBuilder;
import org.apache.fesod.sheet.write.builder.ExcelWriterSheetBuilder;
import org.apache.fesod.sheet.write.metadata.WriteSheet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;

import java.io.Closeable;
import java.io.OutputStream;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.IntConsumer;

/**
 * 海量数据流式分页导出执行模板
 * <p>
 * 提供解耦内存爆炸风险的恒定低内存流式写出能力。支持标准页码分页与主键游标分页两种拉取驱动；
 * 单工作表行数达到配置上限（默认 1,000,000 行，Excel 极限为 1,048,576 行）时，自动无缝跨 Sheet 轮转分割，
 * 新工作表 100% 自动重绘完整表头并无缝继承全部样式、脱敏与安全拦截器。
 * 实现了 {@link AutoCloseable} 与 {@link Closeable}，严格闭环底层物理流生命周期。
 * </p>
 *
 * @param <T> 导出实体模型类型
 * @author Ateng
 * @since 2026-10-20
 */
public class StreamingPageExportTemplate<T> implements AutoCloseable, Closeable {

    private static final Logger log = LoggerFactory.getLogger(StreamingPageExportTemplate.class);

    private static final int EXCEL_MAX_SHEET_ROWS = 1_048_570;

    private final OutputStream outputStream;
    private final Class<T> headClass;

    // 配置项
    private String baseSheetName = "Sheet1";
    private int maxRowsPerSheet = 1_000_000;
    private int defaultPageSize = 1000;
    private SheetNameFormatter sheetNameFormatter = SheetNameFormatter.DEFAULT;
    private BiConsumer<ExcelWriterSheetBuilder, Class<?>> sheetConfigurator;

    // 样式与安全状态
    private ExcelThemeEnum theme;
    private Boolean zebraStripe;
    private Boolean autoColumnWidth;
    private Integer minColumnWidth;
    private Integer maxColumnWidth;
    private String fontName;
    private boolean styleDisabled = false;
    private String watermarkText;
    private String protectionPassword;
    private Locale locale;
    private Collection<String> includeColumnFieldNames;
    private Collection<String> excludeColumnFieldNames;

    // 运行态状态与并发保护（ReentrantLock 防 JDK 21+ 虚拟线程 Pinning）
    private final ReentrantLock writeLock = new ReentrantLock();
    private ExcelWriter excelWriter;
    private WriteSheet currentWriteSheet;
    private volatile int currentSheetIndex = 0;
    private volatile long currentSheetRowCount = 0;
    private volatile long totalExportedCount = 0;
    private volatile boolean firstSheetInitialized = false;
    private volatile boolean finished = false;
    private volatile boolean hasWriteFailure = false;
    private volatile boolean cancelled = false;

    // 进度回调、取消探针与整工作簿 AES-256 加密状态
    private BooleanSupplier cancelledChecker;
    private IntConsumer progressConsumer;
    private BiConsumer<Integer, Long> detailedProgressConsumer;
    private AsyncExportTaskService boundTaskService;
    private String boundTaskId;
    private volatile long expectedTotalRows = 0L;
    private int lastReportedProgress = -1;
    private long batchCounter = 0L;
    private String encryptPassword;
    private ExcelSecurityUtil.TempPlainBuffer tempPlainBuffer;

    /**
     * 构造流式分页导出模板实例
     *
     * @param outputStream 目标输出流（不可为空）
     * @param headClass    导出的实体类型 Class（不可为空）
     */
    public StreamingPageExportTemplate(OutputStream outputStream, Class<T> headClass) {
        Assert.notNull(outputStream, "OutputStream 目标输出流不可为空");
        Assert.notNull(headClass, "headClass 导出的实体 Class 类型不可为空");
        this.outputStream = outputStream;
        this.headClass = headClass;
    }

    // ==================== 链式配置方法 ====================

    /**
     * 设置基础工作表名称（默认为 "Sheet1"）
     *
     * @param baseSheetName 基础工作表名称
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> baseSheetName(String baseSheetName) {
        if (baseSheetName != null && !baseSheetName.isBlank()) {
            this.baseSheetName = baseSheetName;
        }
        return this;
    }

    /**
     * 设置单个工作表最大允许写入行数（超限时自动换 Sheet，必须介于 1 与 1,048,570 之间）
     *
     * @param maxRowsPerSheet 单表最大行数
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> maxRowsPerSheet(int maxRowsPerSheet) {
        Assert.isTrue(maxRowsPerSheet > 0, "maxRowsPerSheet 必须大于 0");
        this.maxRowsPerSheet = Math.min(maxRowsPerSheet, EXCEL_MAX_SHEET_ROWS);
        return this;
    }

    /**
     * 设置默认分页步长大小（默认为 1000）
     *
     * @param defaultPageSize 默认分页大小
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> defaultPageSize(int defaultPageSize) {
        Assert.isTrue(defaultPageSize > 0, "defaultPageSize 必须大于 0");
        this.defaultPageSize = defaultPageSize;
        return this;
    }

    /**
     * 设置跨 Sheet 换页时的工作表名称格式化策略
     *
     * @param sheetNameFormatter 名称格式化器
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> sheetNameFormatter(SheetNameFormatter sheetNameFormatter) {
        if (sheetNameFormatter != null) {
            this.sheetNameFormatter = sheetNameFormatter;
        }
        return this;
    }

    /**
     * 设置商务模版主题
     *
     * @param theme 主题枚举
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> theme(ExcelThemeEnum theme) {
        this.theme = theme;
        return this;
    }

    /**
     * 设置是否开启斑马纹交替底色
     *
     * @param zebraStripe 是否开启斑马纹
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> zebraStripe(boolean zebraStripe) {
        this.zebraStripe = zebraStripe;
        return this;
    }

    /**
     * 设置是否开启智能自适应列宽
     *
     * @param autoColumnWidth 是否开启自适应列宽
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> autoColumnWidth(boolean autoColumnWidth) {
        this.autoColumnWidth = autoColumnWidth;
        return this;
    }

    /**
     * 设置智能自适应列宽字符上下限
     *
     * @param minWidth 最小字符宽度
     * @param maxWidth 最大字符宽度
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> autoColumnWidth(int minWidth, int maxWidth) {
        Assert.isTrue(minWidth >= 1 && minWidth <= 255, "minWidth 必须位于 [1, 255] 区间");
        Assert.isTrue(maxWidth >= 1 && maxWidth <= 255, "maxWidth 必须位于 [1, 255] 区间");
        Assert.isTrue(minWidth <= maxWidth, "minWidth 不能大于 maxWidth");
        this.autoColumnWidth = true;
        this.minColumnWidth = minWidth;
        this.maxColumnWidth = maxWidth;
        return this;
    }

    /**
     * 设置全局字体名称
     *
     * @param fontName 字体名称（如 "微软雅黑"）
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> fontName(String fontName) {
        this.fontName = fontName;
        return this;
    }

    /**
     * 禁用企业级样式体系（输出纯净裸表）
     *
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> disableStyle() {
        this.styleDisabled = true;
        return this;
    }

    /**
     * 设置工作表防拍照半透明暗水印文本
     *
     * @param watermarkText 水印内容
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> watermark(String watermarkText) {
        this.watermarkText = watermarkText;
        return this;
    }

    /**
     * 设置工作表只读保护密码
     *
     * @param protectionPassword 保护密码
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> protect(String protectionPassword) {
        this.protectionPassword = protectionPassword;
        return this;
    }

    /**
     * 设置动态包含的属性字段名称集合（白名单投影）
     *
     * @param columnFieldNames 包含的字段名称集合（为空或 null 则不限制）
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> includeColumns(Collection<String> columnFieldNames) {
        this.includeColumnFieldNames = columnFieldNames;
        return this;
    }

    /**
     * 设置动态排除的属性字段名称集合（黑名单过滤）
     *
     * @param columnFieldNames 排除的字段名称集合（为空或 null 则不限制）
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> excludeColumns(Collection<String> columnFieldNames) {
        this.excludeColumnFieldNames = columnFieldNames;
        return this;
    }

    /**
     * 设置流式导出的国际化语言环境
     *
     * @param locale 语言环境
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> locale(Locale locale) {
        this.locale = locale;
        return this;
    }

    /**
     * 设置实体 Sheet 自定义配置回调（用于挂载特殊拦截器与字典注入）
     *
     * @param sheetConfigurator 回调函数
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> sheetConfigurator(BiConsumer<ExcelWriterSheetBuilder, Class<?>> sheetConfigurator) {
        this.sheetConfigurator = sheetConfigurator;
        return this;
    }

    /**
     * 设置整工作簿 AES-256 加密密码（必须在开始写入前配置）
     *
     * @param password 工作簿访问密码（为空或 null 时不启用加密）
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> encrypt(String password) {
        writeLock.lock();
        try {
            Assert.state(!firstSheetInitialized && !finished, "encrypt(password) 必须在开始写入前调用");
            this.encryptPassword = password;
            return this;
        } finally {
            if (writeLock.isHeldByCurrentThread()) {
                writeLock.unlock();
            }
        }
    }

    /**
     * 设置预期总导出行数，用于基于游标或固定步长分页时精准换算进度百分比 (0~99)
     *
     * @param expectedTotalRows 预期总行数
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> expectedTotalRows(long expectedTotalRows) {
        this.expectedTotalRows = Math.max(0L, expectedTotalRows);
        return this;
    }

    /**
     * 注册实时进度百分比监听回调（中间批次上报 1~99，finish 完成后上报 100）
     *
     * @param progressConsumer 进度百分比消费回调
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> onProgress(IntConsumer progressConsumer) {
        this.progressConsumer = progressConsumer;
        return this;
    }

    /**
     * 注册带已导出行数的实时进度监听回调
     *
     * @param progressListener 进度监听器，参数 1 为进度百分比 (1~100)，参数 2 为已累计导出行数
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> onProgressDetail(BiConsumer<Integer, Long> progressListener) {
        this.detailedProgressConsumer = progressListener;
        return this;
    }

    /**
     * 绑定异步导出任务服务，自动将流式分页写入进度同步上报至对应任务（0~99）
     *
     * @param taskService 异步导出任务服务
     * @param taskId      异步任务 ID
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> onProgress(AsyncExportTaskService taskService, String taskId) {
        this.boundTaskService = taskService;
        this.boundTaskId = taskId;
        return this;
    }

    /**
     * 注册外部取消探针，在每轮分页/游标拉取前后及批次写入前检测任务是否已取消
     * <p>
     * 除外部探针外，模板默认同步响应 {@link Thread#isInterrupted()} 中断信号；
     * 一旦命中取消将立即终止查库与写盘并抛出 {@link ExcelCancelledException}，同时跳过空表初始化、AES 加密封包与 100% 进度回调。
     * </p>
     *
     * @param cancelledChecker 取消状态探针（返回 {@code true} 表示任务已取消；为 {@code null} 时仅响应线程中断）
     * @return 当前模板实例
     */
    public StreamingPageExportTemplate<T> cancelledChecker(BooleanSupplier cancelledChecker) {
        this.cancelledChecker = cancelledChecker;
        return this;
    }

    // ==================== 核心写入与流式导出契约 ====================

    /**
     * 写入一个批次的数据列表，内部根据行数水位自动处理超限跨 Sheet 轮换与即时 Flush
     *
     * @param batch 当前批次数据集合
     */
    public void writeBatch(List<T> batch) {
        writeLock.lock();
        try {
            if (finished) {
                throw new IllegalStateException("StreamingPageExportTemplate 已关闭，无法继续写入数据");
            }
            checkCancelled();
            try {
                ensureFirstSheetCreated();
                if (batch == null || batch.isEmpty()) {
                    return;
                }

                int remainingInBatch = batch.size();
                int batchOffset = 0;

                while (remainingInBatch > 0) {
                    checkCancelled();
                    long capacityInCurrentSheet = maxRowsPerSheet - currentSheetRowCount;
                    if (capacityInCurrentSheet <= 0) {
                        // 当前工作表已满，触发自动分割切入下一个 Sheet
                        openNextSheet();
                        capacityInCurrentSheet = maxRowsPerSheet;
                    }

                    int writeSize = (int) Math.min(remainingInBatch, capacityInCurrentSheet);
                    List<T> subList = batch.subList(batchOffset, batchOffset + writeSize);

                    excelWriter.write(subList, currentWriteSheet);
                    currentSheetRowCount += writeSize;
                    totalExportedCount += writeSize;
                    batchOffset += writeSize;
                    remainingInBatch -= writeSize;
                }

                notifyBatchProgress();
            } catch (Throwable t) {
                hasWriteFailure = true;
                throw ExcelSecurityUtil.translateWriteException(t, "流式分批写入 Excel 失败");
            }
        } finally {
            if (writeLock.isHeldByCurrentThread()) {
                writeLock.unlock();
            }
        }
    }

    /**
     * 基于标准分页模型 {@link PageResult} 驱动流式拉取并自动写出至结束
     *
     * @param pageLoader 分页数据拉取函数（入参为当前页码，从 1 开始；出参为分页结果）
     * @return 总计导出行数
     */
    public long exportByPage(Function<Integer, PageResult<T>> pageLoader) {
        Assert.notNull(pageLoader, "pageLoader 分页查询函数不可为空");
        try {
            int currentPage = 1;
            while (true) {
                checkCancelled();
                PageResult<T> pageResult = pageLoader.apply(currentPage);
                checkCancelled();
                if (pageResult != null && pageResult.getTotal() > this.expectedTotalRows) {
                    this.expectedTotalRows = pageResult.getTotal();
                }
                if (pageResult == null || pageResult.getRecords() == null || pageResult.getRecords().isEmpty()) {
                    ensureFirstSheetCreated();
                    break;
                }

                List<T> records = pageResult.getRecords();
                writeBatch(records);

                // 若本页记录数小于页大小、页大小非正且未告知更大总数、或已达到总数统计，则代表全部数据已读取完毕
                if (pageResult.getSize() <= 0) {
                    if (pageResult.getTotal() <= 0 || totalExportedCount >= pageResult.getTotal()) {
                        break;
                    }
                } else if (records.size() < pageResult.getSize() || (pageResult.getTotal() > 0 && totalExportedCount >= pageResult.getTotal())) {
                    break;
                }
                currentPage++;
            }
            finish();
            return totalExportedCount;
        } catch (ExcelCancelledException ex) {
            this.cancelled = true;
            this.hasWriteFailure = true;
            finish();
            throw ex;
        } catch (Throwable ex) {
            this.hasWriteFailure = true;
            finish();
            if (ex instanceof Error err) {
                throw err;
            }
            if (ex instanceof RuntimeException re) {
                throw re;
            }
            throw ExcelSecurityUtil.translateWriteException(ex, "流式分页导出执行失败");
        }
    }

    /**
     * 基于固定步长的分页函数驱动流式拉取并自动写出至结束
     *
     * @param pageSize   每页拉取条数
     * @param pageLoader 分页数据拉取函数（入参为当前页码，从 1 开始；出参为数据列表）
     * @return 总计导出行数
     */
    public long exportByPage(int pageSize, Function<Integer, List<T>> pageLoader) {
        Assert.isTrue(pageSize > 0, "pageSize 必须大于 0");
        Assert.notNull(pageLoader, "pageLoader 分页查询函数不可为空");
        try {
            int currentPage = 1;
            while (true) {
                checkCancelled();
                List<T> records = pageLoader.apply(currentPage);
                checkCancelled();
                if (records == null || records.isEmpty()) {
                    ensureFirstSheetCreated();
                    break;
                }

                writeBatch(records);

                if (records.size() < pageSize) {
                    break;
                }
                currentPage++;
            }
            finish();
            return totalExportedCount;
        } catch (ExcelCancelledException ex) {
            this.cancelled = true;
            this.hasWriteFailure = true;
            finish();
            throw ex;
        } catch (Throwable ex) {
            this.hasWriteFailure = true;
            finish();
            if (ex instanceof Error err) {
                throw err;
            }
            if (ex instanceof RuntimeException re) {
                throw re;
            }
            throw ExcelSecurityUtil.translateWriteException(ex, "流式固定步长分页导出执行失败");
        }
    }

    /**
     * 基于主键/时间戳游标的流式拉取驱动（专为超大数据量消除数据库深分页慢 SQL 打造）
     *
     * @param initialCursor   初始游标值（如 0L 或 null）
     * @param pageSize        每次游标拉取的步长大小
     * @param cursorLoader    游标数据拉取函数（参数 1 为当前游标值，参数 2 为本次 limit 条数）
     * @param cursorExtractor 游标提取器（从本批次最后一条实体中提取下一次查询的游标值）
     * @param <K>             游标类型（如 Long 或 String）
     * @return 总计导出行数
     */
    public <K> long exportByCursor(
            K initialCursor,
            int pageSize,
            BiFunction<K, Integer, List<T>> cursorLoader,
            Function<T, K> cursorExtractor) {
        Assert.isTrue(pageSize > 0, "pageSize 必须大于 0");
        Assert.notNull(cursorLoader, "cursorLoader 游标拉取函数不可为空");
        Assert.notNull(cursorExtractor, "cursorExtractor 游标提取器不可为空");

        try {
            K currentCursor = initialCursor;
            while (true) {
                checkCancelled();
                List<T> records = cursorLoader.apply(currentCursor, pageSize);
                checkCancelled();
                if (records == null || records.isEmpty()) {
                    ensureFirstSheetCreated();
                    break;
                }

                writeBatch(records);

                T lastRecord = records.get(records.size() - 1);
                K nextCursor = cursorExtractor.apply(lastRecord);

                if (records.size() < pageSize) {
                    break;
                }
                if (java.util.Objects.equals(nextCursor, currentCursor)) {
                    throw new IllegalStateException("流式游标导出检测到停滞游标 [" + nextCursor + "]，已阻断潜在无限循环");
                }
                currentCursor = nextCursor;
            }
            finish();
            return totalExportedCount;
        } catch (ExcelCancelledException ex) {
            this.cancelled = true;
            this.hasWriteFailure = true;
            finish();
            throw ex;
        } catch (Throwable ex) {
            this.hasWriteFailure = true;
            finish();
            if (ex instanceof Error err) {
                throw err;
            }
            if (ex instanceof RuntimeException re) {
                throw re;
            }
            throw ExcelSecurityUtil.translateWriteException(ex, "流式游标分页导出执行失败");
        }
    }

    /**
     * 完成全部写出并刷盘，关闭底层 Fesod 写入引擎（如配置了加密密码则同步执行 AES-256 封包）
     */
    public void finish() {
        writeLock.lock();
        try {
            if (!finished) {
                try {
                    boolean aborted = hasWriteFailure || cancelled;
                    if (!aborted) {
                        ensureFirstSheetCreated();
                    }
                    ExcelSecurityUtil.finishWriterWithOptionalEncryption(
                            this.excelWriter,
                            this.tempPlainBuffer,
                            aborted,
                            "流式导出刷盘或加密失败");
                    if (!aborted) {
                        notifyCompletionProgress();
                    }
                } finally {
                    finished = true;
                    cleanupTempPlainResources();
                }
            }
        } finally {
            if (writeLock.isHeldByCurrentThread()) {
                writeLock.unlock();
            }
        }
    }

    @Override
    public void close() {
        finish();
    }

    // ==================== 内部状态与工作表流转 ====================

    private void ensureFirstSheetCreated() {
        writeLock.lock();
        try {
            if (firstSheetInitialized) {
                return;
            }
            OutputStream targetStream = this.outputStream;
            boolean encrypted = (encryptPassword != null && !encryptPassword.isBlank());
            if (encrypted) {
                this.tempPlainBuffer = ExcelSecurityUtil.openTempPlainBuffer(
                        this.outputStream, this.encryptPassword, "ateng-excel-stream-plain-");
                targetStream = this.tempPlainBuffer.targetOutputStream();
            }

            try {
                // 1. 初始化工作簿级 ExcelWriter
                ExcelWriterBuilder writerBuilder = FesodSheet.write(targetStream, headClass)
                        .registerWriteHandler(new I18nHeadWriteHandler(this.locale))
                        .registerWriteHandler(new SensitiveCellWriteHandler())
                        .registerWriteHandler(new PromptHeadWriteHandler())
                        .registerWriteHandler(new FormulaProtectionCellWriteHandler());

                if (MergeCellWriteHandler.hasMergeAnnotation(headClass)) {
                    writerBuilder.registerWriteHandler(new MergeCellWriteHandler());
                }
                if (ImageRowHeightWriteHandler.hasExcelImage(headClass)) {
                    writerBuilder.registerWriteHandler(new ImageRowHeightWriteHandler(headClass));
                    writerBuilder.registerConverter(new SmartImageConverter());
                }
                List<String> projectedColumns = ExcelUtil.resolveProjectedColumns(headClass, this.includeColumnFieldNames, this.excludeColumnFieldNames);
                if (projectedColumns != null) {
                    writerBuilder.includeColumnFieldNames(projectedColumns);
                    writerBuilder.orderByIncludeColumn(true);
                }
                StreamingWriteSupport.registerEnumConverters(writerBuilder, headClass);

                this.excelWriter = writerBuilder.build();

                // 2. 初始化首个 Sheet（清洗并强制 31 字符上限防表名崩溃）
                this.currentSheetIndex = 0;
                this.currentSheetRowCount = 0;
                String sheetName = SheetNameFormatter.sanitize(sheetNameFormatter.format(baseSheetName, 0));

                ExcelWriterSheetBuilder sheetBuilder = FesodSheet.writerSheet(0, sheetName).head(headClass);
                applySheetConfigurations(sheetBuilder);
                this.currentWriteSheet = sheetBuilder.build();

                // 空跑一次 write(emptyList) 确保当无数据写入时至少正常生成包含表头的单 Sheet
                this.excelWriter.write(Collections.emptyList(), currentWriteSheet);
                this.firstSheetInitialized = true;
            } catch (Throwable t) {
                hasWriteFailure = true;
                if (this.excelWriter != null) {
                    try {
                        this.excelWriter.finish();
                    } catch (Exception ignored) {
                    } finally {
                        this.excelWriter = null;
                    }
                }
                cleanupTempPlainResources();
                throw ExcelSecurityUtil.translateWriteException(t, "初始化流式 Excel 写入引擎失败");
            }
        } finally {
            if (writeLock.isHeldByCurrentThread()) {
                writeLock.unlock();
            }
        }
    }

    private void checkCancelled() {
        if (this.cancelled) {
            throw new ExcelCancelledException(ExcelCancelledException.Operation.EXPORT, this.totalExportedCount);
        }
        if ((this.cancelledChecker != null && this.cancelledChecker.getAsBoolean())
                || Thread.currentThread().isInterrupted()) {
            this.cancelled = true;
            this.hasWriteFailure = true;
            throw new ExcelCancelledException(ExcelCancelledException.Operation.EXPORT, this.totalExportedCount);
        }
    }

    private void notifyBatchProgress() {
        if (!hasProgressListeners()) {
            return;
        }
        int progress;
        if (expectedTotalRows > 0L) {
            progress = (int) Math.min(99L, Math.max(1L, (totalExportedCount * 100L) / expectedTotalRows));
        } else {
            batchCounter++;
            progress = (int) Math.min(95L, Math.max(1L, 100L - Math.round(99.0 / (1.0 + batchCounter * 0.35))));
        }
        if (progress > lastReportedProgress) {
            lastReportedProgress = progress;
            if (progressConsumer != null) {
                progressConsumer.accept(progress);
            }
            if (detailedProgressConsumer != null) {
                detailedProgressConsumer.accept(progress, totalExportedCount);
            }
            if (boundTaskService != null && boundTaskId != null) {
                boundTaskService.updateProgress(boundTaskId, progress);
            }
        }
    }

    private void notifyCompletionProgress() {
        if (!hasProgressListeners()) {
            return;
        }
        if (lastReportedProgress < 100) {
            lastReportedProgress = 100;
            if (progressConsumer != null) {
                progressConsumer.accept(100);
            }
            if (detailedProgressConsumer != null) {
                detailedProgressConsumer.accept(100, totalExportedCount);
            }
        }
    }

    private boolean hasProgressListeners() {
        return progressConsumer != null || detailedProgressConsumer != null
                || (boundTaskService != null && boundTaskId != null);
    }

    private void cleanupTempPlainResources() {
        if (tempPlainBuffer != null) {
            tempPlainBuffer.close();
            tempPlainBuffer = null;
        }
    }

    private void openNextSheet() {
        currentSheetIndex++;
        currentSheetRowCount = 0;
        String nextSheetName = SheetNameFormatter.sanitize(sheetNameFormatter.format(baseSheetName, currentSheetIndex));
        log.info("流式导出数据达到单表上限，自动开启新工作表 [{}] (序号: {})", nextSheetName, currentSheetIndex);

        ExcelWriterSheetBuilder sheetBuilder = FesodSheet.writerSheet(currentSheetIndex, nextSheetName).head(headClass);
        applySheetConfigurations(sheetBuilder);
        this.currentWriteSheet = sheetBuilder.build();

        // 写入空列表触发新 Sheet 重新渲染完整表头
        this.excelWriter.write(Collections.emptyList(), currentWriteSheet);
    }

    private void applySheetConfigurations(ExcelWriterSheetBuilder sheetBuilder) {
        if ((this.watermarkText != null && !this.watermarkText.isBlank()) || (this.protectionPassword != null && !this.protectionPassword.isBlank())) {
            sheetBuilder.registerWriteHandler(new WatermarkSheetWriteHandler(this.watermarkText, this.protectionPassword));
        }
        if (ColumnLockSheetWriteHandler.hasColumnLock(headClass)) {
            sheetBuilder.registerWriteHandler(new ColumnLockSheetWriteHandler(headClass, this.protectionPassword));
        }
        if (sheetConfigurator != null) {
            sheetConfigurator.accept(sheetBuilder, headClass);
        }
        if (DropdownSheetWriteHandler.hasDropdown(headClass)) {
            sheetBuilder.registerWriteHandler(new DropdownSheetWriteHandler(headClass));
        }

        StreamingWriteSupport.applyStyle(
                sheetBuilder,
                headClass,
                new StreamingWriteSupport.StyleOptions(
                        styleDisabled,
                        theme,
                        zebraStripe,
                        autoColumnWidth,
                        minColumnWidth,
                        maxColumnWidth,
                        fontName));
    }

    // ==================== 状态访问器 ====================

    /**
     * 获取当前已导出的总行数
     *
     * @return 总行数
     */
    public long getTotalExportedCount() {
        return totalExportedCount;
    }

    /**
     * 获取当前正在写入的工作表序号（0-based）
     *
     * @return 工作表序号
     */
    public int getCurrentSheetIndex() {
        return currentSheetIndex;
    }

    /**
     * 获取当前工作表已写入的行数
     *
     * @return 当前工作表行数
     */
    public long getCurrentSheetRowCount() {
        return currentSheetRowCount;
    }

    /**
     * 判断当前流式导出任务是否已命中取消信号而终止
     *
     * @return true 若因取消探针或线程中断终止
     */
    public boolean isCancelled() {
        return cancelled;
    }
}
