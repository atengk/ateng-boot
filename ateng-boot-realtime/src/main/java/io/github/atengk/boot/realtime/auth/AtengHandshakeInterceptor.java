package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 实时通信原生 WebSocket 握手安全拦截器
 * <p>
 * 遵循 Query -> Header -> Cookie 三阶优先级自适应提取用户凭据 Token，
 * 调用 RealtimeAuthHandshakeProvider SPI 进行身份解析，
 * 支持 allow-anonymous 匿名防卫放行与 Sec-WebSocket-Protocol 协议回执。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-21
 */
@Slf4j
public class AtengHandshakeInterceptor implements HandshakeInterceptor {

    private final RealtimeProperties properties;
    private final ObjectProvider<RealtimeAuthHandshakeProvider> authProvider;
    private final ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider;
    private final ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider;
    private final RealtimeTokenExtractor fallbackTokenExtractor;

    public AtengHandshakeInterceptor(RealtimeProperties properties,
                                     ObjectProvider<RealtimeAuthHandshakeProvider> authProvider) {
        this(properties, authProvider, null, null);
    }

    public AtengHandshakeInterceptor(RealtimeProperties properties,
                                     ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                                     ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider) {
        this(properties, authProvider, shutdownHandlerProvider, null);
    }

    public AtengHandshakeInterceptor(RealtimeProperties properties,
                                     ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                                     ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                                     ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider) {
        this.properties = properties;
        this.authProvider = authProvider;
        this.shutdownHandlerProvider = shutdownHandlerProvider;
        this.tokenExtractorProvider = tokenExtractorProvider;
        this.fallbackTokenExtractor = new RealtimeTokenExtractor(properties);
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request,
                                   ServerHttpResponse response,
                                   WebSocketHandler wsHandler,
                                   Map<String, Object> attributes) throws Exception {

        // 0. 优雅停机排空防御：正在停机时拒绝新连接，返回 HTTP 503 Service Unavailable
        if (isDraining()) {
            log.warn("[Realtime] 服务端正在执行优雅停机排空，拒绝 WebSocket 握手请求");
            response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
            return false;
        }

        // 1. 处理并回执 Sec-WebSocket-Protocol（满足原生浏览器传递 Token 规范）
        handleSecWebSocketProtocol(request, response);

        // 2. 解析 Query 参数集合
        Map<String, String> queryParams = parseQueryParams(request.getURI());

        // 3. 提取 clientId 与 deviceType
        String clientId = queryParams.get("clientId");
        if (clientId == null || clientId.isBlank()) {
            clientId = UUID.randomUUID().toString().replace("-", "");
        } else {
            clientId = clientId.trim();
        }

        String deviceType = queryParams.get("deviceType");
        if (deviceType == null || deviceType.isBlank()) {
            deviceType = request.getHeaders().getFirst("X-Device-Type");
        }
        if (deviceType != null) {
            deviceType = deviceType.trim();
        }

        // 4. 三阶优先级自适应提取凭据 Token（Query -> Header -> Cookie）
        String token = extractToken(request, queryParams);

        // 5. 鉴权与匿名裁决
        RealtimeAuthHandshakeProvider provider = authProvider.getIfAvailable();

        if (token != null && !token.isBlank()) {
            if (provider != null) {
                RealtimeAuthPayload payload = provider.authenticate(token, attributes);
                if (payload == null) {
                    log.warn("[Realtime] WebSocket 握手鉴权失败: 无效或已过期的 Token");
                    return rejectUnauthorized(response);
                }
                // 绑定已认证身份属性
                String actualDevice = (deviceType != null && !deviceType.isBlank())
                        ? deviceType
                        : payload.getDeviceType();
                SessionKey sessionKey = SessionKey.of(payload.getUserId(), actualDevice, clientId);
                attributes.put(AtengWebSocketHandler.SESSION_KEY_ATTR, sessionKey);
                if (payload.getTenantId() != null) {
                    attributes.put(AtengWebSocketHandler.TENANT_ID_ATTR, payload.getTenantId());
                }
                if (payload.getExtraAttributes() != null) {
                    attributes.putAll(payload.getExtraAttributes());
                }
                log.debug("[Realtime] WebSocket 握手鉴权成功: sessionKey={}", sessionKey);
                return true;
            } else {
                // 未装配 AuthProvider
                if (properties.getAuth().isAllowAnonymous()) {
                    SessionKey sessionKey = SessionKey.anonymous(clientId);
                    attributes.put(AtengWebSocketHandler.SESSION_KEY_ATTR, sessionKey);
                    return true;
                }
                log.warn("[Realtime] WebSocket 未装配鉴权提供者，拒绝凭据连接");
                return rejectUnauthorized(response);
            }
        }

        // 未携带 Token：检查是否允许匿名访问
        if (properties.getAuth().isAllowAnonymous()) {
            SessionKey sessionKey = SessionKey.anonymous(clientId);
            attributes.put(AtengWebSocketHandler.SESSION_KEY_ATTR, sessionKey);
            log.debug("[Realtime] WebSocket 允许匿名访客连接: sessionKey={}", sessionKey);
            return true;
        }

        log.warn("[Realtime] WebSocket 拒绝未携带凭据的连接请求: clientId={}", clientId);
        return rejectUnauthorized(response);
    }

