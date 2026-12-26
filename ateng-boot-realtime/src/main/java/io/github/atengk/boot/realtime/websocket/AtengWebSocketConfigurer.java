package io.github.atengk.boot.realtime.websocket;

import io.github.atengk.boot.realtime.autoconfigure.RealtimeCorsSupport;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.server.support.OriginHandshakeInterceptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 实时通信原生 WebSocket 端点注册器
 * <p>
 * 遵循 Spring Boot 规范注册单/多隔离端点路径、置顶 {@link OriginHandshakeInterceptor} 于鉴权拦截器之前
 * （确保恶意跨站来源在消耗一次性短票据前即被拦截），并自动装配 ReentrantLock 并发安全写装饰器。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class AtengWebSocketConfigurer implements WebSocketConfigurer {

    private final RealtimeProperties properties;
    private final WebSocketHandler webSocketHandler;
    private final ObjectProvider<HandshakeInterceptor> handshakeInterceptors;
    private final RealtimeMetricsRecorder metricsRecorder;

    public AtengWebSocketConfigurer(RealtimeProperties properties,
                                    WebSocketHandler webSocketHandler,
                                    ObjectProvider<HandshakeInterceptor> handshakeInterceptors) {
        this(properties, webSocketHandler, handshakeInterceptors, RealtimeMetricsRecorder.NOOP);
    }

    public AtengWebSocketConfigurer(RealtimeProperties properties,
                                    WebSocketHandler webSocketHandler,
                                    ObjectProvider<HandshakeInterceptor> handshakeInterceptors,
                                    RealtimeMetricsRecorder metricsRecorder) {
        this.properties = properties;
        this.webSocketHandler = webSocketHandler;
        this.handshakeInterceptors = handshakeInterceptors;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        if (!properties.getWebsocket().isEnabled()) {
            log.info("[Realtime] WebSocket 传输引擎已按配置禁用");
            return;
        }

        List<RealtimeWebSocketEndpointSupport.EndpointPolicy> endpoints =
                RealtimeWebSocketEndpointSupport.resolveEndpoints(properties);

        long sendTimeoutMillis = properties.getWebsocket().getSendTimeout().toMillis();
        long sendBufferLimitBytes = properties.getWebsocket().getSendBufferLimit().toBytes();
        int safeSendTimeout = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, sendTimeoutMillis));
        int safeBufferLimit = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, sendBufferLimitBytes));

        // 统一包装为并发安全处理器（内层装配 ReentrantLock 并发安全与分级背压装饰器）
        WebSocketHandler concurrentHandler = new ConcurrentWebSocketHandlerDecorator(
                webSocketHandler,
                safeSendTimeout,
                safeBufferLimit,
                properties.getWebsocket().getOverflowPolicy(),
                metricsRecorder
        );

        List<HandshakeInterceptor> sharedInterceptors = handshakeInterceptors != null
                ? handshakeInterceptors.orderedStream().toList()
                : List.of();
        boolean allowCookieAuth = properties.getAuth() == null || properties.getAuth().isAllowCookieAuth();

        for (RealtimeWebSocketEndpointSupport.EndpointPolicy endpoint : endpoints) {
            log.info("[Realtime] 注册 WebSocket 端点: endpointId={}, path={}, readOnly={}, loginType={}",
                    endpoint.endpointId(), endpoint.path(), endpoint.readOnly(), endpoint.loginType());

            WebSocketHandlerRegistration registration = registry.addHandler(concurrentHandler, endpoint.path());

            // 跨域来源模式校验与装配（支持端点覆盖，空列表仅同源，不再静默回退 "*"）
            RealtimeProperties.CorsProperties cors = endpoint.cors() != null ? endpoint.cors() : properties.getCors();
            RealtimeCorsSupport.validate(cors, allowCookieAuth);
            List<String> allowedOrigins = RealtimeCorsSupport.sanitizeOrigins(cors);
            if (!allowedOrigins.isEmpty()) {
                registration.setAllowedOriginPatterns(allowedOrigins.toArray(new String[0]));
            }

            // 置顶 OriginHandshakeInterceptor 于鉴权拦截器之前，拦截恶意跨站来源，防止提前核销一次性短票据
            OriginHandshakeInterceptor preOriginGuard = new OriginHandshakeInterceptor();
            if (!allowedOrigins.isEmpty()) {
                preOriginGuard.setAllowedOriginPatterns(allowedOrigins);
            }

            List<HandshakeInterceptor> endpointInterceptors = new ArrayList<>(2 + sharedInterceptors.size());
            endpointInterceptors.add(preOriginGuard);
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
