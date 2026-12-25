package io.github.atengk.boot.web.trace;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.web.properties.WebProperties;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * HTTP 请求全生命周期链路追踪过滤器
 * <p>
 * 提取并严格校验入站链路追踪标识（支持自定义头、W3C {@code traceparent} 与已有 MDC 复用），
 * 注入日志 MDC、请求属性与响应头，覆盖 {@code REQUEST}/{@code ASYNC}/{@code ERROR} 分发防止异步与错误链路断裂，
 * 并依托幂等 {@link AsyncListener} 精准维护在途 HTTP 请求计数，动态排除优雅停机控制面路径防排空自锁。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-15
 */
public class TraceFilter extends OncePerRequestFilter implements Ordered {

    /**
     * 默认 MDC 键名
     */
    public static final String MDC_TRACE_ID_KEY = "traceId";

    /**
     * 默认链路追踪响应头键名
     */
    public static final String DEFAULT_HEADER = "X-Trace-Id";

    /**
     * W3C Trace Context 标准入站请求头名
     */
    public static final String W3C_TRACEPARENT_HEADER = "traceparent";

    /**
     * 挂载于 HttpServletRequest 的本次请求确定性 TraceId 属性键（供 ASYNC/ERROR 分发与下游组件复用）
     */
    public static final String TRACE_ID_ATTRIBUTE = TraceFilter.class.getName() + ".TRACE_ID";

    /**
     * 挂载于 HttpServletRequest 的实际生效追踪头名称属性键（供下游异常/缓存/日志过滤器动态读取）
     */
    public static final String TRACE_HEADER_ATTRIBUTE = TraceFilter.class.getName() + ".TRACE_HEADER";

    /**
     * 默认过滤器执行优先级：最高优先级确保最先进入并在出口最后清理
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE;

    private static final int DEFAULT_MAX_TRACE_ID_LENGTH = 64;
    private static final String ACTUATOR_PRE_STOP_PATH = "/actuator/pre-stop";
    private static final String ACTUATOR_PRE_STOP_CAMEL_PATH = "/actuator/preStop";
    private static final String DEFAULT_MVC_PRE_STOP_PATH = "/pre-stop";
    private static final String ZERO_W3C_TRACE_ID = "00000000000000000000000000000000";

    private final WebProperties webProperties;
    private final Environment environment;

    /**
     * 当前在途 HTTP 请求计数器（含未完成的异步请求）
     */
    private final AtomicLong activeRequests = new AtomicLong(0L);

    public TraceFilter(WebProperties webProperties) {
        this(webProperties, null);
    }

    public TraceFilter(WebProperties webProperties, Environment environment) {
        this.webProperties = webProperties != null ? webProperties : new WebProperties();
        this.environment = environment;
    }

    /**
     * 解析当前 HTTP 请求生效的链路追踪响应头名称（优先读取 TraceFilter 挂载的动态属性，回退默认 X-Trace-Id）
     *
     * @param request HTTP 请求对象（允许为 null）
     * @return 生效的追踪头名称
     */
    public static String resolveHeaderName(HttpServletRequest request) {
        if (request != null) {
            Object attr = request.getAttribute(TRACE_HEADER_ATTRIBUTE);
            if (attr instanceof String header && !header.isBlank()) {
                return header;
            }
        }
        return DEFAULT_HEADER;
    }

    /**
     * 解析当前 HTTP 请求生效的追踪标识（依次查 MDC、请求属性、请求头）
     *
     * @param request HTTP 请求对象（允许为 null）
     * @return 追踪标识；缺失返回 null
     */
    public static String resolveTraceId(HttpServletRequest request) {
        String mdc = MDC.get(MDC_TRACE_ID_KEY);
        if (mdc != null && !mdc.isBlank()) {
            return mdc;
        }
        if (request != null) {
            Object attr = request.getAttribute(TRACE_ID_ATTRIBUTE);
            if (attr instanceof String attrTrace && !attrTrace.isBlank()) {
                return attrTrace;
            }
            String headerName = resolveHeaderName(request);
            String headerVal = request.getHeader(headerName);
            if (headerVal != null && !headerVal.isBlank()) {
                return headerVal;
            }
        }
        return null;
    }

