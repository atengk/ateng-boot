package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.enums.SubprotocolEchoMode;
import io.github.atengk.boot.realtime.model.SessionKey;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import io.github.atengk.boot.realtime.websocket.AtengWebSocketHandler;
import io.github.atengk.boot.realtime.websocket.RealtimeWebSocketEndpointSupport;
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

        // 1. 解析 Query 参数集合（Sec-WebSocket-Protocol 延后至鉴权成功后按策略清洗协商，防止认证失败前泄露或反射 Token）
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

        // 3.5 解析当前端点隔离策略
        String explicitEndpointId = resolveExplicitEndpointId(attributes);
        String requestPath = resolveEndpointPath(request);
        RealtimeWebSocketEndpointSupport.EndpointPolicy endpointPolicy =
                RealtimeWebSocketEndpointSupport.resolveForRequest(properties, explicitEndpointId, requestPath);
        boolean effectiveAllowAnonymous = endpointPolicy.allowAnonymous() != null
                ? endpointPolicy.allowAnonymous()
                : properties.getAuth().isAllowAnonymous();

        // 4. 三阶优先级自适应提取凭据 Token（Query -> Header -> Cookie，支持端点覆盖）
        String token = extractToken(request, queryParams, endpointPolicy);

        // 5. 鉴权与匿名裁决（支持有序复合握手鉴权链与端点策略门禁）
        RealtimeHandshakeContext context = RealtimeHandshakeContext.ofWebSocket(
                request,
                endpointPolicy.endpointId(),
                endpointPolicy.path(),
                queryParams,
                endpointPolicy.readOnly(),
                endpointPolicy.allowedAuthTypes(),
                attributes
        );
        attributes.put(AtengWebSocketHandler.ENDPOINT_ID_ATTR, context.getEndpointId());
        if (endpointPolicy.maxConnectionsPerUser() != null) {
            attributes.put(AtengWebSocketHandler.MAX_CONNECTIONS_OVERRIDE_ATTR, endpointPolicy.maxConnectionsPerUser());
        }

        boolean hasProvider = RealtimeHandshakeAuthChain.hasAnyProvider(authProvider);

        if (token != null && !token.isBlank()) {
            if (hasProvider) {
                RealtimeAuthPayload payload;
                try {
                    payload = RealtimeHandshakeAuthChain.authenticate(authProvider, context, token);
                } catch (RealtimeAuthRejectedException ex) {
                    log.warn("[Realtime] WebSocket 握手鉴权被拒绝: status={}, reason={}", ex.getStatus(), ex.getMessage());
                    return rejectWithStatus(response, ex.getStatus());
                }
                if (payload == null) {
                    log.warn("[Realtime] WebSocket 握手鉴权失败: 无效或已过期的 Token");
                    return rejectUnauthorized(response);
                }
                // 绑定已认证身份属性与权限快照
                String actualDevice = (deviceType != null && !deviceType.isBlank())
                        ? deviceType
                        : payload.getDeviceType();
                SessionKey sessionKey = SessionKey.of(payload.getUserId(), actualDevice, clientId);
                attributes.put(AtengWebSocketHandler.SESSION_KEY_ATTR, sessionKey);
                RealtimeHandshakeAuthChain.applyPayloadAttributes(payload, context.isReadOnly(), true, attributes);
                log.debug("[Realtime] WebSocket 握手鉴权成功: sessionKey={}, endpointId={}, authType={}",
                        sessionKey, context.getEndpointId(), payload.getAuthType());
                handleSecWebSocketProtocol(request, response, token, endpointPolicy);
                return true;
            } else {
                // 未装配 AuthProvider
                if (effectiveAllowAnonymous) {
                    SessionKey sessionKey = SessionKey.anonymous(clientId);
                    attributes.put(AtengWebSocketHandler.SESSION_KEY_ATTR, sessionKey);
                    attributes.put(AtengWebSocketHandler.AUTH_TYPE_ATTR, "anonymous");
                    if (context.isReadOnly()) {
                        attributes.put(AtengWebSocketHandler.READ_ONLY_ATTR, Boolean.TRUE);
                    }
                    handleSecWebSocketProtocol(request, response, token, endpointPolicy);
                    return true;
                }
                log.warn("[Realtime] WebSocket 未装配鉴权提供者，拒绝凭据连接");
                return rejectUnauthorized(response);
            }
        }

        // 未携带 Token：检查是否允许匿名访问
        if (effectiveAllowAnonymous) {
            SessionKey sessionKey = SessionKey.anonymous(clientId);
            attributes.put(AtengWebSocketHandler.SESSION_KEY_ATTR, sessionKey);
            attributes.put(AtengWebSocketHandler.AUTH_TYPE_ATTR, "anonymous");
            if (context.isReadOnly()) {
                attributes.put(AtengWebSocketHandler.READ_ONLY_ATTR, Boolean.TRUE);
            }
            log.debug("[Realtime] WebSocket 允许匿名访客连接: sessionKey={}", sessionKey);
            handleSecWebSocketProtocol(request, response, null, endpointPolicy);
            return true;
        }

        log.warn("[Realtime] WebSocket 拒绝未携带凭据的连接请求: clientId={}", clientId);
        return rejectUnauthorized(response);
    }

    private String resolveExplicitEndpointId(Map<String, Object> attributes) {
        if (attributes != null) {
            Object raw = attributes.get(AtengWebSocketHandler.ENDPOINT_ID_ATTR);
            if (raw instanceof String s && !s.isBlank()) {
                return s.trim();
            }
        }
        return null;
    }

    private String resolveEndpointPath(ServerHttpRequest request) {
        if (request != null && request.getURI() != null) {
            return request.getURI().getPath();
        }
        return properties != null && properties.getWebsocket() != null
                ? properties.getWebsocket().getPath()
                : "/ws/realtime";
    }

    /**
     * 设置指定拒绝状态码并显式关闭握手响应通道
     *
     * @param response HTTP 响应
     * @param status   HTTP 状态码
     * @return 恒定返回 false 以阻断握手
     */
    private boolean rejectWithStatus(ServerHttpResponse response, HttpStatus status) {
        response.setStatusCode(status != null ? status : HttpStatus.UNAUTHORIZED);
        try {
            response.close();
        } catch (Exception ex) {
            log.debug("[Realtime] 关闭被拒绝握手响应通道时出现非致命异常: status={}, reason={}",
                    response.getHeaders(), ex.getMessage());
        }
        return false;
    }

    /**
     * 设置 401 未授权状态并显式关闭握手响应通道
     *
     * @param response HTTP 响应
     * @return 恒定返回 false 以阻断握手
     */
    private boolean rejectUnauthorized(ServerHttpResponse response) {
        return rejectWithStatus(response, HttpStatus.UNAUTHORIZED);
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
     * 按照 Query -> Header -> Cookie 优先级提取 Token（支持端点专属覆盖）
     */
    private String extractToken(ServerHttpRequest request,
                                Map<String, String> queryParams,
                                RealtimeWebSocketEndpointSupport.EndpointPolicy policy) {
        RealtimeTokenExtractor extractor = tokenExtractorProvider != null
                ? tokenExtractorProvider.getIfAvailable(() -> fallbackTokenExtractor)
                : fallbackTokenExtractor;
        return extractor.extract(
                request,
                queryParams,
                policy != null ? policy.tokenName() : null,
                policy != null ? policy.tokenQueryParamNames() : null
        );
    }

    private void handleSecWebSocketProtocol(ServerHttpRequest request,
                                            ServerHttpResponse response,
                                            String extractedToken,
                                            RealtimeWebSocketEndpointSupport.EndpointPolicy policy) {
        if (request == null || response == null || request.getHeaders() == null) {
            return;
        }
        List<String> rawHeaders = request.getHeaders().get("Sec-WebSocket-Protocol");
        if (rawHeaders == null || rawHeaders.isEmpty()) {
            return;
        }
        RealtimeProperties.SubprotocolProperties subProps = (policy != null && policy.subprotocol() != null)
                ? policy.subprotocol()
                : (properties != null && properties.getWebsocket() != null
                        ? properties.getWebsocket().getSubprotocol()
                        : new RealtimeProperties.SubprotocolProperties());
        SubprotocolEchoMode mode = (subProps != null && subProps.getEchoMode() != null)
                ? subProps.getEchoMode()
                : SubprotocolEchoMode.WHITELIST;
        if (mode == SubprotocolEchoMode.NONE) {
            return;
        }
        List<String> requestedProtocols = parseRequestedSubprotocols(rawHeaders);
        if (requestedProtocols.isEmpty()) {
            return;
        }
        if (mode == SubprotocolEchoMode.LEGACY) {
            response.getHeaders().set("Sec-WebSocket-Protocol", requestedProtocols.get(0));
            return;
        }
        // WHITELIST 模式：按请求声明顺序选取首个命中允许列表且绝不等于提取 Token 的子协议回写
        List<String> allowedProtocols = subProps != null ? subProps.getAllowedProtocols() : null;
        if (allowedProtocols == null || allowedProtocols.isEmpty()) {
            return;
        }
        String trimmedToken = (extractedToken != null && !extractedToken.isBlank()) ? extractedToken.trim() : null;
        for (String candidate : requestedProtocols) {
            if (trimmedToken != null && trimmedToken.equals(candidate)) {
                continue;
            }
            if (matchesAllowedProtocol(candidate, allowedProtocols)) {
                response.getHeaders().set("Sec-WebSocket-Protocol", candidate);
                return;
            }
        }
    }

    private static List<String> parseRequestedSubprotocols(List<String> rawHeaders) {
        List<String> result = new ArrayList<>();
        for (String headerVal : rawHeaders) {
            if (headerVal == null || headerVal.isBlank()) {
                continue;
            }
            String[] parts = headerVal.split(",");
            for (String part : parts) {
                if (part != null && !part.isBlank()) {
                    result.add(part.trim());
                }
            }
        }
        return result;
    }

    private static boolean matchesAllowedProtocol(String candidate, List<String> allowedProtocols) {
        for (String allowed : allowedProtocols) {
            if (allowed != null && !allowed.isBlank() && allowed.trim().equalsIgnoreCase(candidate)) {
                return true;
            }
        }
        return false;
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
            } catch (Exception ex) {
                log.debug("[Realtime] 解析握手 Query 参数片段失败，已忽略该字段: pair={}, reason={}", pair, ex.getMessage());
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
