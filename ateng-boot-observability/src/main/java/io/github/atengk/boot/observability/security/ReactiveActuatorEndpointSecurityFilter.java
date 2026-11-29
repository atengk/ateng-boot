package io.github.atengk.boot.observability.security;

import io.github.atengk.boot.observability.event.ActuatorAccessDeniedEvent;
import io.github.atengk.boot.observability.properties.ObservabilityProperties;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/**
 * 响应式（WebFlux）Actuator 生产端点高优先级安全守卫过滤器
 * <p>
 * 与 Servlet 版 {@link ActuatorEndpointSecurityFilter} 共享同一容器无关评估内核
 * {@link ActuatorSecurityEvaluator}，在 WebFlux 主业务端口及独立管理端口子上下文对称提供：
 * 白名单免密放行（根索引始终受保护）、代理头防伪造与 CIDR 白名单、{@code X-Actuator-Token} /
 * HTTP Basic Auth 恒定时间认证、HTTP 403 / 404 隐身阻断以及 {@link ActuatorAccessDeniedEvent} 安全审计事件发布。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-28
 */
@Slf4j
public class ReactiveActuatorEndpointSecurityFilter implements WebFilter, Ordered, ApplicationEventPublisherAware {

    /**
     * 过滤器优先级：与 Servlet 版保持一致的高优先级守卫
     */
    public static final int ORDER = ActuatorEndpointSecurityFilter.ORDER;

    /**
     * 授权凭证请求头名称
     */
    public static final String ACTUATOR_TOKEN_HEADER = ActuatorSecurityEvaluator.ACTUATOR_TOKEN_HEADER;

    /**
     * HTTP Basic Auth 请求头名称
     */
    public static final String AUTHORIZATION_HEADER = ActuatorSecurityEvaluator.AUTHORIZATION_HEADER;

    /**
     * 默认 Actuator 端点基础路径
     */
    public static final String DEFAULT_BASE_PATH = ActuatorSecurityEvaluator.DEFAULT_BASE_PATH;

    private final ObservabilityProperties properties;

    @Getter
    private final String basePath;

    private ApplicationEventPublisher eventPublisher;

    public ReactiveActuatorEndpointSecurityFilter(ObservabilityProperties properties) {
        this(properties, DEFAULT_BASE_PATH, null);
    }

    public ReactiveActuatorEndpointSecurityFilter(ObservabilityProperties properties, String basePath) {
        this(properties, basePath, null);
    }

    public ReactiveActuatorEndpointSecurityFilter(
            ObservabilityProperties properties,
            String basePath,
            ApplicationEventPublisher eventPublisher) {
        this.properties = properties;
        this.basePath = ActuatorSecurityEvaluator.normalizeBasePath(basePath);
        this.eventPublisher = eventPublisher;
    }

    @Override
    public void setApplicationEventPublisher(ApplicationEventPublisher applicationEventPublisher) {
        if (this.eventPublisher == null) {
            this.eventPublisher = applicationEventPublisher;
        }
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String relativePath = resolveRelativePath(request);
        String rawRemoteAddr = resolveRawRemoteAddr(request);

        ActuatorSecurityEvaluator.Decision decision = ActuatorSecurityEvaluator.evaluate(
                relativePath,
                rawRemoteAddr,
                headerName -> request.getHeaders().getFirst(headerName),
                properties,
                this.basePath
        );

        if (decision.allowed()) {
            if (decision.actuatorPath() && decision.clientIp() != null && !decision.clientIp().isEmpty()) {
                log.debug("WebFlux Actuator 端点安全放行：来源 IP [{}] 或凭据校验通过，允许访问 [{}]",
                        decision.clientIp(), decision.normalizedPath());
            }
            return chain.filter(exchange);
        }

        log.warn("WebFlux Actuator 端点安全拦截：高危端点 [{}] 访问拒绝，来源 IP: [{}]，原因: {}",
                decision.normalizedPath(), decision.clientIp(), decision.reason());
        publishAccessDeniedEvent(decision.normalizedPath(), decision.clientIp(), decision.reason());
        return rejectAccess(exchange.getResponse(), decision);
    }

    private String resolveRelativePath(ServerHttpRequest request) {
        String withinApp = request.getPath().pathWithinApplication().value();
        if (withinApp != null && !withinApp.isEmpty()) {
            return withinApp;
        }
        return request.getURI().getRawPath();
    }

    private static String resolveRawRemoteAddr(ServerHttpRequest request) {
        InetSocketAddress remoteAddress = request.getRemoteAddress();
        if (remoteAddress == null) {
            return "";
        }
        InetAddress address = remoteAddress.getAddress();
        return address != null ? address.getHostAddress() : remoteAddress.getHostString();
    }

    private void publishAccessDeniedEvent(String uri, String clientIp, String reason) {
        if (this.eventPublisher != null) {
            try {
                this.eventPublisher.publishEvent(new ActuatorAccessDeniedEvent(this, uri, clientIp, reason));
            } catch (Exception ex) {
                log.error("发布 ActuatorAccessDeniedEvent 事件失败: uri={}, clientIp={}", uri, clientIp, ex);
            }
        }
    }

    private Mono<Void> rejectAccess(ServerHttpResponse response, ActuatorSecurityEvaluator.Decision decision) {
        if (response.isCommitted()) {
            return Mono.empty();
        }
        response.setStatusCode(decision.stealthMode() ? HttpStatus.NOT_FOUND : HttpStatus.FORBIDDEN);
        response.getHeaders().setContentType(MediaType.parseMediaType("application/json;charset=UTF-8"));
        byte[] payloadBytes = ActuatorSecurityEvaluator.buildRejectJson(decision).getBytes(StandardCharsets.UTF_8);
        DataBuffer buffer = response.bufferFactory().wrap(payloadBytes);
        return response.writeWith(Mono.just(buffer));
    }
}
