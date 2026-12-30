package io.github.atengk.boot.web.filter;

import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.trace.TraceFilter;
import io.github.atengk.boot.web.util.IpUtil;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 长耗时慢请求性能主动告警过滤器
 * <p>
 * 基于 {@code System.nanoTime()} 单调时钟统计同步与非流式异步 HTTP 请求真实执行耗时，
 * 超过配置阈值 {@code threshold} 时输出防 CRLF 单行 WARN 告警并发布 {@link SlowRequestEvent} 领域事件；
 * 严格以服务端响应状态与媒体类型核验 WebSocket 升级、SSE 事件流与附件/导出流下载，防止伪造请求头绕过监控。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-18
 */
public class SlowRequestFilter extends OncePerRequestFilter implements Ordered {

    private static final Logger log = LoggerFactory.getLogger(SlowRequestFilter.class);

    /**
     * 默认过滤器执行优先级：位于 PayloadLoggingFilter(+40) 之后，ETag(+70) 与 XssFilter(+80) 之前
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 50;

    private static final Duration DEFAULT_THRESHOLD = Duration.ofSeconds(3);
    private static final String UPGRADE_HEADER = "Upgrade";
    private static final String ACCEPT_HEADER = "Accept";
    private static final String CONTENT_TYPE_HEADER = "Content-Type";
    private static final String CONTENT_DISPOSITION_HEADER = "Content-Disposition";
    private static final String ATTACHMENT_DISPOSITION = "attachment";
    private static final String SSE_CONTENT_TYPE = "text/event-stream";
    private static final String OCTET_STREAM_CONTENT_TYPE = "application/octet-stream";

    private final Duration threshold;
    private final List<String> excludeUrls;
    private final boolean skipDownloadResponses;
    private final List<String> skipContentTypes;
    private final ApplicationEventPublisher eventPublisher;

    public SlowRequestFilter() {
        this(DEFAULT_THRESHOLD, Collections.emptyList(), true, Collections.emptyList(), null);
    }

    public SlowRequestFilter(Duration threshold) {
        this(threshold, Collections.emptyList(), true, Collections.emptyList(), null);
    }

    public SlowRequestFilter(WebProperties.SlowRequestProperties properties) {
        this(properties, null);
    }

    public SlowRequestFilter(WebProperties.SlowRequestProperties properties, ApplicationEventPublisher eventPublisher) {
        this(
                properties != null && properties.getThreshold() != null ? properties.getThreshold() : DEFAULT_THRESHOLD,
                properties != null && properties.getExcludeUrls() != null ? properties.getExcludeUrls() : Collections.emptyList(),
                properties == null || properties.isSkipDownloadResponses(),
                properties != null && properties.getSkipContentTypes() != null ? properties.getSkipContentTypes() : Collections.emptyList(),
                eventPublisher
        );
    }

    public SlowRequestFilter(Duration threshold, List<String> excludeUrls) {
        this(threshold, excludeUrls, true, Collections.emptyList(), null);
    }

    public SlowRequestFilter(Duration threshold,
                             List<String> excludeUrls,
                             boolean skipDownloadResponses,
                             List<String> skipContentTypes) {
        this(threshold, excludeUrls, skipDownloadResponses, skipContentTypes, null);
    }

    public SlowRequestFilter(Duration threshold,
                             List<String> excludeUrls,
                             boolean skipDownloadResponses,
                             List<String> skipContentTypes,
                             ApplicationEventPublisher eventPublisher) {
        this.threshold = (threshold != null && !threshold.isNegative()) ? threshold : DEFAULT_THRESHOLD;
        this.excludeUrls = excludeUrls != null ? new ArrayList<>(excludeUrls) : new ArrayList<>();
        this.skipDownloadResponses = skipDownloadResponses;
        this.skipContentTypes = normalizeSkipContentTypes(skipContentTypes);
        this.eventPublisher = eventPublisher;
    }

    private static List<String> normalizeSkipContentTypes(List<String> rawTypes) {
        if (rawTypes == null || rawTypes.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> normalized = new ArrayList<>();
        for (String type : rawTypes) {
            String mediaType = PayloadLoggingFilter.normalizeMediaType(type);
            if (!mediaType.isEmpty()) {
                normalized.add(mediaType);
            }
        }
        return normalized;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    public Duration getThreshold() {
        return threshold;
    }

    public List<String> getExcludeUrls() {
        return Collections.unmodifiableList(excludeUrls);
    }

    public boolean isSkipDownloadResponses() {
        return skipDownloadResponses;
    }

    public List<String> getSkipContentTypes() {
        return Collections.unmodifiableList(skipContentTypes);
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

        long startNanos = System.nanoTime();
        String capturedTraceId = TraceFilter.resolveTraceId(request);
        String capturedClientIp = IpUtil.getClientIp(request);
        try {
            filterChain.doFilter(request, response);
        } finally {
            if (request.isAsyncStarted()) {
                // 对非流式异步请求（如 Callable/DeferredResult）在异步完成时监测真实全链路耗时；SSE/下载流在出口照常跳过
                attachAsyncSlowMonitor(request, response, startNanos, capturedClientIp, capturedTraceId);
            } else if (!shouldSkip(request, response)) {
                evaluateAndAlert(request, response, startNanos, capturedClientIp, capturedTraceId);
            }
        }
    }

    private void attachAsyncSlowMonitor(HttpServletRequest request,
                                        HttpServletResponse response,
                                        long startNanos,
                                        String capturedClientIp,
                                        String capturedTraceId) {
        AtomicBoolean evaluated = new AtomicBoolean(false);
        try {
            request.getAsyncContext().addListener(new AsyncListener() {
                @Override
                public void onComplete(AsyncEvent event) {
                    if (evaluated.compareAndSet(false, true) && !shouldSkipNonAsyncCriteria(request, response)) {
                        evaluateAndAlert(request, response, startNanos, capturedClientIp, capturedTraceId);
                    }
                }

                @Override
                public void onTimeout(AsyncEvent event) {
                    if (evaluated.compareAndSet(false, true) && !shouldSkipNonAsyncCriteria(request, response)) {
                        evaluateAndAlert(request, response, startNanos, capturedClientIp, capturedTraceId);
                    }
                }

                @Override
                public void onError(AsyncEvent event) {
                    if (evaluated.compareAndSet(false, true) && !shouldSkipNonAsyncCriteria(request, response)) {
                        evaluateAndAlert(request, response, startNanos, capturedClientIp, capturedTraceId);
                    }
                }

                @Override
                public void onStartAsync(AsyncEvent event) {
                }
            });
        } catch (IllegalStateException ignored) {
            // 异步上下文已完成，跳过重复监听
        }
    }

    private void evaluateAndAlert(HttpServletRequest request,
                                  HttpServletResponse response,
                                  long startNanos,
                                  String capturedClientIp,
                                  String capturedTraceId) {
        long costTime = Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
        long thresholdMillis = threshold.toMillis();
        if (thresholdMillis >= 0 && costTime >= thresholdMillis) {
            logSlowRequest(request, response, costTime, thresholdMillis, capturedClientIp, capturedTraceId);
        }
    }

    /**
     * 判断当前请求是否匹配排除路径白名单（复用统一规范化路径匹配）
     *
     * @param request HTTP 请求
     * @return true 表示命中白名单需要排除
     */
    protected boolean isExcluded(HttpServletRequest request) {
        return ServletUtil.matchesAnyPath(request, excludeUrls);
    }

