package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServletServerHttpRequest;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * WebSocket 与 SSE 统一三阶凭据提取组件
 * <p>
 * 严格遵循 {@code URL Query -> HTTP Header -> Cookie} 三阶优先级提取访问凭据；
 * 配置显式 {@code ateng.boot.realtime.auth.token-name} 时作为最高优先级统一令牌名，
 * 未显式配置时可按需动态感知目标 {@code StpLogic.getTokenName()} 并保留兼容回退。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Slf4j
public class RealtimeTokenExtractor {

    private static final String DEFAULT_SATOKEN_NAME = "satoken";
    private static final String DEFAULT_HEADER_NAME = "Authorization";
    private static final String DEFAULT_TOKEN_PREFIX = "Bearer ";
    private static final List<String> DEFAULT_QUERY_PARAM_NAMES = List.of("token", DEFAULT_SATOKEN_NAME, "access_token");

    private final RealtimeProperties properties;
    private final Supplier<String> dynamicTokenNameSupplier;

    public RealtimeTokenExtractor(RealtimeProperties properties) {
        this(properties, null);
    }

    public RealtimeTokenExtractor(RealtimeProperties properties, Supplier<String> dynamicTokenNameSupplier) {
        this.properties = properties;
        this.dynamicTokenNameSupplier = dynamicTokenNameSupplier;
    }

    /**
     * 从 WebSocket 握手请求中按三阶优先级提取令牌
     *
     * @param request     WebSocket 握手请求
     * @param queryParams 已解析的 Query 参数映射
     * @return 提取到的令牌（未找到时返回 null）
     */
    public String extract(ServerHttpRequest request, Map<String, String> queryParams) {
        return extract(request, queryParams, null, null);
    }

    /**
     * 从 WebSocket 握手请求中按三阶优先级提取令牌（支持端点级令牌名与 Query 参数覆写）
     *
     * @param request                WebSocket 握手请求
     * @param queryParams            已解析的 Query 参数映射
     * @param overrideTokenName      可选端点专属令牌名覆盖
     * @param overrideQueryParamNames 可选端点专属 Query 参数列表覆盖
     * @return 提取到的令牌（未找到时返回 null）
     */
    public String extract(ServerHttpRequest request,
                          Map<String, String> queryParams,
                          String overrideTokenName,
                          List<String> overrideQueryParamNames) {
        if (request == null) {
            return null;
        }
        Cookie[] cookies = null;
        if (request instanceof ServletServerHttpRequest servletRequest && servletRequest.getServletRequest() != null) {
            cookies = servletRequest.getServletRequest().getCookies();
        }
        String protocolHeader = request.getHeaders() != null
                ? request.getHeaders().getFirst("Sec-WebSocket-Protocol")
                : null;
        return doExtract(
                name -> queryParams != null ? queryParams.get(name) : null,
                name -> request.getHeaders() != null ? request.getHeaders().getFirst(name) : null,
                cookies,
                protocolHeader,
                overrideTokenName,
                overrideQueryParamNames
        );
    }

    /**
     * 从 SSE Servlet 请求中按三阶优先级提取令牌
     *
     * @param request HTTP Servlet 请求
     * @return 提取到的令牌（未找到时返回 null）
     */
    public String extract(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        return doExtract(
                request::getParameter,
                request::getHeader,
                request.getCookies(),
                null,
                null,
                null
        );
    }

