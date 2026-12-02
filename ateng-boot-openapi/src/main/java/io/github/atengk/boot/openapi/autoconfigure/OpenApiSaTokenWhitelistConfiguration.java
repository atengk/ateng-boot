package io.github.atengk.boot.openapi.autoconfigure;

import io.github.atengk.boot.openapi.properties.OpenApiProperties;
import io.github.atengk.boot.openapi.satoken.OpenApiSaTokenWhitelistProvider;
import io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * OpenAPI 与 Sa-Token 动态文档白名单可选协同配置类
 * <p>
 * 独立类隔离 {@link SaTokenWhitelistProvider} 类型引用，确保未引入 {@code ateng-boot-satoken} 时
 * 不会触发 {@link NoClassDefFoundError}；仅在 {@code ateng.boot.openapi.enabled=true} 且
 * {@code ateng.boot.openapi.satoken.auto-whitelist=true} 时才注册白名单提供者 Bean。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "ateng.boot.openapi", name = "enabled", havingValue = "true", matchIfMissing = true)
class OpenApiSaTokenWhitelistConfiguration {

    /**
     * 注册 OpenAPI 文档入口最小权限动态白名单提供者
     *
     * @param properties  OpenAPI 配置属性
     * @param environment Spring 运行环境
     * @return 动态白名单提供者实例
     */
    @Bean(name = "openApiSaTokenWhitelistProvider")
    @ConditionalOnMissingBean(name = "openApiSaTokenWhitelistProvider")
    @ConditionalOnProperty(prefix = "ateng.boot.openapi.satoken", name = "auto-whitelist", havingValue = "true", matchIfMissing = true)
    public SaTokenWhitelistProvider openApiSaTokenWhitelistProvider(OpenApiProperties properties, Environment environment) {
        return new OpenApiSaTokenWhitelistProvider(properties, environment);
    }
}