    /**
     * 获取当前仍在处理中的在途 HTTP 请求数
     *
     * @return 当前活跃请求数量
     */
    public long getActiveRequestCount() {
        return activeRequests.get();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        WebProperties.TraceProperties traceProps = webProperties != null ? webProperties.getTrace() : null;
        String headerName = traceProps != null ? traceProps.getHeader() : null;
        if (headerName == null || headerName.isBlank()) {
            headerName = DEFAULT_HEADER;
        }

        int configuredMax = traceProps != null ? traceProps.getMaxLength() : DEFAULT_MAX_TRACE_ID_LENGTH;
        int maxLength = configuredMax > 0 ? configuredMax : DEFAULT_MAX_TRACE_ID_LENGTH;

        // 1. 解析并持久化本次请求确定性 TraceId（ASYNC/ERROR 分发优先复用首次确定的 TraceId，避免链路分裂）
        String traceId = resolveOrCreateTraceId(request, traceProps, headerName, maxLength);
        request.setAttribute(TRACE_ID_ATTRIBUTE, traceId);
        request.setAttribute(TRACE_HEADER_ATTRIBUTE, headerName);

        String previousMdc = MDC.get(MDC_TRACE_ID_KEY);
        boolean reuseExisting = traceProps == null || traceProps.isReuseExistingMdc();
        boolean hadOuterMdc = reuseExisting && previousMdc != null && previousMdc.equals(traceId);

        // 2. 注入日志上下文 MDC 与 HTTP 响应头
        MDC.put(MDC_TRACE_ID_KEY, traceId);
        if (!response.isCommitted()) {
            response.setHeader(headerName, traceId);
        }

        // 3. 仅对初始业务请求（排除 ASYNC/ERROR 二次分发及停机控制面路径）递增在途计数
        DispatcherType dispatcherType = request.getDispatcherType();
        boolean isInitialDispatch = dispatcherType == null || dispatcherType == DispatcherType.REQUEST;
        boolean trackInFlight = isInitialDispatch && !isShutdownControlPlaneRequest(request);
        AtomicBoolean decremented = trackInFlight ? new AtomicBoolean(false) : null;
        if (trackInFlight) {
            activeRequests.incrementAndGet();
        }

        boolean asyncDeferred = false;
        try {
            filterChain.doFilter(request, response);
            if (trackInFlight && request.isAsyncStarted()) {
                asyncDeferred = attachAsyncCompletionDecrement(request, decremented);
            }
        } finally {
            if (trackInFlight && !asyncDeferred) {
                decrementOnce(decremented);
            }
            // 4. 严格清理/还原当前线程 MDC 追踪标识，防止线程池复用污染
            if (hadOuterMdc) {
                MDC.put(MDC_TRACE_ID_KEY, previousMdc);
            } else {
                MDC.remove(MDC_TRACE_ID_KEY);
            }
        }
    }

    private String resolveOrCreateTraceId(HttpServletRequest request,
                                          WebProperties.TraceProperties traceProps,
                                          String headerName,
                                          int maxLength) {
        // (1) ASYNC / ERROR 二次分发优先复用请求属性中首次确定的 traceId
        Object existingAttr = request.getAttribute(TRACE_ID_ATTRIBUTE);
        if (existingAttr instanceof String attrTrace && isValidTraceId(attrTrace, maxLength)) {
            return attrTrace;
        }
        // (2) 主追踪请求头
        String inboundTraceId = request.getHeader(headerName);
        if (isValidTraceId(inboundTraceId, maxLength)) {
            return inboundTraceId;
        }
        // (3) 兼容解析 W3C traceparent 请求头（00-<32hex>-<16hex>-<2hex>）
        if (traceProps == null || traceProps.isAcceptW3cTraceparent()) {
            String w3cTraceId = extractW3cTraceId(request.getHeader(W3C_TRACEPARENT_HEADER));
            if (isValidTraceId(w3cTraceId, maxLength)) {
                return w3cTraceId;
            }
        }
        // (4) 无缝复用外部追踪框架（如 Micrometer Tracing / OpenTelemetry）已写入的合法 MDC traceId
        if (traceProps == null || traceProps.isReuseExistingMdc()) {
            String existingMdc = MDC.get(MDC_TRACE_ID_KEY);
            if (isValidTraceId(existingMdc, maxLength)) {
                return existingMdc;
            }
        }
        // (5) 生成无锁 32 位安全 UUID
        return IdUtil.fastSimpleUUID();
    }

    private boolean attachAsyncCompletionDecrement(HttpServletRequest request, AtomicBoolean decremented) {
        try {
            request.getAsyncContext().addListener(new AsyncListener() {
                @Override
                public void onComplete(AsyncEvent event) {
                    decrementOnce(decremented);
                }

                @Override
                public void onTimeout(AsyncEvent event) {
                    decrementOnce(decremented);
                }

                @Override
                public void onError(AsyncEvent event) {
                    decrementOnce(decremented);
                }

                @Override
                public void onStartAsync(AsyncEvent event) {
                }
            });
            return true;
        } catch (IllegalStateException ex) {
            // 异步上下文已在返回前结束，交由 finally 立即扣减
            return false;
        }
    }

