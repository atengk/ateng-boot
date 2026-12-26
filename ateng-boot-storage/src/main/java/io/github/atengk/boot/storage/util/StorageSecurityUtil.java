package io.github.atengk.boot.storage.util;

import io.github.atengk.boot.core.util.FileUtil;
import io.github.atengk.boot.core.util.HmacUtil;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.exception.StorageException;
import io.github.atengk.boot.storage.exception.StorageResultCode;
import org.springframework.util.unit.DataSize;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 存储安全防卫、路径清洗与签名通用工具
 * <p>
 * 提供严格的路径遍历与保留名防卫、全路径归一化净化、RFC 3986 逐段 URL 安全编码、MIME 自动推导、
 * 高危可执行/Webshell 后缀拦截以及常量时间 HMAC-SHA256 签名与校验能力。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
public final class StorageSecurityUtil {

    /**
     * 默认单个分片允许的最大容量上限 (100MB)
     */
    public static final long DEFAULT_MAX_CHUNK_SIZE_BYTES = DataSize.ofMegabytes(100).toBytes();

    /**
     * 默认预签名外链允许的最大有效期上限 (7 天，与 AWS S3 SigV4 上限保持双驱动一致)
     */
    public static final Duration DEFAULT_MAX_PRESIGN_DURATION = Duration.ofDays(7);

    private static final String DEFAULT_CONTENT_TYPE = "application/octet-stream";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private static final Map<String, String> MIME_MAP = new HashMap<>();

    /**
     * 内置高危可执行程序、系统脚本与 Webshell 扩展名集合
     */
    private static final Set<String> DANGEROUS_EXTENSIONS = Set.of(
            "sh", "bash", "zsh", "csh", "ksh",
            "bat", "cmd", "exe", "dll", "vbs", "vbe", "ps1", "scr", "com", "msi",
            "hta", "lnk", "pif", "wsf", "wsh", "reg",
            "jsp", "jspx", "php", "phtml", "phar", "asp", "aspx", "ashx", "asmx", "cgi",
            "jar", "war", "ear", "class", "elf"
    );

