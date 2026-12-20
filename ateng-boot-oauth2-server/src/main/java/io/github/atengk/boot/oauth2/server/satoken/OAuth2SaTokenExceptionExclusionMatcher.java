package io.github.atengk.boot.oauth2.server.satoken;

import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.satoken.spi.SaTokenExceptionExclusionMatcher;
import jakarta.servlet.http.HttpServletRequest;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * OAuth 2.0 / OIDC 标准协议路径 Sa-Token 异常拦截豁免匹配器
 * <p>
 * 对接 {@code SaTokenExceptionExclusionMatcher} SPI：当请求精准命中已配置的 7 个标准协议端点路径
 * （支持安全剥离 {@code contextPath} 且严格拦截 {@code ..} 路径穿越绕过）时返回 {@code true}，
 * 使协议端点内部抛出的异常向上透传至专属 {@code OAuth2ProtocolExceptionHandler}，避免被改写为 HTTP 200 {@code Result}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class OAuth2SaTokenExceptionExclusionMatcher implements SaTokenExceptionExclusionMatcher {

    private final Set<String> protocolPaths;

    public OAuth2SaTokenExceptionExclusionMatcher(OAuth2ServerProperties properties) {
        if (properties == null || properties.getEndpoints() == null) {
            this.protocolPaths = Collections.emptySet();
            return;
        }
        OAuth2ServerProperties.EndpointsProperties endpoints = properties.getEndpoints();
        Set<String> paths = new LinkedHashSet<>(7);
        addIfPresent(paths, endpoints.getDiscoveryPath());
        addIfPresent(paths, endpoints.getJwksPath());
        addIfPresent(paths, endpoints.getAuthorizePath());
        addIfPresent(paths, endpoints.getTokenPath());
        addIfPresent(paths, endpoints.getUserInfoPath());
        addIfPresent(paths, endpoints.getRevokePath());
        addIfPresent(paths, endpoints.getLogoutPath());
        this.protocolPaths = Collections.unmodifiableSet(paths);
    }

    @Override
    public boolean shouldExclude(HttpServletRequest request, Throwable exception) {
        if (request == null || protocolPaths.isEmpty()) {
            return false;
        }
        String rawUri = request.getRequestURI();
        if (rawUri == null || rawUri.isBlank() || containsTraversalSegment(rawUri)) {
            return false;
        }
        String lookupPath = resolveLookupPath(request, rawUri);
        if (lookupPath.isBlank() || containsTraversalSegment(lookupPath)) {
            return false;
        }
        return protocolPaths.contains(lookupPath);
    }

    private static String resolveLookupPath(HttpServletRequest request, String rawUri) {
        String contextPath = request.getContextPath();
        String path = rawUri;
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        if (path.isEmpty()) {
            return "/";
        }
        return path;
    }

    private static boolean containsTraversalSegment(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        return lower.contains("/../")
                || lower.endsWith("/..")
                || lower.equals("..")
                || lower.contains("%2e%2e")
                || lower.contains(".%2e")
                || lower.contains("%2e.");
    }

    private static void addIfPresent(Set<String> target, String path) {
        if (path != null && !path.isBlank()) {
            target.add(path.trim());
        }
    }
}