    /**
     * 判定是否应跳过慢请求日志记录（长连接、流式传输或异步挂起请求）
     *
     * @param request  HTTP 请求
     * @param response HTTP 响应
     * @return true 表示需要跳过日志输出
     */
    protected boolean shouldSkip(HttpServletRequest request, HttpServletResponse response) {
        if (request.isAsyncStarted()) {
            return true;
        }
        return shouldSkipNonAsyncCriteria(request, response);
    }

    private boolean shouldSkipNonAsyncCriteria(HttpServletRequest request, HttpServletResponse response) {
        if (isWebSocket(request, response)) {
            return true;
        }
        if (isEventStream(request, response)) {
            return true;
        }
        return skipDownloadResponses && isDownloadResponse(request, response);
    }

    /**
     * 严格基于服务端响应状态（101 Switching Protocols）或响应 Upgrade 头判定 WebSocket 升级，
     * 防止攻击者向普通 JSON/REST 接口伪造请求头 Upgrade/Connection 绕过慢请求监控
     */
    private boolean isWebSocket(HttpServletRequest request, HttpServletResponse response) {
        if (response.getStatus() == HttpServletResponse.SC_SWITCHING_PROTOCOLS) {
            return true;
        }
        String respUpgrade = response.getHeader(UPGRADE_HEADER);
        return respUpgrade != null && !respUpgrade.isBlank();
    }

