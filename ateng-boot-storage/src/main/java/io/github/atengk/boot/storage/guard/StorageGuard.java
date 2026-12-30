package io.github.atengk.boot.storage.guard;

import io.github.atengk.boot.core.util.FileUtil;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import io.github.atengk.boot.storage.metrics.StorageMetricsRecorder;
import io.github.atengk.boot.storage.properties.StorageGuardProperties;
import io.github.atengk.boot.storage.util.StorageSecurityUtil;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.util.unit.DataSize;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 存储安全防卫与文件魔数嗅探器
 * <p>
 * 提供全链路文件上传安全治理：
 * </p>
 * <ul>
 *     <li>扩展名黑名单一票否决（含 Webshell/可执行高危后缀）与白名单校验；</li>
 *     <li>全链路体积配额防卫（含未知流长运行时实时计数流熔断，杜绝 {@code size <= 0} 绕过）；</li>
 *     <li>25+ 种常见二进制魔数与高危可执行特征嗅探（PE/ELF/Mach-O/Shell/Java Class），保障零流截断损耗；</li>
 *     <li>恶意主动 SVG XSS 防御（按 {@code max-svg-inspect-size} 全内容扫描，超限 Fail-Closed 拒收）；</li>
 *     <li>分片上传合并后复核（{@link #inspectCompletedContent}），彻底封堵分片绕过路径。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-10-18
 */
public class StorageGuard {

    /**
     * 头部魔数嗅探缓冲区大小（512 字节，覆盖 TAR ustar 257 偏移与常见容器头）
     */
    public static final int MAX_MAGIC_BUFFER_SIZE = 512;

    private static final long DEFAULT_MAX_SVG_INSPECT_BYTES = DataSize.ofMegabytes(2).toBytes();

    private static final Set<String> STRICT_CHECK_EXTENSIONS = Set.of(
            "png", "jpg", "jpeg", "gif", "webp", "bmp", "ico", "tif", "tiff", "heic", "heif", "avif",
            "pdf", "zip", "jar", "docx", "xlsx", "pptx", "gz", "gzip", "7z", "rar", "tar",
            "mp4", "m4v", "mov", "mkv", "webm", "mp3", "wav", "flac", "ogg", "avi", "doc", "xls", "ppt"
    );

    // === 主动恶意 SVG XSS 载荷检测正则（忽略大小写与空白混淆） ===
    private static final Pattern ACTIVE_SVG_PATTERN = Pattern.compile(
            "<\\s*script\\b"
                    + "|<\\s*foreignobject\\b"
                    + "|<\\s*iframe\\b"
                    + "|<\\s*embed\\b"
                    + "|<\\s*object\\b"
                    + "|\\bon[a-z]{2,24}\\s*="
                    + "|javascript\\s*:"
                    + "|vbscript\\s*:"
                    + "|data\\s*:\\s*text/html",
            Pattern.CASE_INSENSITIVE
    );

    // === 常用标准与高危魔数特征签名 ===
    private static final byte[] MAGIC_PE = {(byte) 0x4D, (byte) 0x5A};
    private static final byte[] MAGIC_ELF = {(byte) 0x7F, (byte) 0x45, (byte) 0x4C, (byte) 0x46};
    private static final byte[] MAGIC_SHEBANG = {(byte) 0x23, (byte) 0x21};
    private static final byte[] MAGIC_JAVA_CLASS = {(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE};
    private static final byte[] MAGIC_MACHO_32_BE = {(byte) 0xFE, (byte) 0xED, (byte) 0xFA, (byte) 0xCE};
    private static final byte[] MAGIC_MACHO_32_LE = {(byte) 0xCE, (byte) 0xFA, (byte) 0xED, (byte) 0xFE};
    private static final byte[] MAGIC_MACHO_64_BE = {(byte) 0xFE, (byte) 0xED, (byte) 0xFA, (byte) 0xCF};
    private static final byte[] MAGIC_MACHO_64_LE = {(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE};
    private static final byte[] MAGIC_PNG = {(byte) 0x89, (byte) 0x50, (byte) 0x4E, (byte) 0x47, (byte) 0x0D, (byte) 0x0A, (byte) 0x1A, (byte) 0x0A};
    private static final byte[] MAGIC_JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] MAGIC_GIF = {(byte) 0x47, (byte) 0x49, (byte) 0x46, (byte) 0x38};
    private static final byte[] MAGIC_BMP = {(byte) 0x42, (byte) 0x4D};
    private static final byte[] MAGIC_ICO = {0x00, 0x00, 0x01, 0x00};
    private static final byte[] MAGIC_TIFF_LE = {0x49, 0x49, 0x2A, 0x00};
    private static final byte[] MAGIC_TIFF_BE = {0x4D, 0x4D, 0x00, 0x2A};
    private static final byte[] MAGIC_PDF = {(byte) 0x25, (byte) 0x50, (byte) 0x44, (byte) 0x46};
    private static final byte[] MAGIC_OLE2 = {(byte) 0xD0, (byte) 0xCF, (byte) 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, (byte) 0x1A, (byte) 0xE1};
    private static final byte[] MAGIC_GZIP = {(byte) 0x1F, (byte) 0x8B};
    private static final byte[] MAGIC_SEVEN_Z = {(byte) 0x37, (byte) 0x7A, (byte) 0xBC, (byte) 0xAF, (byte) 0x27, (byte) 0x1C};
    private static final byte[] MAGIC_RAR = {0x52, 0x61, 0x72, 0x21, 0x1A, 0x07};
    private static final byte[] MAGIC_MP3_ID3 = {(byte) 0x49, (byte) 0x44, (byte) 0x33};
    private static final byte[] MAGIC_FLAC = {0x66, 0x4C, 0x61, 0x43};
    private static final byte[] MAGIC_OGG = {0x4F, 0x67, 0x67, 0x53};
    private static final byte[] MAGIC_MKV = {0x1A, 0x45, (byte) 0xDF, (byte) 0xA3};

    private final StorageGuardProperties properties;

    private final StorageMetricsRecorder metricsRecorder;

    public StorageGuard() {
        this(new StorageGuardProperties(), StorageMetricsRecorder.NOOP);
    }

    public StorageGuard(StorageGuardProperties properties) {
        this(properties, StorageMetricsRecorder.NOOP);
    }

    /**
     * 构造支持可观测安全拦截计数的存储安全防卫器
     *
     * @param properties      安全防卫配置属性
     * @param metricsRecorder 指标记录器（为空时回退 {@link StorageMetricsRecorder#NOOP}）
     */
    public StorageGuard(StorageGuardProperties properties, StorageMetricsRecorder metricsRecorder) {
        this.properties = properties != null ? properties : new StorageGuardProperties();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : StorageMetricsRecorder.NOOP;
    }

    /**
     * 当前安全防卫是否已激活
     */
    public boolean isEnabled() {
        return properties.isEnabled();
    }

    /**
     * 获取安全防卫配置属性
     */
    public StorageGuardProperties getProperties() {
        return properties;
    }

    /**
     * 解析当前生效的恶意 SVG 最大全内容扫描上限（字节）
     */
    public long resolveMaxSvgInspectBytes() {
        DataSize configured = properties.getMaxSvgInspectSize();
        return (configured != null && configured.toBytes() > 0)
                ? configured.toBytes()
                : DEFAULT_MAX_SVG_INSPECT_BYTES;
    }

    // ==========================================
    // 魔数特征嗅探 (Sniff)
    // ==========================================

    /**
     * 基于输入字节数组进行真实文件特征嗅探
     *
     * @param header 头部字节数组
     * @return 识别出的 StorageFileType，若未匹配已知特征则返回 null
     */
    public static StorageFileType sniff(byte[] header) {
        if (header == null || header.length == 0) {
            return null;
        }

        int len = header.length;

        // 1. 高危可执行与脚本特征（优先嗅探拦截）
        if (startsWith(header, MAGIC_PE)) {
            return StorageFileType.PE_EXE;
        }
        if (startsWith(header, MAGIC_ELF)) {
            return StorageFileType.ELF;
        }
        if (startsWith(header, MAGIC_SHEBANG)) {
            return StorageFileType.SHELL;
        }
        if (startsWith(header, MAGIC_JAVA_CLASS)) {
            return StorageFileType.JAVA_CLASS;
        }
        if (startsWith(header, MAGIC_MACHO_32_BE) || startsWith(header, MAGIC_MACHO_32_LE)
                || startsWith(header, MAGIC_MACHO_64_BE) || startsWith(header, MAGIC_MACHO_64_LE)) {
            return StorageFileType.MACH_O;
        }

        // 2. 图片特征
        if (startsWith(header, MAGIC_PNG)) {
            return StorageFileType.PNG;
        }
        if (startsWith(header, MAGIC_JPEG)) {
            return StorageFileType.JPEG;
        }
        if (startsWith(header, MAGIC_GIF)) {
            return StorageFileType.GIF;
        }
        if (startsWith(header, MAGIC_BMP)) {
            return StorageFileType.BMP;
        }
        if (startsWith(header, MAGIC_ICO)) {
            return StorageFileType.ICO;
        }
        if (startsWith(header, MAGIC_TIFF_LE) || startsWith(header, MAGIC_TIFF_BE)) {
            return StorageFileType.TIFF;
        }

        // 3. RIFF 容器族（WEBP, WAV, AVI）
        if (len >= 12 && header[0] == 0x52 && header[1] == 0x49 && header[2] == 0x46 && header[3] == 0x46) {
            if (header[8] == 0x57 && header[9] == 0x45 && header[10] == 0x42 && header[11] == 0x50) {
                return StorageFileType.WEBP;
            }
            if (header[8] == 0x57 && header[9] == 0x41 && header[10] == 0x56 && header[11] == 0x45) {
                return StorageFileType.WAV;
            }
            if (header[8] == 0x41 && header[9] == 0x56 && header[10] == 0x49 && header[11] == 0x20) {
                return StorageFileType.AVI;
            }
        }

        // 4. 文档与办公格式
        if (startsWith(header, MAGIC_PDF)) {
            return StorageFileType.PDF;
        }
        if (startsWith(header, MAGIC_OLE2)) {
            return StorageFileType.OLE2;
        }

        // 5. 压缩与打包格式
        if (len >= 4 && header[0] == 0x50 && header[1] == 0x4B
                && (header[2] == 0x03 || header[2] == 0x05 || header[2] == 0x07)
                && (header[3] == 0x04 || header[3] == 0x06 || header[3] == 0x08)) {
            return StorageFileType.ZIP;
        }
        if (startsWith(header, MAGIC_GZIP)) {
            return StorageFileType.GZIP;
        }
        if (startsWith(header, MAGIC_SEVEN_Z)) {
            return StorageFileType.SEVEN_Z;
        }
        if (startsWith(header, MAGIC_RAR)) {
            return StorageFileType.RAR;
        }
        if (len >= 262 && header[257] == 0x75 && header[258] == 0x73 && header[259] == 0x74
                && header[260] == 0x61 && header[261] == 0x72) {
            return StorageFileType.TAR;
        }

        // 6. ISO BMFF 容器族（HEIC / AVIF / MOV / MP4）与音视频多媒体
        if (len >= 8 && header[4] == 0x66 && header[5] == 0x74 && header[6] == 0x79 && header[7] == 0x70) {
            if (len >= 12) {
                String brand = new String(header, 8, 4, StandardCharsets.US_ASCII);
                if ("heic".equals(brand) || "heix".equals(brand) || "hevc".equals(brand)
                        || "mif1".equals(brand) || "msf1".equals(brand)) {
                    return StorageFileType.HEIC;
                }
                if ("avif".equals(brand) || "avis".equals(brand)) {
                    return StorageFileType.AVIF;
                }
                if ("qt  ".equals(brand)) {
                    return StorageFileType.MOV;
                }
            }
            return StorageFileType.MP4;
        }
        if (startsWith(header, MAGIC_MKV)) {
            return StorageFileType.MKV;
        }
        if (startsWith(header, MAGIC_FLAC)) {
            return StorageFileType.FLAC;
        }
        if (startsWith(header, MAGIC_OGG)) {
            return StorageFileType.OGG;
        }
        if (startsWith(header, MAGIC_MP3_ID3)) {
            return StorageFileType.MP3;
        }
        if (len >= 2 && (header[0] & 0xFF) == 0xFF && ((header[1] & 0xFE) == 0xFA || (header[1] & 0xFE) == 0xF2)) {
            return StorageFileType.MP3;
        }

        // 7. XML / SVG 文本嗅探（跳过 UTF-8 BOM 并收紧标记开头校验，减少普通文本误判）
        int offset = 0;
        if (len >= 3 && (header[0] & 0xFF) == 0xEF && (header[1] & 0xFF) == 0xBB && (header[2] & 0xFF) == 0xBF) {
            offset = 3;
        }
        String textSnippet = new String(header, offset, Math.min(len - offset, 256), StandardCharsets.UTF_8)
                .trim()
                .toLowerCase(Locale.ROOT);
        if (textSnippet.startsWith("<svg")
                || ((textSnippet.startsWith("<?xml") || textSnippet.startsWith("<!--") || textSnippet.startsWith("<!doctype"))
                && textSnippet.contains("<svg"))) {
            return StorageFileType.SVG;
        }
        if (textSnippet.startsWith("<?xml")) {
            return StorageFileType.XML;
        }

        return null;
    }

    private static boolean startsWith(byte[] data, byte[] magic) {
        if (data == null || magic == null || data.length < magic.length) {
            return false;
        }
        for (int i = 0; i < magic.length; i++) {
            if (data[i] != magic[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * 基于输入流嗅探文件类型（保障零流截断损耗，嗅探完成后将流复位）
     */
    public static StorageFileType sniff(InputStream in) throws IOException {
        if (in == null) {
            return null;
        }
        if (!in.markSupported()) {
            throw new IllegalArgumentException("InputStream must support mark/reset for zero-truncation sniffing");
        }
        in.mark(MAX_MAGIC_BUFFER_SIZE);
        try {
            byte[] header = in.readNBytes(MAX_MAGIC_BUFFER_SIZE);
            return sniff(header);
        } finally {
            in.reset();
        }
    }

    // ==========================================
    // 扩展名、容量与全链路流式防卫
    // ==========================================

    /**
     * 前置校验存储路径与文件扩展名黑白名单（仅在开启防卫时生效）
     */
    public String validatePathAndExtension(String path) {
        if (!properties.isEnabled()) {
            return "";
        }
        String cleanPath = StorageSecurityUtil.normalizePath(path);
        String ext = FileUtil.getExtName(cleanPath).toLowerCase(Locale.ROOT);

        // 1. 黑名单扩展名一票否决（优先于白名单）与内置高危/Webshell 后缀拦截
        if (matchesExtension(ext, properties.getDisallowedExtensions())) {
            metricsRecorder.recordSecurityBlocked("extension");
            throw new StorageException(StorageResultCode.STORAGE_FILE_NOT_ALLOWED,
                    "文件扩展名 [" + ext + "] 在安全防卫黑名单中，禁止上传");
        }
        if (StorageSecurityUtil.isDangerousExtension(cleanPath)) {
            metricsRecorder.recordSecurityBlocked("extension");
            throw new StorageException(StorageResultCode.STORAGE_FILE_NOT_ALLOWED,
                    "禁止上传高危可执行文件或脚本: " + ext);
        }

        // 2. 白名单拦截校验（若配置了 allowedExtensions）
        Set<String> allowed = properties.getAllowedExtensions();
        if (allowed != null && !allowed.isEmpty() && !matchesExtension(ext, allowed)) {
            metricsRecorder.recordSecurityBlocked("extension");
            throw new StorageException(StorageResultCode.STORAGE_FILE_NOT_ALLOWED,
                    "文件类型 [" + ext + "] 不被允许上传，允许的类型为: " + allowed);
        }
        return ext;
    }

    /**
     * 解析当前生效的单文件大小上限（字节数；未启用防卫或未配置正值上限时返回 -1）
     */
    public long resolveMaxFileSizeBytes() {
        if (!properties.isEnabled() || properties.getMaxFileSize() == null) {
            return -1L;
        }
        long maxBytes = properties.getMaxFileSize().toBytes();
        return maxBytes > 0 ? maxBytes : -1L;
    }

    /**
     * 校验待上传文件字节大小是否超出安全防卫配额上限
     */
    public void validateFileSize(long size) {
        long maxBytes = resolveMaxFileSizeBytes();
        if (maxBytes > 0 && size > maxBytes) {
            metricsRecorder.recordSecurityBlocked("size_exceeded");
            throw new StorageException(StorageResultCode.STORAGE_SIZE_EXCEEDED,
                    "上传文件大小超出安全防卫配额上限: size=" + size + ", maxBytes=" + maxBytes);
        }
    }

    /**
     * 检验 SVG 字节内容是否包含恶意主动脚本或 XSS 攻击载荷
     *
     * @param path     目标路径（用于告警提示）
     * @param svgBytes SVG 完整字节内容
     */
    public void inspectSvgPayload(String path, byte[] svgBytes) {
        if (!properties.isEnabled() || !properties.isBlockActiveSvg() || svgBytes == null || svgBytes.length == 0) {
            return;
        }
        long maxInspectBytes = resolveMaxSvgInspectBytes();
        if (svgBytes.length > maxInspectBytes) {
            metricsRecorder.recordSecurityBlocked("active_svg");
            throw new StorageException(StorageResultCode.STORAGE_FILE_NOT_ALLOWED,
                    "SVG 文件体积超出安全扫描上限（Fail-Closed 拒收）: path=" + path
                            + ", size=" + svgBytes.length + ", maxSvgInspectSize=" + maxInspectBytes);
        }
        String text = new String(svgBytes, StandardCharsets.UTF_8);
        if (ACTIVE_SVG_PATTERN.matcher(text).find()) {
            metricsRecorder.recordSecurityBlocked("active_svg");
            throw new StorageException(StorageResultCode.STORAGE_FILE_NOT_ALLOWED,
                    "检测到包含主动脚本或危险内嵌载荷的恶意 SVG 文件，禁止上传: " + path);
        }
    }

    /**
     * 对上传文件实施安全防卫、魔数校验、主动 SVG 扫描与未知流长运行时体积熔断（零损耗流包装）
     *
     * @param path                上传目标路径
     * @param in                  上传数据输入流
     * @param declaredContentType 声明的 Content-Type（可选）
     * @return 校验后的结果，包含包装好的流及嗅探类型
     */
    public GuardResult inspect(String path, InputStream in, String declaredContentType) {
        if (!properties.isEnabled()) {
            return new GuardResult(in, null, declaredContentType);
        }

        String ext = validatePathAndExtension(path);

        // 1. 零损耗流读取特征魔数
        InputStream effectiveStream = in;
        if (effectiveStream != null && !effectiveStream.markSupported()) {
            effectiveStream = new BufferedInputStream(effectiveStream, 8192);
        }

        byte[] header = new byte[0];
        if (effectiveStream != null) {
            effectiveStream.mark(MAX_MAGIC_BUFFER_SIZE);
            try {
                header = effectiveStream.readNBytes(MAX_MAGIC_BUFFER_SIZE);
                effectiveStream.reset();
            } catch (IOException e) {
                throw new StorageException(StorageResultCode.UPLOAD_FAILED, "读取文件头部特征魔数失败: " + path, e);
            }
        }

        StorageFileType detected = sniff(header);

        // 2. 伪装攻击拦截与严格魔数强校验
        validateSniffedType(ext, detected);

        // 3. 主动恶意 SVG XSS 扫描（在 max-svg-inspect-size 有界范围内全量读取检查，防头部注释填充绕过）
        if (effectiveStream != null && properties.isBlockActiveSvg()
                && ("svg".equals(ext) || detected == StorageFileType.SVG)) {
            long maxSvgBytes = resolveMaxSvgInspectBytes();
            long maxFileBytes = resolveMaxFileSizeBytes();
            long effectiveLimit = (maxFileBytes > 0) ? Math.min(maxSvgBytes, maxFileBytes) : maxSvgBytes;
            byte[] svgBytes = readBoundedForSvgInspect(path, effectiveStream, effectiveLimit, maxFileBytes);
            inspectSvgPayload(path, svgBytes);
            effectiveStream = new ByteArrayInputStream(svgBytes);
        }

        // 4. 运行时未知流长体积熔断包装（彻底封堵 size <= 0 绕过 maxFileSize）
        long maxFileSizeBytes = resolveMaxFileSizeBytes();
        if (effectiveStream != null && maxFileSizeBytes > 0) {
            effectiveStream = new BoundedSizeInputStream(effectiveStream, maxFileSizeBytes, metricsRecorder);
        }

        String effectiveMime = detected != null ? detected.getMimeType() : declaredContentType;
        return new GuardResult(effectiveStream, detected, effectiveMime);
    }

    /**
     * 对分片上传合并后的产物执行安全复核（校验扩展名、最终大小、头部魔数与主动 SVG 载荷）
     *
     * @param path              最终目标对象路径
     * @param actualSize        最终对象物理字节大小
     * @param sampleBytes       对象头部字节（或完整 SVG 字节）
     * @param truncatedToSample 若对象实际体积大于 {@code sampleBytes.length} 则为 {@code true}
     */
    public void inspectCompletedContent(String path, long actualSize, byte[] sampleBytes, boolean truncatedToSample) {
        if (!properties.isEnabled() || !properties.isInspectChunkedComplete()) {
            return;
        }
        String ext = validatePathAndExtension(path);
        validateFileSize(actualSize);
        StorageFileType detected = sniff(sampleBytes);
        validateSniffedType(ext, detected);

        if (properties.isBlockActiveSvg() && ("svg".equals(ext) || detected == StorageFileType.SVG)) {
            long maxSvgBytes = resolveMaxSvgInspectBytes();
            if (actualSize > maxSvgBytes || truncatedToSample) {
                metricsRecorder.recordSecurityBlocked("active_svg");
                throw new StorageException(StorageResultCode.STORAGE_FILE_NOT_ALLOWED,
                        "分片合并产物 SVG 体积超出安全扫描上限（Fail-Closed 拒收）: path=" + path
                                + ", size=" + actualSize + ", maxSvgInspectSize=" + maxSvgBytes);
            }
            inspectSvgPayload(path, sampleBytes);
        }
    }

    private void validateSniffedType(String ext, StorageFileType detected) {
        // 伪装攻击拦截（高危二进制伪装为普通图片/文档）
        if (detected != null && detected.isDangerous()) {
            metricsRecorder.recordSecurityBlocked("magic");
            if (!detected.getExtensions().contains(ext)) {
                throw new StorageException(StorageResultCode.STORAGE_FILE_TYPE_MISMATCH,
                        "检测到文件伪装攻击：文件声明扩展名为 [" + ext + "]，但实际内容特征为高危文件 [" + detected.getName() + "]");
            }
            throw new StorageException(StorageResultCode.STORAGE_FILE_NOT_ALLOWED,
                    "禁止上传高危二进制内容: " + detected.getName());
        }

        // 严格魔数强校验
        if (properties.isStrictMagicCheck()) {
            if (detected != null) {
                if (STRICT_CHECK_EXTENSIONS.contains(ext) && !detected.getExtensions().contains(ext)) {
                    metricsRecorder.recordSecurityBlocked("magic");
                    throw new StorageException(StorageResultCode.STORAGE_FILE_TYPE_MISMATCH,
                            "文件真实类型与扩展名不匹配：声明扩展名为 [" + ext + "]，但实际内容特征为 [" + detected.getName() + "]");
                }
            } else if (STRICT_CHECK_EXTENSIONS.contains(ext)) {
                metricsRecorder.recordSecurityBlocked("magic");
                throw new StorageException(StorageResultCode.STORAGE_FILE_TYPE_MISMATCH,
                        "文件魔数强校验失败：未检测到扩展名 [" + ext + "] 所需的标准头部特征魔数");
            }
        }
    }

    private byte[] readBoundedForSvgInspect(String path, InputStream in, long effectiveLimit, long maxFileBytes) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        long total = 0L;
        try {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (maxFileBytes > 0 && total > maxFileBytes) {
                    metricsRecorder.recordSecurityBlocked("size_exceeded");
                    throw new StorageException(StorageResultCode.STORAGE_SIZE_EXCEEDED,
                            "上传文件大小超出安全防卫配额上限: size>" + maxFileBytes + ", maxBytes=" + maxFileBytes);
                }
                if (total > effectiveLimit) {
                    metricsRecorder.recordSecurityBlocked("active_svg");
                    throw new StorageException(StorageResultCode.STORAGE_FILE_NOT_ALLOWED,
                            "SVG 文件体积超出安全扫描上限（Fail-Closed 拒收）: path=" + path
                                    + ", maxSvgInspectSize=" + resolveMaxSvgInspectBytes());
                }
                baos.write(buffer, 0, read);
            }
            return baos.toByteArray();
        } catch (IOException e) {
            throw new StorageException(StorageResultCode.UPLOAD_FAILED, "读取 SVG 文件内容执行安全扫描失败: " + path, e);
        }
    }

    private static boolean matchesExtension(String ext, Set<String> extensions) {
        if (extensions == null || extensions.isEmpty()) {
            return false;
        }
        return extensions.stream()
                .filter(e -> e != null && !e.isBlank())
                .map(StorageGuard::normalizeExtension)
                .anyMatch(e -> e.equals(ext));
    }

    private static String normalizeExtension(String rawExt) {
        String clean = rawExt.trim().toLowerCase(Locale.ROOT);
        return clean.startsWith(".") ? clean.substring(1) : clean;
    }

    /**
     * 运行时有界字节计数输入流（在流读取越过 maxBytes 时立刻熔断抛出 STORAGE_SIZE_EXCEEDED）
     */
    private static final class BoundedSizeInputStream extends FilterInputStream {

        private final long maxBytes;
        private final StorageMetricsRecorder metricsRecorder;
        private long readCount;

        BoundedSizeInputStream(InputStream in, long maxBytes, StorageMetricsRecorder metricsRecorder) {
            super(in);
            this.maxBytes = maxBytes;
            this.metricsRecorder = metricsRecorder;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b != -1) {
                incrementAndCheck(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int read = in.read(b, off, len);
            if (read > 0) {
                incrementAndCheck(read);
            }
            return read;
        }

        private void incrementAndCheck(int delta) {
            readCount += delta;
            if (readCount > maxBytes) {
                metricsRecorder.recordSecurityBlocked("size_exceeded");
                throw new StorageException(StorageResultCode.STORAGE_SIZE_EXCEEDED,
                        "上传数据流实时读取超出安全防卫配额上限: readBytes=" + readCount + ", maxBytes=" + maxBytes);
            }
        }
    }

    /**
     * 检验结果承载对象
     */
    @Getter
    @RequiredArgsConstructor
    public static class GuardResult {
        private final InputStream guardedStream;
        private final StorageFileType detectedType;
        private final String detectedMimeType;
    }
}