    private String doExtract(Function<String, String> queryLookup,
                             Function<String, String> headerLookup,
                             Cookie[] cookies,
                             String secWebSocketProtocol,
                             String overrideTokenName,
                             List<String> overrideQueryParamNames) {
        RealtimeProperties.AuthProperties authProps = (properties != null && properties.getAuth() != null)
                ? properties.getAuth()
                : new RealtimeProperties.AuthProperties();

        ResolvedTokenName resolved = resolveEffectiveTokenName(authProps, overrideTokenName);
        String effectiveTokenName = resolved.tokenName();
        boolean explicit = resolved.explicit();

        List<String> tokenParamNames;
        if (overrideQueryParamNames != null && !overrideQueryParamNames.isEmpty()) {
            tokenParamNames = overrideQueryParamNames;
        } else {
            tokenParamNames = (authProps.getTokenQueryParamNames() != null && !authProps.getTokenQueryParamNames().isEmpty())
                    ? authProps.getTokenQueryParamNames()
                    : DEFAULT_QUERY_PARAM_NAMES;
        }

        // 一阶：Query 参数（优先 effectiveTokenName，其次 tokenQueryParamNames）
        if (effectiveTokenName != null) {
            String val = queryLookup.apply(effectiveTokenName);
            if (val != null && !val.isBlank()) {
                return val.trim();
            }
        }
        for (String paramName : tokenParamNames) {
            if (paramName != null && !paramName.isBlank()) {
                String val = queryLookup.apply(paramName.trim());
                if (val != null && !val.isBlank()) {
                    return val.trim();
                }
            }
        }

        // 二阶：HTTP Header（优先 effectiveTokenName，其次 headerName，WS 兜底 Sec-WebSocket-Protocol）
        String tokenPrefix = authProps.getTokenPrefix() != null ? authProps.getTokenPrefix() : DEFAULT_TOKEN_PREFIX;
        if (effectiveTokenName != null) {
            String token = stripTokenPrefix(headerLookup.apply(effectiveTokenName), tokenPrefix);
            if (token != null) {
                return token;
            }
        }
        String headerName = (authProps.getHeaderName() != null && !authProps.getHeaderName().isBlank())
                ? authProps.getHeaderName().trim()
                : DEFAULT_HEADER_NAME;
        if (effectiveTokenName == null || !effectiveTokenName.equalsIgnoreCase(headerName)) {
            String token = stripTokenPrefix(headerLookup.apply(headerName), tokenPrefix);
            if (token != null) {
                return token;
            }
        }
        if (secWebSocketProtocol != null && !secWebSocketProtocol.isBlank()) {
            String[] parts = secWebSocketProtocol.split(",");
            for (String part : parts) {
                String candidate = part.trim();
                if (!candidate.isBlank() && !"bearer".equalsIgnoreCase(candidate)) {
                    return candidate;
                }
            }
        }

        // 三阶：Cookie（按优先顺序全量扫描，避免数组下标顺序导致串读）
        if (cookies != null && cookies.length > 0) {
            if (effectiveTokenName != null) {
                String token = findCookieValue(cookies, effectiveTokenName);
                if (token != null) {
                    return token;
                }
            }
            String cookieName = authProps.getCookieName();
            if (cookieName != null && !cookieName.isBlank()) {
                String trimmedCookieName = cookieName.trim();
                if (!explicit || !DEFAULT_SATOKEN_NAME.equalsIgnoreCase(trimmedCookieName)) {
                    String token = findCookieValue(cookies, trimmedCookieName);
                    if (token != null) {
                        return token;
                    }
                }
            }
            for (String paramName : tokenParamNames) {
                if (paramName == null || paramName.isBlank()) {
                    continue;
                }
                String trimmedParam = paramName.trim();
                if (explicit && DEFAULT_SATOKEN_NAME.equalsIgnoreCase(trimmedParam)) {
                    continue;
                }
                String token = findCookieValue(cookies, trimmedParam);
                if (token != null) {
                    return token;
                }
            }
        }

        return null;
    }

    private ResolvedTokenName resolveEffectiveTokenName(RealtimeProperties.AuthProperties authProps,
                                                      String overrideTokenName) {
        if (overrideTokenName != null && !overrideTokenName.isBlank()) {
            return new ResolvedTokenName(overrideTokenName.trim(), true);
        }
        String configuredTokenName = authProps.getTokenName();
        if (configuredTokenName != null && !configuredTokenName.isBlank()) {
            return new ResolvedTokenName(configuredTokenName.trim(), true);
        }
        if (dynamicTokenNameSupplier != null) {
            try {
                String dynamicName = dynamicTokenNameSupplier.get();
                if (dynamicName != null && !dynamicName.isBlank()) {
                    return new ResolvedTokenName(dynamicName.trim(), false);
                }
            } catch (Throwable t) {
                log.debug("[Realtime] 动态探测 Sa-Token tokenName 失败，忽略回退默认提取规则: {}", t.getMessage());
            }
        }
        return new ResolvedTokenName(null, false);
    }

    private String stripTokenPrefix(String rawValue, String tokenPrefix) {
        if (rawValue == null || rawValue.isBlank()) {
            return null;
        }
        String trimmed = rawValue.trim();
        if (tokenPrefix != null && !tokenPrefix.isEmpty()) {
            if (trimmed.regionMatches(true, 0, tokenPrefix, 0, tokenPrefix.length())) {
                String stripped = trimmed.substring(tokenPrefix.length()).trim();
                return stripped.isEmpty() ? null : stripped;
            }
            String trimmedPrefix = tokenPrefix.trim();
            if (!trimmedPrefix.isEmpty() && trimmed.equalsIgnoreCase(trimmedPrefix)) {
                return null;
            }
        }
        return trimmed;
    }

    private String findCookieValue(Cookie[] cookies, String targetName) {
        for (Cookie cookie : cookies) {
            if (cookie != null
                    && targetName.equalsIgnoreCase(cookie.getName())
                    && cookie.getValue() != null
                    && !cookie.getValue().isBlank()) {
                return cookie.getValue().trim();
            }
        }
        return null;
    }

    private record ResolvedTokenName(String tokenName, boolean explicit) {
    }
}