    /**
     * 响应已声明 Content-Type 时严格以响应实际媒体类型为准，防止客户端伪造 Accept: text/event-stream
     * 遮蔽普通 JSON 慢请求或 SSE 错误回落 JSON 响应
     */
    private boolean isEventStream(HttpServletRequest request, HttpServletResponse response) {
        String respContentType = resolveResponseContentType(response);
        if (respContentType != null && !respContentType.isBlank()) {
            return SSE_CONTENT_TYPE.equals(PayloadLoggingFilter.normalizeMediaType(respContentType));
        }
        String reqAccept = request.getHeader(ACCEPT_HEADER);
        if (reqAccept != null && reqAccept.toLowerCase(Locale.ROOT).contains(SSE_CONTENT_TYPE)) {
            return true;
        }
        String reqContentType = request.getContentType();
        return reqContentType != null && reqContentType.toLowerCase(Locale.ROOT).contains(SSE_CONTENT_TYPE);
    }

    private boolean isDownloadResponse(HttpServletRequest request, HttpServletResponse response) {
        if (isAttachmentDisposition(response.getHeader(CONTENT_DISPOSITION_HEADER))) {
            return true;
        }
        String respContentType = resolveResponseContentType(response);
        if (respContentType != null && !respContentType.isBlank()) {
            return matchesDownloadOrCustomMime(respContentType);
        }
        String reqAccept = request.getHeader(ACCEPT_HEADER);
        if (reqAccept != null && reqAccept.toLowerCase(Locale.ROOT).contains(OCTET_STREAM_CONTENT_TYPE)) {
            return true;
        }
        String reqContentType = request.getContentType();
        return reqContentType != null && reqContentType.toLowerCase(Locale.ROOT).contains(OCTET_STREAM_CONTENT_TYPE);
    }

    private static String resolveResponseContentType(HttpServletResponse response) {
        String respContentType = response.getContentType();
        if (respContentType == null || respContentType.isBlank()) {
            respContentType = response.getHeader(CONTENT_TYPE_HEADER);
        }
        return respContentType;
    }

    private static boolean isAttachmentDisposition(String contentDisposition) {
        if (contentDisposition == null || contentDisposition.isBlank()) {
            return false;
        }
        int semicolonIndex = contentDisposition.indexOf(';');
        String directive = (semicolonIndex >= 0 ? contentDisposition.substring(0, semicolonIndex) : contentDisposition)
                .trim()
                .toLowerCase(Locale.ROOT);
        return ATTACHMENT_DISPOSITION.equals(directive);
    }

    private boolean matchesDownloadOrCustomMime(String contentType) {
        String mediaType = PayloadLoggingFilter.normalizeMediaType(contentType);
        if (mediaType.isEmpty()) {
            return false;
        }
        if (PayloadLoggingFilter.isDownloadOrExportContentType(mediaType)) {
            return true;
        }
        for (String configured : skipContentTypes) {
            if ("*".equals(configured)) {
                return true;
            }
            if (configured.endsWith("*")) {
                String prefix = configured.substring(0, configured.length() - 1);
                if (!prefix.isEmpty() && mediaType.startsWith(prefix)) {
                    return true;
                }
            } else if (mediaType.equals(configured)) {
                return true;
            }
        }
        return false;
    }

    private void logSlowRequest(HttpServletRequest request,
                                HttpServletResponse response,
                                long costTime,
                                long thresholdMillis,
                                String capturedClientIp,
                                String capturedTraceId) {
        String method = sanitizeLogField(request.getMethod() != null ? request.getMethod() : "UNKNOWN");
        String uri = sanitizeLogField(request.getRequestURI() != null ? request.getRequestURI() : "");
        int status = response.getStatus();
        String clientIp = sanitizeLogField((capturedClientIp != null && !capturedClientIp.isBlank()) ? capturedClientIp : "-");
        String traceId = (capturedTraceId != null && !capturedTraceId.isBlank())
                ? capturedTraceId
                : TraceFilter.resolveTraceId(request);
        String safeTraceId = sanitizeLogField((traceId != null && !traceId.isBlank()) ? traceId : "-");

        log.warn("[SLOW_REQUEST] 检测到慢 HTTP 请求: method=[{}], uri=[{}], status=[{}], cost=[{}ms], threshold=[{}ms], clientIp=[{}], traceId=[{}]",
                method, uri, status, costTime, thresholdMillis, clientIp, safeTraceId);

        if (eventPublisher != null) {
            try {
                eventPublisher.publishEvent(new SlowRequestEvent(
                        this, method, uri, status, costTime, thresholdMillis, clientIp, safeTraceId));
            } catch (Exception ex) {
                log.warn("发布 SlowRequestEvent 领域事件异常", ex);
            }
        }
    }

    private static String sanitizeLogField(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            sb.append((c < 0x20 || c == 0x7F) ? ' ' : c);
        }
        return sb.toString();
    }
}
