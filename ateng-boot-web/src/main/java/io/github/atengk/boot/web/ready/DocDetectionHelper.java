package io.github.atengk.boot.web.ready;

import org.springframework.core.env.Environment;
import org.springframework.util.ClassUtils;

/**
 * 在线文档组件（Knife4j / SpringDoc OpenAPI）弱引用嗅探辅助工具
 *
 * @author Ateng
 * @since 2026-10-30
 */
final class DocDetectionHelper {

    private DocDetectionHelper() {
    }

    static boolean isKnife4jPresent(ClassLoader classLoader, Environment environment) {
        return ClassUtils.isPresent("com.github.xiaoymin.knife4j.spring.configuration.Knife4jAutoConfiguration", classLoader)
                || ClassUtils.isPresent("com.github.xiaoymin.knife4j.spring.extension.Knife4jOpenApiCustomizer", classLoader)
                || (environment != null && Boolean.parseBoolean(environment.getProperty("knife4j.enable", "false")));
    }

    static boolean isKnife4jEnabled(ClassLoader classLoader, Environment environment) {
        if (!isKnife4jPresent(classLoader, environment)) {
            return false;
        }
        if (environment != null && environment.getProperty("knife4j.production", Boolean.class, false)) {
            // Knife4j 官方生产屏蔽开关 knife4j.production=true 已开启，视为不对外暴露
            return false;
        }
        return environment != null ? environment.getProperty("knife4j.enable", Boolean.class, true) : true;
    }

    static boolean isSpringDocPresent(ClassLoader classLoader, Environment environment) {
        boolean classPresent = ClassUtils.isPresent("org.springdoc.core.properties.SpringDocConfigProperties", classLoader)
                || ClassUtils.isPresent("org.springdoc.webmvc.ui.SwaggerIndexTransformer", classLoader);
        if (classPresent) {
            return true;
        }
        if (environment == null) {
            return false;
        }
        // 类路径未引入 SpringDoc 时，仅当显式配置为开启状态（或自定义 UI 路径）才视为存在，避免配置 enabled=false 时误报
        boolean apiDocsExplicitlyTrue = Boolean.TRUE.equals(environment.getProperty("springdoc.api-docs.enabled", Boolean.class));
        boolean swaggerUiExplicitlyTrue = Boolean.TRUE.equals(environment.getProperty("springdoc.swagger-ui.enabled", Boolean.class));
        String customPath = environment.getProperty("springdoc.swagger-ui.path");
        return apiDocsExplicitlyTrue || swaggerUiExplicitlyTrue || (customPath != null && !customPath.isBlank());
    }

    static boolean isSpringDocEnabled(ClassLoader classLoader, Environment environment) {
        if (!isSpringDocPresent(classLoader, environment)) {
            return false;
        }
        if (environment == null) {
            return true;
        }
        boolean apiDocsEnabled = environment.getProperty("springdoc.api-docs.enabled", Boolean.class, true);
        boolean swaggerUiEnabled = environment.getProperty("springdoc.swagger-ui.enabled", Boolean.class, true);
        return apiDocsEnabled || swaggerUiEnabled;
    }

    static String resolveDocPath(Environment environment, ClassLoader classLoader) {
        if (isKnife4jEnabled(classLoader, environment)) {
            return "/doc.html";
        }
        if (isSpringDocPresent(classLoader, environment)) {
            boolean apiDocsEnabled = environment != null ? environment.getProperty("springdoc.api-docs.enabled", Boolean.class, true) : true;
            boolean swaggerUiEnabled = environment != null ? environment.getProperty("springdoc.swagger-ui.enabled", Boolean.class, true) : true;
            if (apiDocsEnabled && swaggerUiEnabled) {
                String customPath = environment != null ? environment.getProperty("springdoc.swagger-ui.path") : null;
                if (customPath != null && !customPath.isBlank()) {
                    String trimmed = customPath.trim();
                    return trimmed.startsWith("/") ? trimmed : ("/" + trimmed);
                }
                return "/swagger-ui/index.html";
            }
        }
        return null;
    }
}
