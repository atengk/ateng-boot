package io.github.atengk.boot.sample.workflow.config;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 工作流示例上下文透传过滤器
 * <p>
 * 演示网关或鉴权过滤器从请求头 {@code X-Tenant-Id} / {@code X-User-Id}
 * 提取租户与操作人身份并注入 Core 四维上下文（请求结束于 {@code finally} 确定性清理）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class WorkflowSampleContextFilter extends OncePerRequestFilter {

    /**
     * 租户标识请求头名称
     */
    public static final String HEADER_TENANT_ID = "X-Tenant-Id";

    /**
     * 当前操作人标识请求头名称
     */
    public static final String HEADER_USER_ID = "X-User-Id";

    /**
     * 默认体验租户标识
     */
    public static final String DEFAULT_TENANT_ID = "tenant-demo";

    /**
     * 默认体验发起人标识
     */
    public static final String DEFAULT_USER_ID = "alice";

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String tenantHeader = request.getHeader(HEADER_TENANT_ID);
        String userHeader = request.getHeader(HEADER_USER_ID);
        String tenantId = StringUtils.hasText(tenantHeader) ? tenantHeader.trim() : DEFAULT_TENANT_ID;
        String userId = StringUtils.hasText(userHeader) ? userHeader.trim() : DEFAULT_USER_ID;

        TenantContextHolder.setTenantId(tenantId);
        UserContextHolder.set(userId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            UserContextHolder.clear();
            TenantContextHolder.clear();
        }
    }
}
