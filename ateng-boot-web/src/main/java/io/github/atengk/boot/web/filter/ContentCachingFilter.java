package io.github.atengk.boot.web.filter;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.web.trace.TraceFilter;
import io.github.atengk.boot.web.util.ServletUtil;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.util.unit.DataSize;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 通用请求体缓存与防爆过滤器
 * 针对非文件上传、非表单且非二进制直传的写请求（POST/PUT/PATCH 以及携带请求体的 DELETE）
 * 自动将 HttpServletRequest 升级为可重复读取的 {@link CachedBodyHttpServletRequest}，
 * 内置排除路径白名单、防重包装判定及请求体最大载荷上限快速失败屏障
 *
 * @author Ateng
 * @since 2026-10-18
 */
public class ContentCachingFilter extends OncePerRequestFilter implements Ordered {

    /**
     * 默认过滤器执行优先级：置于 TraceFilter(+0)、SecurityHeadersFilter(+5)、IpAccessControlFilter(+10)、CorsFilter(+20) 之后，早于下游日志审计过滤器
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 30;

    private final int maxBodySize;
    private final List<String> excludeUrls;
    private final boolean useHttpStatus;

    public ContentCachingFilter() {
        this(CachedBodyHttpServletRequest.DEFAULT_MAX_BODY_SIZE, Collections.emptyList(), false);
    }

    public ContentCachingFilter(int maxBodySize) {
        this(maxBodySize, Collections.emptyList(), false);
    }

    public ContentCachingFilter(DataSize maxBodySize) {
        this(maxBodySize != null ? CachedBodyHttpServletRequest.resolveSafeLimit(maxBodySize.toBytes())
                : CachedBodyHttpServletRequest.DEFAULT_MAX_BODY_SIZE, Collections.emptyList(), false);
    }

    public ContentCachingFilter(DataSize maxBodySize, List<String> excludeUrls, boolean useHttpStatus) {
        this(maxBodySize != null ? CachedBodyHttpServletRequest.resolveSafeLimit(maxBodySize.toBytes())
                : CachedBodyHttpServletRequest.DEFAULT_MAX_BODY_SIZE, excludeUrls, useHttpStatus);
    }

    public ContentCachingFilter(int maxBodySize, List<String> excludeUrls, boolean useHttpStatus) {
        this.maxBodySize = CachedBodyHttpServletRequest.resolveSafeLimit(maxBodySize);
        this.excludeUrls = excludeUrls != null ? List.copyOf(excludeUrls) : Collections.emptyList();
        this.useHttpStatus = useHttpStatus;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    /**
     * 获取请求体最大缓存字节数上限
     *
     * @return 最大字节数
     */
    public int getMaxBodySize() {
        return maxBodySize;
    }

    /**
     * 获取排除缓存路径白名单
     *
     * @return 不可变路径列表
     */
    public List<String> getExcludeUrls() {
        return excludeUrls;
    }

    /**
     * 将原始请求升级包装为可重复读请求包装器
     *
     * @param request 原始 HTTP 请求
     * @return 可重读包装器
     * @throws IOException 发生 IO 读取异常时抛出
     */
    protected HttpServletRequest wrapRequest(HttpServletRequest request) throws IOException {
        return new CachedBodyHttpServletRequest(request, this.maxBodySize);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (ServletUtil.matchesAnyPath(request, this.excludeUrls)) {
            filterChain.doFilter(request, response);
            return;
        }
        if (shouldCacheRequest(request)
                && WebUtils.getNativeRequest(request, CachedBodyHttpServletRequest.class) == null) {
            HttpServletRequest wrappedRequest;
            try {
                wrappedRequest = wrapRequest(request);
            } catch (BusinessException e) {
                writePayloadTooLargeFallback(request, response, e, this.useHttpStatus);
                return;
            }
            filterChain.doFilter(wrappedRequest, response);
        } else {
            filterChain.doFilter(request, response);
        }
    }

    /**
     * 判断当前请求是否应被包装为可重读请求体
     */
    static boolean shouldCacheRequest(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        String contentType = request.getContentType();
        if (contentType != null) {
            String lower = contentType.toLowerCase(Locale.ROOT);
            if (lower.startsWith("multipart/") || lower.startsWith("application/x-www-form-urlencoded")) {
                return false;
            }
            if (PayloadLoggingFilter.isBinaryOrMultipart(contentType)) {
                return false;
            }
        }
        String method = request.getMethod();
        if ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method)) {
            return true;
        }
        // 支持携带 JSON/文本请求体的 DELETE 请求（如批量删除接口配合 @ApiSign / @ApiDecrypt）
        if ("DELETE".equalsIgnoreCase(method)) {
            if (request.getContentLengthLong() > 0L) {
                return true;
            }
            String transferEncoding = request.getHeader("Transfer-Encoding");
            return transferEncoding != null && transferEncoding.toLowerCase(Locale.ROOT).contains("chunked");
        }
        return false;
    }

    static void writePayloadTooLargeFallback(HttpServletRequest request,
                                             HttpServletResponse response,
                                             BusinessException e,
                                             boolean useHttpStatus) throws IOException {
        if (response == null || response.isCommitted()) {
            return;
        }
        String traceHeader = TraceFilter.resolveHeaderName(request);
        String traceId = TraceFilter.resolveTraceId(request);
        if (traceId != null && !traceId.isBlank() && !response.containsHeader(traceHeader)) {
            response.setHeader(traceHeader, traceId);
        }
        int httpStatus = useHttpStatus ? HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE : HttpServletResponse.SC_OK;
        ServletUtil.writeJson(response, httpStatus, Result.fail(e.getCode(), e.getMsg()));
    }
}
