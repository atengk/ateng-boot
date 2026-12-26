package io.github.atengk.boot.excel.util;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.FileUtil;
import io.github.atengk.boot.excel.exception.ExcelValidationException;
import io.github.atengk.boot.excel.metrics.ExcelMetricsRecorder;
import io.github.atengk.boot.excel.properties.ExcelSecurityProperties;
import org.apache.fesod.sheet.ExcelWriter;
import org.apache.poi.hssf.record.EOFRecord;
import org.apache.poi.hssf.record.FilePassRecord;
import org.apache.poi.hssf.record.crypto.Biff8EncryptionKey;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.util.ZipSecureFile;
import org.apache.poi.poifs.crypt.Decryptor;
import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.crypt.Encryptor;
import org.apache.poi.poifs.filesystem.DocumentInputStream;
import org.apache.poi.poifs.filesystem.FileMagic;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.util.RecordFormatException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;
import org.springframework.util.unit.DataSize;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * Excel 安全、公式注入防御、ZipBomb 防护与整工作簿 AES-256 加解密工具类
 * <p>
 * 1. 依据 OWASP 与 CWE-1236 规范，识别与对称转译/反转译潜在的 CSV/Excel 公式注入前缀（含 {@code \n}、前导空白+触发符与可选 {@code |} DDE）；
 * 2. 精确区分加密 OOXML（{@code .xlsx}）、加密 BIFF8（{@code .xls}）与未加密普通 {@code .xls}，杜绝误判拒读；
 * 3. 依托阈值双路径（默认 {@code <= 2MB} 堆内快路径，超出切受管磁盘临时文件并在 {@code finally} 确定性销毁）实现零 OOM 加解密；
 * 4. 统一纳管 Apache POI {@link ZipSecureFile} 压缩炸弹防线与上传文件大小 / Sheet 数量硬护栏。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-20
 */
public final class ExcelSecurityUtil {

    private static final Logger log = LoggerFactory.getLogger(ExcelSecurityUtil.class);

    private static final char SINGLE_QUOTE = '\'';
    private static final int DEFAULT_CRYPTO_TEMP_THRESHOLD_BYTES = 2 * 1024 * 1024;
    private static final int MAX_OLE2_PEEK_BYTES = 16 * 1024 * 1024;
    private static final int MAX_BIFF_HEADER_RECORDS_TO_SCAN = 64;
    private static final int COPY_BUFFER_SIZE = 8192;

    private static final ReentrantLock ZIP_GUARD_LOCK = new ReentrantLock();
    private static volatile boolean zipGuardDefaultsCaptured = false;
    private static double originalMinInflateRatio = ZipSecureFile.getMinInflateRatio();
    private static long originalMaxEntrySize = ZipSecureFile.getMaxEntrySize();
    private static long originalMaxTextSize = ZipSecureFile.getMaxTextSize();
    private static volatile ExcelSecurityProperties activeZipGuardOwner;

    private ExcelSecurityUtil() {
        // 工具类禁止实例化
    }

    // ==================== ZipBomb 与解包安全防线 ====================

    /**
     * 将安全配置中的 ZipBomb 防护参数应用至 Apache POI {@link ZipSecureFile} 全局防线
     *
     * @param security 安全配置属性（为 null 时忽略）
     */
    public static void applyZipBombGuard(ExcelSecurityProperties security) {
        if (security == null) {
            return;
        }
        ZIP_GUARD_LOCK.lock();
        try {
            if (!zipGuardDefaultsCaptured) {
                originalMinInflateRatio = ZipSecureFile.getMinInflateRatio();
                originalMaxEntrySize = ZipSecureFile.getMaxEntrySize();
                originalMaxTextSize = ZipSecureFile.getMaxTextSize();
                zipGuardDefaultsCaptured = true;
            }
            activeZipGuardOwner = security;
            if (!security.isZipBombGuardEnabled()) {
                restoreZipDefaultsLocked();
                return;
            }
            if (security.getMinInflateRatio() >= 0.0d && security.getMinInflateRatio() <= 1.0d) {
                ZipSecureFile.setMinInflateRatio(security.getMinInflateRatio());
            }
            if (security.getMaxEntrySize() != null && security.getMaxEntrySize().toBytes() > 0) {
                ZipSecureFile.setMaxEntrySize(security.getMaxEntrySize().toBytes());
            }
            if (security.getMaxTextSize() > 0) {
                ZipSecureFile.setMaxTextSize(security.getMaxTextSize());
            }
        } finally {
            if (ZIP_GUARD_LOCK.isHeldByCurrentThread()) {
                ZIP_GUARD_LOCK.unlock();
            }
        }
    }

    /**
     * 仅在当前 {@link ZipSecureFile} 参数仍归属指定安全配置实例时对称恢复 JVM 原始默认值
     *
     * @param expectedOwner 预期归属的安全配置对象
     */
    public static void restoreZipBombGuardDefaultsIfOwned(ExcelSecurityProperties expectedOwner) {
        if (expectedOwner == null) {
            return;
        }
        ZIP_GUARD_LOCK.lock();
        try {
            if (activeZipGuardOwner == expectedOwner && zipGuardDefaultsCaptured) {
                restoreZipDefaultsLocked();
                activeZipGuardOwner = null;
            }
        } finally {
            if (ZIP_GUARD_LOCK.isHeldByCurrentThread()) {
                ZIP_GUARD_LOCK.unlock();
            }
        }
    }

    /**
     * 无条件恢复 Apache POI {@link ZipSecureFile} 启动前原始默认值
     */
    public static void restoreZipBombGuardDefaults() {
        ZIP_GUARD_LOCK.lock();
        try {
            if (zipGuardDefaultsCaptured) {
                restoreZipDefaultsLocked();
                activeZipGuardOwner = null;
            }
        } finally {
            if (ZIP_GUARD_LOCK.isHeldByCurrentThread()) {
                ZIP_GUARD_LOCK.unlock();
            }
        }
    }

