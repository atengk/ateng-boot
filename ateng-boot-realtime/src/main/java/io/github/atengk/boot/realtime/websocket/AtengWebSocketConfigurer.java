package io.github.atengk.boot.realtime.websocket;

import io.github.atengk.boot.realtime.autoconfigure.RealtimeCorsSupport;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.List;
import java.util.Map;

/**
 * 实时通信原生 WebSocket 端点注册器
 * <p>
 * 遵循 Spring Boot 规范注册单/多隔离端点路径、配置跨域放行白名单，并自动装配并发写安全装饰器。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
@RequiredArgsConstructor
public class AtengWebSocketConfigurer implements WebSocketConfigurer {

    private final RealtimeProperties properties;
    private final WebSocketHandler webSocketHandler;
    private final ObjectProvider<HandshakeInterceptor> handshakeInterceptors;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        if (!properties.getWebsocket().isEnabled()) {
            log.info("[Realtime] WebSocket 传输引擎已按配置禁用");
            return;
        }

        List<RealtimeWebSocketEndpointSupport.EndpointPolicy> endpoints =
                RealtimeWebSocketEndpointSupport.resolveEndpoints(properties);

        // 统一包装为并发安全处理器（内层装配 ReentrantLock 并发安全与分级背压装饰器）
        WebSocketHandler concurrentHandler = new ConcurrentWebSocketHandlerDecorator(
                webSocketHandler,
                (int) properties.getWebsocket().getSendTimeout().toMillis(),
                (int) properties.getWebsocket().getSendBufferLimit().toBytes(),
                properties.getWebsocket().getOverflowPolicy()
        );

        List<HandshakeInterceptor> sharedInterceptors = handshakeInterceptors != null
                ? handshakeInterceptors.orderedStream().toList()
                : List.of();

        for (RealtimeWebSocketEndpointSupport.EndpointPolicy endpoint : endpoints) {
            log.info("[Realtime] 注册 WebSocket 端点: endpointId={}, path={}, readOnly={}",
                    endpoint.endpointId(), endpoint.path(), endpoint.readOnly());

            WebSocketHandlerRegistration registration = registry.addHandler(concurrentHandler, endpoint.path());

            // 跨域来源模式校验与装配（支持端点覆盖，空列表仅同源，不再静默回退 "*"）
            RealtimeProperties.CorsProperties cors = endpoint.cors() != null ? endpoint.cors() : properties.getCors();
            RealtimeCorsSupport.validate(cors);
            List<String> allowedOrigins = RealtimeCorsSupport.sanitizeOrigins(cors);
            if (!allowedOrigins.isEmpty()) {
                registration.setAllowedOriginPatterns(allowedOrigins.toArray(new String[0]));
            }

            // 首置注入逻辑端点 ID 属性，确保含 servlet.context-path 时仍能精准匹配端点策略
            java.util.List<HandshakeInterceptor> endpointInterceptors = new java.util.ArrayList<>(1 + sharedInterceptors.size());
            endpointInterceptors.add(new EndpointTaggingHandshakeInterceptor(endpoint.endpointId()));
            endpointInterceptors.addAll(sharedInterceptors);
            registration.addInterceptors(endpointInterceptors.toArray(new HandshakeInterceptor[0]));
        }
    }

    private static final class EndpointTaggingHandshakeInterceptor implements HandshakeInterceptor {

        private final String endpointId;

        private EndpointTaggingHandshakeInterceptor(String endpointId) {
            this.endpointId = endpointId;
        }

        @Override
        public boolean beforeHandshake(ServerHttpRequest request,
                                       ServerHttpResponse response,
                                       WebSocketHandler wsHandler,
                                       Map<String, Object> attributes) {
            if (attributes != null) {
                attributes.putIfAbsent(AtengWebSocketHandler.ENDPOINT_ID_ATTR, endpointId);
            }
            return true;
        }

        @Override
        public void afterHandshake(ServerHttpRequest request,
                                   ServerHttpResponse response,
                                   WebSocketHandler wsHandler,
                                   Exception exception) {
        }
    }
}
