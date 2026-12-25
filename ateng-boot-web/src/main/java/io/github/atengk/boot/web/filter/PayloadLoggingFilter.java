package io.github.atengk.boot.web.filter;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.trace.TraceFilter;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.util.unit.DataSize;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.WebUtils;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * HTTP Payload 双向安全采样打印与截断防 OOM 过滤器
 * <p>
 * 采用直通透传 + 旁路有界捕获的 {@link BoundedPayloadCaptureResponseWrapper}，彻底根除传统无界响应缓存
 * 引发的大文件下载 OOM 与 SSE 实时推送阻塞问题；内置 MIME 过滤防卫、可配扩展敏感字段与截断边界防泄露掩码、
 * {@code System.nanoTime()} 单调计时、异步全链路耗时与 TraceId 保真、CRLF 日志清洗及状态码自适应提升。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-18
 */
public class PayloadLoggingFilter extends OncePerRequestFilter implements Ordered {

    private static final Logger log = LoggerFactory.getLogger(PayloadLoggingFilter.class);

    /**
     * 默认过滤器执行优先级：位于可重读管道(+30)之后，慢请求告警过滤器(+50)之前
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 40;

    public static final DataSize DEFAULT_MAX_PAYLOAD_SIZE = DataSize.ofKilobytes(4);
    public static final String BINARY_STREAM_PLACEHOLDER = "[BINARY_STREAM]";
    public static final String TRUNCATED_SUFFIX = " ... [TRUNCATED]";

    /**
     * 内置敏感字段基线（覆盖常见口令、密钥、令牌及授权字段）
     */
    private static final List<String> DEFAULT_SENSITIVE_FIELDS = List.of(
            "password", "passwd", "pwd", "oldPassword", "newPassword", "confirmPassword",
            "secret", "secretKey", "appSecret", "apiKey", "api_key", "privateKey", "private_key",
            "token", "accessToken", "access_token", "refreshToken", "refresh_token",
            "authorization", "auth"
    );

    /**
     * 常见文件下载与导出流媒体类型集合（归一化小写基础 MIME，不含参数后缀）
     */
    public static final Set<String> DOWNLOAD_EXPORT_CONTENT_TYPES = Set.of(
            "application/octet-stream",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/msword",
            "text/csv",
            "application/csv",
            "application/pdf",
            "application/zip",
            "application/x-zip-compressed",
            "application/x-tar",
            "application/gzip",
            "application/x-gzip",
            "application/x-7z-compressed",
            "application/x-ndjson",
            "application/protobuf",
            "application/grpc",
            "application/wasm"
    );

    private static final SensitivePatterns DEFAULT_PATTERNS = compileSensitivePatterns(DEFAULT_SENSITIVE_FIELDS);

    private final DataSize maxPayloadSize;
    private final List<String> excludeUrls;
    private final SensitivePatterns sensitivePatterns;

    public PayloadLoggingFilter() {
        this(DEFAULT_MAX_PAYLOAD_SIZE, Collections.emptyList(), Collections.emptyList());
    }

    public PayloadLoggingFilter(DataSize maxPayloadSize) {
        this(maxPayloadSize, Collections.emptyList(), Collections.emptyList());
    }

    public PayloadLoggingFilter(WebProperties.PayloadLogProperties properties) {
        this(
                properties != null && properties.getMaxPayloadSize() != null ? properties.getMaxPayloadSize() : DEFAULT_MAX_PAYLOAD_SIZE,
                properties != null && properties.getExcludeUrls() != null ? properties.getExcludeUrls() : Collections.emptyList(),
                properties != null && properties.getSensitiveFields() != null ? properties.getSensitiveFields() : Collections.emptyList()
        );
    }

    public PayloadLoggingFilter(DataSize maxPayloadSize, List<String> excludeUrls) {
        this(maxPayloadSize, excludeUrls, Collections.emptyList());
    }

