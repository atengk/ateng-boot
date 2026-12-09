package io.github.atengk.boot.realtime.websocket;

import io.github.atengk.boot.realtime.auth.RealtimeHandshakeContext;
import io.github.atengk.boot.realtime.autoconfigure.RealtimeCorsSupport;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * WebSocket 多端点配置解析、路径唯一性校验与策略定位辅助组件
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class RealtimeWebSocketEndpointSupport {

    private RealtimeWebSocketEndpointSupport() {
    }

    /**
     * 校验全部 WebSocket 端点路径唯一性与跨域配置合法性（启动期 Fail-Fast）
     *
     * @param properties 实时底座配置属性
     */
    public static void validate(RealtimeProperties properties) {
        resolveEndpoints(properties);
    }

    /**
     * 解析并校验全部 WebSocket 端点策略描述符（保持声明顺序，主端点 default 始终位于首位）
     *
     * @param properties 实时底座配置属性
     * @return 不可变端点策略列表
     */
    public static List<EndpointPolicy> resolveEndpoints(RealtimeProperties properties) {
        RealtimeProperties actualProps = properties != null ? properties : new RealtimeProperties();
        RealtimeProperties.WebSocketProperties wsProps = actualProps.getWebsocket() != null
                ? actualProps.getWebsocket()
                : new RealtimeProperties.WebSocketProperties();
        if (!wsProps.isEnabled()) {
            return Collections.emptyList();
        }

        Map<String, RealtimeProperties.WebSocketEndpointProperties> configured = wsProps.getEndpoints();
        RealtimeProperties.WebSocketEndpointProperties defaultOverride = configured != null
                ? configured.get(RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID)
                : null;

        String rawDefaultPath = (defaultOverride != null && defaultOverride.getPath() != null && !defaultOverride.getPath().isBlank())
                ? defaultOverride.getPath()
                : wsProps.getPath();
        String defaultPath = normalizeAndRequirePath(RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID, rawDefaultPath);

        Map<String, EndpointPolicy> byId = new LinkedHashMap<>();
        Map<String, String> pathOwners = new LinkedHashMap<>();
        pathOwners.put(defaultPath, RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID);
        byId.put(
                RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID,
                buildPolicy(RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID, defaultPath, defaultOverride, wsProps)
        );

        if (configured != null && !configured.isEmpty()) {
            for (Map.Entry<String, RealtimeProperties.WebSocketEndpointProperties> entry : configured.entrySet()) {
                String rawId = entry.getKey();
                if (rawId == null || rawId.isBlank()) {
                    throw new IllegalStateException("Invalid WebSocket endpoint configuration: endpointId must not be blank");
                }
                String endpointId = rawId.trim();
                if (RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID.equals(endpointId)) {
                    continue;
                }
                RealtimeProperties.WebSocketEndpointProperties cfg = entry.getValue();
                if (cfg == null) {
                    throw new IllegalStateException("Invalid WebSocket endpoint [" + endpointId + "]: configuration must not be null");
                }
                String path = normalizeAndRequirePath(endpointId, cfg.getPath());
                String existingOwner = pathOwners.putIfAbsent(path, endpointId);
                if (existingOwner != null) {
                    throw new IllegalStateException(
                            "Duplicate WebSocket endpoint path [" + path + "] declared by ["
                                    + existingOwner + "] and [" + endpointId + "]");
                }
                byId.put(endpointId, buildPolicy(endpointId, path, cfg, wsProps));
            }
        }

        return List.copyOf(new ArrayList<>(byId.values()));
    }

    /**
     * 根据显式 endpointId 或请求 URI 路径解析命中的端点策略，未显式命中时回退至 default 端点
     *
     * @param properties         实时底座配置属性
     * @param explicitEndpointId 显式传入的 endpointId（可空）
     * @param requestPath        请求 URI 路径（可空）
     * @return 匹配的端点策略（绝不为 null）
     */
    public static EndpointPolicy resolveForRequest(RealtimeProperties properties,
                                                   String explicitEndpointId,
                                                   String requestPath) {
        List<EndpointPolicy> policies = resolveEndpoints(properties);
        if (policies.isEmpty()) {
            RealtimeProperties.WebSocketProperties wsProps = (properties != null && properties.getWebsocket() != null)
                    ? properties.getWebsocket()
                    : new RealtimeProperties.WebSocketProperties();
            return buildPolicy(RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID, "/ws/realtime", null, wsProps);
        }
        if (explicitEndpointId != null && !explicitEndpointId.isBlank()) {
            String targetId = explicitEndpointId.trim();
            for (EndpointPolicy policy : policies) {
                if (policy.endpointId().equals(targetId)) {
                    return policy;
                }
            }
        }
        if (requestPath != null && !requestPath.isBlank()) {
            String normalizedReq = normalizePath(requestPath);
            for (EndpointPolicy policy : policies) {
                if (policy.path().equals(normalizedReq)) {
                    return policy;
                }
            }
            for (EndpointPolicy policy : policies) {
                if (!RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID.equals(policy.endpointId())
                        && normalizedReq.endsWith(policy.path())) {
                    return policy;
                }
            }
        }
        return policies.get(0);
    }

    private static EndpointPolicy buildPolicy(String endpointId,
                                              String normalizedPath,
                                              RealtimeProperties.WebSocketEndpointProperties cfg,
                                              RealtimeProperties.WebSocketProperties globalWsProps) {
        RealtimeProperties.SubprotocolProperties effectiveSubprotocol =
                (cfg != null && cfg.getSubprotocol() != null)
                        ? cfg.getSubprotocol()
                        : (globalWsProps != null ? globalWsProps.getSubprotocol() : new RealtimeProperties.SubprotocolProperties());
        if (cfg == null) {
            return new EndpointPolicy(
                    endpointId, normalizedPath, Collections.emptySet(),
                    null, null, null, false, null, null, effectiveSubprotocol);
        }
        if (cfg.getCors() != null) {
            RealtimeCorsSupport.validate(cfg.getCors());
        }
        Set<String> allowedAuthTypes = sanitizeSet(cfg.getAllowedAuthTypes());
        String tokenName = (cfg.getTokenName() != null && !cfg.getTokenName().isBlank())
                ? cfg.getTokenName().trim()
                : null;
        List<String> queryParams = sanitizeList(cfg.getTokenQueryParamNames());
        Integer maxConnections = cfg.getMaxConnectionsPerUser();
        if (maxConnections != null && maxConnections < 0) {
            throw new IllegalStateException(
                    "Invalid maxConnectionsPerUser for WebSocket endpoint [" + endpointId + "]: " + maxConnections);
        }
        return new EndpointPolicy(
                endpointId,
                normalizedPath,
                allowedAuthTypes,
                cfg.getAllowAnonymous(),
                tokenName,
                queryParams,
                cfg.isReadOnly(),
                maxConnections,
                cfg.getCors(),
                effectiveSubprotocol
        );
    }

    private static String normalizeAndRequirePath(String endpointId, String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalStateException(
                    "Invalid WebSocket endpoint [" + endpointId + "]: path must not be blank");
        }
        return normalizePath(rawPath);
    }

    static String normalizePath(String rawPath) {
        String trimmed = rawPath.trim();
        if (!trimmed.startsWith("/")) {
            trimmed = "/" + trimmed;
        }
        while (trimmed.length() > 1 && trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static Set<String> sanitizeSet(Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>(raw.size());
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                result.add(item.trim());
            }
        }
        return result.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(result);
    }

    private static List<String> sanitizeList(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        List<String> result = new ArrayList<>(raw.size());
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                result.add(item.trim());
            }
        }
        return result.isEmpty() ? null : Collections.unmodifiableList(result);
    }

    /**
     * 解析后的不可变 WebSocket 端点策略描述符
     */
    public record EndpointPolicy(
            String endpointId,
            String path,
            Set<String> allowedAuthTypes,
            Boolean allowAnonymous,
            String tokenName,
            List<String> tokenQueryParamNames,
            boolean readOnly,
            Integer maxConnectionsPerUser,
            RealtimeProperties.CorsProperties cors,
            RealtimeProperties.SubprotocolProperties subprotocol
    ) {
    }
}
