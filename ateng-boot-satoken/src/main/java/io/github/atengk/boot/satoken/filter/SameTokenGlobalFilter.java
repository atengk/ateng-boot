package io.github.atengk.boot.satoken.filter;

import cn.dev33.satoken.exception.SameTokenInvalidException;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.satoken.interceptor.SameTokenCheckSupport;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.util.SaTokenPathNormalizer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * 微服务集群内部全局 HTTP Same-Token 零信任校验过滤器
 * <p>
 * 当配置 {@code ateng.boot.satoken.same-token.global-check=true} 时挂载于 Servlet 过滤器链前沿
 * （优先级 {@link #ORDER} 为 {@code +25}，位于 {@code TraceFilter (+0)}、{@code SecurityHeadersFilter (+5)}、
 * {@code IpAccessControlFilter (+10)}、{@code CorsFilter / ActuatorEndpointSecurityFilter (+20)} 之后，
 * 且早于 {@code ContentCachingFilter (+30)}、{@code PayloadLoggingFilter (+40)} 与 {@code SlowRequestFilter (+50)}），
 * 依托 {@link SaTokenPathNormalizer} 精确剥离 {@code contextPath} 并拦截遍历变体，拒绝非法探测并返回统一 403 Result 响应。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-28
 */
@Slf4j
public class SameTokenGlobalFilter extends OncePerRequestFilter implements Ordered {

    /**
     * 过滤器优先级：晚于 Trace (+0)/SecurityHeaders (+5)/IpAccess (+10)/Cors 与 Actuator (+20)，
     * 早于 ContentCaching (+30)/PayloadLogging (+40)/SlowRequest (+50)
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 25;

    private static final String REJECT_MESSAGE = "微服务内部鉴权凭据无效或已失效";
    private static final String FALLBACK_REJECT_JSON = "{\"code\":403,\"msg\":\"" + REJECT_MESSAGE + "\"}";

    private final SaTokenProperties properties;
    private final SaTokenMetricsRecorder metricsRecorder;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public SameTokenGlobalFilter(SaTokenProperties properties) {
        this(properties, null);
    }

    public SameTokenGlobalFilter(SaTokenProperties properties, SaTokenMetricsRecorder metricsRecorder) {
        this.properties = properties;
        this.metricsRecorder = metricsRecorder;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        SaTokenProperties.SameTokenProperties sameTokenProps = properties != null ? properties.getSameToken() : null;
        if (sameTokenProps == null || !sameTokenProps.isEnabled() || !sameTokenProps.isGlobalCheck()) {
            filterChain.doFilter(request, response);
            return;
        }

        String rawUri = request.getRequestURI();
        String normalizedPath = SaTokenPathNormalizer.resolveRawNormalizedPath(request);
        if (isExcluded(rawUri, normalizedPath, sameTokenProps.getExcludes())) {
            filterChain.doFilter(request, response);
            return;
        }

        try {
            SameTokenCheckSupport.validate(properties, request::getHeader, false);
            filterChain.doFilter(request, response);
        } catch (SameTokenInvalidException ex) {
            recordRejection();
            log.warn("全局 Same-Token 拦截 - 微服务内部鉴权凭据无效或缺失: uri={}", normalizedPath);
            writeRejectResponse(response);
        }
    }

    private boolean isExcluded(String rawUri, String normalizedPath, List<String> excludes) {
        if (SaTokenPathNormalizer.containsTraversalRisk(rawUri)
                || SaTokenPathNormalizer.containsTraversalRisk(normalizedPath)) {
            return false;
        }
        if (excludes == null || excludes.isEmpty()) {
            return false;
        }
        for (String pattern : excludes) {
            String normalizedPattern = SaTokenPathNormalizer.normalizePattern(pattern);
            if (normalizedPattern != null && pathMatcher.match(normalizedPattern, normalizedPath)) {
                return true;
            }
        }
        return false;
    }

    private void writeRejectResponse(HttpServletResponse response) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/json;charset=UTF-8");
        Result<Void> result = Result.fail(CommonResultCode.FORBIDDEN.getCode(), REJECT_MESSAGE);
        String payload = Objects.requireNonNullElse(JsonUtil.toJsonString(result), FALLBACK_REJECT_JSON);
        response.getWriter().write(payload);
        response.getWriter().flush();
    }

    private void recordRejection() {
        SaTokenMetricsRecorder recorder = metricsRecorder != null ? metricsRecorder : SaTokenMetricsRecorder.Holder.get();
        try {
            recorder.recordRejection("same_token");
        } catch (Exception ignored) {
        }
    }
}
