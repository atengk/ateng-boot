package io.github.atengk.boot.web.cors;

import io.github.atengk.boot.web.properties.WebProperties;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 默认动态跨域来源判定提供者
 * <p>
 * 基于严格 {@link URI} 结构化解析实现零绕过跨域源校验：
 * 1. 拒绝 {@code "null"}、含控制字符、含 {@code userInfo}（{@code @}）、含路径/查询串或未授权非 {@code http}/{@code https} 协议的畸形 Origin；
 * 2. 支持经 {@code allowedCustomSchemes} Opt-in 授权的桌面/混合壳自定义协议（如 {@code tauri}、{@code capacitor}、{@code app}），
 * 且在启动期与运行期双层永久拦截高危/非网络语义协议黑名单；
 * 3. {@code allowLocalhost=true} 时仅精确匹配 {@code http}/{@code https} 的 {@code localhost}、{@code 127.0.0.1} 与 {@code [::1]}，
 * 彻底阻断 {@code localhost.attacker.com} 前缀绕过及自定义协议绕过白名单；
 * 4. {@code allowCredentials=true} 时按 Fail-Closed 原则强制忽略配置中的通配符 {@code "*"}；
 * 5. 支持精确源与结构化子域通配（如 {@code https://*.ateng.com}、{@code https://*.ateng.com:8443}、{@code *.ateng.com}）；
 * 自定义协议 Origin 必须命中显式声明对应协议前缀的模式，不被无协议或通配协议模式隐式吸收，且不套用默认端口 {@code 80}。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class DefaultCorsOriginProvider implements CorsOriginProvider {

    /**
     * 永久禁止的高危或非 CORS 语义协议黑名单（无论配置如何，启动期与运行期均强制拦截）
     */
    private static final Set<String> BLOCKED_CUSTOM_SCHEMES = Set.of(
            "javascript", "data", "file", "blob", "vbscript", "about", "mailto",
            "tel", "sms", "filesystem", "ftp", "ftps", "ws", "wss",
            "jar", "jndi", "ldap", "ldaps", "rmi", "gopher", "dict"
    );

    private final WebProperties.CorsProperties properties;

    public DefaultCorsOriginProvider(WebProperties.CorsProperties properties) {
        this.properties = Objects.requireNonNull(properties, "CorsProperties must not be null");
    }

    @Override
    public boolean isAllowed(String origin) {
        ParsedOrigin parsedOrigin = parseStrictOrigin(origin, properties.getAllowedCustomSchemes());
        if (parsedOrigin == null) {
            return false;
        }

        boolean isHttpOrigin = isHttpScheme(parsedOrigin.scheme());

        // 1. 本地开发精确主机放行 (仅限 http/https 且精确匹配 localhost / 127.0.0.1 / [::1])
        if (isHttpOrigin && properties.isAllowLocalhost() && isExactLocalhost(parsedOrigin.host())) {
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
                // Fail-Closed：仅对 http/https 且未开启 allowCredentials 时放行通配符 *，自定义协议严禁被 * 隐式吸收
                if (isHttpOrigin && !allowCredentials) {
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
     * 校验协议名是否符合 RFC 3986 规范（{@code ALPHA *( ALPHA / DIGIT / "+" / "-" / "." )}）
     *
     * @param scheme 待校验的纯协议名（不含 {@code ://}）
     * @return true 表示协议名语法合法
     */
    public static boolean isValidSchemeSyntax(String scheme) {
        if (scheme == null || scheme.isEmpty()) {
            return false;
        }
        char first = scheme.charAt(0);
        if (!isAsciiAlpha(first)) {
            return false;
        }
        for (int i = 1; i < scheme.length(); i++) {
            char c = scheme.charAt(i);
            if (!isAsciiAlpha(c) && (c < '0' || c > '9') && c != '+' && c != '-' && c != '.') {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断协议名是否命中永久危险协议黑名单
     *
     * @param scheme 待检查的协议名
     * @return true 表示属于不可绕过的永久禁止协议
     */
    public static boolean isBlockedCustomScheme(String scheme) {
        if (scheme == null || scheme.isBlank()) {
            return false;
        }
        return BLOCKED_CUSTOM_SCHEMES.contains(scheme.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 严格解析 HTTP/HTTPS Origin 头，拒绝控制字符、null 源、用户信息(@)、路径与查询串
     */
    static ParsedOrigin parseStrictOrigin(String origin) {
        return parseStrictOrigin(origin, Collections.emptyList());
    }

    /**
     * 严格解析 Origin 头（支持经 Opt-in {@code allowedCustomSchemes} 授权的合法非 HTTP 协议，且永久拦截黑名单协议）
     *
     * @param origin               客户端请求头携带的原始 Origin 值
     * @param allowedCustomSchemes Opt-in 允许的自定义协议集合（为空时仅放行 http/https）
     * @return 校验通过的结构化 Origin；非法或未授权时返回 null
     */
    static ParsedOrigin parseStrictOrigin(String origin, Collection<String> allowedCustomSchemes) {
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
        if (!isHttpScheme(lowerScheme)) {
            if (BLOCKED_CUSTOM_SCHEMES.contains(lowerScheme) || !isValidSchemeSyntax(lowerScheme)) {
                return null;
            }
            Set<String> normalizedSchemes = normalizeAllowedCustomSchemes(allowedCustomSchemes);
            if (!normalizedSchemes.contains(lowerScheme)) {
                return null;
            }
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

    private static Set<String> normalizeAllowedCustomSchemes(Collection<String> rawSchemes) {
        if (rawSchemes == null || rawSchemes.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> normalized = new HashSet<>(rawSchemes.size());
        for (String raw : rawSchemes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String lower = raw.trim().toLowerCase(Locale.ROOT);
            if (isHttpScheme(lower) || !isValidSchemeSyntax(lower) || BLOCKED_CUSTOM_SCHEMES.contains(lower)) {
                continue;
            }
            normalized.add(lower);
        }
        return normalized;
    }

    private static boolean isHttpScheme(String lowerScheme) {
        return "http".equals(lowerScheme) || "https".equals(lowerScheme);
    }

    private static boolean isAsciiAlpha(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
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
            if ("*".equals(requiredScheme)) {
                // 通配协议 *:// 仅允许匹配 http/https，禁止隐式吸收自定义协议
                if (!isHttpScheme(origin.scheme())) {
                    return false;
                }
            } else if (!requiredScheme.equals(origin.scheme())) {
                return false;
            }
        } else if (!isHttpScheme(origin.scheme())) {
            // 省略协议前缀的模式（如 localhost、*.example.com）仅允许匹配 http/https，自定义协议必须显式声明 scheme://
            return false;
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
        int defaultPort = defaultPortFor(scheme);
        if (portPattern == null) {
            // 模式未显式声明端口时，http/https 允许默认端口（80 / 443），自定义协议仅允许无端口；需放行任意端口时应显式配置 :*
            return originPort == -1 || (defaultPort > 0 && originPort == defaultPort);
        }
        if ("*".equals(portPattern)) {
            return true;
        }
        try {
            int expectedPort = Integer.parseInt(portPattern);
            if (expectedPort < 1 || expectedPort > 65535) {
                return false;
            }
            int effectiveOriginPort = originPort == -1 ? defaultPort : originPort;
            return effectiveOriginPort == expectedPort;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static int defaultPortFor(String scheme) {
        if ("https".equals(scheme)) {
            return 443;
        }
        if ("http".equals(scheme)) {
            return 80;
        }
        return -1;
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
