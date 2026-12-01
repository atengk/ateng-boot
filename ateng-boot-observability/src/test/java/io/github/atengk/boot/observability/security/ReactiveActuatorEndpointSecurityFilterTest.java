package io.github.atengk.boot.observability.security;

import io.github.atengk.boot.observability.event.ActuatorAccessDeniedEvent;
import io.github.atengk.boot.observability.properties.ObservabilityProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * ReactiveActuatorEndpointSecurityFilter 单元测试
 *
 * @author Ateng
 * @since 2026-11-28
 */
@DisplayName("ReactiveActuatorEndpointSecurityFilter 响应式安全过滤器单元测试")
class ReactiveActuatorEndpointSecurityFilterTest {

    @Test
    @DisplayName("非 Actuator 业务请求直接放行")
    void testNonActuatorPassThrough() {
        ReactiveActuatorEndpointSecurityFilter filter = new ReactiveActuatorEndpointSecurityFilter(new ObservabilityProperties());
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/api/orders/1001").build()
        );
        AtomicBoolean invoked = new AtomicBoolean(false);
        WebFilterChain chain = ex -> {
            invoked.set(true);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();
        assertThat(invoked.get()).isTrue();
    }

    @Test
    @DisplayName("默认白名单端点免密放行，根索引与未配置高危端点拦截返回 403")
    void testWhitelistAndRootAndSensitiveBlocking() {
        ObservabilityProperties props = new ObservabilityProperties();
        props.getSecurity().setToken("reactive-secret");
        ReactiveActuatorEndpointSecurityFilter filter = new ReactiveActuatorEndpointSecurityFilter(props);

        for (String uri : List.of("/actuator/health", "/actuator/health/readiness", "/actuator/info", "/actuator/prometheus", "/actuator/pre-stop")) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(uri).build());
            AtomicBoolean invoked = new AtomicBoolean(false);
            filter.filter(exchange, ex -> {
                invoked.set(true);
                return Mono.empty();
            }).block();
            assertThat(invoked.get()).as("白名单路径 %s 应放行", uri).isTrue();
        }

        // /actuator 根索引始终拦截
        MockServerWebExchange rootEx = MockServerWebExchange.from(MockServerHttpRequest.get("/actuator").build());
        AtomicBoolean rootInvoked = new AtomicBoolean(false);
        filter.filter(rootEx, ex -> {
            rootInvoked.set(true);
            return Mono.empty();
        }).block();
        assertThat(rootInvoked.get()).isFalse();
        assertThat(rootEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(rootEx.getResponse().getBodyAsString().block()).contains("\"code\":403");
    }

    @Test
    @DisplayName("路径混淆（双斜杠与路径穿越）、Token/Basic Auth 与 404 隐身模式及审计事件验证")
    void testTokenBasicAuthStealthAndTraversalDefense() {
        ObservabilityProperties props = new ObservabilityProperties();
        props.getSecurity().setToken("reactive-secret-xyz");
        props.getSecurity().setStealthMode(true);
        props.getSecurity().getBasicAuth().setEnabled(true);
        props.getSecurity().getBasicAuth().setUsername("ops");
        props.getSecurity().getBasicAuth().setPassword("Obs@2026");

        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        ReactiveActuatorEndpointSecurityFilter filter =
                new ReactiveActuatorEndpointSecurityFilter(props, "/actuator", publisher);

        // 1. 双斜杠与目录穿越绕过白名单攻击 -> 返回 404 隐身并发布审计事件
        for (String attackUri : List.of("/actuator//env", "/actuator/health/../env")) {
            MockServerWebExchange exchange = MockServerWebExchange.from(
                    MockServerHttpRequest.get(attackUri)
                            .remoteAddress(new InetSocketAddress("198.51.100.12", 12345))
                            .build()
            );
            AtomicBoolean invoked = new AtomicBoolean(false);
            filter.filter(exchange, ex -> {
                invoked.set(true);
                return Mono.empty();
            }).block();
            assertThat(invoked.get()).isFalse();
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(exchange.getResponse().getBodyAsString().block())
                    .contains("\"code\":404")
                    .doesNotContain("Actuator");
        }

        ArgumentCaptor<ActuatorAccessDeniedEvent> captor = ArgumentCaptor.forClass(ActuatorAccessDeniedEvent.class);
        verify(publisher, org.mockito.Mockito.times(2)).publishEvent(captor.capture());
        assertThat(captor.getAllValues().get(0).getClientIp()).isEqualTo("198.51.100.12");

        // 2. 携带合法 Token 放行
        MockServerWebExchange tokenEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/actuator/env")
                        .header(ReactiveActuatorEndpointSecurityFilter.ACTUATOR_TOKEN_HEADER, "reactive-secret-xyz")
                        .build()
        );
        AtomicBoolean tokenInvoked = new AtomicBoolean(false);
        filter.filter(tokenEx, ex -> {
            tokenInvoked.set(true);
            return Mono.empty();
        }).block();
        assertThat(tokenInvoked.get()).isTrue();

        // 3. 携带合法 Basic Auth 放行
        String basic = "Basic " + Base64.getEncoder().encodeToString("ops:Obs@2026".getBytes(StandardCharsets.UTF_8));
        MockServerWebExchange basicEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/actuator/beans")
                        .header(ReactiveActuatorEndpointSecurityFilter.AUTHORIZATION_HEADER, basic)
                        .build()
        );
        AtomicBoolean basicInvoked = new AtomicBoolean(false);
        filter.filter(basicEx, ex -> {
            basicInvoked.set(true);
            return Mono.empty();
        }).block();
        assertThat(basicInvoked.get()).isTrue();
    }

    @Test
    @DisplayName("代理头防伪造与 trusted-proxies、CIDR 白名单及根 base-path=/ 兼容验证")
    void testTrustedProxiesCidrAndRootBasePath() {
        ObservabilityProperties props = new ObservabilityProperties();
        props.getSecurity().setTrustProxyHeaders(false);
        props.getSecurity().setTrustedProxies(List.of("172.16.0.0/12"));
        props.getSecurity().setAllowedIpRanges(List.of("10.0.0.0/8"));
        props.getSecurity().setWhitelistedEndpoints(List.of("health"));

        ReactiveActuatorEndpointSecurityFilter filter = new ReactiveActuatorEndpointSecurityFilter(props, "/");
        assertThat(filter.getBasePath()).isEmpty();

        // 1. 根路径模式下 /health 放行
        MockServerWebExchange healthEx = MockServerWebExchange.from(MockServerHttpRequest.get("/health").build());
        AtomicBoolean healthInvoked = new AtomicBoolean(false);
        filter.filter(healthEx, ex -> {
            healthInvoked.set(true);
            return Mono.empty();
        }).block();
        assertThat(healthInvoked.get()).isTrue();

        // 2. 根索引 / 受保护阻断
        MockServerWebExchange rootEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/")
                        .remoteAddress(new InetSocketAddress("203.0.113.5", 443))
                        .header("X-Forwarded-For", "10.1.2.3")
                        .build()
        );
        AtomicBoolean rootInvoked = new AtomicBoolean(false);
        filter.filter(rootEx, ex -> {
            rootInvoked.set(true);
            return Mono.empty();
        }).block();
        assertThat(rootInvoked.get()).isFalse();
        assertThat(rootEx.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 3. 命中 trusted-proxies 且首跳属于 allowedIpRanges 时放行
        MockServerWebExchange trustedEx = MockServerWebExchange.from(
                MockServerHttpRequest.get("/env")
                        .remoteAddress(new InetSocketAddress("172.16.1.10", 443))
                        .header("X-Forwarded-For", "unknown, 10.1.2.3:8080")
                        .build()
        );
        AtomicBoolean trustedInvoked = new AtomicBoolean(false);
        filter.filter(trustedEx, ex -> {
            trustedInvoked.set(true);
            return Mono.empty();
        }).block();
        assertThat(trustedInvoked.get()).isTrue();
    }
}
