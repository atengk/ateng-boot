package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.enums.ChannelType;
import jakarta.servlet.http.HttpServletRequest;
import lombok.Getter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServletServerHttpRequest;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * 传输中立的实时建连握手上下文值对象
 * <p>
 * 统一封装 WebSocket {@link ServerHttpRequest}（SSE 场景自动经 {@link ServletServerHttpRequest} 适配）、
 * 目标逻辑端点标识（{@code endpointId}）、端点路径、Query 参数、只读策略与允许认证方式白名单，
 * 使 WebSocket 与 SSE 共用同一套有序复合握手鉴权链及租户解析 SPI。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
public class RealtimeHandshakeContext {

    public static final String DEFAULT_WEBSOCKET_ENDPOINT_ID = "default";
    public static final String DEFAULT_SSE_ENDPOINT_ID = "sse";

    private final ServerHttpRequest request;
    private final HttpServletRequest servletRequest;
    private final ChannelType channelType;
    private final String endpointId;
    private final String endpointPath;
    private final Map<String, String> queryParams;
    private final boolean readOnly;
    private final Set<String> allowedAuthTypes;
    private final String loginType;
    private final Map<String, Object> attributes;

    private RealtimeHandshakeContext(ServerHttpRequest request,
                                     HttpServletRequest servletRequest,
                                     ChannelType channelType,
                                     String endpointId,
                                     String endpointPath,
                                     Map<String, String> queryParams,
                                     boolean readOnly,
                                     Set<String> allowedAuthTypes,
                                     String loginType,
                                     Map<String, Object> attributes) {
        this.request = request;
        this.servletRequest = servletRequest;
        this.channelType = channelType;
        this.endpointId = (endpointId != null && !endpointId.isBlank())
                ? endpointId.trim()
                : (channelType == ChannelType.SSE ? DEFAULT_SSE_ENDPOINT_ID : DEFAULT_WEBSOCKET_ENDPOINT_ID);
        this.endpointPath = endpointPath;
        this.queryParams = (queryParams != null && !queryParams.isEmpty())
                ? Collections.unmodifiableMap(new LinkedHashMap<>(queryParams))
                : Collections.emptyMap();
        this.readOnly = readOnly;
        this.allowedAuthTypes = sanitizeStringSet(allowedAuthTypes);
        this.loginType = (loginType != null && !loginType.isBlank()) ? loginType.trim() : null;
        this.attributes = attributes != null ? attributes : new LinkedHashMap<>();
    }

    /**
     * 构建 WebSocket 握手上下文
     */
    public static RealtimeHandshakeContext ofWebSocket(ServerHttpRequest request,
                                                       String endpointId,
                                                       String endpointPath,
                                                       Map<String, String> queryParams,
                                                       boolean readOnly,
                                                       Set<String> allowedAuthTypes,
                                                       Map<String, Object> attributes) {
        return ofWebSocket(request, endpointId, endpointPath, queryParams, readOnly, allowedAuthTypes, null, attributes);
    }

    /**
     * 构建 WebSocket 握手上下文（支持端点级 loginType 账号体系覆盖）
     */
    public static RealtimeHandshakeContext ofWebSocket(ServerHttpRequest request,
                                                       String endpointId,
                                                       String endpointPath,
                                                       Map<String, String> queryParams,
                                                       boolean readOnly,
                                                       Set<String> allowedAuthTypes,
                                                       String loginType,
                                                       Map<String, Object> attributes) {
        HttpServletRequest servletReq = (request instanceof ServletServerHttpRequest ssr) ? ssr.getServletRequest() : null;
        return new RealtimeHandshakeContext(
                request, servletReq, ChannelType.WEBSOCKET, endpointId, endpointPath,
                queryParams, readOnly, allowedAuthTypes, loginType, attributes);
    }

    /**
     * 构建 SSE 建连上下文（将 {@link HttpServletRequest} 适配为 {@link ServerHttpRequest}）
     */
    public static RealtimeHandshakeContext ofSse(HttpServletRequest servletRequest,
                                                 String endpointPath,
                                                 Map<String, String> queryParams,
                                                 Set<String> allowedAuthTypes,
                                                 Map<String, Object> attributes) {
        ServerHttpRequest adapted = servletRequest != null ? new ServletServerHttpRequest(servletRequest) : null;
        return new RealtimeHandshakeContext(
                adapted, servletRequest, ChannelType.SSE, DEFAULT_SSE_ENDPOINT_ID, endpointPath,
                queryParams, false, allowedAuthTypes, null, attributes);
    }

    /**
     * 读取指定请求头首个值（兼容 WebSocket {@link ServerHttpRequest} 与 Servlet 请求）
     */
    public String getHeader(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        if (servletRequest != null) {
            String val = servletRequest.getHeader(name);
            if (val != null && !val.isBlank()) {
                return val.trim();
            }
        }
        if (request != null && request.getHeaders() != null) {
            String val = request.getHeaders().getFirst(name);
            if (val != null && !val.isBlank()) {
                return val.trim();
            }
        }
        return null;
    }

    /**
     * 读取指定 Query 参数值
     */
    public String getQueryParam(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String val = queryParams.get(name);
        if (val != null && !val.isBlank()) {
            return val.trim();
        }
        if (servletRequest != null) {
            String param = servletRequest.getParameter(name);
            if (param != null && !param.isBlank()) {
                return param.trim();
            }
        }
        return null;
    }

    /**
     * 校验给定认证方式是否命中当前端点允许列表
     */
    public boolean isAuthTypeAllowed(String authType) {
        if (allowedAuthTypes.isEmpty()) {
            return true;
        }
        if (authType == null || authType.isBlank()) {
            return false;
        }
        String normalized = authType.trim();
        for (String allowed : allowedAuthTypes) {
            if (allowed.equalsIgnoreCase(normalized)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> sanitizeStringSet(Set<String> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String item : source) {
            if (item != null && !item.isBlank()) {
                result.add(item.trim());
            }
        }
        return result.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(result);
    }
}