    public PayloadLoggingFilter(DataSize maxPayloadSize, List<String> excludeUrls, List<String> extraSensitiveFields) {
        this.maxPayloadSize = maxPayloadSize != null ? maxPayloadSize : DEFAULT_MAX_PAYLOAD_SIZE;
        this.excludeUrls = excludeUrls != null ? new ArrayList<>(excludeUrls) : new ArrayList<>();
        if (extraSensitiveFields == null || extraSensitiveFields.isEmpty()) {
            this.sensitivePatterns = DEFAULT_PATTERNS;
        } else {
            Set<String> merged = new LinkedHashSet<>(DEFAULT_SENSITIVE_FIELDS);
            for (String field : extraSensitiveFields) {
                if (field != null && !field.isBlank()) {
                    merged.add(field.trim());
                }
            }
            this.sensitivePatterns = compileSensitivePatterns(merged);
        }
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    public DataSize getMaxPayloadSize() {
        return maxPayloadSize;
    }

    public List<String> getExcludeUrls() {
        return Collections.unmodifiableList(excludeUrls);
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return true;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (isExcluded(request)) {
            filterChain.doFilter(request, response);
            return;
        }

        HttpServletRequest requestToUse;
        try {
            requestToUse = wrapRequestIfNecessary(request);
        } catch (BusinessException e) {
            ContentCachingFilter.writePayloadTooLargeFallback(request, response, e, false);
            return;
        }

        int captureLimit = resolveCaptureLimit();
        BoundedPayloadCaptureResponseWrapper responseWrapper =
                new BoundedPayloadCaptureResponseWrapper(response, captureLimit);

        long startNanos = System.nanoTime();
        String capturedTraceId = resolveSafeTraceId(requestToUse);
        Throwable error = null;
        try {
            filterChain.doFilter(requestToUse, responseWrapper);
        } catch (Throwable t) {
            error = t;
            throw t;
        } finally {
            if (requestToUse.isAsyncStarted()) {
                final Throwable finalError = error;
                AtomicBoolean logged = new AtomicBoolean(false);
                try {
                    requestToUse.getAsyncContext().addListener(new AsyncListener() {
                        @Override
                        public void onComplete(AsyncEvent event) {
                            logOnceAsync(logged, requestToUse, responseWrapper, startNanos, capturedTraceId, finalError);
                        }

                        @Override
                        public void onTimeout(AsyncEvent event) {
                            logOnceAsync(logged, requestToUse, responseWrapper, startNanos, capturedTraceId,
                                    event.getThrowable() != null ? event.getThrowable() : finalError);
                        }

                        @Override
                        public void onError(AsyncEvent event) {
                            logOnceAsync(logged, requestToUse, responseWrapper, startNanos, capturedTraceId,
                                    event.getThrowable() != null ? event.getThrowable() : finalError);
                        }

                        @Override
                        public void onStartAsync(AsyncEvent event) {
                        }
                    });
                } catch (IllegalStateException ex) {
                    long costMs = elapsedMillis(startNanos);
                    logPayload(requestToUse, responseWrapper, costMs, capturedTraceId, error);
                }
            } else {
                long costMs = elapsedMillis(startNanos);
                logPayload(requestToUse, responseWrapper, costMs, capturedTraceId, error);
            }
        }
    }

    private void logOnceAsync(AtomicBoolean logged,
                              HttpServletRequest request,
                              BoundedPayloadCaptureResponseWrapper responseWrapper,
                              long startNanos,
                              String capturedTraceId,
                              Throwable error) {
        if (logged.compareAndSet(false, true)) {
            long costMs = elapsedMillis(startNanos);
            logPayload(request, responseWrapper, costMs, capturedTraceId, error);
        }
    }

    private int resolveCaptureLimit() {
        long bytes = maxPayloadSize != null ? maxPayloadSize.toBytes() : DEFAULT_MAX_PAYLOAD_SIZE.toBytes();
        if (bytes <= 0L) {
            return 0;
        }
        return (int) Math.min(bytes, WebProperties.MAX_SAFE_BODY_CACHE_BYTES);
    }

    private static long elapsedMillis(long startNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
    }

    /**
     * 判断当前请求是否命中排除白名单（复用统一防绕过路径规范化匹配）
     *
     * @param request HTTP 请求
     * @return true 表示需要排除
     */
    protected boolean isExcluded(HttpServletRequest request) {
        return ServletUtil.matchesAnyPath(request, excludeUrls);
    }

    /**
     * 当上游未装配 ContentCachingFilter 时，防御性将写请求包装为 CachedBodyHttpServletRequest 保证流可重读
     *
     * @param request 原始请求
     * @return 升级后的请求包装器
     * @throws IOException IO 异常
     */
    protected HttpServletRequest wrapRequestIfNecessary(HttpServletRequest request) throws IOException {
        if (ContentCachingFilter.shouldCacheRequest(request)
                && WebUtils.getNativeRequest(request, CachedBodyHttpServletRequest.class) == null) {
            long limit = Math.max(maxPayloadSize.toBytes(), 2L * 1024 * 1024);
            return new CachedBodyHttpServletRequest(request, limit);
        }
        return request;
    }

    /**
     * 单行聚合输出 HTTP 采样日志（兼容旧签名保留委托入口）
     */
    protected void logPayload(HttpServletRequest request,
                              ContentCachingResponseWrapper response,
                              long costTime,
                              Throwable error) {
        String traceId = resolveSafeTraceId(request);
        String reqBody = extractRequestBody(request);
        String respBody = extractResponseBody(response);
        emitLog(request, response.getStatus(), costTime, traceId, reqBody, respBody, error);
    }

    /**
     * 单行聚合输出 HTTP 采样日志（直通有界捕获路径）
     */
    protected void logPayload(HttpServletRequest request,
                              BoundedPayloadCaptureResponseWrapper response,
                              long costTime,
                              String capturedTraceId,
                              Throwable error) {
        String traceId = (capturedTraceId != null && !capturedTraceId.isBlank())
                ? capturedTraceId
                : resolveSafeTraceId(request);
        String reqBody = extractRequestBody(request);
        String respBody = extractResponseBody(response);
        emitLog(request, response.getStatus(), costTime, traceId, reqBody, respBody, error);
    }

    private void emitLog(HttpServletRequest request,
                         int responseStatus,
                         long costTime,
                         String traceId,
                         String reqBody,
                         String respBody,
                         Throwable error) {
        String method = sanitizeSingleLine(request.getMethod() != null ? request.getMethod() : "UNKNOWN");
        String uri = sanitizeSingleLine(request.getRequestURI() != null ? request.getRequestURI() : "");
        String safeTraceId = sanitizeSingleLine(traceId);
        String safeReqBody = sanitizeSingleLine(reqBody);
        String safeRespBody = sanitizeSingleLine(respBody);
        int status = (error != null && responseStatus < 400)
                ? HttpServletResponse.SC_INTERNAL_SERVER_ERROR
                : responseStatus;

        if (status >= 400) {
            log.warn("[HTTP_PAYLOAD] traceId=[{}], method=[{}], uri=[{}], status=[{}], cost=[{}ms], reqBody=[{}], respBody=[{}]",
                    safeTraceId, method, uri, status, costTime, safeReqBody, safeRespBody);
        } else {
            log.info("[HTTP_PAYLOAD] traceId=[{}], method=[{}], uri=[{}], status=[{}], cost=[{}ms], reqBody=[{}], respBody=[{}]",
                    safeTraceId, method, uri, status, costTime, safeReqBody, safeRespBody);
        }
    }

    private String resolveSafeTraceId(HttpServletRequest request) {
        String traceId = TraceFilter.resolveTraceId(request);
        return (traceId != null && !traceId.isBlank()) ? traceId : "-";
    }

    /**
     * 提取并安全清洗请求载荷
     */
    protected String extractRequestBody(HttpServletRequest request) {
        String contentType = request.getContentType();
        if (isBinaryOrMultipart(contentType)) {
            return BINARY_STREAM_PLACEHOLDER;
        }

        byte[] bodyBytes = null;
        CachedBodyHttpServletRequest cachedReq = WebUtils.getNativeRequest(request, CachedBodyHttpServletRequest.class);
        if (cachedReq != null) {
            bodyBytes = cachedReq.getCachedBody();
        }

        Charset charset = resolveCharset(contentType, request.getCharacterEncoding());

        // 若请求体流未缓存但属于表单提交，从已解析的 parameterMap 提取键值对（敏感键直接掩码防含 & 密码截断泄露）
        if ((bodyBytes == null || bodyBytes.length == 0) && isForm(contentType)) {
            Map<String, String[]> parameterMap = request.getParameterMap();
            if (parameterMap != null && !parameterMap.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String[]> entry : parameterMap.entrySet()) {
                    String key = entry.getKey();
                    boolean sensitiveKey = sensitivePatterns.isSensitiveFieldName(key);
                    String[] values = entry.getValue();
                    if (values == null) {
                        continue;
                    }
                    for (String val : values) {
                        if (sb.length() > 0) {
                            sb.append("&");
                        }
                        sb.append(key).append("=").append(sensitiveKey ? "***" : (val != null ? val : ""));
                    }
                }
                return formatPayload(sb.toString().getBytes(charset), charset);
            }
        }

        if (bodyBytes == null || bodyBytes.length == 0) {
            return "";
        }

        if (contentType != null && !isTextOrJson(contentType)) {
            return BINARY_STREAM_PLACEHOLDER;
        }

        return formatPayload(bodyBytes, charset);
    }

