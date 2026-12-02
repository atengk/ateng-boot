package io.github.atengk.boot.openapi.env;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * OpenAPI 总开关关闭时的 SpringDoc 双关防呆环境后处理器
 * <p>
 * 在 {@code ConfigDataEnvironmentPostProcessor} 加载全部配置文件之后执行：
 * 当检测到 {@code ateng.boot.openapi.enabled=false} 时，采用高优先级属性源（{@code addFirst}）
 * 强制将 {@code springdoc.api-docs.enabled=false} 与 {@code springdoc.swagger-ui.enabled=false}
 * 注入 {@link ConfigurableEnvironment}，确保原生 SpringDoc 端点彻底零装配、零暴露，并消除生产自检告警。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
public class OpenApiEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /**
     * 注入属性源名称
     */
    public static final String PROPERTY_SOURCE_NAME = "atengOpenApiDisableOverride";

    /**
     * 执行优先级：位于 ConfigDataEnvironmentPostProcessor 之后，确保读取到最终生效的 enabled 配置
     */
    public static final int ORDER = Ordered.LOWEST_PRECEDENCE - 10;

    private static final String OPENAPI_ENABLED_KEY = "ateng.boot.openapi.enabled";

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment == null) {
            return;
        }
        MutablePropertySources propertySources = environment.getPropertySources();
        boolean enabled = resolveEnabled(environment);

        if (enabled) {
            propertySources.remove(PROPERTY_SOURCE_NAME);
            return;
        }

        // 先移除可能已存在的同名属性源，再以 addFirst 置顶强制压制公共配置中残留的 springdoc.*=true
        propertySources.remove(PROPERTY_SOURCE_NAME);
        Map<String, Object> overrides = new LinkedHashMap<>(2);
        overrides.put("springdoc.api-docs.enabled", Boolean.FALSE);
        overrides.put("springdoc.swagger-ui.enabled", Boolean.FALSE);
        propertySources.addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, overrides));
    }

    private static boolean resolveEnabled(ConfigurableEnvironment environment) {
        try {
            Boolean bound = Binder.get(environment).bind(OPENAPI_ENABLED_KEY, Boolean.class).orElse(null);
            if (bound != null) {
                return bound;
            }
        } catch (Exception ignored) {
            // Binder 解析失败时降级直接读取 Environment 原始属性
        }
        try {
            return Boolean.TRUE.equals(environment.getProperty(OPENAPI_ENABLED_KEY, Boolean.class, Boolean.TRUE));
        } catch (Exception ignored) {
            return true;
        }
    }
}
