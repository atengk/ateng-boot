package io.github.atengk.boot.web.cors;

import io.github.atengk.boot.web.properties.WebProperties;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 默认动态跨域来源判定提供者
 * <p>
 * 基于严格 {@link URI} 结构化解析实现零绕过跨域源校验：
 * 1. 拒绝 {@code "null"}、含控制字符、含 {@code userInfo}（{@code @}）、含路径/查询串或非 {@code http}/{@code https} 协议的畸形 Origin；
 * 2. {@code allowLocalhost=true} 时仅精确匹配 {@code localhost}、{@code 127.0.0.1} 与 {@code [::1]}，彻底阻断 {@code localhost.attacker.com} 前缀绕过；
 * 3. {@code allowCredentials=true} 时按 Fail-Closed 原则强制忽略配置中的通配符 {@code "*"}；
 * 4. 支持精确源与结构化子域通配（如 {@code https://*.ateng.com}、{@code https://*.ateng.com:8443}、{@code *.ateng.com}）。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class DefaultCorsOriginProvider implements CorsOriginProvider {

    private final WebProperties.CorsProperties properties;

    public DefaultCorsOriginProvider(WebProperties.CorsProperties properties) {
        this.properties = Objects.requireNonNull(properties, "CorsProperties must not be null");
    }

    @Override
    public boolean isAllowed(String origin) {
        ParsedOrigin parsedOrigin = parseStrictOrigin(origin);
        if (parsedOrigin == null) {
            return false;
        }

        // 1. 本地开发精确主机放行 (仅精确匹配 localhost / 127.0.0.1 / [::1])
        if (properties.isAllowLocalhost() && isExactLocalhost(parsedOrigin.host())) {
            return true;
        }

        List<String> allowedOrigins = properties.getAllowedOrigins();
        if (allowedOrigins == null || allowedOrigins.isEmpty()) {
            return false;
        }

        boolean allowCredentials = Boolean.TRUE.equals(properties.getAllowCredentials());
        for (String rawPattern : allowedOrigins) {
            if (!StringUtils.hasText(rawPattern)) {
                continue;
            }
            String pattern = rawPattern.trim();
            if ("*".equals(pattern)) {
                // Fail-Closed：开启 allowCredentials=true 时严禁通配符 * 反射任意源
                if (!allowCredentials) {
                    return true;
                }
                continue;
            }
            if ("null".equalsIgnoreCase(pattern)) {
                continue;
            }
            if (matchesStructuredPattern(parsedOrigin, pattern)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 严格解析 HTTP/HTTPS Origin 头，拒绝控制字符、null 源、用户信息(@)、路径与查询串
     */
    static ParsedOrigin parseStrictOrigin(String origin) {
        if (!StringUtils.hasText(origin)) {
            return null;
        }
        String trimmed = origin.trim();
        if ("null".equalsIgnoreCase(trimmed) || containsControlOrSpace(trimmed)) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            return null;
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
            return null;
        }
        if (uri.getRawUserInfo() != null
                || (uri.getRawPath() != null && !uri.getRawPath().isEmpty())
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            return null;
        }
        String host = uri.getHost();
        if (!StringUtils.hasText(host)) {
            return null;
        }
        int port = uri.getPort();
        if (port < -1 || port > 65535) {
            return null;
        }
        return new ParsedOrigin(lowerScheme, normalizeHost(host), port);
    }

    private static boolean isExactLocalhost(String normalizedHost) {
        return "localhost".equals(normalizedHost)
                || "127.0.0.1".equals(normalizedHost)
                || "::1".equals(normalizedHost);
    }

    private static boolean matchesStructuredPattern(ParsedOrigin origin, String pattern) {
        if (containsControlOrSpace(pattern)) {
            return false;
        }
        String lowerPattern = pattern.toLowerCase(Locale.ROOT);
        String requiredScheme = null;
        String authority = lowerPattern;
        int schemeIdx = lowerPattern.indexOf("://");
        if (schemeIdx >= 0) {
            requiredScheme = lowerPattern.substring(0, schemeIdx);
            authority = lowerPattern.substring(schemeIdx + 3);
            if (!"*".equals(requiredScheme) && !requiredScheme.equals(origin.scheme())) {
                return false;
            }
        }
        // 严禁模式内携带路径、用户信息或查询参数
        if (authority.isEmpty() || authority.indexOf('/') >= 0 || authority.indexOf('@') >= 0
                || authority.indexOf('?') >= 0 || authority.indexOf('#') >= 0) {
            return false;
        }

        String hostPattern;
        String portPattern = null;
        if (authority.startsWith("[")) {
            int closing = authority.indexOf(']');
            if (closing < 0) {
                return false;
            }
            hostPattern = authority.substring(1, closing);
            if (closing + 1 < authority.length()) {
                if (authority.charAt(closing + 1) != ':') {
                    return false;
                }
                portPattern = authority.substring(closing + 2);
            }
        } else {
            int colonIdx = authority.lastIndexOf(':');
            if (colonIdx >= 0) {
                hostPattern = authority.substring(0, colonIdx);
                portPattern = authority.substring(colonIdx + 1);
            } else {
                hostPattern = authority;
            }
        }

        if (!matchesHost(origin.host(), hostPattern)) {
            return false;
        }
        return matchesPort(origin.scheme(), origin.port(), portPattern);
    }

    private static boolean matchesHost(String originHost, String hostPattern) {
        if (!StringUtils.hasText(hostPattern)) {
            return false;
        }
        if (hostPattern.equals(originHost)) {
            return true;
        }
        // 仅允许规范子域前缀通配 *.example.com（要求严格匹配至少一级子域名且不含额外通配符）
        if (hostPattern.startsWith("*.") && hostPattern.length() > 2 && hostPattern.indexOf('*', 1) < 0) {
            String suffix = hostPattern.substring(1); // ".example.com"
            return originHost.length() > suffix.length() && originHost.endsWith(suffix);
        }
        return false;
    }

    private static boolean matchesPort(String scheme, int originPort, String portPattern) {
        if (portPattern == null) {
            // 模式未显式声明端口时，仅允许协议默认端口（80 / 443）；需放行任意端口时应显式配置 :*
            return originPort == -1 || originPort == defaultPortFor(scheme);
        }
        if ("*".equals(portPattern)) {
            return true;
        }
        try {
            int expectedPort = Integer.parseInt(portPattern);
            if (expectedPort < 1 || expectedPort > 65535) {
                return false;
            }
            int effectiveOriginPort = originPort == -1 ? defaultPortFor(scheme) : originPort;
            return effectiveOriginPort == expectedPort;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static int defaultPortFor(String scheme) {
        return "https".equals(scheme) ? 443 : 80;
    }

    private static String normalizeHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.startsWith("[") && lower.endsWith("]") && lower.length() > 2) {
            return lower.substring(1, lower.length() - 1);
        }
        return lower;
    }

    private static boolean containsControlOrSpace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    record ParsedOrigin(String scheme, String host, int port) {
    }
}