    /**
     * 提取并安全清洗直通有界捕获响应载荷
     */
    protected String extractResponseBody(BoundedPayloadCaptureResponseWrapper response) {
        String contentType = response.getContentType();
        if (response.isCaptureAborted() || isBinaryOrMultipart(contentType)) {
            return BINARY_STREAM_PLACEHOLDER;
        }

        byte[] bodyBytes = response.getCapturedBytes();
        if (bodyBytes.length == 0) {
            return "";
        }

        if (contentType != null && !isTextOrJson(contentType)) {
            return BINARY_STREAM_PLACEHOLDER;
        }

        if (contentType == null && !isLikelyText(bodyBytes)) {
            return BINARY_STREAM_PLACEHOLDER;
        }

        Charset charset = resolveCharset(contentType, response.getCharacterEncoding());
        return formatCapturedPayload(bodyBytes, response.isTruncated(), charset);
    }

    /**
     * 提取并安全清洗传统 ContentCachingResponseWrapper 响应载荷（向后兼容保留）
     */
    protected String extractResponseBody(ContentCachingResponseWrapper response) {
        String contentType = response.getContentType();
        if (isBinaryOrMultipart(contentType)) {
            return BINARY_STREAM_PLACEHOLDER;
        }

        byte[] bodyBytes = response.getContentAsByteArray();
        if (bodyBytes.length == 0) {
            return "";
        }

        if (contentType != null && !isTextOrJson(contentType)) {
            return BINARY_STREAM_PLACEHOLDER;
        }

        if (contentType == null && !isLikelyText(bodyBytes)) {
            return BINARY_STREAM_PLACEHOLDER;
        }

        Charset charset = resolveCharset(contentType, response.getCharacterEncoding());
        return formatPayload(bodyBytes, charset);
    }

