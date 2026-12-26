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

    private static final String DEFAULT_LOGIN_TYPE = "login";

    private RealtimeWebSocketEndpointSupport() {
    }

    /**
     * 校验全部 WebSocket 端点路径唯一性、保留端点名冲突与跨域配置合法性（启动期 Fail-Fast）
     *
     * @param properties 实时底座配置属性
     */
    public static void validate(RealtimeProperties properties) {
        resolveEndpoints(properties);
    }

    /**
     * 汇总全局与全部 WebSocket 附加端点纳管的 Sa-Token {@code loginType} 集合（自动归一默认 {@code "login"}）
     *
     * @param properties 实时底座配置属性
     * @return 非空不可变账号体系集合
     */
    public static Set<String> resolveManagedLoginTypes(RealtimeProperties properties) {
        Set<String> types = new LinkedHashSet<>();
        String globalType = (properties != null && properties.getAuth() != null
                && properties.getAuth().getLoginType() != null
                && !properties.getAuth().getLoginType().isBlank())
                ? properties.getAuth().getLoginType().trim()
                : DEFAULT_LOGIN_TYPE;
        types.add(globalType);

        if (properties != null && properties.getWebsocket() != null
                && properties.getWebsocket().getEndpoints() != null) {
            for (RealtimeProperties.WebSocketEndpointProperties ep : properties.getWebsocket().getEndpoints().values()) {
                if (ep != null && ep.getLoginType() != null && !ep.getLoginType().isBlank()) {
                    types.add(ep.getLoginType().trim());
                }
            }
        }
        return Collections.unmodifiableSet(types);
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
        boolean allowCookieAuth = actualProps.getAuth() == null || actualProps.getAuth().isAllowCookieAuth();

        Map<String, RealtimeProperties.WebSocketEndpointProperties> configured = wsProps.getEndpoints();
        RealtimeProperties.WebSocketEndpointProperties defaultOverride = null;
        if (configured != null) {
            for (Map.Entry<String, RealtimeProperties.WebSocketEndpointProperties> entry : configured.entrySet()) {
                String rawId = entry.getKey();
                if (rawId != null && RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID.equals(rawId.trim())) {
                    if (defaultOverride != null) {
                        throw new IllegalStateException("Duplicate WebSocket endpoint configuration for [default]");
                    }
                    defaultOverride = entry.getValue();
                }
            }
        }

        String rawDefaultPath = (defaultOverride != null && defaultOverride.getPath() != null && !defaultOverride.getPath().isBlank())
                ? defaultOverride.getPath()
                : wsProps.getPath();
        String defaultPath = normalizeAndRequirePath(RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID, rawDefaultPath);

        Map<String, EndpointPolicy> byId = new LinkedHashMap<>();
        Map<String, String> pathOwners = new LinkedHashMap<>();
        pathOwners.put(defaultPath, RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID);
        byId.put(
                RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID,
                buildPolicy(RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID, defaultPath, defaultOverride, wsProps, allowCookieAuth)
        );

        if (configured != null && !configured.isEmpty()) {
            for (Map.Entry<String, RealtimeProperties.WebSocketEndpointProperties> entry : configured.entrySet()) {
                String rawId = entry.getKey();
                if (rawId == null || rawId.isBlank()) {
                    throw new IllegalStateException("Invalid WebSocket endpoint configuration: endpointId must not be blank");
                }
                String endpointId = rawId.trim();
                if (RealtimeHandshakeContext.DEFAULT_SSE_ENDPOINT_ID.equalsIgnoreCase(endpointId)) {
                    throw new IllegalStateException(
                            "Invalid WebSocket endpoint configuration: endpointId [sse] is reserved for SSE channel");
                }
                if (RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID.equals(endpointId)) {
                    continue;
                }
                if (byId.containsKey(endpointId)) {
                    throw new IllegalStateException("Duplicate WebSocket endpointId [" + endpointId + "]");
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
                byId.put(endpointId, buildPolicy(endpointId, path, cfg, wsProps, allowCookieAuth));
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
            return buildPolicy(RealtimeHandshakeContext.DEFAULT_WEBSOCKET_ENDPOINT_ID, "/ws/realtime", null, wsProps, false);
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
                                              RealtimeProperties.WebSocketProperties globalWsProps,
                                              boolean allowCookieAuth) {
        RealtimeProperties.SubprotocolProperties effectiveSubprotocol =
                (cfg != null && cfg.getSubprotocol() != null)
                        ? cfg.getSubprotocol()
                        : (globalWsProps != null ? globalWsProps.getSubprotocol() : new RealtimeProperties.SubprotocolProperties());
        if (cfg == null) {
            return new EndpointPolicy(
                    endpointId, normalizedPath, Collections.emptySet(),
                    null, null, null, null, false, null, null, effectiveSubprotocol);
        }
        if (cfg.getCors() != null) {
            RealtimeCorsSupport.validate(cfg.getCors(), allowCookieAuth);
        }
        Set<String> allowedAuthTypes = sanitizeSet(cfg.getAllowedAuthTypes());
        String loginType = (cfg.getLoginType() != null && !cfg.getLoginType().isBlank())
                ? cfg.getLoginType().trim()
                : null;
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
                loginType,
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

    public static String normalizePath(String rawPath) {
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
            String loginType,
            String tokenName,
            List<String> tokenQueryParamNames,
            boolean readOnly,
            Integer maxConnectionsPerUser,
            RealtimeProperties.CorsProperties cors,
            RealtimeProperties.SubprotocolProperties subprotocol
    ) {
        /**
         * 兼容旧版 10 参构造（无独立 loginType 覆盖）
         */
        public EndpointPolicy(
                String endpointId,
                String path,
                Set<String> allowedAuthTypes,
                Boolean allowAnonymous,
                String tokenName,
                List<String> tokenQueryParamNames,
                boolean readOnly,
                Integer maxConnectionsPerUser,
                RealtimeProperties.CorsProperties cors,
                RealtimeProperties.SubprotocolProperties subprotocol) {
            this(endpointId, path, allowedAuthTypes, allowAnonymous, null,
                    tokenName, tokenQueryParamNames, readOnly, maxConnectionsPerUser, cors, subprotocol);
        }
    }
}