    private void decrementOnce(AtomicBoolean decremented) {
        if (decremented != null && decremented.compareAndSet(false, true)) {
            activeRequests.decrementAndGet();
        }
    }

    /**
     * 解析 W3C Trace Context {@code traceparent} 标头并提取 32 位十六进制 trace-id
     *
     * @param traceparent 原始 traceparent 请求头值
     * @return 合法的 32 位十六进制小写 trace-id；格式不合法或全零返回 null
     */
    public static String extractW3cTraceId(String traceparent) {
        if (traceparent == null || traceparent.isBlank()) {
            return null;
        }
        String trimmed = traceparent.trim();
        String[] parts = trimmed.split("-");
        if (parts.length < 4) {
            return null;
        }
        String version = parts[0];
        String traceId = parts[1];
        String parentId = parts[2];
        String flags = parts[3];
        if (version.length() != 2 || "ff".equalsIgnoreCase(version)
                || traceId.length() != 32 || parentId.length() != 16 || flags.length() != 2) {
            return null;
        }
        if (!isHex(version) || !isHex(traceId) || !isHex(parentId) || !isHex(flags)) {
            return null;
        }
        String lowerTraceId = traceId.toLowerCase(Locale.ROOT);
        if (ZERO_W3C_TRACE_ID.equals(lowerTraceId)) {
            return null;
        }
        return lowerTraceId;
    }

    private static boolean isHex(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    static boolean isValidTraceId(String traceId, int maxLength) {
        if (traceId == null || traceId.isEmpty() || traceId.length() > maxLength) {
            return false;
        }
        for (int i = 0; i < traceId.length(); i++) {
            char c = traceId.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.' || c == ':';
            if (!allowed) {
                return false;
            }
        }
        return true;
    }

    private boolean isShutdownControlPlaneRequest(HttpServletRequest request) {
        WebProperties.GracefulShutdownProperties shutdownProps =
                webProperties != null ? webProperties.getShutdown() : null;
        if (shutdownProps != null && !shutdownProps.isEnabled()) {
            return false;
        }
        String path = ServletUtil.resolveNormalizedPath(request);
        if (DEFAULT_MVC_PRE_STOP_PATH.equals(path)
                || ACTUATOR_PRE_STOP_PATH.equals(path)
                || ACTUATOR_PRE_STOP_CAMEL_PATH.equals(path)) {
            return true;
        }
        String configuredMvcPath = shutdownProps != null ? shutdownProps.getMvcEndpointPath() : null;
        if (configuredMvcPath != null && !configuredMvcPath.isBlank()) {
            String normalizedConfigured = ServletUtil.normalizePath(configuredMvcPath);
            if (!"/".equals(normalizedConfigured) && normalizedConfigured.equals(path)) {
                return true;
            }
        }
        // 动态感知自定义 management.endpoints.web.base-path 与 path-mapping，避免控制面请求自计数活锁
        if (environment != null) {
            for (String dynamicPath : resolveDynamicActuatorPreStopPaths()) {
                if (dynamicPath.equals(path)) {
                    return true;
                }
            }
        }
        return false;
    }

    private Set<String> resolveDynamicActuatorPreStopPaths() {
        Set<String> paths = new LinkedHashSet<>();
        String basePath = environment.getProperty("management.endpoints.web.base-path", "/actuator");
        String normalizedBase = ServletUtil.normalizePath(basePath);
        String prefix = "/".equals(normalizedBase) ? "" : normalizedBase;
        paths.add(ServletUtil.normalizePath(prefix + "/pre-stop"));
        paths.add(ServletUtil.normalizePath(prefix + "/preStop"));

        String mappedCamel = environment.getProperty("management.endpoints.web.path-mapping.preStop");
        if (mappedCamel != null && !mappedCamel.isBlank()) {
            paths.add(ServletUtil.normalizePath(prefix + "/" + mappedCamel.trim()));
        }
        String mappedKebab = environment.getProperty("management.endpoints.web.path-mapping.pre-stop");
        if (mappedKebab != null && !mappedKebab.isBlank()) {
            paths.add(ServletUtil.normalizePath(prefix + "/" + mappedKebab.trim()));
        }
        return paths;
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilterErrorDispatch() {
        return false;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
