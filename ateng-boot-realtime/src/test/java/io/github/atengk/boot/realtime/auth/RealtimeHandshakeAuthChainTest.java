package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.autoconfigure.AtengRealtimeAutoConfiguration;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.session.RealtimeSession;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.sse.AtengSseController;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.web.socket.WebSocketHandler;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 复合握手鉴权链与自动装配共存测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("复合握手鉴权链与自动装配测试")
class RealtimeHandshakeAuthChainTest {

    private final WebSocketHandler wsHandler = mock(WebSocketHandler.class);

    @Test
    @DisplayName("自定义 Provider 与 SaTokenRealtimeAuthProvider 在容器中自动共存")
    void testCustomProviderCoexistsWithSaTokenProvider() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengRealtimeAutoConfiguration.class))
                .withUserConfiguration(CustomProviderConfig.class)
                .run(context -> {
                    List<RealtimeAuthHandshakeProvider> providers = context.getBeanProvider(RealtimeAuthHandshakeProvider.class)
                            .orderedStream()
                            .toList();
                    assertThat(providers).hasSize(3);
                    assertThat(providers).anyMatch(p -> p instanceof SaTokenRealtimeAuthProvider);
                    assertThat(providers).anyMatch(p -> p instanceof RealtimeHandshakeTicketAuthProvider);
                    assertThat(providers).anyMatch(p -> p == CustomProviderConfig.CUSTOM_PROVIDER);
                });
    }

    @Test
    @DisplayName("复合链按 order 排序，supports 跳过不匹配提供者，返回 null 回落下一提供者，显式拒绝立即阻断")
    void testOrderedChainSupportsFallthroughAndExplicitReject() throws Exception {
        List<String> invocationOrder = new ArrayList<>();

        RealtimeAuthHandshakeProvider highOrderNullProvider = new RealtimeAuthHandshakeProvider() {
            @Override
            public int getOrder() {
                return -10;
            }

            @Override
            public boolean supports(RealtimeHandshakeContext context, String token) {
                invocationOrder.add("p1:supports");
                return true;
            }

            @Override
            public RealtimeAuthPayload authenticate(String token) {
                invocationOrder.add("p1:auth");
                if ("rejected-token".equals(token)) {
                    throw new RealtimeAuthRejectedException(HttpStatus.UNAUTHORIZED, "Explicitly rejected");
                }
                return null;
            }
        };

        RealtimeAuthHandshakeProvider unsupportedProvider = new RealtimeAuthHandshakeProvider() {
            @Override
            public int getOrder() {
                return -5;
            }

            @Override
            public boolean supports(RealtimeHandshakeContext context, String token) {
                invocationOrder.add("p2:supports");
                return false;
            }

            @Override
            public RealtimeAuthPayload authenticate(String token) {
                invocationOrder.add("p2:auth");
                return RealtimeAuthPayload.of("should-not-hit");
            }
        };

        RealtimeAuthHandshakeProvider fallbackProvider = new RealtimeAuthHandshakeProvider() {
            @Override
            public int getOrder() {
                return 100;
            }

            @Override
            public boolean supports(RealtimeHandshakeContext context, String token) {
                invocationOrder.add("p3:supports");
                return true;
            }

            @Override
            public RealtimeAuthPayload authenticate(String token) {
                invocationOrder.add("p3:auth");
                return RealtimeAuthPayload.builder()
                        .userId("user-chain")
                        .authType("satoken")
                        .scopes(Set.of("ws:read"))
                        .build();
            }
        };

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("p3", fallbackProvider);
        beanFactory.addBean("p2", unsupportedProvider);
        beanFactory.addBean("p1", highOrderNullProvider);

        RealtimeProperties properties = new RealtimeProperties();
        AtengHandshakeInterceptor interceptor = new AtengHandshakeInterceptor(
                properties, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        // 1. p1 返回 null，p2 supports=false 跳过，p3 成功接管
        ServerHttpRequest okReq = mock(ServerHttpRequest.class);
        when(okReq.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime?token=valid-tok&clientId=c-chain"));
        when(okReq.getHeaders()).thenReturn(new HttpHeaders());
        ServerHttpResponse okResp = mock(ServerHttpResponse.class);
        when(okResp.getHeaders()).thenReturn(new HttpHeaders());

        boolean passed = interceptor.beforeHandshake(okReq, okResp, wsHandler, new HashMap<>());
        assertThat(passed).isTrue();
        assertThat(invocationOrder).containsExactly(
                "p1:supports", "p1:auth",
                "p2:supports",
                "p3:supports", "p3:auth"
        );

        // 2. p1 抛出 RealtimeAuthRejectedException，立即阻断，不再尝试 p3
        invocationOrder.clear();
        ServerHttpRequest rejReq = mock(ServerHttpRequest.class);
        when(rejReq.getURI()).thenReturn(URI.create("ws://localhost:8080/ws/realtime?token=rejected-token"));
        when(rejReq.getHeaders()).thenReturn(new HttpHeaders());
        ServerHttpResponse rejResp = mock(ServerHttpResponse.class);
        when(rejResp.getHeaders()).thenReturn(new HttpHeaders());

        boolean rejected = interceptor.beforeHandshake(rejReq, rejResp, wsHandler, new HashMap<>());
        assertThat(rejected).isFalse();
        verify(rejResp).setStatusCode(HttpStatus.UNAUTHORIZED);
        assertThat(invocationOrder).containsExactly("p1:supports", "p1:auth");
    }

    @Test
    @DisplayName("SSE 控制器接入同一有序复合鉴权链并适配 RealtimeHandshakeContext")
    void testSseControllerUsesOrderedCompositeAuthChain() {
        RealtimeAuthHandshakeProvider shareOnlyProvider = new RealtimeAuthHandshakeProvider() {
            @Override
            public int getOrder() {
                return -20;
            }

            @Override
            public boolean supports(RealtimeHandshakeContext context, String token) {
                return context != null && token != null && token.startsWith("sse_");
            }

            @Override
            public RealtimeAuthPayload authenticate(String token) {
                return RealtimeAuthPayload.builder()
                        .userId("sse-special")
                        .authType("share_ticket")
                        .tenantId(202L)
                        .build();
            }
        };
        RealtimeAuthHandshakeProvider defaultProvider = token -> RealtimeAuthPayload.builder()
                .userId("sse-default")
                .authType("satoken")
                .tenantId(101L)
                .build();

        StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();
        beanFactory.addBean("defaultProvider", defaultProvider);
        beanFactory.addBean("shareOnlyProvider", shareOnlyProvider);

        RealtimeProperties properties = new RealtimeProperties();
        RealtimeSessionManager sessionManager = new RealtimeSessionManager(properties);
        AtengSseController controller = new AtengSseController(
                properties, sessionManager, beanFactory.getBeanProvider(RealtimeAuthHandshakeProvider.class));

        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getHeader("Authorization")).thenReturn("Bearer sse_abc");
        when(req.getRequestURI()).thenReturn("/sse/realtime");
        SseEmitter emitter = controller.connect("c-sse-chain", null, "web", null, req);
        assertThat(emitter).isNotNull();

        RealtimeSession session = sessionManager.getSession(
                io.github.atengk.boot.realtime.model.SessionKey.of("sse-special", "web", "c-sse-chain"));
        assertThat(session).isNotNull();
        assertThat(session.getAuthType()).isEqualTo("share_ticket");
        assertThat(session.getTenantId()).isEqualTo(202L);
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomProviderConfig {
        static final RealtimeAuthHandshakeProvider CUSTOM_PROVIDER = token -> null;

        @Bean
        public RealtimeAuthHandshakeProvider customAuthProvider() {
            return CUSTOM_PROVIDER;
        }
    }
}
