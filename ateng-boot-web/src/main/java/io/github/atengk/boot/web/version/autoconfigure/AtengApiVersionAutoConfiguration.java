package io.github.atengk.boot.web.version.autoconfigure;

import io.github.atengk.boot.web.version.interceptor.ApiVersionDeprecationInterceptor;
import io.github.atengk.boot.web.version.mapping.ApiVersionRequestMappingHandlerMapping;
import io.github.atengk.boot.web.version.properties.ApiVersionProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration;
import org.springframework.boot.autoconfigure.web.servlet.WebMvcRegistrations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * API 多版本控制自动装配
 * 装配感知 {@link io.github.atengk.boot.web.version.annotation.ApiVersion} 的 {@link WebMvcRegistrations} 扩展点、
 * {@link ApiVersionRequestMappingHandlerMapping} 与 RFC 8594 废弃响应头拦截器
 *
 * @author Ateng
 * @since 2026-10-27
 */
@Slf4j
@AutoConfiguration
@AutoConfigureBefore(WebMvcAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnClass(WebMvcRegistrations.class)
@EnableConfigurationProperties(ApiVersionProperties.class)
@ConditionalOnProperty(prefix = "ateng.boot.web.api-version", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AtengApiVersionAutoConfiguration {

    /**
     * 注册 API 版本感知型 WebMvcRegistrations 扩展点
     *
     * @param properties API 版本配置属性
     * @return WebMvcRegistrations 实例
     */
    @Bean
    @ConditionalOnMissingBean(WebMvcRegistrations.class)
    public WebMvcRegistrations apiVersionWebMvcRegistrations(ApiVersionProperties properties) {
        return new WebMvcRegistrations() {
            @Override
            public RequestMappingHandlerMapping getRequestMappingHandlerMapping() {
                return new ApiVersionRequestMappingHandlerMapping(properties);
            }
        };
    }

    /**
     * 注册 RFC 8594 API 版本废弃响应头（Deprecation / Sunset）拦截器
     *
     * @return ApiVersionDeprecationInterceptor 实例
     */
    @Bean
    @ConditionalOnMissingBean(ApiVersionDeprecationInterceptor.class)
    public ApiVersionDeprecationInterceptor apiVersionDeprecationInterceptor() {
        return new ApiVersionDeprecationInterceptor();
    }

    /**
     * 将废弃版本拦截器注册至 Spring MVC 拦截器链
     *
     * @param interceptor 废弃版本拦截器
     * @return WebMvcConfigurer 实例
     */
    @Bean
    @ConditionalOnMissingBean(name = "apiVersionWebMvcConfigurer")
    public WebMvcConfigurer apiVersionWebMvcConfigurer(ApiVersionDeprecationInterceptor interceptor) {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(interceptor);
            }
        };
    }

    /**
     * 启动期诊断检查：若容器中存在自定义 {@link WebMvcRegistrations} 覆盖导致 {@link ApiVersionRequestMappingHandlerMapping} 未生效，输出清晰告警
     *
     * @param mappingsProvider RequestMappingHandlerMapping 提供者
     * @return SmartInitializingSingleton 诊断器
     */
    @Bean
    @ConditionalOnMissingBean(name = "apiVersionMappingConflictChecker")
    public SmartInitializingSingleton apiVersionMappingConflictChecker(
            ObjectProvider<RequestMappingHandlerMapping> mappingsProvider) {
        return () -> {
            boolean hasApiVersionMapping = mappingsProvider.stream()
                    .anyMatch(ApiVersionRequestMappingHandlerMapping.class::isInstance);
            if (!hasApiVersionMapping && mappingsProvider.stream().findAny().isPresent()) {
                log.warn("[ateng-boot-web] 检测到容器中存在自定义 WebMvcRegistrations/RequestMappingHandlerMapping，"
                        + "已覆盖默认 ApiVersionRequestMappingHandlerMapping，@ApiVersion 多版本路由将不会生效！"
                        + "如需共存请在自定义 WebMvcRegistrations#getRequestMappingHandlerMapping 中返回 ApiVersionRequestMappingHandlerMapping 实例。");
            }
        };
    }
}
