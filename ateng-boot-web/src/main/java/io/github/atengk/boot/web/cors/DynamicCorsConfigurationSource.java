package io.github.atengk.boot.web.cors;

import io.github.atengk.boot.web.properties.WebProperties;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

import java.util.Collections;
import java.util.Objects;

/**
 * 动态跨域配置源实现
 * <p>
 * 实现 Spring 原生 {@link CorsConfigurationSource}，基于 {@link CorsOriginProvider} 实施请求时动态校验与凭据安全反射：
 * 1. 当客户端未携带 {@code Origin}（非跨域或同源请求）时返回 {@code null}；
 * 2. 当携带非法或未授信 {@code Origin}（或 {@code allowCredentials=true} 时为 {@code "null"}/{@code "*"}/畸形源）时，
 * 返回空 {@link CorsConfiguration}，使 Spring {@code DefaultCorsProcessor} 对跨域预检与实际非预检请求均执行 403 阻断；
 * 3. 来源合法时严格反射具体 {@code Origin}，禁止在开启凭据时反射通配符。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class DynamicCorsConfigurationSource implements CorsConfigurationSource {

    /**
     * 共享只读空跨域配置：驱动 Spring DefaultCorsProcessor 拒绝非法跨域预检与实际请求（403）
     */
    private static final CorsConfiguration DENY_CORS_CONFIGURATION = new CorsConfiguration();

    private final CorsOriginProvider originProvider;
    private final WebProperties.CorsProperties properties;

    public DynamicCorsConfigurationSource(CorsOriginProvider originProvider,
                                          WebProperties.CorsProperties properties) {
        this.originProvider = Objects.requireNonNull(originProvider, "CorsOriginProvider must not be null");
        this.properties = Objects.requireNonNull(properties, "CorsProperties must not be null");
    }

    @Override
    public CorsConfiguration getCorsConfiguration(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String origin = request.getHeader("Origin");
        if (!StringUtils.hasText(origin)) {
            return null;
        }

        String trimmedOrigin = origin.trim();
        // 双重 Fail-Closed 防卫：无论自定义 CorsOriginProvider 如何实现，拒绝非法格式/null/通配符/未授权协议/黑名单协议源反射
        if (DefaultCorsOriginProvider.parseStrictOrigin(trimmedOrigin, properties.getAllowedCustomSchemes()) == null) {
            return DENY_CORS_CONFIGURATION;
        }

        // 委托 SPI 动态校验来源
        if (!originProvider.isAllowed(trimmedOrigin)) {
            return DENY_CORS_CONFIGURATION;
        }

        // 来源合法，动态构建 CorsConfiguration 并安全反射真实 Origin
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(Collections.singletonList(trimmedOrigin));

        if (properties.getAllowedMethods() != null && !properties.getAllowedMethods().isEmpty()) {
            config.setAllowedMethods(properties.getAllowedMethods());
        }
        if (properties.getAllowedHeaders() != null && !properties.getAllowedHeaders().isEmpty()) {
            config.setAllowedHeaders(properties.getAllowedHeaders());
        }
        if (properties.getExposedHeaders() != null && !properties.getExposedHeaders().isEmpty()) {
            config.setExposedHeaders(properties.getExposedHeaders());
        }
        if (properties.getAllowCredentials() != null) {
            config.setAllowCredentials(properties.getAllowCredentials());
        }
        if (properties.getMaxAge() != null) {
            config.setMaxAge(properties.getMaxAge().toSeconds());
        }

        return config;
    }
}
