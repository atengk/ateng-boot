package io.github.atengk.boot.observability.autoconfigure;

import io.github.atengk.boot.observability.properties.ObservabilityProperties;
import io.github.atengk.boot.observability.security.ReactiveActuatorEndpointSecurityFilter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

/**
 * 响应式（WebFlux）Actuator 端点生产安全守卫自动装配配置
 * <p>
 * 仅在 Reactive Web 环境下自动生效，装配 {@link ReactiveActuatorEndpointSecurityFilter}
 * 拦截敏感端点并复用 {@code ateng.boot.observability.security.*} 全量安全策略。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-28
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnClass({WebFilter.class, Mono.class})
@ConditionalOnProperty(prefix = "ateng.boot.observability", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ObservabilityProperties.class)
public class AtengReactiveSecurityAutoConfiguration {

    /**
     * 注册响应式 Actuator 端点高优先级安全守卫过滤器
     *
     * @param properties             可观测配置属性
     * @param environment            Spring 环境配置
     * @param eventPublisherProvider 事件发布器可选提供者
     * @return ReactiveActuatorEndpointSecurityFilter 实例
     */
    @Bean
    @ConditionalOnMissingBean(ReactiveActuatorEndpointSecurityFilter.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.security", name = "lockdown-enabled", havingValue = "true", matchIfMissing = true)
    public ReactiveActuatorEndpointSecurityFilter reactiveActuatorEndpointSecurityFilter(
            ObservabilityProperties properties,
            Environment environment,
            ObjectProvider<ApplicationEventPublisher> eventPublisherProvider) {
        String basePath = environment.getProperty(
                "management.endpoints.web.base-path",
                ReactiveActuatorEndpointSecurityFilter.DEFAULT_BASE_PATH
        );
        return new ReactiveActuatorEndpointSecurityFilter(properties, basePath, eventPublisherProvider.getIfAvailable());
    }
}
