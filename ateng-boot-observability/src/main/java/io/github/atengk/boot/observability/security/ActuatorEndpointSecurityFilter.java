package io.github.atengk.boot.observability.security;

import io.github.atengk.boot.observability.event.ActuatorAccessDeniedEvent;
import io.github.atengk.boot.observability.properties.ObservabilityProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationEventPublisherAware;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Actuator 生产端点高优先级安全守卫过滤器
 * <p>
 * 部署于 Servlet 容器最前沿，委托容器无关评估内核 {@link ActuatorSecurityEvaluator} 执行双层立体生产安全加固：
 * 1. 可配置黄金探针与度量白名单免密放行（默认：{@code /health}、{@code /info}、{@code /prometheus} 与 {@code /pre-stop}），{@code /actuator} 根索引端点始终受拦截保护；
 * 2. 第一层（网络层）：默认严格采信网络层 {@code RemoteAddr}，仅当开启 {@code trust-proxy-headers} 或直连命中 {@code trusted-proxies} 时解析代理请求头，并基于 {@link io.github.atengk.boot.core.util.CidrMatcher} 实现内网 IP / CIDR 网段白名单免密放行（{@code allowed-ip-ranges}）；
 * 3. 第二层（凭据层）：未命中白名单的外网请求，支持 {@code X-Actuator-Token} 或 {@code Authorization: Basic} 双重认证互斥核验（OR 逻辑）；
 * 4. 恒定时间防时序攻击（Timing Attack）对比凭证，未授权或凭据不匹配时支持常规 HTTP 403 与隐身 HTTP 404（{@code stealth-mode}）阻断响应，并统一发布 {@link ActuatorAccessDeniedEvent} 领域事件。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-22
 */
@Slf4j
public class ActuatorEndpointSecurityFilter extends OncePerRequestFilter implements Ordered, ApplicationEventPublisherAware {

    /**
     * 过滤器优先级：高优先级守卫，优先于大部分业务拦截器
     */
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 20;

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

    public ActuatorEndpointSecurityFilter(ObservabilityProperties properties) {
        this(properties, DEFAULT_BASE_PATH, null);
    }

    public ActuatorEndpointSecurityFilter(ObservabilityProperties properties, String basePath) {
        this(properties, basePath, null);
    }

    public ActuatorEndpointSecurityFilter(ObservabilityProperties properties, String basePath, ApplicationEventPublisher eventPublisher) {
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
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {

        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        String rawPath = (contextPath != null && !contextPath.isEmpty() && uri != null && uri.startsWith(contextPath))
                ? uri.substring(contextPath.length())
                : uri;

        ActuatorSecurityEvaluator.Decision decision = ActuatorSecurityEvaluator.evaluate(
                rawPath,
                request.getRemoteAddr(),
                request::getHeader,
                properties,
                this.basePath
        );

        if (decision.allowed()) {
            if (decision.actuatorPath() && decision.clientIp() != null && !decision.clientIp().isEmpty()) {
                log.debug("Actuator 端点安全放行：来源 IP [{}] 或凭据校验通过，允许访问 [{}]",
                        decision.clientIp(), decision.normalizedPath());
            }
            filterChain.doFilter(request, response);
            return;
        }

        log.warn("Actuator 端点安全拦截：高危端点 [{}] 访问拒绝，来源 IP: [{}]，原因: {}",
                decision.normalizedPath(), decision.clientIp(), decision.reason());
        publishAccessDeniedEvent(decision.normalizedPath(), decision.clientIp(), decision.reason());
        rejectAccess(response, decision);
    }

    /**
     * 发布未授权访问拦截领域事件
     */
    private void publishAccessDeniedEvent(String uri, String clientIp, String reason) {
        if (this.eventPublisher != null) {
            try {
                this.eventPublisher.publishEvent(new ActuatorAccessDeniedEvent(this, uri, clientIp, reason));
            } catch (Exception ex) {
                log.error("发布 ActuatorAccessDeniedEvent 事件失败: uri={}, clientIp={}", uri, clientIp, ex);
            }
        }
    }

    /**
     * 阻断未授权请求并返回规范 JSON 响应（隐身模式下返回 HTTP 404，常规模式返回 HTTP 403）
     */
    private void rejectAccess(HttpServletResponse response, ActuatorSecurityEvaluator.Decision decision) throws IOException {
        response.setContentType("application/json;charset=UTF-8");
        response.setStatus(decision.stealthMode() ? HttpServletResponse.SC_NOT_FOUND : HttpServletResponse.SC_FORBIDDEN);
        response.getWriter().write(ActuatorSecurityEvaluator.buildRejectJson(decision));
        response.getWriter().flush();
    }
}
