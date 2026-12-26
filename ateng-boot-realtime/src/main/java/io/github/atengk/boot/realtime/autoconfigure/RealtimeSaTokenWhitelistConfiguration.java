package io.github.atengk.boot.realtime.autoconfigure;

import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.websocket.RealtimeWebSocketEndpointSupport;
import io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 实时通信端点与 Sa-Token 免登录白名单可选协同配置类
 * <p>
 * 独立隔离 {@link SaTokenWhitelistProvider} 类加载引用，确保未引入 {@code ateng-boot-satoken} 时
 * 绝不抛出 {@link NoClassDefFoundError}。开启 {@code ateng.boot.satoken.interceptor.check-login=true}
 * 全局登录拦截时，自动放行全部已启用的 WebSocket（主端点与附加端点）及 SSE 接入路径，
 * 将握手鉴权完整移交实时底座自身的 {@code AtengHandshakeInterceptor} / {@code AtengSseController}（支持短票据、Query/Subprotocol 与匿名策略）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(prefix = "ateng.boot.realtime.auth", name = "auto-register-satoken-whitelist", havingValue = "true", matchIfMissing = true)
class RealtimeSaTokenWhitelistConfiguration {

    @Bean(name = "realtimeEndpointSaTokenWhitelistProvider")
    @ConditionalOnMissingBean(name = "realtimeEndpointSaTokenWhitelistProvider")
    public SaTokenWhitelistProvider realtimeEndpointSaTokenWhitelistProvider(RealtimeProperties properties) {
        return () -> collectEndpointPaths(properties);
    }

    static Set<String> collectEndpointPaths(RealtimeProperties properties) {
        if (properties == null || !properties.isEnabled()) {
            return Collections.emptySet();
        }
        Set<String> paths = new LinkedHashSet<>();
        if (properties.getWebsocket() != null && properties.getWebsocket().isEnabled()) {
            List<RealtimeWebSocketEndpointSupport.EndpointPolicy> endpoints =
                    RealtimeWebSocketEndpointSupport.resolveEndpoints(properties);
            for (RealtimeWebSocketEndpointSupport.EndpointPolicy policy : endpoints) {
                if (policy != null && policy.path() != null && !policy.path().isBlank()) {
                    paths.add(policy.path());
                }
            }
        }
        if (properties.getSse() != null && properties.getSse().isEnabled()
                && properties.getSse().getPath() != null && !properties.getSse().getPath().isBlank()) {
            paths.add(RealtimeWebSocketEndpointSupport.normalizePath(properties.getSse().getPath()));
        }
        return paths.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(paths);
    }
}