    /**
     * 设置 401 未授权状态并显式关闭握手响应通道
     *
     * @param response HTTP 响应
     * @return 恒定返回 false 以阻断握手
     */
    private boolean rejectUnauthorized(ServerHttpResponse response) {
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        try {
            response.close();
        } catch (Exception ignored) {
        }
        return false;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request,
                               ServerHttpResponse response,
                               WebSocketHandler wsHandler,
                               Exception exception) {
        if (exception != null) {
            log.warn("[Realtime] WebSocket 握手发生异常: error={}", exception.getMessage());
        }
    }

    /**
     * 按照 Query -> Header -> Cookie 优先级提取 Token
     */
    private String extractToken(ServerHttpRequest request, Map<String, String> queryParams) {
        RealtimeTokenExtractor extractor = tokenExtractorProvider != null
                ? tokenExtractorProvider.getIfAvailable(() -> fallbackTokenExtractor)
                : fallbackTokenExtractor;
        return extractor.extract(request, queryParams);
    }

    private void handleSecWebSocketProtocol(ServerHttpRequest request, ServerHttpResponse response) {
        List<String> protocols = request.getHeaders().get("Sec-WebSocket-Protocol");
        if (protocols != null && !protocols.isEmpty()) {
            String selectedProtocol = protocols.get(0);
            if (selectedProtocol.contains(",")) {
                selectedProtocol = selectedProtocol.split(",")[0].trim();
            }
            response.getHeaders().set("Sec-WebSocket-Protocol", selectedProtocol);
        }
    }

    private Map<String, String> parseQueryParams(URI uri) {
        if (uri == null || uri.getRawQuery() == null || uri.getRawQuery().isBlank()) {
            return Collections.emptyMap();
        }
        Map<String, String> params = new LinkedHashMap<>();
        String[] pairs = uri.getRawQuery().split("&");
        for (String pair : pairs) {
            int idx = pair.indexOf("=");
            try {
                if (idx > 0) {
                    String key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                    String val = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                    params.put(key, val);
                } else if (idx < 0 && !pair.isBlank()) {
                    params.put(URLDecoder.decode(pair, StandardCharsets.UTF_8), "");
                }
            } catch (Exception ignored) {
            }
        }
        return params;
    }

    private boolean isDraining() {
        if (shutdownHandlerProvider != null) {
            RealtimeGracefulShutdownHandler shutdownHandler = shutdownHandlerProvider.getIfAvailable();
            return shutdownHandler != null && shutdownHandler.isDraining();
        }
        return false;
    }
}
