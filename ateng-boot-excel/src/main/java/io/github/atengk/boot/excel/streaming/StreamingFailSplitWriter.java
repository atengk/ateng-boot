package io.github.atengk.boot.excel.streaming;

import io.github.atengk.boot.excel.converter.SmartImageConverter;
import io.github.atengk.boot.excel.enums.ExcelThemeEnum;
import io.github.atengk.boot.excel.handler.*;
import io.github.atengk.boot.excel.model.ExcelErrorRow;
import io.github.atengk.boot.excel.model.ExcelRowAware;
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
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * 抗 OOM 大数据集流式差错隔离写入器
 * <p>
 * 面向万级至十万级以上大数据集导入校验失败明细导出场景设计，依托 Apache Fesod 流式 SXSSF 写出引擎与
 * 批感知 {@link FailSplitRowWriteHandler}，实现恒定低内存分批追加写出：
 * <ul>
 *     <li><b>懒初始化</b>：支持 {@link Supplier} 延迟建流，全程 0 条失败数据时默认不打开输出流、不落盘空文件（可按需开启 {@link #writeHeaderWhenEmpty(boolean)}）；</li>
 *     <li><b>双上限正交保护</b>：支持 {@link #maxPreviewErrors(int)}（内存留存轻量预览且自动剥离 {@code rowData}）与 {@link #maxWriteRows(long)}（写盘行数上限截断与 {@code truncated} 标记）；</li>
 *     <li><b>真抗 OOM 标红策略</b>：默认启用工作簿级样式缓存浅粉红标红与末尾【失败原因】列（可选在末尾追加【原始行号】列保持 0-based 列索引零偏移），默认关闭 POI 单元格悬浮批注以规避 {@code XSSFCommentsTable} 堆内存溢出（可按需通过 {@link #enableCellComments(boolean)} 或 {@link #maxCommentRows(int)} 开启）；</li>
 *     <li><b>企业级对称能力</b>：全链路 {@link ReentrantLock} 防虚拟线程 Pinning，单工作表超限自动跨 Sheet 轮转，全面继承动态脱敏、公式防注入、主题样式与可选整工作簿 AES-256 加密。</li>
 * </ul>
 * </p>
 *
 * @param <T> 失败数据实体模型类型
 * @author Ateng
 * @since 2026-12-14
 */
public class StreamingFailSplitWriter<T> implements AutoCloseable, Closeable {

    private static final Logger log = LoggerFactory.getLogger(StreamingFailSplitWriter.class);

    private static final int EXCEL_MAX_SHEET_ROWS = 1_048_570;

    private final OutputStream providedOutputStream;
    private final Supplier<OutputStream> outputStreamSupplier;
    private final boolean ownsOutputStream;
    private final Class<T> headClass;

    // 布局与分片配置
    private String baseSheetName = "纠错清单";
    private int maxRowsPerSheet = 1_000_000;
    private SheetNameFormatter sheetNameFormatter = SheetNameFormatter.DEFAULT;
    private BiConsumer<ExcelWriterSheetBuilder, Class<?>> sheetConfigurator;

    // 差错隔离、预览上限与抗 OOM 控制
    private int maxPreviewErrors = 0;
    private long maxWriteRows = 0L;
    private boolean includeRowIndexColumn = false;
    private boolean enableCellComments = false;
    private int maxCommentRows = 0;
    private boolean writeHeaderWhenEmpty = false;
    private boolean includeNullRowData = false;

    // 样式与安全配置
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
    private String encryptPassword;

    // 运行态与并发保护（ReentrantLock 防 JDK 21+ 虚拟线程 Pinning）
    private final ReentrantLock writeLock = new ReentrantLock();
    private OutputStream resolvedOutputStream;
    private ExcelSecurityUtil.TempPlainBuffer tempPlainBuffer;
    private ExcelWriter excelWriter;
    private FailSplitRowWriteHandler failSplitHandler;
    private WriteSheet currentWriteSheet;
    private final List<ExcelErrorRow> previewErrors = new ArrayList<>();

    private volatile int currentSheetIndex = 0;
    private volatile long currentSheetRowCount = 0L;
    private volatile long totalFailedRowCount = 0L;
    private volatile long writtenRowCount = 0L;
    private volatile boolean truncated = false;
    private volatile boolean firstSheetInitialized = false;
    private volatile boolean finished = false;
    private volatile boolean hasWriteFailure = false;

    /**
     * 基于已有输出流构造流式差错隔离写入器（调用方负责管理外部传入输出流的关闭）
     *
     * @param outputStream 目标输出流（不可为空）
     * @param headClass    实体类型 Class（不可为空）
     */
    public StreamingFailSplitWriter(OutputStream outputStream, Class<T> headClass) {
        Assert.notNull(outputStream, "OutputStream 目标输出流不可为空");
        Assert.notNull(headClass, "headClass 导出的实体 Class 类型不可为空");
        this.providedOutputStream = outputStream;
        this.outputStreamSupplier = null;
        this.ownsOutputStream = false;
        this.headClass = headClass;
    }

    /**
     * 基于输出流延迟供给器构造流式差错隔离写入器（仅在首次真正写入失败行或启用空表头时打开流，并在关闭时自动释放所建流）
     *
     * @param outputStreamSupplier 延迟创建输出流的供给函数（不可为空）
     * @param headClass            实体类型 Class（不可为空）
     */
    public StreamingFailSplitWriter(Supplier<OutputStream> outputStreamSupplier, Class<T> headClass) {
        Assert.notNull(outputStreamSupplier, "outputStreamSupplier 延迟输出流供给器不可为空");
        Assert.notNull(headClass, "headClass 导出的实体 Class 类型不可为空");
        this.providedOutputStream = null;
        this.outputStreamSupplier = outputStreamSupplier;
        this.ownsOutputStream = true;
        this.headClass = headClass;
    }

    // ==================== 链式配置方法 ====================

    /**
     * 设置基础工作表名称（默认为 "纠错清单"）
     */
    public StreamingFailSplitWriter<T> baseSheetName(String baseSheetName) {
        if (baseSheetName != null && !baseSheetName.isBlank()) {
            this.baseSheetName = baseSheetName;
        }
        return this;
    }

    /**
     * 设置单个工作表最大允许写入行数（超限时自动跨 Sheet 轮转，必须介于 1 与 1,048,570 之间）
     */
    public StreamingFailSplitWriter<T> maxRowsPerSheet(int maxRowsPerSheet) {
        Assert.isTrue(maxRowsPerSheet > 0, "maxRowsPerSheet 必须大于 0");
        this.maxRowsPerSheet = Math.min(maxRowsPerSheet, EXCEL_MAX_SHEET_ROWS);
        return this;
    }

    /**
     * 设置跨 Sheet 换页时的工作表名称格式化策略
     */
    public StreamingFailSplitWriter<T> sheetNameFormatter(SheetNameFormatter sheetNameFormatter) {
        if (sheetNameFormatter != null) {
            this.sheetNameFormatter = sheetNameFormatter;
        }
        return this;
    }

    /**
     * 设置内存轻量错误预览样本上限（默认为 0 不保留内存样本；留存的 {@link ExcelErrorRow} 会自动剥离 {@code rowData}）
     */
    public StreamingFailSplitWriter<T> maxPreviewErrors(int maxPreviewErrors) {
        Assert.isTrue(maxPreviewErrors >= 0, "maxPreviewErrors 不能为负数");
        this.maxPreviewErrors = maxPreviewErrors;
        return this;
    }

    /**
     * 设置流式写出至 Excel 的最大失败数据行数上限（0 表示不限制；超限时停止写盘并标记 {@link #isTruncated()}）
     */
    public StreamingFailSplitWriter<T> maxWriteRows(long maxWriteRows) {
        Assert.isTrue(maxWriteRows >= 0L, "maxWriteRows 不能为负数");
        this.maxWriteRows = maxWriteRows;
        return this;
    }

    /**
     * 设置是否在实体列末尾额外追加【原始行号】列（排布为 {@code [原实体列..., 原始行号, 失败原因]}，保持实体列 0-based 索引零偏移）
     */
    public StreamingFailSplitWriter<T> includeRowIndexColumn(boolean includeRowIndexColumn) {
        this.includeRowIndexColumn = includeRowIndexColumn;
        return this;
    }

    /**
     * 设置是否在出错单元格挂载 POI 悬浮批注（默认 false 以严防万级批注导致堆内存溢出）
     */
    public StreamingFailSplitWriter<T> enableCellComments(boolean enableCellComments) {
        this.enableCellComments = enableCellComments;
        return this;
    }

    /**
     * 设置最多为前多少行失败数据挂载悬浮批注（大于 0 时自动启用批注并限行保护）
     */
    public StreamingFailSplitWriter<T> maxCommentRows(int maxCommentRows) {
        Assert.isTrue(maxCommentRows >= 0, "maxCommentRows 不能为负数");
        this.maxCommentRows = maxCommentRows;
        if (maxCommentRows > 0) {
            this.enableCellComments = true;
        }
        return this;
    }

    /**
     * 设置全程 0 条失败数据时在关闭阶段是否仍输出仅包含表头的合法空工作簿（默认为 false 不创建流/不写空文件）
     */
    public StreamingFailSplitWriter<T> writeHeaderWhenEmpty(boolean writeHeaderWhenEmpty) {
        this.writeHeaderWhenEmpty = writeHeaderWhenEmpty;
        return this;
    }

    /**
     * 设置当 {@link ExcelErrorRow} 的 {@code rowData} 为 {@code null}（如类型转换异常导致无法实例化完整实体）时，
     * 是否尝试创建空实体占位行并将原始行号与失败原因写入纠错清单（默认 {@code false} 保持历史跳过行为）
     */
    public StreamingFailSplitWriter<T> includeNullRowData(boolean includeNullRowData) {
        this.includeNullRowData = includeNullRowData;
        return this;
    }

    /**
     * 设置工作表主题样式
     *
     * @param theme 企业级主题枚举
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> theme(ExcelThemeEnum theme) {
        this.theme = theme;
        return this;
    }

    /**
     * 设置是否启用奇偶行斑马纹底色
     *
     * @param zebraStripe 是否启用斑马纹
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> zebraStripe(boolean zebraStripe) {
        this.zebraStripe = zebraStripe;
        return this;
    }

    /**
     * 设置是否开启智能自适应列宽
     *
     * @param autoColumnWidth 是否开启自适应列宽
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> autoColumnWidth(boolean autoColumnWidth) {
        this.autoColumnWidth = autoColumnWidth;
        return this;
    }

    /**
     * 设置智能自适应列宽上下限（单位：字符数）
     *
     * @param minWidth 最小字符宽度（必须大于 0）
     * @param maxWidth 最大字符宽度（必须大于等于 minWidth）
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> autoColumnWidth(int minWidth, int maxWidth) {
        Assert.isTrue(minWidth > 0 && maxWidth >= minWidth, "列宽上下限配置非法: minWidth 必须大于 0 且不大于 maxWidth");
        this.autoColumnWidth = true;
        this.minColumnWidth = minWidth;
        this.maxColumnWidth = maxWidth;
        return this;
    }

    /**
     * 设置全局正文字体名称
     *
     * @param fontName 字体名称（如 "微软雅黑"）
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> fontName(String fontName) {
        this.fontName = fontName;
        return this;
    }

    /**
     * 禁用企业级默认样式与自适应列宽（输出纯净裸表以追求极限写盘吞吐）
     *
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> disableStyle() {
        this.styleDisabled = true;
        return this;
    }

    /**
     * 设置工作表防拍照半透明暗水印文本
     *
     * @param watermarkText 暗水印文本内容
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> watermark(String watermarkText) {
        this.watermarkText = watermarkText;
        return this;
    }

    /**
     * 设置工作表只读保护密码
     *
     * @param protectionPassword 工作表锁定密码
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> protect(String protectionPassword) {
        this.protectionPassword = protectionPassword;
        return this;
    }

    /**
     * 设置动态列投影白名单字段集合
     *
     * @param columnFieldNames 仅导出保留的字段名集合
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> includeColumns(Collection<String> columnFieldNames) {
        this.includeColumnFieldNames = columnFieldNames;
        return this;
    }

    /**
     * 设置动态列投影黑名单字段集合
     *
     * @param columnFieldNames 需要剔除的字段名集合
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> excludeColumns(Collection<String> columnFieldNames) {
        this.excludeColumnFieldNames = columnFieldNames;
        return this;
    }

    /**
     * 设置国际化表头语言环境
     *
     * @param locale 语言区域
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> locale(Locale locale) {
        this.locale = locale;
        return this;
    }

    /**
     * 设置实体 Sheet 自定义配置回调
     *
     * @param sheetConfigurator 自定义配置回调函数
     * @return 当前写入器实例
     */
    public StreamingFailSplitWriter<T> sheetConfigurator(BiConsumer<ExcelWriterSheetBuilder, Class<?>> sheetConfigurator) {
        this.sheetConfigurator = sheetConfigurator;
        return this;
    }

    /**
     * 设置整工作簿 AES-256 加密密码（必须在首次写入或关闭前调用）
     */
    public StreamingFailSplitWriter<T> encrypt(String password) {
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

    // ==================== 分批流式写入接口 ====================

    /**
     * 分批追加写入校验错误明细列表
     * <p>
     * 批内自动按原始物理行号去重合并同一行的多列错误说明；缺失 {@code rowData} 实体对象的记录将防御跳过。
     * </p>
     *
     * @param batchErrors 当前批次的错误明细列表
     */
    @SuppressWarnings("unchecked")
    public void writeErrors(List<ExcelErrorRow> batchErrors) {
        if (batchErrors == null || batchErrors.isEmpty()) {
            return;
        }
        writeLock.lock();
        try {
            ensureNotFinished();
            Map<RowGroupKey, RowGroup<T>> grouped = new LinkedHashMap<>();
            for (ExcelErrorRow err : batchErrors) {
                if (err == null) {
                    continue;
                }
                T rowBean = null;
                if (err.getRowData() != null) {
                    rowBean = (T) err.getRowData();
                } else if (includeNullRowData) {
                    rowBean = instantiateEmptyRowBean();
                }
                if (rowBean == null) {
                    continue;
                }
                final T finalRowBean = rowBean;
                RowGroupKey key = (err.getRowIndex() != null)
                        ? RowGroupKey.byRowIndex(err.getRowIndex())
                        : RowGroupKey.byIdentity(finalRowBean);
                RowGroup<T> group = grouped.computeIfAbsent(key, k -> new RowGroup<>(err.getRowIndex(), finalRowBean));
                group.addError(err);
                capturePreviewError(err);
            }
            if (grouped.isEmpty()) {
                return;
            }
            List<T> dataList = new ArrayList<>(grouped.size());
            List<FailSplitRowWriteHandler.RowErrorContext> contexts = new ArrayList<>(grouped.size());
            for (RowGroup<T> group : grouped.values()) {
                dataList.add(group.rowBean);
                contexts.add(group.toContext());
            }
            appendRowsLocked(dataList, contexts);
        } finally {
            if (writeLock.isHeldByCurrentThread()) {
                writeLock.unlock();
            }
        }
    }

    /**
     * 显式指定失败实体列表与关联错误明细进行分批追加写出
     *
     * @param failedList  失败的实体对象列表
     * @param batchErrors 关联的校验错误明细列表（可为空）
     */
    public void writeFailedRows(List<T> failedList, List<ExcelErrorRow> batchErrors) {
        if (failedList == null || failedList.isEmpty()) {
            return;
        }
        writeLock.lock();
        try {
            ensureNotFinished();

            Map<Object, RowGroup<T>> byIdentity = new IdentityHashMap<>();
            Map<Integer, RowGroup<T>> byRowIndex = new LinkedHashMap<>();
            List<RowGroup<T>> orderedGroups = new ArrayList<>();

            if (batchErrors != null) {
                for (ExcelErrorRow err : batchErrors) {
                    if (err == null) {
                        continue;
                    }
                    capturePreviewError(err);
                    if (err.getRowData() != null) {
                        RowGroup<T> idGroup = byIdentity.computeIfAbsent(err.getRowData(),
                                k -> new RowGroup<>(err.getRowIndex(), null));
                        idGroup.addError(err);
                    }
                    if (err.getRowIndex() != null) {
                        RowGroup<T> idxGroup = byRowIndex.computeIfAbsent(err.getRowIndex(), k -> {
                            RowGroup<T> created = new RowGroup<>(k, null);
                            orderedGroups.add(created);
                            return created;
                        });
                        idxGroup.addError(err);
                    }
                }
            }

            List<T> dataList = new ArrayList<>(failedList.size());
            List<FailSplitRowWriteHandler.RowErrorContext> contexts = new ArrayList<>(failedList.size());

            for (int i = 0; i < failedList.size(); i++) {
                T bean = failedList.get(i);
                if (bean == null) {
                    continue;
                }
                RowGroup<T> matched = byIdentity.get(bean);
                Integer rowIndex = null;
                if (bean instanceof ExcelRowAware aware) {
                    rowIndex = aware.getRowIndex();
                }
                if (matched == null && rowIndex != null) {
                    matched = byRowIndex.get(rowIndex);
                }
                if (matched == null && orderedGroups.size() == failedList.size() && i < orderedGroups.size()) {
                    matched = orderedGroups.get(i);
                }

                dataList.add(bean);
                if (matched != null) {
                    FailSplitRowWriteHandler.RowErrorContext rawCtx = matched.toContext();
                    Integer resolvedRowIdx = (rowIndex != null) ? rowIndex : rawCtx.originalRowIndex();
                    contexts.add(new FailSplitRowWriteHandler.RowErrorContext(
                            resolvedRowIdx,
                            rawCtx.summary(),
                            rawCtx.cellErrorsByColIndex(),
                            rawCtx.cellErrorsByFieldName()));
                } else {
                    contexts.add(new FailSplitRowWriteHandler.RowErrorContext(rowIndex, "", Collections.emptyMap(), Collections.emptyMap()));
                }
            }

            if (!dataList.isEmpty()) {
                appendRowsLocked(dataList, contexts);
            }
        } finally {
            if (writeLock.isHeldByCurrentThread()) {
                writeLock.unlock();
            }
        }
    }

    /**
     * 追加写入单条失败数据与失败说明（自动尝试从 {@link ExcelRowAware} 读取物理行号）
     *
     * @param rowData 失败行实体对象
     * @param reason  失败原因说明
     */
    public void writeFailedRow(T rowData, String reason) {
        Integer rowIndex = (rowData instanceof ExcelRowAware aware) ? aware.getRowIndex() : null;
        writeFailedRow(rowIndex, rowData, reason);
    }

    /**
     * 追加写入单条失败数据、1-based 原始物理行号与失败说明
     *
     * @param rowIndex 原始 Excel 1-based 物理行号（可为 null）
     * @param rowData  失败行实体对象（为 null 时忽略）
     * @param reason   失败原因说明
     */
    public void writeFailedRow(Integer rowIndex, T rowData, String reason) {
        if (rowData == null) {
            return;
        }
        writeLock.lock();
        try {
            ensureNotFinished();
            String safeReason = (reason != null) ? reason : "";
            if (maxPreviewErrors > 0 && previewErrors.size() < maxPreviewErrors) {
                previewErrors.add(ExcelErrorRow.builder()
                        .rowIndex(rowIndex)
                        .columnName("整行")
                        .message(safeReason)
                        .rowData(null)
                        .build());
            }
            FailSplitRowWriteHandler.RowErrorContext ctx = new FailSplitRowWriteHandler.RowErrorContext(
                    rowIndex, safeReason, Collections.emptyMap(), Collections.emptyMap());
            appendRowsLocked(Collections.singletonList(rowData), Collections.singletonList(ctx));
        } finally {
            if (writeLock.isHeldByCurrentThread()) {
                writeLock.unlock();
            }
        }
    }

    /**
     * 刷盘收尾并关闭底层写入引擎与延迟打开的输出流（如配置加密密码则执行 AES-256 整工作簿加密）
     */
    public void finish() {
        writeLock.lock();
        try {
            if (!finished) {
                try {
                    if (!hasWriteFailure && !firstSheetInitialized && writeHeaderWhenEmpty) {
                        ensureWriterInitialized();
                    }
                    if (firstSheetInitialized || this.excelWriter != null) {
                        ExcelSecurityUtil.finishWriterWithOptionalEncryption(
                                this.excelWriter,
                                this.tempPlainBuffer,
                                this.hasWriteFailure || !firstSheetInitialized,
                                "流式差错导出刷盘或加密失败");
                        this.excelWriter = null;
                    }
                } finally {
                    finished = true;
                    cleanupResources();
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

    // ==================== 内部写入与懒初始化逻辑 ====================

    private void ensureNotFinished() {
        if (finished) {
            throw new IllegalStateException("StreamingFailSplitWriter 已关闭，无法继续写入差错数据");
        }
    }

    private T instantiateEmptyRowBean() {
        try {
            var ctor = headClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            return ctor.newInstance();
        } catch (Exception ex) {
            log.debug("无法为类型 [{}] 构造空实体占位行: {}", headClass.getName(), ex.getMessage());
            return null;
        }
    }

    private void appendRowsLocked(List<T> rows, List<FailSplitRowWriteHandler.RowErrorContext> contexts) {
        totalFailedRowCount += rows.size();

        int writableCount = rows.size();
        if (maxWriteRows > 0L) {
            long remainingQuota = maxWriteRows - writtenRowCount;
            if (remainingQuota <= 0L) {
                truncated = true;
                return;
            }
            if (rows.size() > remainingQuota) {
                writableCount = (int) remainingQuota;
                truncated = true;
            }
        }

        try {
            ensureWriterInitialized();

            int offset = 0;
            int remaining = writableCount;
            while (remaining > 0) {
                long capacityInCurrentSheet = maxRowsPerSheet - currentSheetRowCount;
                if (capacityInCurrentSheet <= 0L) {
                    openNextSheet();
                    capacityInCurrentSheet = maxRowsPerSheet;
                }

                int writeSize = (int) Math.min(remaining, capacityInCurrentSheet);
                List<T> subData = rows.subList(offset, offset + writeSize);
                List<FailSplitRowWriteHandler.RowErrorContext> subContexts = contexts.subList(offset, offset + writeSize);

                failSplitHandler.prepareBatch(subContexts);
                try {
                    excelWriter.write(subData, currentWriteSheet);
                } finally {
                    failSplitHandler.clearBatch();
                }

                currentSheetRowCount += writeSize;
                writtenRowCount += writeSize;
                offset += writeSize;
                remaining -= writeSize;
            }
        } catch (Throwable t) {
            hasWriteFailure = true;
            throw ExcelSecurityUtil.translateWriteException(t, "流式差错隔离写入 Excel 失败");
        }
    }

    private void ensureWriterInitialized() {
        if (firstSheetInitialized) {
            return;
        }
        OutputStream baseTarget = resolveTargetOutputStream();
        OutputStream writerTarget = baseTarget;
        boolean encrypted = (encryptPassword != null && !encryptPassword.isBlank());
        if (encrypted) {
            this.tempPlainBuffer = ExcelSecurityUtil.openTempPlainBuffer(
                    baseTarget, this.encryptPassword, "ateng-excel-fail-plain-");
            writerTarget = this.tempPlainBuffer.targetOutputStream();
        }

        try {
            List<String> projectedColumns = ExcelUtil.resolveProjectedColumns(
                    headClass, this.includeColumnFieldNames, this.excludeColumnFieldNames);
            boolean projected = (projectedColumns != null);

            this.failSplitHandler = new FailSplitRowWriteHandler(
                    this.enableCellComments, this.maxCommentRows, this.includeRowIndexColumn, projected);

            ExcelWriterBuilder writerBuilder = FesodSheet.write(writerTarget, headClass)
                    .registerWriteHandler(new I18nHeadWriteHandler(this.locale))
                    .registerWriteHandler(new SensitiveCellWriteHandler())
                    .registerWriteHandler(new PromptHeadWriteHandler())
                    .registerWriteHandler(new FormulaProtectionCellWriteHandler())
                    .registerWriteHandler(this.failSplitHandler);

            if (MergeCellWriteHandler.hasMergeAnnotation(headClass)) {
                writerBuilder.registerWriteHandler(new MergeCellWriteHandler());
            }
            if (ImageRowHeightWriteHandler.hasExcelImage(headClass)) {
                writerBuilder.registerWriteHandler(new ImageRowHeightWriteHandler(headClass));
                writerBuilder.registerConverter(new SmartImageConverter());
            }
            if (projectedColumns != null) {
                writerBuilder.includeColumnFieldNames(projectedColumns);
                writerBuilder.orderByIncludeColumn(true);
            }
            StreamingWriteSupport.registerEnumConverters(writerBuilder, headClass);

            this.excelWriter = writerBuilder.build();

            this.currentSheetIndex = 0;
            this.currentSheetRowCount = 0L;
            String sheetName = SheetNameFormatter.sanitize(sheetNameFormatter.format(baseSheetName, 0));
            ExcelWriterSheetBuilder sheetBuilder = FesodSheet.writerSheet(0, sheetName).head(headClass);
            applySheetConfigurations(sheetBuilder);
            this.currentWriteSheet = sheetBuilder.build();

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
            cleanupResources();
            throw ExcelSecurityUtil.translateWriteException(t, "初始化流式差错隔离写入引擎失败");
        }
    }

    private OutputStream resolveTargetOutputStream() {
        if (providedOutputStream != null) {
            return providedOutputStream;
        }
        if (resolvedOutputStream == null) {
            OutputStream supplied = outputStreamSupplier.get();
            Assert.state(supplied != null, "outputStreamSupplier 返回的输出流不可为空");
            resolvedOutputStream = supplied;
        }
        return resolvedOutputStream;
    }

    private void openNextSheet() {
        currentSheetIndex++;
        currentSheetRowCount = 0L;
        String nextSheetName = SheetNameFormatter.sanitize(sheetNameFormatter.format(baseSheetName, currentSheetIndex));
        log.info("流式差错导出达到单表上限，自动开启新工作表 [{}] (序号: {})", nextSheetName, currentSheetIndex);

        ExcelWriterSheetBuilder sheetBuilder = FesodSheet.writerSheet(currentSheetIndex, nextSheetName).head(headClass);
        applySheetConfigurations(sheetBuilder);
        this.currentWriteSheet = sheetBuilder.build();

        this.excelWriter.write(Collections.emptyList(), currentWriteSheet);
    }

    private void applySheetConfigurations(ExcelWriterSheetBuilder sheetBuilder) {
        if ((this.watermarkText != null && !this.watermarkText.isBlank())
                || (this.protectionPassword != null && !this.protectionPassword.isBlank())) {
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

    private void capturePreviewError(ExcelErrorRow error) {
        if (maxPreviewErrors <= 0 || previewErrors.size() >= maxPreviewErrors || error == null) {
            return;
        }
        previewErrors.add(ExcelErrorRow.builder()
                .rowIndex(error.getRowIndex())
                .columnIndex(error.getColumnIndex())
                .columnName(error.getColumnName())
                .fieldName(error.getFieldName())
                .invalidValue(error.getInvalidValue())
                .message(error.getMessage())
                .rowData(null)
                .build());
    }

    private void cleanupResources() {
        if (tempPlainBuffer != null) {
            tempPlainBuffer.close();
            tempPlainBuffer = null;
        }
        if (ownsOutputStream && resolvedOutputStream != null) {
            try {
                resolvedOutputStream.close();
            } catch (Exception ex) {
                log.debug("关闭流式差错导出目标输出流时发生非致命异常: {}", ex.getMessage());
            } finally {
                resolvedOutputStream = null;
            }
        }
    }

    // ==================== 只读状态访问器 ====================

    /**
     * 获取累计提交的失败数据总行数（不受 {@link #maxWriteRows(long)} 写盘截断影响）
     */
    public long getTotalFailedRowCount() {
        return totalFailedRowCount;
    }

    /**
     * 获取实际已流式写出到 Excel 文件的失败行数
     */
    public long getWrittenRowCount() {
        return writtenRowCount;
    }

    /**
     * 判断是否真正写出了至少一行失败数据（或开启了空表头写出）
     */
    public boolean hasWrittenRows() {
        return writtenRowCount > 0L || (firstSheetInitialized && writeHeaderWhenEmpty);
    }

    /**
     * 判断写盘输出是否因超出 {@link #maxWriteRows(long)} 上限而被截断
     */
    public boolean isTruncated() {
        return truncated;
    }

    /**
     * 获取内存中保留的轻量错误预览样本列表（受 {@link #maxPreviewErrors(int)} 约束，且 {@code rowData} 均已剥离为 {@code null}）
     */
    public List<ExcelErrorRow> getPreviewErrors() {
        writeLock.lock();
        try {
            return Collections.unmodifiableList(new ArrayList<>(previewErrors));
        } finally {
            if (writeLock.isHeldByCurrentThread()) {
                writeLock.unlock();
            }
        }
    }

    /**
     * 获取当前正在写入的工作表序号（0-based）
     */
    public int getCurrentSheetIndex() {
        return currentSheetIndex;
    }

    // ==================== 内部批内分组归并辅助 ====================

    private record RowGroupKey(Integer rowIndex, Object identity) {
        static RowGroupKey byRowIndex(Integer rowIndex) {
            return new RowGroupKey(rowIndex, null);
        }

        static RowGroupKey byIdentity(Object bean) {
            return new RowGroupKey(null, new IdentityRef(bean));
        }
    }

    private static final class IdentityRef {
        private final Object target;

        private IdentityRef(Object target) {
            this.target = target;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof IdentityRef other && this.target == other.target;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(target);
        }
    }

    private static final class RowGroup<T> {
        private final Integer rowIndex;
        private final T rowBean;
        private final StringBuilder summaryBuilder = new StringBuilder();
        private final Map<Integer, String> byColIndex = new HashMap<>();
        private final Map<String, String> byFieldName = new HashMap<>();

        private RowGroup(Integer rowIndex, T rowBean) {
            this.rowIndex = rowIndex;
            this.rowBean = rowBean;
        }

        private void addError(ExcelErrorRow err) {
            String msg = (err.getMessage() != null) ? err.getMessage() : "校验失败";
            String colDesc = (err.getColumnName() != null) ? err.getColumnName() : err.getFieldName();
            String item = (colDesc != null && !colDesc.isBlank()) ? (colDesc + ": " + msg) : msg;
            if (!summaryBuilder.isEmpty()) {
                summaryBuilder.append("；");
            }
            summaryBuilder.append(item);
            if (err.getColumnIndex() != null) {
                byColIndex.merge(err.getColumnIndex(), msg, (oldVal, newVal) -> oldVal + "；" + newVal);
            }
            if (err.getFieldName() != null) {
                byFieldName.merge(err.getFieldName(), msg, (oldVal, newVal) -> oldVal + "；" + newVal);
            }
        }

        private FailSplitRowWriteHandler.RowErrorContext toContext() {
            return new FailSplitRowWriteHandler.RowErrorContext(
                    rowIndex,
                    summaryBuilder.toString(),
                    byColIndex,
                    byFieldName);
        }
    }
}
