package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.enums.SubprotocolEchoMode;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 实时通信原生 WebSocket 握手安全拦截器
 * <p>
 * 遵循 Query -> Header -> Cookie 三阶优先级自适应提取用户凭据 Token，
 * 调用 {@link RealtimeHandshakeAuthChain} 有序复合鉴权链进行身份解析，
 * 支持端点级 {@code login-type} / {@code allowed-auth-types} / {@code read-only} / {@code subprotocol} 隔离策略、
 * {@code query-ticket-only} 与 {@code allow-cookie-auth} 防线，以及绝不反射原始 Token 的子协议回执。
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
    private final RealtimeMetricsRecorder metricsRecorder;

    public AtengHandshakeInterceptor(RealtimeProperties properties,
                                     ObjectProvider<RealtimeAuthHandshakeProvider> authProvider) {
        this(properties, authProvider, null, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengHandshakeInterceptor(RealtimeProperties properties,
                                     ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                                     ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider) {
        this(properties, authProvider, shutdownHandlerProvider, null, RealtimeMetricsRecorder.NOOP);
    }

    public AtengHandshakeInterceptor(RealtimeProperties properties,
                                     ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                                     ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                                     ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider) {
        this(properties, authProvider, shutdownHandlerProvider, tokenExtractorProvider, RealtimeMetricsRecorder.NOOP);
    }

    public AtengHandshakeInterceptor(RealtimeProperties properties,
                                     ObjectProvider<RealtimeAuthHandshakeProvider> authProvider,
                                     ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                                     ObjectProvider<RealtimeTokenExtractor> tokenExtractorProvider,
                                     RealtimeMetricsRecorder metricsRecorder) {
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.authProvider = authProvider;
        this.shutdownHandlerProvider = shutdownHandlerProvider;
        this.tokenExtractorProvider = tokenExtractorProvider;
        this.fallbackTokenExtractor = new RealtimeTokenExtractor(this.properties);
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request,
                                   ServerHttpResponse response,
                                   WebSocketHandler wsHandler,
                                   Map<String, Object> attributes) throws Exception {

        // 0. 优雅停机排空防御：正在停机时拒绝新连接，返回 HTTP 503 Service Unavailable
        if (isDraining()) {
            log.warn("[Realtime] 服务端正在执行优雅停机排空，拒绝 WebSocket 握手请求");
            metricsRecorder.recordHandshake("websocket", "rejected", "draining");
            return rejectWithStatus(response, HttpStatus.SERVICE_UNAVAILABLE);
        }

        // 1. 解析 Query 参数集合（首参优先，对齐 Servlet getParameter 防止 HPP 参数污染）
        Map<String, String> queryParams = parseQueryParams(request.getURI());

        // 2. 提取 clientId 与 deviceType
        String clientId = queryParams.get("clientId");
        if (clientId == null || clientId.isBlank()) {
            clientId = UUID.randomUUID().toString().replace("-", "");
        } else {
            clientId = clientId.trim();
        }

        String deviceType = queryParams.get("deviceType");
        if (deviceType == null || deviceType.isBlank()) {
            deviceType = request.getHeaders() != null ? request.getHeaders().getFirst("X-Device-Type") : null;
        }
        if (deviceType != null) {
            deviceType = deviceType.trim();
        }

        // 3. 解析当前端点隔离策略
        String explicitEndpointId = resolveExplicitEndpointId(attributes);
        String requestPath = resolveEndpointPath(request);
        RealtimeWebSocketEndpointSupport.EndpointPolicy endpointPolicy =
                RealtimeWebSocketEndpointSupport.resolveForRequest(properties, explicitEndpointId, requestPath);
        boolean effectiveAllowAnonymous = endpointPolicy.allowAnonymous() != null
                ? endpointPolicy.allowAnonymous()
                : properties.getAuth().isAllowAnonymous();

        // 4. 三阶优先级自适应提取凭据 Token（Query -> Header -> Cookie，支持端点覆盖与子协议过滤）
        RealtimeTokenExtractor extractor = resolveExtractor();
        List<String> allowedSubprotocols = endpointPolicy.subprotocol() != null
                ? endpointPolicy.subprotocol().getAllowedProtocols()
                : null;
        String token = extractor.extract(
                request,
                queryParams,
                endpointPolicy.tokenName(),
                endpointPolicy.tokenQueryParamNames(),
                endpointPolicy.loginType(),
                allowedSubprotocols
        );
        // 若开启 query-ticket-only=true 且客户端在 URL Query 传入了非短票据凭据，未回退到安全头/Cookie 时直接拒绝防匿名降级
        if ((token == null || token.isBlank())
                && extractor.hasRejectedNonTicketQueryToken(
                queryParams::get, endpointPolicy.tokenName(), endpointPolicy.tokenQueryParamNames(), endpointPolicy.loginType())) {
            log.warn("[Realtime-Security] 已开启 query-ticket-only=true，拒绝通过 URL Query 传递长效凭据: endpointId={}",
                    endpointPolicy.endpointId());
            metricsRecorder.recordHandshake("websocket", "rejected", "unauthorized");
            return rejectUnauthorized(response);
        }

        // 5. 构建传输中立握手上下文
        RealtimeHandshakeContext context = RealtimeHandshakeContext.ofWebSocket(
                request,
                endpointPolicy.endpointId(),
                endpointPolicy.path(),
                queryParams,
                endpointPolicy.readOnly(),
                endpointPolicy.allowedAuthTypes(),
                endpointPolicy.loginType(),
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
                    metricsRecorder.recordHandshake("websocket", "rejected", mapStatusReason(ex.getStatus()));
                    return rejectWithStatus(response, ex.getStatus());
                }
                if (payload == null || payload.getUserId() == null || payload.getUserId().isBlank()) {
                    log.warn("[Realtime] WebSocket 握手鉴权失败: 无效、已过期或用户标识为空的凭据");
                    metricsRecorder.recordHandshake("websocket", "rejected", "unauthorized");
                    return rejectUnauthorized(response);
                }
                String actualDevice = (deviceType != null && !deviceType.isBlank())
                        ? deviceType
                        : payload.getDeviceType();
                SessionKey sessionKey;
                try {
                    sessionKey = SessionKey.of(payload.getUserId(), actualDevice, clientId);
                } catch (IllegalArgumentException ex) {
                    log.warn("[Realtime] WebSocket 握手会话标识非法: reason={}", ex.getMessage());
                    metricsRecorder.recordHandshake("websocket", "rejected", "bad_request");
                    return rejectWithStatus(response, HttpStatus.BAD_REQUEST);
                }
                attributes.put(AtengWebSocketHandler.SESSION_KEY_ATTR, sessionKey);
                RealtimeHandshakeAuthChain.applyPayloadAttributes(payload, context.isReadOnly(), true, attributes);
                // 若提供者未填充 tokenFingerprint 且非短票据，基于原始 Token 补记不可逆指纹以支撑单端精确强退
                if (!attributes.containsKey(AtengWebSocketHandler.TOKEN_FINGERPRINT_ATTR)) {
                    String fingerprint = RealtimeTokenFingerprintUtil.fingerprint(token);
                    if (fingerprint != null) {
                        attributes.put(AtengWebSocketHandler.TOKEN_FINGERPRINT_ATTR, fingerprint);
                    }
                }
                log.debug("[Realtime] WebSocket 握手鉴权成功: sessionKey={}, endpointId={}, authType={}",
                        sessionKey, context.getEndpointId(), payload.getAuthType());
                handleSecWebSocketProtocol(request, response, token, endpointPolicy);
                metricsRecorder.recordHandshake("websocket", "success", "ok");
                return true;
            } else {
                // 未装配 AuthProvider：校验匿名策略与端点白名单
                if (effectiveAllowAnonymous) {
                    if (!context.isAuthTypeAllowed("anonymous")) {
                        log.warn("[Realtime] 端点策略禁止匿名接入: endpointId={}, allowed={}",
                                context.getEndpointId(), context.getAllowedAuthTypes());
                        metricsRecorder.recordHandshake("websocket", "rejected", "forbidden");
                        return rejectWithStatus(response, HttpStatus.FORBIDDEN);
                    }
                    SessionKey sessionKey = safeAnonymousKey(clientId);
                    if (sessionKey == null) {
                        metricsRecorder.recordHandshake("websocket", "rejected", "bad_request");
                        return rejectWithStatus(response, HttpStatus.BAD_REQUEST);
                    }
                    attributes.put(AtengWebSocketHandler.SESSION_KEY_ATTR, sessionKey);
                    attributes.put(AtengWebSocketHandler.AUTH_TYPE_ATTR, "anonymous");
                    if (context.isReadOnly()) {
                        attributes.put(AtengWebSocketHandler.READ_ONLY_ATTR, Boolean.TRUE);
                    }
                    handleSecWebSocketProtocol(request, response, null, endpointPolicy);
                    metricsRecorder.recordHandshake("websocket", "success", "ok");
                    return true;
                }
                log.warn("[Realtime] WebSocket 未装配鉴权提供者，拒绝凭据连接");
                metricsRecorder.recordHandshake("websocket", "rejected", "unauthorized");
                return rejectUnauthorized(response);
            }
        }

        // 未携带 Token：检查是否允许匿名访问与端点白名单
        if (effectiveAllowAnonymous) {
            if (!context.isAuthTypeAllowed("anonymous")) {
                log.warn("[Realtime] 端点策略禁止匿名接入: endpointId={}, allowed={}",
                        context.getEndpointId(), context.getAllowedAuthTypes());
                metricsRecorder.recordHandshake("websocket", "rejected", "forbidden");
                return rejectWithStatus(response, HttpStatus.FORBIDDEN);
            }
            SessionKey sessionKey = safeAnonymousKey(clientId);
            if (sessionKey == null) {
                metricsRecorder.recordHandshake("websocket", "rejected", "bad_request");
                return rejectWithStatus(response, HttpStatus.BAD_REQUEST);
            }
            attributes.put(AtengWebSocketHandler.SESSION_KEY_ATTR, sessionKey);
            attributes.put(AtengWebSocketHandler.AUTH_TYPE_ATTR, "anonymous");
            if (context.isReadOnly()) {
                attributes.put(AtengWebSocketHandler.READ_ONLY_ATTR, Boolean.TRUE);
            }
            log.debug("[Realtime] WebSocket 允许匿名访客连接: sessionKey={}", sessionKey);
            handleSecWebSocketProtocol(request, response, null, endpointPolicy);
            metricsRecorder.recordHandshake("websocket", "success", "ok");
            return true;
        }

        log.warn("[Realtime] WebSocket 拒绝未携带凭据的连接请求: clientId={}", clientId);
        metricsRecorder.recordHandshake("websocket", "rejected", "unauthorized");
        return rejectUnauthorized(response);
    }

    private static SessionKey safeAnonymousKey(String clientId) {
        try {
            return SessionKey.anonymous(clientId);
        } catch (IllegalArgumentException ex) {
            log.warn("[Realtime] 匿名连接 clientId 非法: reason={}", ex.getMessage());
            return null;
        }
    }

    private static String mapStatusReason(HttpStatus status) {
        if (status == null) {
            return "unauthorized";
        }
        return switch (status) {
            case FORBIDDEN -> "forbidden";
            case TOO_MANY_REQUESTS -> "quota_exceeded";
            case SERVICE_UNAVAILABLE -> "service_unavailable";
            case BAD_REQUEST -> "bad_request";
            default -> "unauthorized";
        };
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

    private boolean rejectWithStatus(ServerHttpResponse response, HttpStatus status) {
        HttpStatus actualStatus = status != null ? status : HttpStatus.UNAUTHORIZED;
        response.setStatusCode(actualStatus);
        try {
            response.close();
        } catch (Exception ex) {
            log.debug("[Realtime] 关闭被拒绝握手响应通道时出现非致命异常: status={}, reason={}",
                    actualStatus.value(), ex.getMessage());
        }
        return false;
    }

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

    private RealtimeTokenExtractor resolveExtractor() {
        return tokenExtractorProvider != null
                ? tokenExtractorProvider.getIfAvailable(() -> fallbackTokenExtractor)
                : fallbackTokenExtractor;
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
        String trimmedToken = (extractedToken != null && !extractedToken.isBlank()) ? extractedToken.trim() : null;
        if (mode == SubprotocolEchoMode.LEGACY) {
            // 即使在 LEGACY 模式下也绝不将已认证凭据反射回响应头
            for (String candidate : requestedProtocols) {
                if (trimmedToken != null && trimmedToken.equals(candidate)) {
                    continue;
                }
                response.getHeaders().set("Sec-WebSocket-Protocol", candidate);
                return;
            }
            return;
        }
        // WHITELIST 模式：按请求声明顺序选取首个命中允许列表且绝不等于提取 Token 的子协议回写
        List<String> allowedProtocols = subProps != null ? subProps.getAllowedProtocols() : null;
        if (allowedProtocols == null || allowedProtocols.isEmpty()) {
            return;
        }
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
                    // 首参优先，对齐 Servlet HttpServletRequest.getParameter() 防 HPP 冲突
                    params.putIfAbsent(key, val);
                } else if (idx < 0 && !pair.isBlank()) {
                    params.putIfAbsent(URLDecoder.decode(pair, StandardCharsets.UTF_8), "");
                }
            } catch (Exception ex) {
                String safeKey = idx > 0 ? pair.substring(0, Math.min(idx, 32)) : "<malformed>";
                log.debug("[Realtime] 解析握手 Query 参数片段失败，已忽略该字段: key={}, reason={}", safeKey, ex.getMessage());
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
