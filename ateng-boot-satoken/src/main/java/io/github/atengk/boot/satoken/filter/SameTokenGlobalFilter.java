package io.github.atengk.boot.satoken.filter;

import cn.dev33.satoken.exception.SameTokenInvalidException;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.satoken.interceptor.SameTokenCheckSupport;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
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
import java.util.regex.Pattern;

/**
 * 微服务集群内部全局 HTTP Same-Token 零信任校验过滤器
 * <p>
 * 当配置 {@code ateng.boot.satoken.same-token.global-check=true} 时挂载于 Servlet 过滤器链前沿
 * （优先级 {@link #ORDER} 晚于 {@code TraceFilter} 与 {@code ActuatorEndpointSecurityFilter}），
 * 对未命中白名单（{@code excludes}）的入站请求统一校验内网同源凭据，无需在业务 Controller 逐一标注
 * {@code @CheckSameToken}，拦截后返回与 {@code SaTokenExceptionHandler} 一致的 HTTP 200 + 403 Result 响应。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-28
 */
@Slf4j
public class SameTokenGlobalFilter extends OncePerRequestFilter implements Ordered {

    /**
     * 过滤器优先级：晚于 TraceFilter (+10) 与 ActuatorEndpointSecurityFilter (+20)，确保日志及返回体具备 TraceId
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 50;

    private static final Pattern MULTI_SLASH_PATTERN = Pattern.compile("/+");
    private static final String REJECT_MESSAGE = "微服务内部鉴权凭据无效或已失效";
    private static final String FALLBACK_REJECT_JSON = "{\"code\":403,\"msg\":\"" + REJECT_MESSAGE + "\"}";

    private final SaTokenProperties properties;
    private final AntPathMatcher pathMatcher = new AntPathMatcher();

    public SameTokenGlobalFilter(SaTokenProperties properties) {
        this.properties = properties;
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

        String normalizedPath = resolveNormalizedPath(request);
        if (isExcluded(normalizedPath, sameTokenProps.getExcludes())) {
            filterChain.doFilter(request, response);
            return;
        }

        try {
            SameTokenCheckSupport.validate(properties, request::getHeader, false);
            filterChain.doFilter(request, response);
        } catch (SameTokenInvalidException ex) {
            log.warn("全局 Same-Token 拦截 - 微服务内部鉴权凭据无效或缺失: uri={}", normalizedPath);
            writeRejectResponse(response);
        }
    }

    private String resolveNormalizedPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        String path = (contextPath != null && !contextPath.isEmpty() && uri != null && uri.startsWith(contextPath))
                ? uri.substring(contextPath.length())
                : uri;
        if (path == null || path.isEmpty()) {
            return "/";
        }
        String collapsed = MULTI_SLASH_PATTERN.matcher(path).replaceAll("/");
        return collapsed.startsWith("/") ? collapsed : "/" + collapsed;
    }

    private boolean isExcluded(String normalizedPath, List<String> excludes) {
        if (containsTraversalSegment(normalizedPath)) {
            return false;
        }
        if (excludes == null || excludes.isEmpty()) {
            return false;
        }
        for (String pattern : excludes) {
            if (pattern == null || pattern.isBlank()) {
                continue;
            }
            if (pathMatcher.match(pattern.trim(), normalizedPath)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsTraversalSegment(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String lower = path.toLowerCase(java.util.Locale.ROOT);
        return "..".equals(path)
                || path.startsWith("../")
                || path.endsWith("/..")
                || path.contains("/../")
                || path.indexOf(';') >= 0
                || path.indexOf('\\') >= 0
                || lower.contains("%2e")
                || lower.contains("%2f")
                || lower.contains("%5c");
    }

    private void writeRejectResponse(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("application/json;charset=UTF-8");
        Result<Void> result = Result.fail(CommonResultCode.FORBIDDEN.getCode(), REJECT_MESSAGE);
        String payload = Objects.requireNonNullElse(JsonUtil.toJsonString(result), FALLBACK_REJECT_JSON);
        response.getWriter().write(payload);
        response.getWriter().flush();
    }
}
