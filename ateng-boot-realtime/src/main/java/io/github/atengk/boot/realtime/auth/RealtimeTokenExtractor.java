package io.github.atengk.boot.realtime.auth;

import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServletServerHttpRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * WebSocket 与 SSE 统一三阶凭据提取组件
 * <p>
 * 严格遵循 {@code URL Query -> HTTP Header -> Cookie} 三阶优先级提取访问凭据；
 * 配置显式 {@code ateng.boot.realtime.auth.token-name} 时作为最高优先级统一令牌名，
 * 未显式配置时可按端点/全局 {@code loginType} 动态感知目标 {@code StpLogic.getTokenName()} 并保留兼容回退。
 * 内置多项协议安全防线：聚合多行 {@code Sec-WebSocket-Protocol} 并自动跳过已声明协议白名单（如 {@code bearer}/{@code realtime.v1}）、
 * 精确大小写匹配 Cookie 名称、支持关闭 Cookie 鉴权（防 CSWSH）与限制 Query 仅接受短票据，并拦截 {@code Basic} 等异构认证头误读。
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
    private final Function<String, String> dynamicTokenNameResolver;

    public RealtimeTokenExtractor(RealtimeProperties properties) {
        this(properties, (Function<String, String>) null);
    }

    public RealtimeTokenExtractor(RealtimeProperties properties, Supplier<String> dynamicTokenNameSupplier) {
        this(properties, dynamicTokenNameSupplier != null ? loginType -> dynamicTokenNameSupplier.get() : null);
    }

    public RealtimeTokenExtractor(RealtimeProperties properties, Function<String, String> dynamicTokenNameResolver) {
        this.properties = properties;
        this.dynamicTokenNameResolver = dynamicTokenNameResolver;
    }

    /**
     * 从 WebSocket 握手请求中按三阶优先级提取令牌
     *
     * @param request     WebSocket 握手请求
     * @param queryParams 已解析的 Query 参数映射
     * @return 提取到的令牌（未找到时返回 null）
     */
    public String extract(ServerHttpRequest request, Map<String, String> queryParams) {
        return extract(request, queryParams, null, null, null, null);
    }

    /**
     * 从 WebSocket 握手请求中按三阶优先级提取令牌（支持端点级令牌名与 Query 参数覆写）
     *
     * @param request                 WebSocket 握手请求
     * @param queryParams             已解析的 Query 参数映射
     * @param overrideTokenName       可选端点专属令牌名覆盖
     * @param overrideQueryParamNames 可选端点专属 Query 参数列表覆盖
     * @return 提取到的令牌（未找到时返回 null）
     */
    public String extract(ServerHttpRequest request,
                          Map<String, String> queryParams,
                          String overrideTokenName,
                          List<String> overrideQueryParamNames) {
        return extract(request, queryParams, overrideTokenName, overrideQueryParamNames, null, null);
    }

    /**
     * 从 WebSocket 握手请求中按三阶优先级提取令牌（完整支持端点级账号体系与子协议白名单过滤）
     *
     * @param request                 WebSocket 握手请求
     * @param queryParams             已解析的 Query 参数映射
     * @param overrideTokenName       可选端点专属令牌名覆盖
     * @param overrideQueryParamNames 可选端点专属 Query 参数列表覆盖
     * @param overrideLoginType       可选端点专属 Sa-Token loginType 覆盖
     * @param allowedSubprotocols     可选当前端点子协议白名单（跳过已知子协议名称防误当 Token）
     * @return 提取到的令牌（未找到时返回 null）
     */
    public String extract(ServerHttpRequest request,
                          Map<String, String> queryParams,
                          String overrideTokenName,
                          List<String> overrideQueryParamNames,
                          String overrideLoginType,
                          List<String> allowedSubprotocols) {
        if (request == null) {
            return null;
        }
        Cookie[] cookies = null;
        if (request instanceof ServletServerHttpRequest servletRequest && servletRequest.getServletRequest() != null) {
            cookies = servletRequest.getServletRequest().getCookies();
        }
        List<String> protocolHeaders = request.getHeaders() != null
                ? request.getHeaders().get("Sec-WebSocket-Protocol")
                : null;
        List<String> effectiveSubprotocols = allowedSubprotocols;
        if (effectiveSubprotocols == null && properties != null
                && properties.getWebsocket() != null
                && properties.getWebsocket().getSubprotocol() != null) {
            effectiveSubprotocols = properties.getWebsocket().getSubprotocol().getAllowedProtocols();
        }
        return doExtract(
                name -> queryParams != null ? queryParams.get(name) : null,
                name -> request.getHeaders() != null ? request.getHeaders().getFirst(name) : null,
                cookies,
                protocolHeaders,
                overrideTokenName,
                overrideQueryParamNames,
                overrideLoginType,
                effectiveSubprotocols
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
                null,
                null,
                null
        );
    }

    /**
     * 判定请求是否在开启 {@code query-ticket-only=true} 时通过 URL Query 传入了非短票据凭据（用于阻断静默匿名降级）
     */
    public boolean hasRejectedNonTicketQueryToken(Function<String, String> queryLookup,
                                                  String overrideTokenName,
                                                  List<String> overrideQueryParamNames,
                                                  String overrideLoginType) {
        RealtimeProperties.AuthProperties authProps = resolveAuthProps();
        if (!authProps.isQueryTicketOnly() || queryLookup == null) {
            return false;
        }
        String rawQueryToken = findQueryTokenRaw(queryLookup, authProps, overrideTokenName, overrideQueryParamNames, overrideLoginType);
        if (rawQueryToken == null) {
            return false;
        }
        return !isTicketToken(rawQueryToken, authProps);
    }

    private String doExtract(Function<String, String> queryLookup,
                             Function<String, String> headerLookup,
                             Cookie[] cookies,
                             List<String> secWebSocketProtocols,
                             String overrideTokenName,
                             List<String> overrideQueryParamNames,
                             String overrideLoginType,
                             List<String> allowedSubprotocols) {
        RealtimeProperties.AuthProperties authProps = resolveAuthProps();

        ResolvedTokenName resolved = resolveEffectiveTokenName(authProps, overrideTokenName, overrideLoginType);
        String effectiveTokenName = resolved.tokenName();
        boolean explicit = resolved.explicit();

        List<String> tokenParamNames = resolveQueryParamNames(authProps, overrideQueryParamNames);

        // 一阶：Query 参数（优先 effectiveTokenName，其次 tokenQueryParamNames；query-ticket-only=true 时仅接受短票据前缀）
        String queryCandidate = findQueryTokenRaw(queryLookup, effectiveTokenName, tokenParamNames);
        if (queryCandidate != null) {
            if (!authProps.isQueryTicketOnly() || isTicketToken(queryCandidate, authProps)) {
                return queryCandidate;
            }
            log.debug("[Realtime-Security] 已开启 query-ticket-only=true，忽略 URL Query 中的非短票据凭据");
        }

        // 二阶：HTTP Header（优先 effectiveTokenName，其次 headerName，WS 兜底聚合多行 Sec-WebSocket-Protocol）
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
        if (secWebSocketProtocols != null && !secWebSocketProtocols.isEmpty()) {
            for (String candidate : parseSubprotocolValues(secWebSocketProtocols)) {
                if (!isKnownSubprotocolName(candidate, allowedSubprotocols)) {
                    return candidate;
                }
            }
        }

        // 三阶：Cookie（受 allow-cookie-auth 门禁控制；按优先顺序精确大小写全量扫描）
        if (authProps.isAllowCookieAuth() && cookies != null && cookies.length > 0) {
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
            if (!explicit) {
                for (String paramName : tokenParamNames) {
                    if (paramName == null || paramName.isBlank()) {
                        continue;
                    }
                    String trimmedParam = paramName.trim();
                    String token = findCookieValue(cookies, trimmedParam);
                    if (token != null) {
                        return token;
                    }
                }
            }
        }

        return null;
    }

    private RealtimeProperties.AuthProperties resolveAuthProps() {
        return (properties != null && properties.getAuth() != null)
                ? properties.getAuth()
                : new RealtimeProperties.AuthProperties();
    }

    private List<String> resolveQueryParamNames(RealtimeProperties.AuthProperties authProps,
                                                List<String> overrideQueryParamNames) {
        if (overrideQueryParamNames != null && !overrideQueryParamNames.isEmpty()) {
            return overrideQueryParamNames;
        }
        return (authProps.getTokenQueryParamNames() != null && !authProps.getTokenQueryParamNames().isEmpty())
                ? authProps.getTokenQueryParamNames()
                : DEFAULT_QUERY_PARAM_NAMES;
    }

    private String findQueryTokenRaw(Function<String, String> queryLookup,
                                     RealtimeProperties.AuthProperties authProps,
                                     String overrideTokenName,
                                     List<String> overrideQueryParamNames,
                                     String overrideLoginType) {
        ResolvedTokenName resolved = resolveEffectiveTokenName(authProps, overrideTokenName, overrideLoginType);
        List<String> tokenParamNames = resolveQueryParamNames(authProps, overrideQueryParamNames);
        return findQueryTokenRaw(queryLookup, resolved.tokenName(), tokenParamNames);
    }

    private String findQueryTokenRaw(Function<String, String> queryLookup,
                                     String effectiveTokenName,
                                     List<String> tokenParamNames) {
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
        return null;
    }

    private boolean isTicketToken(String candidate, RealtimeProperties.AuthProperties authProps) {
        String ticketPrefix = (authProps.getTicket() != null
                && authProps.getTicket().getTokenPrefix() != null
                && !authProps.getTicket().getTokenPrefix().isBlank())
                ? authProps.getTicket().getTokenPrefix().trim()
                : RealtimeHandshakeTicketService.DEFAULT_TOKEN_PREFIX;
        return candidate.startsWith(ticketPrefix) && candidate.length() > ticketPrefix.length();
    }

    private static List<String> parseSubprotocolValues(List<String> rawHeaders) {
        List<String> values = new ArrayList<>();
        for (String header : rawHeaders) {
            if (header == null || header.isBlank()) {
                continue;
            }
            for (String part : header.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    values.add(trimmed);
                }
            }
        }
        return values;
    }

    private static boolean isKnownSubprotocolName(String candidate, List<String> allowedSubprotocols) {
        if ("bearer".equalsIgnoreCase(candidate)) {
            return true;
        }
        if (allowedSubprotocols != null) {
            for (String allowed : allowedSubprotocols) {
                if (allowed != null && !allowed.isBlank() && allowed.trim().equalsIgnoreCase(candidate)) {
                    return true;
                }
            }
        }
        return false;
    }

    private ResolvedTokenName resolveEffectiveTokenName(RealtimeProperties.AuthProperties authProps,
                                                        String overrideTokenName,
                                                        String overrideLoginType) {
        if (overrideTokenName != null && !overrideTokenName.isBlank()) {
            return new ResolvedTokenName(overrideTokenName.trim(), true);
        }
        String configuredTokenName = authProps.getTokenName();
        if (configuredTokenName != null && !configuredTokenName.isBlank()) {
            return new ResolvedTokenName(configuredTokenName.trim(), true);
        }
        if (dynamicTokenNameResolver != null) {
            try {
                String effectiveLoginType = (overrideLoginType != null && !overrideLoginType.isBlank())
                        ? overrideLoginType.trim()
                        : authProps.getLoginType();
                String dynamicName = dynamicTokenNameResolver.apply(effectiveLoginType);
                if (dynamicName != null && !dynamicName.isBlank()) {
                    return new ResolvedTokenName(dynamicName.trim(), false);
                }
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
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
            String trimmedPrefix = tokenPrefix.trim();
            if (trimmed.regionMatches(true, 0, tokenPrefix, 0, tokenPrefix.length())) {
                String stripped = trimmed.substring(tokenPrefix.length()).trim();
                return stripped.isEmpty() ? null : stripped;
            }
            if (!trimmedPrefix.isEmpty()) {
                if (trimmed.equalsIgnoreCase(trimmedPrefix)) {
                    return null;
                }
                // 兼容 tokenPrefix 未配尾空格（例如 "Bearer"）时的空白边界剥离，避免把 "BearerToken123" 误切
                if (trimmed.length() > trimmedPrefix.length()
                        && trimmed.regionMatches(true, 0, trimmedPrefix, 0, trimmedPrefix.length())
                        && Character.isWhitespace(trimmed.charAt(trimmedPrefix.length()))) {
                    String stripped = trimmed.substring(trimmedPrefix.length()).trim();
                    return stripped.isEmpty() ? null : stripped;
                }
            }
            // 若值带有其他 HTTP 认证 Scheme（如 "Basic dXNlcjpwYXNz" / "Digest ..."），绝不将其原样误判为 Bearer Token
            if (containsWhitespace(trimmed)) {
                return null;
            }
        }
        return trimmed;
    }

    private static boolean containsWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private String findCookieValue(Cookie[] cookies, String targetName) {
        for (Cookie cookie : cookies) {
            if (cookie != null
                    && targetName.equals(cookie.getName())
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
