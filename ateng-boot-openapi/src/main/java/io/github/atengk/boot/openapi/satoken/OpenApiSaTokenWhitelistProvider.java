package io.github.atengk.boot.openapi.satoken;

import io.github.atengk.boot.openapi.properties.OpenApiProperties;
import io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * OpenAPI 文档入口最小权限动态白名单提供者
 * <p>
 * 实现 {@link SaTokenWhitelistProvider} SPI：仅在 OpenAPI 总开关与 {@code auto-whitelist} 均为开启状态时，
 * 按当前实际启用的能力（基础 Swagger/OpenAPI 入口、{@code redirect-docs}、{@code export.enabled}
 * 及合法自定义的 {@code springdoc.swagger-ui.path} / {@code springdoc.api-docs.path}）动态向
 * Sa-Token 路由拦截器注册放行路径，并严格拦截根路径与危险通配误配置。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
public class OpenApiSaTokenWhitelistProvider implements SaTokenWhitelistProvider {

    private static final Logger log = LoggerFactory.getLogger(OpenApiSaTokenWhitelistProvider.class);

    private static final String SPRINGDOC_SWAGGER_UI_PATH_KEY = "springdoc.swagger-ui.path";
    private static final String SPRINGDOC_API_DOCS_PATH_KEY = "springdoc.api-docs.path";

    private final OpenApiProperties properties;
    private final Environment environment;

    public OpenApiSaTokenWhitelistProvider(OpenApiProperties properties, Environment environment) {
        this.properties = properties;
        this.environment = environment;
    }

    @Override
    public Set<String> getWhitelist() {
        if (properties != null && (!properties.isEnabled() || !properties.getSatoken().isAutoWhitelist())) {
            return Collections.emptySet();
        }

        Set<String> paths = new LinkedHashSet<>();
        // 1. 基础 SpringDoc 与 Swagger UI 静态入口
        paths.add("/swagger-ui.html");
        paths.add("/swagger-ui");
        paths.add("/swagger-ui/**");
        paths.add("/v3/api-docs");
        paths.add("/v3/api-docs/**");
        paths.add("/webjars/**");
        paths.add("/swagger-resources/**");

        // 2. 条件入口：仅在开启友好重定向或离线导出时才放行对应路径
        if (properties == null || properties.isRedirectDocs()) {
            paths.add("/docs");
            paths.add("/doc");
        }
        if (properties != null && properties.getExport().isEnabled()) {
            paths.add("/docs/export/**");
        }

        // 3. 兼容自定义 SpringDoc 路径配置并执行防全站误放行守卫
        appendCustomApiDocsPath(paths);
        appendCustomSwaggerUiPath(paths);

        return Collections.unmodifiableSet(paths);
    }

    private void appendCustomApiDocsPath(Set<String> paths) {
        String customPath = normalizeSafePath(bindStringProperty(SPRINGDOC_API_DOCS_PATH_KEY), SPRINGDOC_API_DOCS_PATH_KEY);
        if (customPath == null) {
            return;
        }
        paths.add(customPath);
        paths.add(customPath + "/**");
    }

    private void appendCustomSwaggerUiPath(Set<String> paths) {
        String customPath = normalizeSafePath(bindStringProperty(SPRINGDOC_SWAGGER_UI_PATH_KEY), SPRINGDOC_SWAGGER_UI_PATH_KEY);
        if (customPath == null) {
            return;
        }
        paths.add(customPath);
        int lastSlash = customPath.lastIndexOf('/');
        String lastSegment = lastSlash >= 0 ? customPath.substring(lastSlash + 1) : customPath;
        if (!lastSegment.contains(".") && !lastSegment.contains("*")) {
            paths.add(customPath + "/**");
        }
    }

    private String bindStringProperty(String key) {
        if (environment == null || !StringUtils.hasText(key)) {
            return null;
        }
        try {
            return Binder.get(environment).bind(key, String.class).orElse(null);
        } catch (Exception ignored) {
            try {
                return environment.getProperty(key);
            } catch (Exception ex) {
                log.debug("Failed to read custom OpenAPI path property [{}]: {}", key, ex.getMessage());
                return null;
            }
        }
    }

    private static String normalizeSafePath(String rawPath, String propertyKey) {
        if (!StringUtils.hasText(rawPath)) {
            return null;
        }
        String normalized = rawPath.trim().replaceAll("/+", "/");
        if (!normalized.startsWith("/")) {
            normalized = "/" + normalized;
        }
        while (normalized.length() > 1 && normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if ("/".equals(normalized)
                || normalized.contains("..")
                || normalized.contains("*")
                || normalized.contains("?")
                || normalized.contains(";")
                || normalized.chars().anyMatch(Character::isWhitespace)) {
            log.warn("Ignored unsafe custom OpenAPI whitelist path from [{}]: [{}]", propertyKey, rawPath);
            return null;
        }
        return normalized;
    }
}