    /**
     * Windows 保留设备名集合（跨宿主路径中立拦截，杜绝跨平台落盘异常）
     */
    private static final Set<String> WINDOWS_RESERVED_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    );

    static {
        MIME_MAP.put("jpg", "image/jpeg");
        MIME_MAP.put("jpeg", "image/jpeg");
        MIME_MAP.put("png", "image/png");
        MIME_MAP.put("gif", "image/gif");
        MIME_MAP.put("webp", "image/webp");
        MIME_MAP.put("svg", "image/svg+xml");
        MIME_MAP.put("bmp", "image/bmp");
        MIME_MAP.put("ico", "image/x-icon");
        MIME_MAP.put("tif", "image/tiff");
        MIME_MAP.put("tiff", "image/tiff");
        MIME_MAP.put("heic", "image/heic");
        MIME_MAP.put("heif", "image/heif");
        MIME_MAP.put("avif", "image/avif");
        MIME_MAP.put("pdf", "application/pdf");
        MIME_MAP.put("json", "application/json");
        MIME_MAP.put("xml", "application/xml");
        MIME_MAP.put("txt", "text/plain");
        MIME_MAP.put("log", "text/plain");
        MIME_MAP.put("md", "text/markdown");
        MIME_MAP.put("yaml", "application/yaml");
        MIME_MAP.put("yml", "application/yaml");
        MIME_MAP.put("html", "text/html");
        MIME_MAP.put("htm", "text/html");
        MIME_MAP.put("css", "text/css");
        MIME_MAP.put("js", "application/javascript");
        MIME_MAP.put("zip", "application/zip");
        MIME_MAP.put("tar", "application/x-tar");
        MIME_MAP.put("gz", "application/gzip");
        MIME_MAP.put("7z", "application/x-7z-compressed");
        MIME_MAP.put("rar", "application/vnd.rar");
        MIME_MAP.put("mp3", "audio/mpeg");
        MIME_MAP.put("wav", "audio/wav");
        MIME_MAP.put("flac", "audio/flac");
        MIME_MAP.put("ogg", "audio/ogg");
        MIME_MAP.put("mp4", "video/mp4");
        MIME_MAP.put("mov", "video/quicktime");
        MIME_MAP.put("mkv", "video/x-matroska");
        MIME_MAP.put("webm", "video/webm");
        MIME_MAP.put("avi", "video/x-msvideo");
        MIME_MAP.put("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        MIME_MAP.put("xls", "application/vnd.ms-excel");
        MIME_MAP.put("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        MIME_MAP.put("doc", "application/msword");
        MIME_MAP.put("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
        MIME_MAP.put("ppt", "application/vnd.ms-powerpoint");
        MIME_MAP.put("csv", "text/csv");
    }

    private StorageSecurityUtil() {
    }

    // ==========================================
    // 路径规范化与跨宿主安全清洗
    // ==========================================

    /**
     * 规范化并清洗存储对象路径（防御路径穿越攻击、控制字符注入与跨宿主保留设备名）
     * <ol>
     *     <li>拦截 null、空白、任意 ASCII 控制字符（{@code 0x00~0x1F}、{@code 0x7F}）与 Windows 盘符冒号；</li>
     *     <li>统一将反斜杠 {@code \} 转换为斜杠 {@code /}；</li>
     *     <li>逐级解析路径段，发现 {@code ..} 或 Windows 保留设备名（如 {@code CON}、{@code NUL}、{@code COM1}）立即 Fail-Fast 阻断；</li>
     *     <li>剥除首尾多余斜杠，返回纯净规范的相对路径。</li>
     * </ol>
     *
     * @param rawPath 原始输入路径
     * @return 经过深度清洗与归一化的安全相对路径（例如 {@code "uploads/2026/avatar.png"}）
     * @throws StorageException 若路径为空、含控制字符、含盘符、含保留设备名或存在路径穿越逃逸风险
     */
    public static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能为空");
        }
        assertNoControlChars(rawPath, "存储路径");

        // 统一斜杠并消除两端空白
        String path = rawPath.trim().replace('\\', '/');

        // 防御 Windows 盘符（如 C:/file）
        if (path.contains(":")) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能包含驱动器盘符标识: " + rawPath);
        }

        String[] segments = path.split("/");
        Deque<String> stack = new ArrayDeque<>();

        for (String segment : segments) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty() || ".".equals(trimmed)) {
                continue;
            }
            if ("..".equals(trimmed)) {
                throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径包含路径遍历逃逸风险: " + rawPath);
            }
            if (isWindowsReservedName(trimmed)) {
                throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径包含非法系统保留设备名: " + trimmed);
            }
            stack.addLast(trimmed);
        }

        if (stack.isEmpty()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "规范化后的存储路径为空");
        }

        return String.join("/", stack);
    }

    /**
     * 判断单个路径段是否命中 Windows 系统保留设备名（忽略大小写及后续扩展名，如 {@code CON}、{@code nul.txt}）
     */
    private static boolean isWindowsReservedName(String segment) {
        int dotIdx = segment.indexOf('.');
        String base = (dotIdx >= 0 ? segment.substring(0, dotIdx) : segment).trim().toUpperCase(Locale.ROOT);
        return WINDOWS_RESERVED_NAMES.contains(base);
    }

    /**
     * 校验字符串不包含任何 ASCII 控制字符（含 {@code \0}、{@code \r}、{@code \n}、{@code \t} 与 {@code DEL}）
     */
    public static void assertNoControlChars(String value, String fieldDesc) {
        if (value == null || value.isEmpty()) {
            return;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                throw new StorageException(StorageResultCode.INVALID_PATH,
                        fieldDesc + "包含非法控制字符");
            }
        }
    }

    /**
     * 按 RFC 3986 path-segment 规则对规范化相对路径逐段安全百分号编码，保留目录分隔符 {@code /}
     * <p>
     * 空格编码为 {@code %20}，{@code #}、{@code &}、{@code +}、{@code ?}、{@code %} 及中文等非 ASCII 字节均编码为 {@code %XX}，
     * 彻底杜绝 URL 截断与 Query 参数走私，同时保持常规安全路径（如 {@code docs/2026/manual.pdf}）可读性与向后兼容。
     * </p>
     *
     * @param cleanPath 规范化相对路径
     * @return 逐段编码后的 URL 路径字符串
     */
    public static String encodeUrlPath(String cleanPath) {
        if (cleanPath == null || cleanPath.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(cleanPath.length() + 16);
        byte[] utf8 = cleanPath.getBytes(StandardCharsets.UTF_8);
        for (byte b : utf8) {
            int c = b & 0xFF;
            if (isUnreservedOrSlash(c)) {
                sb.append((char) c);
            } else {
                sb.append('%');
                sb.append(Character.toUpperCase(Character.forDigit((c >> 4) & 0xF, 16)));
                sb.append(Character.toUpperCase(Character.forDigit(c & 0xF, 16)));
            }
        }
        return sb.toString();
    }

    private static boolean isUnreservedOrSlash(int c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '-' || c == '_' || c == '.' || c == '~' || c == '/';
    }

    /**
     * 格式化并拼接包含自定义域名或相对路径前缀的完整访问 URL（对路径逐段执行安全 URL 编码）
     *
     * @param domain    自定义域名或前缀（例如 {@code "https://cdn.example.com"} 或 {@code "http://localhost:8080"}）
     * @param cleanPath 已经过规范化的相对存储路径
     * @return 拼接后的规范 URL（例如 {@code "https://cdn.example.com/images/avatar.png"} 或 {@code "/images/avatar.png"}）
     */
    public static String formatDomainUrl(String domain, String cleanPath) {
        if (cleanPath == null || cleanPath.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "存储路径不能为空");
        }
        String relativePath = cleanPath.startsWith("/") ? cleanPath.substring(1) : cleanPath;
        String encodedPath = encodeUrlPath(relativePath);
        if (domain != null && !domain.isBlank()) {
            String trimmedDomain = domain.trim();
            String cleanDomain = trimmedDomain.endsWith("/")
                    ? trimmedDomain.substring(0, trimmedDomain.length() - 1)
                    : trimmedDomain;
            return cleanDomain + "/" + encodedPath;
        }
        return "/" + encodedPath;
    }

    // ==========================================
    // 预签名载荷构造、防篡改校验与时长上限护栏
    // ==========================================

    /**
     * 校验预签名外链有效时长是否合法且未超出允许的最大上限
     *
     * @param duration    请求的预签名有效期
     * @param maxDuration 允许的最大预签名有效期上限（为空时回退 {@link #DEFAULT_MAX_PRESIGN_DURATION}）
     */
    public static void validatePresignDuration(Duration duration, Duration maxDuration) {
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "预签名外链有效时长必须大于 0");
        }
        Duration effectiveMax = (maxDuration != null && !maxDuration.isNegative() && !maxDuration.isZero())
                ? maxDuration
                : DEFAULT_MAX_PRESIGN_DURATION;
        if (duration.compareTo(effectiveMax) > 0) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED,
                    "预签名外链有效时长超出允许的最大上限: duration=" + duration + ", maxDuration=" + effectiveMax);
        }
    }

    /**
     * 构建预签名只读下载 HMAC 签名摘要数据源载荷
     *
     * @param cleanPath   规范化相对存储路径
     * @param expires     Unix 秒级过期时间戳
     * @param filename    自定义友好下载文件名（可选）
     * @param contentType 响应 Content-Type（可选）
     * @param disposition 响应 Content-Disposition（可选）
     * @return 规约签名源载荷字符串
     */
    public static String buildPresignedDownloadSignaturePayload(String cleanPath, long expires,
                                                               String filename, String contentType, String disposition) {
        return buildPresignedDownloadSignaturePayload(cleanPath, expires, filename, contentType, disposition, null);
    }

    /**
     * 构建预签名下载载荷字符串（支持绑定命名存储源 source 防止跨源重放篡改，并拦截控制字符注入）
     *
     * @param cleanPath   标准化相对路径
     * @param expires     Unix 秒级过期时间戳
     * @param filename    自定义下载文件名（可选）
     * @param contentType 自定义响应 Content-Type（可选）
     * @param disposition 自定义响应 Content-Disposition（可选）
     * @param source      命名存储源标识（可选，空值时与单源历史签名格式完全兼容）
     * @return 待签名的载荷字符串
     */
    public static String buildPresignedDownloadSignaturePayload(String cleanPath, long expires,
                                                               String filename, String contentType,
                                                               String disposition, String source) {
        assertNoControlChars(cleanPath, "预签名下载路径");
        assertNoControlChars(filename, "预签名下载文件名");
        assertNoControlChars(contentType, "预签名响应 Content-Type");
        assertNoControlChars(disposition, "预签名响应 Content-Disposition");
        assertNoControlChars(source, "预签名存储源标识");

        StringBuilder sb = new StringBuilder();
        sb.append(cleanPath).append(":").append(expires);
        if (filename != null && !filename.isBlank()) {
            sb.append(":fn=").append(filename.trim());
        }
        if (contentType != null && !contentType.isBlank()) {
            sb.append(":ct=").append(contentType.trim());
        }
        if (disposition != null && !disposition.isBlank()) {
            sb.append(":cd=").append(disposition.trim());
        }
        if (source != null && !source.isBlank()) {
            sb.append(":src=").append(source.trim());
        }
        return sb.toString();
    }

    /**
     * 构建预签名直传写入 HMAC 签名摘要数据源载荷（无指定存储源便捷重载）
     */
    public static String buildPresignedUploadSignaturePayload(String cleanPath, long expires,
                                                              String contentType, long maxBytes) {
        return buildPresignedUploadSignaturePayload(cleanPath, expires, contentType, maxBytes, null);
    }

    /**
     * 构建预签名直传写入 HMAC 签名摘要数据源载荷（支持绑定命名存储源 source 防止跨源重放篡改）
     */
    public static String buildPresignedUploadSignaturePayload(String cleanPath, long expires,
                                                              String contentType, long maxBytes, String source) {
        return buildPresignedUploadSignaturePayload(cleanPath, expires, contentType, maxBytes, source, null);
    }

    /**
     * 构建预签名直传写入 HMAC 签名摘要数据源载荷（支持绑定命名存储源 source 与精确字节长度 contentLength）
     */
    public static String buildPresignedUploadSignaturePayload(String cleanPath, long expires,
                                                              String contentType, long maxBytes,
                                                              String source, Long contentLength) {
        return buildPresignedUploadSignaturePayload(cleanPath, expires, contentType, maxBytes, source, contentLength, null);
    }

    /**
     * 构建预签名直传写入 HMAC 签名摘要数据源载荷（支持绑定命名存储源、精确字节长度与自定义必带请求头）
     * <p>
     * 当 {@code headers} 为空时退化为既有 6 参载荷，与历史 V1 签名逐字节 100% 兼容；
     * 当 {@code headers} 非空时按小写键名字典序规范化编码并追加 {@code :hdr=<canonical>} 纳入防篡改验签。
     * </p>
     *
     * @param cleanPath     规范化相对存储路径
     * @param expires       Unix 秒级过期时间戳
     * @param contentType   严格限定的内容类型（可选）
     * @param maxBytes      允许上传的最大字节大小
     * @param source        命名存储源标识（可选）
     * @param contentLength 精确锁定的单文件字节长度（可选）
     * @param headers       自定义必带 HTTP 请求头（可选）
     * @return 待签名的载荷字符串
     */
    public static String buildPresignedUploadSignaturePayload(String cleanPath, long expires,
                                                              String contentType, long maxBytes,
                                                              String source, Long contentLength,
                                                              Map<String, String> headers) {
        assertNoControlChars(cleanPath, "预签名上传路径");
        assertNoControlChars(contentType, "预签名上传 Content-Type");
        assertNoControlChars(source, "预签名存储源标识");

        String ct = (contentType != null && !contentType.isBlank()) ? contentType.trim() : "";
        String normalizedSource = (source != null && !source.isBlank()) ? source.trim() : "";
        String canonicalHeaders = canonicalizeSignedHeaders(headers);

        StringBuilder sb = new StringBuilder();
        sb.append(cleanPath).append(":").append(expires).append(":").append(ct).append(":").append(maxBytes);
        if (contentLength != null) {
            sb.append(":").append(normalizedSource).append(":cl=").append(contentLength);
        } else if (!normalizedSource.isEmpty() || !canonicalHeaders.isEmpty()) {
            sb.append(":").append(normalizedSource);
        }
        if (!canonicalHeaders.isEmpty()) {
            sb.append(":hdr=").append(canonicalHeaders);
        }
        return sb.toString();
    }

    /**
     * 将自定义必带 HTTP 请求头规范化为排序编码串，用于纳入 HMAC-SHA256 签名载荷
     *
     * @param headers 自定义请求头映射
     * @return 规范化字符串（无有效头时返回空字符串）
     */
    public static String canonicalizeSignedHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return "";
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            String rawKey = entry.getKey();
            if (rawKey == null || rawKey.isBlank()) {
                continue;
            }
            String lowerKey = validateAndNormalizeSignedHeaderName(rawKey);
            String rawVal = entry.getValue() != null ? entry.getValue().trim() : "";
            assertNoControlChars(rawVal, "预签名自定义请求头值");
            sorted.put(lowerKey, rawVal);
        }
        if (sorted.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        return sb.toString();
    }

    /**
     * 提取排序后的小写自定义签名请求头名称列表（用于 Query 参数 {@code signedHeaders} 传输）
     *
     * @param headers 自定义请求头映射
     * @return 排序去重后的小写头名列表
     */
    public static List<String> extractSignedHeaderNames(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Collections.emptyList();
        }
        TreeMap<String, Boolean> sorted = new TreeMap<>();
        for (String rawKey : headers.keySet()) {
            if (rawKey != null && !rawKey.isBlank()) {
                sorted.put(validateAndNormalizeSignedHeaderName(rawKey), Boolean.TRUE);
            }
        }
        return sorted.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(sorted.keySet()));
    }

    /**
     * 解析预签名直传 URL 中的 {@code signedHeaders} 逗号分隔参数为去重小写头名列表
     *
     * @param signedHeadersParam Query 参数原文
     * @return 解析后的小写头名列表
     */
    public static List<String> parseSignedHeaderNames(String signedHeadersParam) {
        if (signedHeadersParam == null || signedHeadersParam.isBlank()) {
            return Collections.emptyList();
        }
        Set<String> names = new LinkedHashSet<>();
        for (String token : signedHeadersParam.split(",")) {
            if (token != null && !token.isBlank()) {
                names.add(validateAndNormalizeSignedHeaderName(token));
            }
        }
        return names.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(names));
    }

    private static String validateAndNormalizeSignedHeaderName(String rawKey) {
        assertNoControlChars(rawKey, "预签名自定义请求头名称");
        String normalized = rawKey.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "预签名自定义请求头名称不能为空");
        }
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            boolean validToken = (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.';
            if (!validToken) {
                throw new StorageException(StorageResultCode.OPERATION_FAILED,
                        "预签名自定义请求头名称包含非法字符: " + rawKey);
            }
        }
        return normalized;
    }

    /**
     * 校验预签名直传请求中的精确字节长度与自定义头约束（Fail-Fast 单入口防卫）
     *
     * @param contentLength 精确锁定的单文件字节长度（可为 null）
     * @param maxSizeBytes  允许的最大文件字节大小（&lt;= 0 表示不限制）
     * @param headers       自定义必带 HTTP 请求头（可为 null）
     */
    public static void validatePresignedUploadConstraints(Long contentLength, long maxSizeBytes, Map<String, String> headers) {
        if (contentLength != null) {
            if (contentLength <= 0) {
                throw new StorageException(StorageResultCode.OPERATION_FAILED,
                        "预签名直传精确字节长度 contentLength 必须大于 0: " + contentLength);
            }
            if (maxSizeBytes > 0 && contentLength > maxSizeBytes) {
                throw new StorageException(StorageResultCode.STORAGE_SIZE_EXCEEDED,
                        "预签名直传精确字节长度超出最大允许限制: contentLength="
                                + contentLength + ", maxSizeBytes=" + maxSizeBytes);
            }
        }
        if (headers != null && !headers.isEmpty()) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String key = entry.getKey();
                if (key == null || key.isBlank()) {
                    continue;
                }
                if ("Content-Length".equalsIgnoreCase(key.trim())) {
                    throw new StorageException(StorageResultCode.OPERATION_FAILED,
                            "请通过 PresignedUploadRequest.contentLength 设置精确字节长度，禁止在 headers 中手工传入 Content-Length");
                }
                validateAndNormalizeSignedHeaderName(key);
                assertNoControlChars(entry.getValue(), "预签名自定义请求头值");
            }
        }
    }

    /**
     * 构建预签名分片直传 HMAC 签名摘要数据源载荷（无指定存储源便捷重载）
     */
    public static String buildPresignedUploadPartSignaturePayload(String cleanPath, long expires,
                                                                  String uploadId, int chunkIndex) {
        return buildPresignedUploadPartSignaturePayload(cleanPath, expires, uploadId, chunkIndex, null);
    }

    /**
     * 构建预签名分片直传 HMAC 签名摘要数据源载荷（支持绑定命名存储源 source 防止跨源重放篡改）
     */
    public static String buildPresignedUploadPartSignaturePayload(String cleanPath, long expires,
                                                                  String uploadId, int chunkIndex, String source) {
        assertNoControlChars(cleanPath, "预签名分片路径");
        assertNoControlChars(uploadId, "预签名分片会话标识");
        assertNoControlChars(source, "预签名存储源标识");
        StringBuilder sb = new StringBuilder();
        sb.append(cleanPath).append(":").append(expires).append(":").append(uploadId).append(":").append(chunkIndex);
        if (source != null && !source.isBlank()) {
            sb.append(":").append(source.trim());
        }
        return sb.toString();
    }

    // ==========================================
    // MIME 推导、高危后缀检测与 HMAC 签名
    // ==========================================

    /**
     * 根据文件名自动推导标准 MIME 内容类型 (Content-Type)
     *
     * @param filename 文件名或路径
     * @return 推导出的 MIME 类型；若无法识别则保底返回 application/octet-stream
     */
    public static String determineContentType(String filename) {
        if (filename == null || filename.isBlank()) {
            return DEFAULT_CONTENT_TYPE;
        }
        String ext = FileUtil.getExtName(filename);
        if (!ext.isEmpty()) {
            String mime = MIME_MAP.get(ext);
            if (mime != null) {
                return mime;
            }
        }
        String guessed = URLConnection.guessContentTypeFromName(filename);
        return (guessed != null && !guessed.isBlank()) ? guessed : DEFAULT_CONTENT_TYPE;
    }

    /**
     * 检查文件是否属于危险可执行脚本或 Webshell 扩展名类型
     *
     * @param filename 文件名或路径
     * @return true 表示命中高危黑名单后缀，false 表示安全
     */
    public static boolean isDangerousExtension(String filename) {
        if (filename == null || filename.isBlank()) {
            return false;
        }
        String ext = FileUtil.getExtName(filename);
        return DANGEROUS_EXTENSIONS.contains(ext);
    }

    /**
     * 基于 HMAC-SHA256 算法计算待签名字符串的消息认证码（小写十六进制）
     */
    public static String hmacSha256(String data, String key) {
        if (data == null || key == null || key.isBlank()) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "HMAC 签名数据或密钥不能为空");
        }
        try {
            return HmacUtil.hmacSha256Hex(data, key);
        } catch (Exception e) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "计算 HMAC-SHA256 签名异常", e);
        }
    }

    /**
     * 校验 HMAC-SHA256 签名是否合法（采用常量时间比对，防御时序侧信道攻击 Timing Attack）
     */
    public static boolean verifyHmacSha256(String data, String key, String signature) {
        if (data == null || key == null || key.isBlank() || signature == null || signature.isBlank()) {
            return false;
        }
        try {
            String expected = hmacSha256(data, key);
            return HmacUtil.verifyHex(expected, signature);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 生成高强度 256 位安全随机密钥（64 位小写十六进制字符串）
     */
    public static String generateRandomSecretKey() {
        byte[] randomBytes = new byte[32];
        SECURE_RANDOM.nextBytes(randomBytes);
        return HexFormat.of().formatHex(randomBytes);
    }

    // ==========================================
    // 前缀删除熔断、端点路径、Content-Disposition 与限流拷贝
    // ==========================================

    /**
     * 校验并清洗用于批量删除的前缀（防清库与误删熔断保护）
     */
    public static String validatePrefixForDeletion(String rawPrefix) {
        if (rawPrefix == null || rawPrefix.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "批量删除前缀不能为空");
        }
        assertNoControlChars(rawPrefix, "批量删除前缀");
        if (rawPrefix.contains("*") || rawPrefix.contains("?")) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "批量删除前缀不能包含通配符: " + rawPrefix);
        }

        String path = rawPrefix.trim().replace('\\', '/');
        if (path.contains(":")) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "批量删除前缀不能包含驱动器盘符标识: " + rawPrefix);
        }

        boolean endsWithSlash = path.endsWith("/");

        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        path = path.trim();

        if (path.isEmpty() || ".".equals(path) || "..".equals(path)) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "禁止使用根路径作为批量删除前缀，触发防清库熔断保护: " + rawPrefix);
        }

        String[] segments = path.split("/");
        Deque<String> stack = new ArrayDeque<>();
        for (String segment : segments) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty() || ".".equals(trimmed)) {
                continue;
            }
            if ("..".equals(trimmed)) {
                throw new StorageException(StorageResultCode.INVALID_PATH, "批量删除前缀包含路径遍历逃逸风险: " + rawPrefix);
            }
            if (isWindowsReservedName(trimmed)) {
                throw new StorageException(StorageResultCode.INVALID_PATH, "批量删除前缀包含非法系统保留设备名: " + trimmed);
            }
            stack.addLast(trimmed);
        }

        if (stack.isEmpty()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "规范化后的批量删除前缀为空，触发防清库熔断保护");
        }

        String normalized = String.join("/", stack);
        return endsWithSlash ? normalized + "/" : normalized;
    }

    /**
     * 校验并规范化用于生命周期 TTL 过期清理的安全目录前缀（防误删根目录硬护栏）
     */
    public static String validateLifecyclePrefix(String rawPrefix) {
        String validated = validatePrefixForDeletion(rawPrefix);
        String rawNormalized = rawPrefix.trim().replace('\\', '/');
        for (String segment : rawNormalized.split("/")) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            if (trimmed.startsWith(".")) {
                throw new StorageException(StorageResultCode.INVALID_PATH,
                        "生命周期清理前缀禁止包含隐藏目录或相对路径段: " + rawPrefix);
            }
        }
        String withoutTrailingSlash = validated.endsWith("/")
                ? validated.substring(0, validated.length() - 1)
                : validated;
        if (withoutTrailingSlash.isEmpty()) {
            throw new StorageException(StorageResultCode.INVALID_PATH,
                    "禁止使用根路径作为生命周期清理前缀: " + rawPrefix);
        }
        return withoutTrailingSlash + "/";
    }

    /**
     * 规范化本地存储 Web 端点路径（补全前导斜杠、折叠连续斜杠并剥除尾部多余斜杠）
     */
    public static String normalizeEndpointPath(String endpoint, String defaultEndpoint) {
        String raw = (endpoint != null && !endpoint.isBlank()) ? endpoint.trim() : defaultEndpoint;
        if (raw == null || raw.isBlank()) {
            throw new StorageException(StorageResultCode.INVALID_PATH, "本地存储端点路径不能为空");
        }
        assertNoControlChars(raw, "本地存储端点路径");
        String normalized = raw.replace('\\', '/').trim();
        while (normalized.contains("//")) {
            normalized = normalized.replace("//", "/");
        }
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * 构建符合 RFC 5987 与 RFC 6266 标准的 Content-Disposition 响应头值（防 CRLF 注入）
     */
    public static String formatContentDisposition(String filename) {
        if (filename == null || filename.isBlank()) {
            return "attachment";
        }
        // 清洗 CRLF 与空字符防御 HTTP 响应拆分注入攻击
        String clean = filename.replace("\r", "").replace("\n", "").replace("\0", "").trim();
        String basename = FileUtil.cleanFilename(clean).replace("\"", "");
        if (basename.isBlank()) {
            return "attachment";
        }
        String encoded = URLEncoder.encode(basename, StandardCharsets.UTF_8).replace("+", "%20");

        // 构建 ASCII 回退文件名，非 ASCII 字符替换为下划线
        StringBuilder asciiFallback = new StringBuilder();
        for (char c : basename.toCharArray()) {
            if (c > 31 && c < 127 && c != '"' && c != '\\') {
                asciiFallback.append(c);
            } else {
                asciiFallback.append('_');
            }
        }
        String fallback = !asciiFallback.isEmpty() ? asciiFallback.toString() : "download";
        return "attachment; filename=\"" + fallback + "\"; filename*=UTF-8''" + encoded;
    }

    /**
     * 受上限约束的流式字节拷贝（防御未知长度分片流导致磁盘爆盘或 OOM）
     *
     * @param in       输入流
     * @param out      输出流
     * @param maxBytes 允许的最大字节上限（<= 0 时不限制）
     * @return 实际拷贝的总字节数
     * @throws IOException      流读写异常
     * @throws StorageException 当实际读取字节数超出 maxBytes 时抛出 STORAGE_SIZE_EXCEEDED
     */
    public static long copyWithMaxBytes(InputStream in, OutputStream out, long maxBytes) throws IOException {
        if (in == null || out == null) {
            throw new StorageException(StorageResultCode.OPERATION_FAILED, "流拷贝入参不能为空");
        }
        byte[] buffer = new byte[16384];
        long totalRead = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            totalRead += read;
            if (maxBytes > 0 && totalRead > maxBytes) {
                throw new StorageException(StorageResultCode.STORAGE_SIZE_EXCEEDED,
                        "数据流体积超出允许的最大上限: maxBytes=" + maxBytes);
            }
            out.write(buffer, 0, read);
        }
        return totalRead;
    }

    /**
     * 解析单个分片允许的最大字节上限（未配置或非正值时回退至默认 100MB）
     */
    public static long resolveMaxChunkSizeBytes(DataSize maxChunkSize) {
        return (maxChunkSize != null && maxChunkSize.toBytes() > 0)
                ? maxChunkSize.toBytes()
                : DEFAULT_MAX_CHUNK_SIZE_BYTES;
    }

    /**
     * 前置校验已知分片大小是否超出允许上限
     */
    public static void validateChunkSize(long size, long maxChunkSizeBytes) {
        if (size > 0 && size > maxChunkSizeBytes) {
            throw new StorageException(StorageResultCode.STORAGE_SIZE_EXCEEDED,
                    "分片声明大小超出允许的最大上限: size=" + size + ", maxBytes=" + maxChunkSizeBytes);
        }
    }

    /**
     * 解析驱动实例的低基数可观测指标标签（{@code local} / {@code s3} / {@code custom}）
     * 采用类名判定以完全隔离无 AWS SDK 类路径场景
     */
    public static String resolveDriverMetricTag(StorageDriver driver) {
        if (driver == null) {
            return "custom";
        }
        String className = driver.getClass().getName();
        if (className.endsWith(".LocalDriver")) {
            return "local";
        }
        if (className.endsWith(".S3Driver")) {
            return "s3";
        }
        return "custom";
    }
}