    private static void restoreZipDefaultsLocked() {
        ZipSecureFile.setMinInflateRatio(originalMinInflateRatio);
        ZipSecureFile.setMaxEntrySize(originalMaxEntrySize);
        ZipSecureFile.setMaxTextSize(originalMaxTextSize);
    }

    /**
     * 校验上传/读取文件字节体积是否超出安全配置上限（{@code maxUploadSize <= 0} 表示不限制）
     *
     * @param sizeBytes 文件字节数（小于 0 时跳过未知长度校验）
     */
    public static void validateUploadSize(long sizeBytes) {
        if (sizeBytes < 0) {
            return;
        }
        long maxBytes = resolveMaxUploadSizeBytes();
        if (maxBytes > 0 && sizeBytes > maxBytes) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("size_limit");
            throw new ExcelValidationException("Excel 文件大小 (" + FileUtil.formatSize(sizeBytes)
                    + ") 超出允许的最大安全限制 (" + FileUtil.formatSize(maxBytes) + ")");
        }
    }

    /**
     * 校验工作簿 Sheet 数量是否超出安全配置上限（{@code maxSheetCount <= 0} 表示不限制）
     *
     * @param sheetCount 实际 Sheet 数量
     */
    public static void validateSheetCount(int sheetCount) {
        ExcelSecurityProperties security = ExcelUtil.getSecurityProperties();
        int maxSheets = security != null ? security.getMaxSheetCount() : 100;
        if (maxSheets > 0 && sheetCount > maxSheets) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("sheet_limit");
            throw new ExcelValidationException("Excel 工作表数量 (" + sheetCount
                    + ") 超出允许的最大安全限制 (" + maxSheets + ")");
        }
    }

    /**
     * 判定异常链中是否包含 POI 压缩炸弹或解包体积越界特征（带环引用保护）
     *
     * @param throwable 捕获的异常
     * @return true 表示命中 ZipBomb / 超大解压条目防线
     */
    public static boolean isZipBombException(Throwable throwable) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth < 32 && visited.add(current)) {
            if (current instanceof RecordFormatException) {
                return true;
            }
            String msg = current.getMessage();
            if (msg != null) {
                String lower = msg.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("zip bomb")
                        || lower.contains("exceeds the max")
                        || lower.contains("text size")
                        || lower.contains("max entry size")
                        || lower.contains("inflate ratio")) {
                    return true;
                }
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }

    /**
     * 在模块边界统一转译读取阶段异常：精确识别压缩炸弹、保留前置校验/业务异常与因果链，严禁吞咽 {@link Error}
     *
     * @param throwable     捕获的异常
     * @param messagePrefix 兜底异常消息前缀
     * @return 转译后的运行时异常
     */
    public static RuntimeException translateReadException(Throwable throwable, String messagePrefix) {
        if (throwable instanceof Error err) {
            throw err;
        }
        if (throwable instanceof BusinessException be) {
            return be;
        }
        if (throwable instanceof IllegalArgumentException || throwable instanceof IllegalStateException) {
            return (RuntimeException) throwable;
        }
        if (isZipBombException(throwable)) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("zip_bomb");
            return new ExcelValidationException("检测到疑似 Excel 压缩炸弹或超大异常解压内容，已安全阻断: " + throwable.getMessage(), throwable);
        }
        return new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                messagePrefix + ": " + throwable.getMessage(), throwable);
    }

    // ==================== 受管明文临时文件加密缓冲 ====================

    /**
     * 受管明文缓冲会话（按 {@code crypto-temp-threshold} 阈值走堆内快路径或自动溢出受管临时文件，
     * 用于长生命周期写入器完成写出后再统一执行 AES-256 整工作簿加密，并在结束时确定性释放资源与销毁临时文件）
     */
    public static final class TempPlainBuffer implements Closeable {

        private final OutputStream finalTargetOut;
        private final String password;
        private final ThresholdSpillingOutputStream spillingOut;
        private boolean streamClosed = false;

        private TempPlainBuffer(OutputStream finalTargetOut, String password, ThresholdSpillingOutputStream spillingOut) {
            this.finalTargetOut = finalTargetOut;
            this.password = password;
            this.spillingOut = spillingOut;
        }

        /**
         * 获取底层写手应实际写入的目标输出流（小于阈值驻留堆内，超出阈值自动溢出至受管临时文件）
         */
        public OutputStream targetOutputStream() {
            return spillingOut;
        }

        /**
         * 闭合明文流并将缓冲数据使用 AES-256 算法加密写出至最终目标输出流
         */
        public void encryptToTarget() {
            closePlainStream();
            if (password == null || password.isBlank()) {
                return;
            }
            if (spillingOut.tempFile != null) {
                encryptWorkbook(spillingOut.tempFile, finalTargetOut, password);
            } else {
                try {
                    encryptBytes(spillingOut.toByteArray(), finalTargetOut, password);
                } catch (BusinessException be) {
                    throw be;
                } catch (Exception ex) {
                    throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                            "Excel 工作簿 AES-256 加密失败: " + ex.getMessage(), ex);
                }
            }
        }

        private void closePlainStream() {
            if (!streamClosed && spillingOut != null) {
                streamClosed = true;
                try {
                    spillingOut.close();
                } catch (IOException ex) {
                    throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                            "关闭 Excel 明文加密缓冲流失败: " + ex.getMessage(), ex);
                }
            }
        }

        @Override
        public void close() {
            if (!streamClosed && spillingOut != null) {
                streamClosed = true;
                try {
                    spillingOut.close();
                } catch (Exception ex) {
                    log.debug("清理关闭 Excel 明文加密缓冲流时发生非致命异常: {}", ex.getMessage());
                }
            }
            if (spillingOut != null) {
                spillingOut.cleanupOnFailure();
            }
        }
    }

    /**
     * 创建受管明文加密缓冲会话（不超过 {@code crypto-temp-threshold} 走内存快路径，超出自动溢出受管临时文件）
     *
     * @param finalTargetOut 加密后的最终输出流（不可为空）
     * @param password       访问密码（不可为空白）
     * @param tempPrefix     溢出临时文件名前缀
     * @return 受管明文缓冲会话（必须配合 try-finally 调用 {@link TempPlainBuffer#close()}）
     */
    public static TempPlainBuffer openTempPlainBuffer(OutputStream finalTargetOut, String password, String tempPrefix) {
        Assert.notNull(finalTargetOut, "finalTargetOut 目标输出流不可为空");
        Assert.hasText(password, "工作簿加密密码不可为空");
        String prefix = (tempPrefix != null && !tempPrefix.isBlank()) ? tempPrefix : "ateng-excel-plain-";
        ThresholdSpillingOutputStream spillingOut = new ThresholdSpillingOutputStream(resolveCryptoTempThresholdBytes(), prefix);
        return new TempPlainBuffer(finalTargetOut, password, spillingOut);
    }

    /**
     * 对输入流套用配置的 {@code max-upload-size} 上传体量防卫包装（适用于 CSV 及未走解密流的读取入口）
     *
     * @param inputStream 原始输入流
     * @return 启用体量上限时返回受限包装流，关闭上限（{@code <= 0}）时原样返回
     */
    public static InputStream wrapUploadSizeLimit(InputStream inputStream) {
        Assert.notNull(inputStream, "inputStream 不可为空");
        long maxBytes = resolveMaxUploadSizeBytes();
        return maxBytes > 0L ? new SizeBoundedInputStream(inputStream, maxBytes) : inputStream;
    }

    /**
     * 统一执行“无密码直写或受管临时文件缓冲后 AES-256 加密”的一站式包装逻辑
     *
     * @param targetOut  最终输出流（不可为空）
     * @param password   可选加密密码（为空或 null 时直接明文写至 targetOut）
     * @param tempPrefix 临时文件前缀
     * @param writer     实际写手逻辑（接收应写入的目标输出流）
     */
    public static void writeWithOptionalEncryption(OutputStream targetOut,
                                                   String password,
                                                   String tempPrefix,
                                                   Consumer<OutputStream> writer) {
        Assert.notNull(targetOut, "targetOut 目标输出流不可为空");
        Assert.notNull(writer, "writer 写出回调不可为空");
        if (password == null || password.isBlank()) {
            writer.accept(targetOut);
            return;
        }
        try (TempPlainBuffer buffer = openTempPlainBuffer(targetOut, password, tempPrefix)) {
            writer.accept(buffer.targetOutputStream());
            buffer.encryptToTarget();
        }
    }

    /**
     * 统一收尾 Fesod {@link ExcelWriter} 并在需要时完成受管临时文件的 AES-256 加密输出
     *
     * @param excelWriter     底层写入器（可为 null）
     * @param tempPlainBuffer 受管明文临时缓冲（可为 null）
     * @param hasWriteFailure 前置写入过程是否已发生异常
     * @param failureMessage  刷盘/加密失败时的上下文异常消息前缀
     */
    public static void finishWriterWithOptionalEncryption(ExcelWriter excelWriter,
                                                          TempPlainBuffer tempPlainBuffer,
                                                          boolean hasWriteFailure,
                                                          String failureMessage) {
        try {
            if (!hasWriteFailure) {
                if (excelWriter != null) {
                    excelWriter.finish();
                }
                if (tempPlainBuffer != null) {
                    tempPlainBuffer.encryptToTarget();
                }
            } else if (excelWriter != null) {
                try {
                    excelWriter.finish();
                } catch (Exception ex) {
                    log.debug("异常回滚阶段收尾 ExcelWriter 发生非致命异常: {}", ex.getMessage());
                }
            }
        } catch (BusinessException be) {
            throw be;
        } catch (RuntimeException ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    failureMessage + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * 在模块边界统一转译写入阶段抛出的底层驱动异常，100% 保留原始 {@code cause} 链与前置断言异常语义
     *
     * @param throwable     捕获的异常
     * @param messagePrefix 转译后的错误消息前缀
     * @return 待抛出的运行时异常
     */
    public static RuntimeException translateWriteException(Throwable throwable, String messagePrefix) {
        if (throwable instanceof Error err) {
            throw err;
        }
        if (throwable instanceof BusinessException be) {
            return be;
        }
        if (throwable instanceof IllegalArgumentException || throwable instanceof IllegalStateException) {
            return (RuntimeException) throwable;
        }
        return new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                messagePrefix + ": " + throwable.getMessage(), throwable);
    }

    // ==================== 公式注入防御 (CWE-1236) ====================

    /**
     * 检查字符串是否以潜在的公式注入特殊字符开头（默认口径，不含管道符 {@code |}）
     * <p>
     * 覆盖范围：{@code =}, {@code +}, {@code -}, {@code @}, {@code \t} (0x09), {@code \r} (0x0D), {@code \n} (0x0A)，
     * 以及任意前导空白字符（空格 / NBSP / 全角空格）后紧跟上述触发字符的变体（如 {@code " =CMD|..."}）。
     * </p>
     *
     * @param value 待检查字符串
     * @return true 表示存在潜在公式或 DDE 触发前缀
     */
    public static boolean isFormulaLeading(String value) {
        return isFormulaLeading(value, false);
    }

    /**
     * 检查字符串是否以潜在的公式注入特殊字符开头（支持可选纳管管道符 {@code |} DDE 触发符）
     *
     * @param value       待检查字符串
     * @param includePipe 是否将 {@code |} 视为公式/DDE 触发字符
     * @return true 表示存在潜在公式或 DDE 触发前缀
     */
    public static boolean isFormulaLeading(String value, boolean includePipe) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        char first = value.charAt(0);
        if (isDirectFormulaTrigger(first, includePipe)) {
            return true;
        }
        // 防御以普通空白/不间断空格前置掩盖的公式注入（如 " =CMD|..."、"\u00A0+1"）
        if (isIgnorableLeadingSpace(first)) {
            for (int i = 1; i < value.length(); i++) {
                char c = value.charAt(i);
                if (isIgnorableLeadingSpace(c)) {
                    continue;
                }
                return isDirectFormulaTrigger(c, includePipe);
            }
        }
        return false;
    }

    private static boolean isDirectFormulaTrigger(char c, boolean includePipe) {
        return c == '=' || c == '+' || c == '-' || c == '@'
                || c == '\t' || c == '\r' || c == '\n'
                || (includePipe && c == '|');
    }

    private static boolean isIgnorableLeadingSpace(char c) {
        return c == ' ' || c == '\u00A0' || c == '\u3000' || c == '\u2007' || c == '\u202F';
    }

    /**
     * 检查字符串是否已具备单引号保护前缀
     *
     * @param value 待检查字符串
     * @return true 表示以单引号开头且后接潜在公式字符
     */
    public static boolean isAlreadyEscaped(String value) {
        return isAlreadyEscaped(value, false);
    }

    /**
     * 检查字符串是否已具备单引号保护前缀（支持可选 {@code |} DDE 口径）
     *
     * @param value       待检查字符串
     * @param includePipe 是否包含管道符 {@code |}
     * @return true 表示以单引号开头且后接潜在公式字符
     */
    public static boolean isAlreadyEscaped(String value, boolean includePipe) {
        if (value == null || value.length() < 2) {
            return false;
        }
        return value.charAt(0) == SINGLE_QUOTE && isFormulaLeading(value.substring(1), includePipe);
    }

    /**
     * 对潜在公式注入字符串执行安全转译（前置单引号，保持幂等防二次转译）
     *
     * @param value 原始字符串
     * @return 转译后的安全文本（非公式字符或已转译文本原样返回）
     */
    public static String escapeFormulaLeading(String value) {
        return escapeFormulaLeading(value, false);
    }

    /**
     * 对潜在公式注入字符串执行安全转译（支持可选 {@code |} DDE 口径，保持幂等防二次转译）
     *
     * @param value       原始字符串
     * @param includePipe 是否将管道符 {@code |} 纳入防护
     * @return 转译后的安全文本
     */
    public static String escapeFormulaLeading(String value, boolean includePipe) {
        if (value == null || value.isEmpty()) {
            return value;
        }
        if (isFormulaLeading(value, includePipe) && !isAlreadyEscaped(value, includePipe)) {
            return SINGLE_QUOTE + value;
        }
        return value;
    }

    /**
     * 对转译保护的字符串执行反向还原（脱去保护单引号）
     *
     * @param value 单元格读取文本
     * @return 还原后的真实明文字符串
     */
    public static String unescapeFormulaLeading(String value) {
        return unescapeFormulaLeading(value, false);
    }

    /**
     * 对转译保护的字符串执行反向还原（支持可选 {@code |} DDE 口径）
     *
     * @param value       单元格读取文本
     * @param includePipe 是否包含管道符 {@code |}
     * @return 还原后的真实明文字符串
     */
    public static String unescapeFormulaLeading(String value, boolean includePipe) {
        if (isAlreadyEscaped(value, includePipe)) {
            return value.substring(1);
        }
        return value;
    }

    // ==================== 整工作簿加密探测与 AES-256 / BIFF8 加解密 ====================

    /**
     * 判断输入流是否为加密的 Excel 工作簿（精确区分加密 {@code .xlsx}、加密 {@code .xls} 与未加密普通 {@code .xls}）
     * <p>
     * 注意：入参流必须支持 {@code mark()/reset()}（例如 {@link BufferedInputStream} 或 {@link ByteArrayInputStream}），
     * 探测结束后会自动 {@code reset()} 恢复读取位置。对于超过 16MB 的超大 OLE2 流请改用 {@link #isEncryptedWorkbook(Path)}。
     * </p>
     *
     * @param in 支持 mark/reset 的输入流（为 null 时直接返回 false）
     * @return true 表示为已加密的工作簿；普通未加密 {@code .xls} / {@code .xlsx} / CSV 返回 false
     */
    public static boolean isEncryptedWorkbook(InputStream in) {
        if (in == null) {
            return false;
        }
        Assert.isTrue(in.markSupported(), "InputStream 必须支持 mark/reset (可通过 new BufferedInputStream(in) 包装)，以防止探测魔数消耗流数据损坏原始流");
        try {
            if (FileMagic.valueOf(in) != FileMagic.OLE2) {
                return false;
            }
            in.mark(MAX_OLE2_PEEK_BYTES);
            try {
                try (POIFSFileSystem fs = new POIFSFileSystem(new NonClosingInputStream(in))) {
                    return inspectPoifsEncryption(fs) != EncryptionKind.NONE;
                }
            } finally {
                in.reset();
            }
        } catch (IOException ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "嗅探 Excel 文件格式失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 零拷贝探测磁盘文件是否为加密的 Excel 工作簿（推荐用于大文件）
     *
     * @param file Excel 文件路径（为 null 或不存在时返回 false）
     * @return true 表示为已加密工作簿
     */
    public static boolean isEncryptedWorkbook(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return false;
        }
        try (InputStream headIn = new BufferedInputStream(Files.newInputStream(file), 64)) {
            if (FileMagic.valueOf(headIn) != FileMagic.OLE2) {
                return false;
            }
        } catch (IOException ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "嗅探 Excel 文件魔数失败: " + ex.getMessage(), ex);
        }
        try (POIFSFileSystem fs = new POIFSFileSystem(file.toFile(), true)) {
            return inspectPoifsEncryption(fs) != EncryptionKind.NONE;
        } catch (IOException ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "探测 Excel OLE2 容器加密标记失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 使用 POI 原生 Agile Encryption (AES-256 + SHA-512) 对明文 Excel 流进行整工作簿强加密
     * <p>
     * 采用阈值双路径策略：不超过 {@code crypto-temp-threshold}（默认 2MB）的小文件走堆内快路径，
     * 超过阈值时自动切换受管磁盘临时文件缓冲，并在 {@code finally} 块确定性物理销毁。
     * </p>
     *
     * @param in       明文 Excel 输入流（不可为空）
     * @param out      加密后的目标输出流（不可为空）
     * @param password 访问密码（不可为空）
     */
    public static void encryptWorkbook(InputStream in, OutputStream out, String password) {
        Assert.notNull(in, "InputStream 明文输入流不可为空");
        Assert.notNull(out, "OutputStream 目标输出流不可为空");
        Assert.hasText(password, "工作簿加密密码不可为空");

        SpooledData spooled = null;
        try {
            spooled = spoolWithThreshold(in, resolveCryptoTempThresholdBytes(), -1L, "ateng-excel-enc-plain-");
            if (spooled.tempFile != null) {
                encryptWorkbook(spooled.tempFile, out, password);
            } else {
                encryptBytes(spooled.memoryBytes, out, password);
            }
        } catch (BusinessException be) {
            throw be;
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Excel 工作簿 AES-256 加密失败: " + ex.getMessage(), ex);
        } finally {
            if (spooled != null) {
                spooled.cleanup();
            }
        }
    }

    /**
     * 使用 POI 原生 Agile Encryption (AES-256 + SHA-512) 对指定明文文件进行整工作簿强加密
     *
     * @param plainFile 明文 Excel 文件路径（不可为空且必须存在）
     * @param out       加密后的目标输出流（不可为空）
     * @param password  访问密码（不可为空）
     */
    public static void encryptWorkbook(Path plainFile, OutputStream out, String password) {
        Assert.notNull(plainFile, "plainFile 明文文件路径不可为空");
        Assert.isTrue(Files.isRegularFile(plainFile), "plainFile 必须为合法文件");
        Assert.notNull(out, "OutputStream 目标输出流不可为空");
        Assert.hasText(password, "工作簿加密密码不可为空");

        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            EncryptionInfo info = new EncryptionInfo(EncryptionMode.agile);
            Encryptor encryptor = info.getEncryptor();
            encryptor.confirmPassword(password);
            try (InputStream fis = Files.newInputStream(plainFile);
                 OutputStream encOut = encryptor.getDataStream(fs)) {
                fis.transferTo(encOut);
            }
            fs.writeFilesystem(out);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Excel 工作簿 AES-256 加密失败: " + ex.getMessage(), ex);
        }
    }

    private static void encryptBytes(byte[] plainBytes, OutputStream out, String password) throws Exception {
        try (POIFSFileSystem fs = new POIFSFileSystem()) {
            EncryptionInfo info = new EncryptionInfo(EncryptionMode.agile);
            Encryptor encryptor = info.getEncryptor();
            encryptor.confirmPassword(password);
            try (OutputStream encOut = encryptor.getDataStream(fs)) {
                encOut.write(plainBytes);
            }
            fs.writeFilesystem(out);
        }
    }

    /**
     * 解密受密码保护的 Excel 工作簿（同时支持加密 {@code .xlsx} 与加密 {@code .xls}）并输出明文流
     *
     * @param in       加密 Excel 输入流（不可为空）
     * @param out      明文输出流（不可为空）
     * @param password 工作簿解密密码（不可为空）
     */
    public static void decryptWorkbook(InputStream in, OutputStream out, String password) {
        Assert.notNull(in, "InputStream 输入流不可为空");
        Assert.notNull(out, "OutputStream 输出流不可为空");
        if (password == null || password.isBlank()) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("encrypted");
            throw new ExcelValidationException("Excel 工作簿已加密，必须提供访问密码以完成解密");
        }

        try (POIFSFileSystem fs = new POIFSFileSystem(in)) {
            decryptPoifs(fs, out, password);
        } catch (ExcelValidationException eve) {
            throw eve;
        } catch (GeneralSecurityException gse) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("encrypted");
            throw new ExcelValidationException("Excel 工作簿访问密码错误，解密失败: " + gse.getMessage(), gse);
        } catch (Exception ex) {
            throw new ExcelValidationException("Excel 工作簿解密失败: " + ex.getMessage(), ex);
        }
    }

    private static void decryptPoifs(POIFSFileSystem fs, OutputStream out, String password) throws Exception {
        EncryptionKind kind = inspectPoifsEncryption(fs);
        if (kind == EncryptionKind.OOXML) {
            EncryptionInfo info = new EncryptionInfo(fs);
            Decryptor decryptor = Decryptor.getInstance(info);
            if (!decryptor.verifyPassword(password)) {
                ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("encrypted");
                throw new ExcelValidationException("Excel 工作簿访问密码错误，解密失败",
                        new SecurityException("Workbook password verification failed"));
            }
            try (InputStream decryptedStream = decryptor.getDataStream(fs)) {
                decryptedStream.transferTo(out);
            }
            return;
        }
        if (kind == EncryptionKind.BIFF8_XLS) {
            Biff8EncryptionKey.setCurrentUserPassword(password);
            try (HSSFWorkbook workbook = new HSSFWorkbook(fs)) {
                workbook.unwriteProtectWorkbook();
                // 写出前清空线程密码，确保输出为标准未加密明文 .xls
                Biff8EncryptionKey.setCurrentUserPassword(null);
                workbook.write(out);
            } catch (org.apache.poi.EncryptedDocumentException ede) {
                ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("encrypted");
                throw new ExcelValidationException("Excel (.xls) 工作簿访问密码错误，解密失败: " + ede.getMessage(), ede);
            } finally {
                Biff8EncryptionKey.setCurrentUserPassword(null);
            }
            return;
        }
        throw new ExcelValidationException("非加密工作簿格式，无法执行解密");
    }

    /**
     * 将加密的 Excel 输入流解密并写入受管临时文件
     *
     * @param in       加密的 Excel 输入流
     * @param password 工作簿解密密码
     * @return 存储解密明文的临时文件路径
     */
    public static Path decryptWorkbookToTempFile(InputStream in, String password) {
        Path tempFile = null;
        try {
            tempFile = ExcelUtil.createTempFile("ateng-excel-dec-", ".tmp");
            try (OutputStream fos = Files.newOutputStream(tempFile)) {
                decryptWorkbook(in, fos, password);
                return tempFile;
            } catch (Exception ex) {
                deleteQuietly(tempFile);
                throw ex;
            }
        } catch (ExcelValidationException eve) {
            throw eve;
        } catch (Exception ex) {
            throw new ExcelValidationException("创建解密临时文件失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 透明嗅探并解密 Excel 输入流（同时兼容未加密 {@code .xls}、加密 {@code .xls}、未加密 {@code .xlsx}、加密 {@code .xlsx} 与上传大小护栏）
     * <p>
     * 采用阈值双路径策略（默认 {@code <= 2MB} 走堆内快路径，超出切受管磁盘临时文件），所有临时文件均注册至
     * {@code cleanupRegistrar}，保障流关闭时确定性物理销毁。
     * </p>
     *
     * @param in               原始输入流
     * @param password         解密密码（可为 null）
     * @param cleanupRegistrar 受管清理资源注册回调
     * @return 可供后续直接解析的明文输入流
     */
    public static InputStream decryptIfEncrypted(InputStream in, String password, Consumer<AutoCloseable> cleanupRegistrar) {
        Assert.notNull(in, "InputStream 输入流不可为空");
        Assert.notNull(cleanupRegistrar, "cleanupRegistrar 受管清理资源注册回调不可为空");

        long maxUploadBytes = resolveMaxUploadSizeBytes();
        InputStream guarded = maxUploadBytes > 0 ? new SizeBoundedInputStream(in, maxUploadBytes) : in;
        InputStream markable = guarded.markSupported() ? guarded : new BufferedInputStream(guarded);

        FileMagic magic;
        try {
            magic = FileMagic.valueOf(markable);
        } catch (IOException ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "嗅探 Excel 文件魔数失败: " + ex.getMessage(), ex);
        }

        // 1. 非 OLE2 格式（如明文 .xlsx / CSV）：直接放行受大小限制的输入流，零额外缓冲开销
        if (magic != FileMagic.OLE2) {
            return markable;
        }

        // 2. OLE2 容器：按阈值落盘/内存缓冲后精确检测加密类型（避免消费丢流并准确放行普通未加密 .xls）
        int threshold = resolveCryptoTempThresholdBytes();
        SpooledData spooled;
        try {
            spooled = spoolWithThreshold(markable, threshold, maxUploadBytes, "ateng-excel-ole2-");
        } catch (ExcelValidationException eve) {
            throw eve;
        } catch (IOException ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "读取 Excel OLE2 容器失败: " + ex.getMessage(), ex);
        }

        boolean transferOwnershipToCleanup = false;
        try {
            EncryptionKind kind;
            try (POIFSFileSystem fs = openPoifs(spooled)) {
                kind = inspectPoifsEncryption(fs);
                if (kind == EncryptionKind.NONE) {
                    // 普通未加密 .xls 文件：直接返回完整流并托管临时文件清理
                    InputStream plainXls = openSpooledInputStream(spooled, cleanupRegistrar);
                    transferOwnershipToCleanup = true;
                    return plainXls;
                }
                if (password == null || password.isBlank()) {
                    ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("encrypted");
                    throw new ExcelValidationException("Excel 工作簿已加密，必须提供访问密码以完成解密");
                }
                return decryptPoifsWithThreshold(fs, password, threshold, cleanupRegistrar);
            }
        } catch (ExcelValidationException eve) {
            throw eve;
        } catch (GeneralSecurityException gse) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("encrypted");
            throw new ExcelValidationException("Excel 工作簿访问密码错误，解密失败: " + gse.getMessage(), gse);
        } catch (Exception ex) {
            throw new ExcelValidationException("Excel 工作簿解密失败: " + ex.getMessage(), ex);
        } finally {
            if (!transferOwnershipToCleanup) {
                spooled.cleanup();
            }
        }
    }

    private static InputStream decryptPoifsWithThreshold(POIFSFileSystem fs,
                                                         String password,
                                                         int threshold,
                                                         Consumer<AutoCloseable> cleanupRegistrar) throws Exception {
        // 小文件优先内存快路径；写出量超过阈值时自动平滑溢写至受管临时文件
        ThresholdSpillingOutputStream spillOut = new ThresholdSpillingOutputStream(threshold, "ateng-excel-dec-");
        try {
            decryptPoifs(fs, spillOut, password);
            spillOut.close();
            if (spillOut.tempFile != null) {
                Path decFile = spillOut.tempFile;
                InputStream decIs = Files.newInputStream(decFile);
                cleanupRegistrar.accept(() -> {
                    try {
                        decIs.close();
                    } finally {
                        deleteQuietly(decFile);
                    }
                });
                return decIs;
            }
            InputStream memIs = new CloseableByteArrayInputStream(spillOut.toByteArray());
            cleanupRegistrar.accept(memIs);
            return memIs;
        } catch (Exception ex) {
            spillOut.cleanupOnFailure();
            throw ex;
        }
    }

    private static POIFSFileSystem openPoifs(SpooledData spooled) throws IOException {
        if (spooled.tempFile != null) {
            return new POIFSFileSystem(spooled.tempFile.toFile(), true);
        }
        return new POIFSFileSystem(new ByteArrayInputStream(spooled.memoryBytes));
    }

    private static InputStream openSpooledInputStream(SpooledData spooled, Consumer<AutoCloseable> cleanupRegistrar) throws IOException {
        if (spooled.tempFile != null) {
            Path file = spooled.tempFile;
            InputStream fis = Files.newInputStream(file);
            cleanupRegistrar.accept(() -> {
                try {
                    fis.close();
                } finally {
                    deleteQuietly(file);
                }
            });
            return fis;
        }
        InputStream memIs = new CloseableByteArrayInputStream(spooled.memoryBytes);
        cleanupRegistrar.accept(memIs);
        return memIs;
    }

    /**
     * 确定性可关闭的内存字节输入流（用于小文件堆内加解密快路径，确保 cleanup 钩子触发后再次读取抛出标准 IOException）
     */
    private static final class CloseableByteArrayInputStream extends FilterInputStream {
        private volatile boolean closed = false;

        private CloseableByteArrayInputStream(byte[] buf) {
            super(new ByteArrayInputStream(buf));
        }

        @Override
        public int read() throws IOException {
            ensureOpen();
            return super.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            ensureOpen();
            return super.read(b, off, len);
        }

        @Override
        public void close() throws IOException {
            this.closed = true;
            super.close();
        }

        private void ensureOpen() throws IOException {
            if (closed) {
                throw new IOException("解密输入流已关闭");
            }
        }
    }

    private static EncryptionKind inspectPoifsEncryption(POIFSFileSystem fs) {
        if (fs == null || fs.getRoot() == null) {
            return EncryptionKind.NONE;
        }
        if (fs.getRoot().hasEntry(EncryptionInfo.ENCRYPTION_INFO_ENTRY)
                || fs.getRoot().hasEntry(Decryptor.DEFAULT_POIFS_ENTRY)) {
            return EncryptionKind.OOXML;
        }
        String workbookEntry = null;
        if (fs.getRoot().hasEntry("Workbook")) {
            workbookEntry = "Workbook";
        } else if (fs.getRoot().hasEntry("Book")) {
            workbookEntry = "Book";
        }
        if (workbookEntry != null) {
            try (DocumentInputStream dis = fs.createDocumentInputStream(workbookEntry)) {
                if (hasBiff8FilePassRecord(dis)) {
                    return EncryptionKind.BIFF8_XLS;
                }
            } catch (Exception ex) {
                log.debug("探测 BIFF8 Workbook FilePassRecord 异常，按非加密处理: {}", ex.getMessage());
            }
        }
        return EncryptionKind.NONE;
    }

    private static boolean hasBiff8FilePassRecord(DocumentInputStream dis) throws IOException {
        byte[] header = new byte[4];
        for (int i = 0; i < MAX_BIFF_HEADER_RECORDS_TO_SCAN; i++) {
            int read = readFully(dis, header);
            if (read < 4) {
                return false;
            }
            int sid = (header[0] & 0xFF) | ((header[1] & 0xFF) << 8);
            int len = (header[2] & 0xFF) | ((header[3] & 0xFF) << 8);
            if (sid == FilePassRecord.sid) {
                return true;
            }
            if (sid == EOFRecord.sid) {
                return false;
            }
            if (len > 0) {
                skipFully(dis, len);
            }
        }
        return false;
    }

    private static int readFully(InputStream in, byte[] buf) throws IOException {
        int total = 0;
        while (total < buf.length) {
            int n = in.read(buf, total, buf.length - total);
            if (n < 0) {
                break;
            }
            total += n;
        }
        return total;
    }

    private static void skipFully(InputStream in, long bytes) throws IOException {
        long remaining = bytes;
        byte[] discard = new byte[Math.min(COPY_BUFFER_SIZE, (int) Math.min(remaining, COPY_BUFFER_SIZE))];
        while (remaining > 0) {
            int toRead = (int) Math.min(discard.length, remaining);
            int n = in.read(discard, 0, toRead);
            if (n < 0) {
                return;
            }
            remaining -= n;
        }
    }

    private static int resolveCryptoTempThresholdBytes() {
        ExcelSecurityProperties security = ExcelUtil.getSecurityProperties();
        DataSize threshold = security != null ? security.getCryptoTempThreshold() : null;
        if (threshold == null || threshold.toBytes() <= 0) {
            return DEFAULT_CRYPTO_TEMP_THRESHOLD_BYTES;
        }
        return (int) Math.min(Integer.MAX_VALUE, threshold.toBytes());
    }

    private static long resolveMaxUploadSizeBytes() {
        ExcelSecurityProperties security = ExcelUtil.getSecurityProperties();
        DataSize maxUpload = security != null ? security.getMaxUploadSize() : null;
        return maxUpload != null ? maxUpload.toBytes() : 0L;
    }

    private static SpooledData spoolWithThreshold(InputStream in,
                                                  int thresholdBytes,
                                                  long maxBytes,
                                                  String tempPrefix) throws IOException {
        ThresholdSpillingOutputStream out = new ThresholdSpillingOutputStream(thresholdBytes, tempPrefix);
        byte[] buffer = new byte[COPY_BUFFER_SIZE];
        long total = 0L;
        try {
            int n;
            while ((n = in.read(buffer)) != -1) {
                total += n;
                if (maxBytes > 0 && total > maxBytes) {
                    ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("size_limit");
                    throw new ExcelValidationException("Excel 文件大小超出允许的最大安全限制 (" + FileUtil.formatSize(maxBytes) + ")");
                }
                out.write(buffer, 0, n);
            }
            out.close();
            if (out.tempFile != null) {
                return new SpooledData(null, out.tempFile);
            }
            return new SpooledData(out.toByteArray(), null);
        } catch (IOException | RuntimeException ex) {
            out.cleanupOnFailure();
            throw ex;
        }
    }

    private static void deleteQuietly(Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (Exception ignored) {
            }
        }
    }

    private enum EncryptionKind {
        NONE,
        OOXML,
        BIFF8_XLS
    }

    private record SpooledData(byte[] memoryBytes, Path tempFile) {
        void cleanup() {
            deleteQuietly(tempFile);
        }
    }

    private static final class NonClosingInputStream extends FilterInputStream {
        private NonClosingInputStream(InputStream in) {
            super(in);
        }

        @Override
        public void close() {
            // 不关闭底层调用方传入的输入流
        }
    }

    private static final class SizeBoundedInputStream extends FilterInputStream {
        private final long maxBytes;
        private long readBytes = 0L;

        private SizeBoundedInputStream(InputStream in, long maxBytes) {
            super(in);
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) {
                incrementAndCheck(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                incrementAndCheck(n);
            }
            return n;
        }

        private void incrementAndCheck(int delta) {
            readBytes += delta;
            if (readBytes > maxBytes) {
                ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("size_limit");
                throw new ExcelValidationException("Excel 文件大小超出允许的最大安全限制 (" + FileUtil.formatSize(maxBytes) + ")");
            }
        }
    }

    private static final class ThresholdSpillingOutputStream extends OutputStream {
        private final int threshold;
        private final String tempPrefix;
        private ByteArrayOutputStream memoryOut = new ByteArrayOutputStream(8192);
        private OutputStream fileOut;
        private Path tempFile;
        private long written = 0L;

        private ThresholdSpillingOutputStream(int threshold, String tempPrefix) {
            this.threshold = Math.max(1024, threshold);
            this.tempPrefix = tempPrefix;
        }

        @Override
        public void write(int b) throws IOException {
            ensureCapacity(1);
            if (fileOut != null) {
                fileOut.write(b);
            } else {
                memoryOut.write(b);
            }
            written++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            ensureCapacity(len);
            if (fileOut != null) {
                fileOut.write(b, off, len);
            } else {
                memoryOut.write(b, off, len);
            }
            written += len;
        }

        private void ensureCapacity(int incoming) throws IOException {
            if (fileOut == null && written + incoming > threshold) {
                tempFile = ExcelUtil.createTempFile(tempPrefix, ".tmp");
                fileOut = Files.newOutputStream(tempFile);
                memoryOut.writeTo(fileOut);
                memoryOut = null;
            }
        }

        byte[] toByteArray() {
            return memoryOut != null ? memoryOut.toByteArray() : new byte[0];
        }

        @Override
        public void close() throws IOException {
            if (fileOut != null) {
                fileOut.close();
            }
        }

        void cleanupOnFailure() {
            if (fileOut != null) {
                try {
                    fileOut.close();
                } catch (Exception ignored) {
                }
            }
            deleteQuietly(tempFile);
        }
    }

    // ==================== 受管路径防穿越统一校验 ====================

    /**
     * 判断原始路径字符串中是否显式包含父级目录穿越片段（{@code ..}）
     *
     * @param rawPath 原始路径字符串
     * @return true 表示存在 {@code ..} 路径片段
     */
    public static boolean hasTraversalSegment(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return false;
        }
        String normalizedSep = rawPath.replace('\\', '/');
        for (String segment : normalizedSep.split("/+")) {
            if ("..".equals(segment.trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 将输入路径清洗归一化并校验其严格限定在受管基准目录之内（防御 Path Traversal）
     * <p>
     * 统一拦截空字符 {@code \0}、任何 {@code ..} 路径段、POSIX 前导 {@code /} 越界路径以及跨盘符/目录外绝对路径，
     * 校验失败时立即抛出 {@link ExcelValidationException}。
     * </p>
     *
     * @param baseDir 基准根目录
     * @param rawPath 待解析的相对或绝对路径
     * @return 归一化且确认落在 {@code baseDir} 之内的安全路径
     * @throws ExcelValidationException 路径为空、包含穿越片段或超出基准目录边界时抛出
     */
    public static Path resolveContainedPath(Path baseDir, String rawPath) {
        if (baseDir == null) {
            throw new ExcelValidationException("基准存储目录不能为空");
        }
        if (rawPath == null || rawPath.isBlank()) {
            throw new ExcelValidationException("文件路径不能为空");
        }
        if (rawPath.contains("\0") || hasTraversalSegment(rawPath)) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("path_traversal");
            throw new ExcelValidationException("检测到高危路径穿越参数: " + rawPath);
        }

        Path normalizedBase = baseDir.toAbsolutePath().normalize();
        String cleaned;
        try {
            cleaned = FileUtil.cleanPath(rawPath);
        } catch (IllegalArgumentException ex) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("path_traversal");
            throw new ExcelValidationException("非法路径参数: " + rawPath, ex);
        }
        if (cleaned.isEmpty()) {
            throw new ExcelValidationException("文件路径不能为空");
        }

        // 统一拦截 POSIX 前导 '/' 与原生绝对路径越界，避免 Windows 下将 '/etc/passwd' 降级为相对子路径
        if (cleaned.startsWith("/") || Paths.get(cleaned).isAbsolute()) {
            Path resolved = Paths.get(cleaned).toAbsolutePath().normalize();
            if (!resolved.startsWith(normalizedBase)) {
                ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("path_traversal");
                throw new ExcelValidationException("检测到路径越界访问，超出允许根目录: " + rawPath);
            }
            return resolved;
        }

        try {
            Path resolved = FileUtil.resolveSafePath(normalizedBase, cleaned);
            if (!resolved.normalize().startsWith(normalizedBase)) {
                ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("path_traversal");
                throw new ExcelValidationException("检测到路径逃逸风险: " + rawPath);
            }
            return resolved;
        } catch (IllegalArgumentException ex) {
            ExcelMetricsRecorder.Holder.get().recordSecurityBlocked("path_traversal");
            throw new ExcelValidationException("检测到路径逃逸风险: " + rawPath, ex);
        }
    }
}
