package io.github.atengk.boot.sample.auditdiff.config;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 样例 HTTP 请求用户与租户上下文提取过滤器
 * 从请求头 {@code X-User-Id} 与 {@code X-Tenant-Id} 注入上下文（缺省使用体验默认身份），并在 {@code finally} 严格清理防止线程复用污染
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 20)
public class AuditSampleContextFilter extends OncePerRequestFilter {

    private static final String HEADER_USER_ID = "X-User-Id";
    private static final String HEADER_TENANT_ID = "X-Tenant-Id";
    private static final String DEFAULT_USER_ID = "u-1001";
    private static final String DEFAULT_TENANT_ID = "tenant-demo";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String userId = resolveHeaderOrDefault(request.getHeader(HEADER_USER_ID), DEFAULT_USER_ID);
        String tenantId = resolveHeaderOrDefault(request.getHeader(HEADER_TENANT_ID), DEFAULT_TENANT_ID);
        UserContextHolder.setUserId(userId);
        TenantContextHolder.setTenantId(tenantId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            TenantContextHolder.clear();
            UserContextHolder.clear();
        }
    }

    private static String resolveHeaderOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }
}
