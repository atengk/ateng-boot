package io.github.atengk.boot.web.version.interceptor;

import io.github.atengk.boot.web.version.annotation.ApiVersion;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * API 版本废弃治理拦截器（遵循 RFC 8594）
 * <p>
 * 当命中的控制器方法或类标注了 {@code @ApiVersion(deprecated = true)} 时，自动向响应头注入
 * {@code Deprecation: true} 与可选的 {@code Sunset} 计划下线时间头，辅助客户端平滑迁移升级。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-25
 */
public class ApiVersionDeprecationInterceptor implements HandlerInterceptor {

    public static final String HEADER_DEPRECATION = "Deprecation";
    public static final String HEADER_SUNSET = "Sunset";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod handlerMethod) || response == null || response.isCommitted()) {
            return true;
        }
        ApiVersion apiVersion = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getMethod(), ApiVersion.class);
        if (apiVersion == null) {
            apiVersion = AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getBeanType(), ApiVersion.class);
        }
        if (apiVersion == null || !apiVersion.deprecated()) {
            return true;
        }
        if (!response.containsHeader(HEADER_DEPRECATION)) {
            response.setHeader(HEADER_DEPRECATION, "true");
        }
        String sunset = sanitizeHeaderValue(apiVersion.sunset());
        if (StringUtils.hasText(sunset) && !response.containsHeader(HEADER_SUNSET)) {
            response.setHeader(HEADER_SUNSET, sunset);
        }
        return true;
    }

    private static String sanitizeHeaderValue(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.replace("\r", "").replace("\n", "").trim();
    }
}