    /**
     * 格式化载荷字节，执行安全截断与凭据掩码（包含截断边界未闭合敏感值尾部兜底掩码）
     */
    protected String formatPayload(byte[] bytes, Charset charset) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        int limit = resolveCaptureLimit();
        boolean truncated = bytes.length > limit;
        int lengthToDecode = truncated ? limit : bytes.length;
        String content = decodeSafe(bytes, lengthToDecode, truncated, charset);
        String masked = maskSensitiveData(content, this.sensitivePatterns, truncated);
        return truncated ? masked + TRUNCATED_SUFFIX : masked;
    }

    private String formatCapturedPayload(byte[] capturedBytes, boolean truncated, Charset charset) {
        if (capturedBytes == null || capturedBytes.length == 0) {
            return truncated ? TRUNCATED_SUFFIX.trim() : "";
        }
        int limit = resolveCaptureLimit();
        boolean effectiveTruncated = truncated || capturedBytes.length > limit;
        int lengthToDecode = Math.min(capturedBytes.length, limit);
        String content = decodeSafe(capturedBytes, lengthToDecode, effectiveTruncated, charset);
        String masked = maskSensitiveData(content, this.sensitivePatterns, effectiveTruncated);
        return effectiveTruncated ? masked + TRUNCATED_SUFFIX : masked;
    }

    private static String decodeSafe(byte[] bytes, int lengthToDecode, boolean truncated, Charset charset) {
        if (lengthToDecode <= 0) {
            return "";
        }
        if (!truncated) {
            return new String(bytes, 0, lengthToDecode, charset);
        }
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        int maxChars = Math.max(1, (int) Math.ceil(lengthToDecode * (double) decoder.maxCharsPerByte()));
        CharBuffer out = CharBuffer.allocate(maxChars);
        decoder.decode(ByteBuffer.wrap(bytes, 0, lengthToDecode), out, false);
        out.flip();
        return out.toString();
    }

    /**
     * 对 JSON、Form 与 XML 格式字符串中的敏感凭据执行正则掩码（含 XML CDATA 与截断边界未闭合值防泄露）
     *
     * @param payload 原始载荷字符串
     * @return 掩码后的载荷字符串
     */
    public static String maskSensitiveData(String payload) {
        return maskSensitiveData(payload, DEFAULT_PATTERNS, true);
    }

    private static String maskSensitiveData(String payload, SensitivePatterns patterns, boolean checkTruncatedTail) {
        if (payload == null || payload.isBlank()) {
            return payload;
        }
        String masked = patterns.jsonPattern().matcher(payload).replaceAll("$1\"***\"");
        masked = patterns.formPattern().matcher(masked).replaceAll("$1$2***");
        masked = patterns.xmlPattern().matcher(masked).replaceAll("$1***$3");
        if (checkTruncatedTail) {
            // 截断边界兜底：防止超长载荷刚好切在未闭合 JSON 字符串或未闭合 XML 标签内部导致凭据片段泄漏
            masked = patterns.truncatedJsonPattern().matcher(masked).replaceAll("$1\"***\"");
            masked = patterns.truncatedXmlPattern().matcher(masked).replaceAll("$1***");
        }
        return masked;
    }

    private static SensitivePatterns compileSensitivePatterns(Collection<String> fieldNames) {
        StringBuilder alt = new StringBuilder();
        Set<String> normalizedNames = new LinkedHashSet<>();
        for (String name : fieldNames) {
            if (name == null || name.isBlank()) {
                continue;
            }
            String trimmed = name.trim();
            normalizedNames.add(trimmed.toLowerCase(Locale.ROOT));
            if (alt.length() > 0) {
                alt.append('|');
            }
            alt.append(Pattern.quote(trimmed));
        }
        String group = alt.toString();
        Pattern jsonPattern = Pattern.compile(
                "(?i)(\"(?:" + group + ")\"\\s*:\\s*)(?:\"(?:\\\\.|[^\"\\\\])*\"|[^,}\\]\\s]+)",
                Pattern.CASE_INSENSITIVE
        );
        Pattern truncatedJsonPattern = Pattern.compile(
                "(?i)(\"(?:" + group + ")\"\\s*:\\s*)\"(?:\\\\.|[^\"\\\\])*$",
                Pattern.CASE_INSENSITIVE
        );
        Pattern formPattern = Pattern.compile(
                "(?i)(^|&)((?:" + group + ")=)([^&]*)",
                Pattern.CASE_INSENSITIVE
        );
        // 兼容普通文本及 <![CDATA[...]]> XML 标签
        Pattern xmlPattern = Pattern.compile(
                "(?i)(<(" + group + ")(?:\\s[^>]*)?>)(?:<!\\[CDATA\\[[\\s\\S]*?\\]\\]>|[^<]*)(</\\2>)",
                Pattern.CASE_INSENSITIVE
        );
        Pattern truncatedXmlPattern = Pattern.compile(
                "(?i)(<(?:" + group + ")(?:\\s[^>]*)?>)(?:<!\\[CDATA\\[[\\s\\S]*|[^<]*)$",
                Pattern.CASE_INSENSITIVE
        );
        return new SensitivePatterns(normalizedNames, jsonPattern, truncatedJsonPattern, formPattern, xmlPattern, truncatedXmlPattern);
    }

    private static String sanitizeSingleLine(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        boolean needsSanitize = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                needsSanitize = true;
                break;
            }
        }
        if (!needsSanitize) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            sb.append((c < 0x20 || c == 0x7F) ? ' ' : c);
        }
        return sb.toString();
    }

    /**
     * 校验是否为文本或 JSON 类型 MIME
     */
    public static boolean isTextOrJson(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return false;
        }
        String lower = contentType.toLowerCase(Locale.ROOT);
        return lower.contains("application/json")
                || lower.contains("application/problem+json")
                || lower.contains("application/xml")
                || lower.contains("text/xml")
                || lower.contains("+json")
                || lower.contains("+xml")
                || lower.contains("text/plain")
                || lower.contains("text/html")
                || lower.startsWith("text/")
                || lower.contains("application/x-www-form-urlencoded");
    }

    /**
     * 校验是否为表单提交
     */
    public static boolean isForm(String contentType) {
        return contentType != null && contentType.toLowerCase(Locale.ROOT).contains("application/x-www-form-urlencoded");
    }

    /**
     * 提取并归一化 Content-Type 基础媒体类型（剥离 {@code ;charset=...} 等参数并转为小写）
     *
     * @param contentType 原始 Content-Type 标头
     * @return 归一化后的媒体类型；为空时返回空串
     */
    public static String normalizeMediaType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return "";
        }
        int semicolonIndex = contentType.indexOf(';');
        String base = semicolonIndex >= 0 ? contentType.substring(0, semicolonIndex) : contentType;
        return base.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 校验是否为文件下载或 Office/CSV/PDF/归档等导出流媒体类型
     *
     * @param contentType 原始或已归一化的 Content-Type
     * @return true 表示属于常见下载/导出流媒体类型
     */
    public static boolean isDownloadOrExportContentType(String contentType) {
        String mediaType = normalizeMediaType(contentType);
        return !mediaType.isEmpty() && DOWNLOAD_EXPORT_CONTENT_TYPES.contains(mediaType);
    }

    /**
     * 校验是否为二进制流、大文件、导出文件、字体或分块传输流
     */
    public static boolean isBinaryOrMultipart(String contentType) {
        String mediaType = normalizeMediaType(contentType);
        if (mediaType.isEmpty()) {
            return false;
        }
        return mediaType.startsWith("multipart/")
                || mediaType.startsWith("image/")
                || mediaType.startsWith("audio/")
                || mediaType.startsWith("video/")
                || mediaType.startsWith("font/")
                || "text/event-stream".equals(mediaType)
                || isDownloadOrExportContentType(mediaType);
    }

    private static boolean isLikelyText(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return true;
        }
        int checkLen = Math.min(bytes.length, 128);
        for (int i = 0; i < checkLen; i++) {
            if (bytes[i] == 0) {
                return false;
            }
        }
        return true;
    }

    private Charset resolveCharset(String contentType, String characterEncoding) {
        if (contentType != null && !contentType.isBlank()) {
            try {
                Charset mediaCharset = MediaType.parseMediaType(contentType).getCharset();
                if (mediaCharset != null) {
                    if (StandardCharsets.ISO_8859_1.equals(mediaCharset) && isJsonMediaType(contentType)) {
                        return StandardCharsets.UTF_8;
                    }
                    return mediaCharset;
                }
            } catch (Exception ignored) {
            }
        }
        if (characterEncoding != null && !characterEncoding.isBlank()) {
            try {
                Charset charset = Charset.forName(characterEncoding);
                if (!StandardCharsets.ISO_8859_1.equals(charset)) {
                    return charset;
                }
            } catch (Exception ignored) {
            }
        }
        return StandardCharsets.UTF_8;
    }

    private static boolean isJsonMediaType(String contentType) {
        String mediaType = normalizeMediaType(contentType);
        return "application/json".equals(mediaType)
                || "application/problem+json".equals(mediaType)
                || mediaType.endsWith("+json");
    }

    private record SensitivePatterns(
            Set<String> normalizedNames,
            Pattern jsonPattern,
            Pattern truncatedJsonPattern,
            Pattern formPattern,
            Pattern xmlPattern,
            Pattern truncatedXmlPattern
    ) {
        boolean isSensitiveFieldName(String fieldName) {
            return fieldName != null && normalizedNames.contains(fieldName.trim().toLowerCase(Locale.ROOT));
        }
    }
}
