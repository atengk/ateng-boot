package io.github.atengk.boot.oauth2.server.support;

import io.github.atengk.boot.oauth2.server.exception.OAuth2ProtocolException;
import io.github.atengk.boot.oauth2.server.model.OAuth2Client;
import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 字节级 {@code redirect_uri} 精确匹配、协议安全校验与防丢失查询参数拼接工具
 * <p>
 * 严格遵循 RFC 6749 §3.1.2 与 RFC 9700 最佳实践：对授权请求传入的 {@code redirect_uri}
 * 实施未经规范化的字节级精确白名单比对，严禁通配符、Fragment {@code #}、路径穿越 {@code /../} 及用户信息段；
 * 默认强制 HTTPS，回环 HTTP（localhost/127.0.0.1/[::1]）与原生应用自定义 Scheme 须显式配置放行。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class OAuth2RedirectUriValidator {

    private static final Pattern VALID_SCHEME_PATTERN = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*$");
    private static final Set<String> DANGEROUS_SCHEMES = Set.of("javascript", "data", "vbscript", "file", "about", "blob");

    private OAuth2RedirectUriValidator() {
    }

    /**
     * 执行授权端点 {@code redirect_uri} 字节级精确匹配与传输安全校验
     * 校验失败将直接抛出不携带重定向地址的 HTTP 400 协议异常，严禁将错误重定向至未校验 URL
     *
     * @param client               已加载的客户端配置
     * @param requestedRedirectUri 请求携带的原始 redirect_uri 参数
     * @param properties           授权服务器配置属性
     * @return 校验通过的原始 redirect_uri
     */
    public static String validateAuthorizeRedirectUri(OAuth2Client client,
                                                      String requestedRedirectUri,
                                                      OAuth2ServerProperties properties) {
        if (client == null) {
            throw OAuth2ProtocolException.invalidClient("客户端不存在或未启用");
        }
        if (requestedRedirectUri == null || requestedRedirectUri.isBlank()) {
            throw OAuth2ProtocolException.invalidRedirectUri("授权请求必须显式携带 redirect_uri 参数");
        }
        Set<String> registeredUris = client.getRedirectUris();
        if (registeredUris == null || !registeredUris.contains(requestedRedirectUri)) {
            throw OAuth2ProtocolException.invalidRedirectUri("redirect_uri 未在客户端注册白名单中精确匹配");
        }
        validateUriSecurity(requestedRedirectUri, properties);
        return requestedRedirectUri;
    }

    /**
     * 校验回调 URL 语法结构、传输协议以及防注入约束
     *
     * @param rawUri     待校验回调地址
     * @param properties 授权服务器配置属性
     */
    public static void validateUriSecurity(String rawUri, OAuth2ServerProperties properties) {
        if (rawUri.indexOf('*') >= 0) {
            throw OAuth2ProtocolException.invalidRedirectUri("redirect_uri 严禁包含通配符 *");
        }
        if (rawUri.indexOf('#') >= 0) {
            throw OAuth2ProtocolException.invalidRedirectUri("redirect_uri 严禁包含 Fragment (#) 片段");
        }
        if (hasControlOrWhitespace(rawUri)) {
            throw OAuth2ProtocolException.invalidRedirectUri("redirect_uri 包含非法空白或控制字符");
        }

        URI uri;
        try {
            uri = URI.create(rawUri);
        } catch (IllegalArgumentException ex) {
            throw OAuth2ProtocolException.invalidRedirectUri("redirect_uri 格式非法: " + ex.getMessage());
        }

        String scheme = uri.getScheme();
        if (scheme == null || !VALID_SCHEME_PATTERN.matcher(scheme).matches()) {
            throw OAuth2ProtocolException.invalidRedirectUri("redirect_uri 缺少合法的 Scheme");
        }
        if (uri.getRawUserInfo() != null) {
            throw OAuth2ProtocolException.invalidRedirectUri("redirect_uri 严禁包含用户信息段");
        }
        if (containsDotDotSegment(uri.getRawPath())) {
            throw OAuth2ProtocolException.invalidRedirectUri("redirect_uri 路径严禁包含 /../ 穿越段");
        }

        String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
        if (DANGEROUS_SCHEMES.contains(normalizedScheme)) {
            throw OAuth2ProtocolException.invalidRedirectUri("禁止使用危险协议 Scheme: " + normalizedScheme);
        }

        if ("https".equals(normalizedScheme)) {
            if (uri.getHost() == null || uri.getHost().isBlank()) {
                throw OAuth2ProtocolException.invalidRedirectUri("HTTPS 回调地址必须包含有效主机名");
            }
            return;
        }

        if ("http".equals(normalizedScheme)) {
            String host = uri.getHost();
            if (!isLoopbackHost(host)) {
                throw OAuth2ProtocolException.invalidRedirectUri("非本地回环地址严禁使用明文 HTTP redirect_uri");
            }
            if (properties == null || !properties.isAllowInsecureHttpRedirect()) {
                throw OAuth2ProtocolException.invalidRedirectUri(
                        "当前未启用 allow-insecure-http-redirect，禁止回环 HTTP redirect_uri");
            }
            return;
        }

        if (properties == null || !properties.isAllowCustomSchemeRedirect()) {
            throw OAuth2ProtocolException.invalidRedirectUri(
                    "当前未启用 allow-custom-scheme-redirect，禁止自定义 Scheme redirect_uri: " + normalizedScheme);
        }
    }

    /**
     * 将附加查询参数安全追加至目标基础 URL（完整保留目标 URL 原有路径与既有查询参数）
     *
     * @param baseUri 基础回调或页面 URL
     * @param params  待追加的键值对集合（按遍历顺序追加，值为 null 的键自动跳过）
     * @return 拼接完成后的目标 URL
     */
    public static String appendQueryParams(String baseUri, Map<String, String> params) {
        if (baseUri == null || baseUri.isBlank()) {
            throw new IllegalArgumentException("appendQueryParams baseUri 不能为空");
        }
        if (params == null || params.isEmpty()) {
            return baseUri;
        }
        StringBuilder sb = new StringBuilder(baseUri);
        boolean hasQuery = baseUri.indexOf('?') >= 0;
        boolean needSeparator = !hasQuery || (!baseUri.endsWith("?") && !baseUri.endsWith("&"));
        char nextSeparator = hasQuery ? '&' : '?';

        for (Map.Entry<String, String> entry : params.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || key.isBlank() || value == null) {
                continue;
            }
            if (needSeparator) {
                sb.append(nextSeparator);
                nextSeparator = '&';
            } else {
                needSeparator = true;
                nextSeparator = '&';
            }
            sb.append(encodeQueryComponent(key)).append('=').append(encodeQueryComponent(value));
        }
        return sb.toString();
    }

    private static String encodeQueryComponent(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static boolean hasControlOrWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isISOControl(ch) || Character.isWhitespace(ch)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsDotDotSegment(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return false;
        }
        String lowerPath = rawPath.toLowerCase(Locale.ROOT);
        if (lowerPath.contains("/../") || lowerPath.endsWith("/..")
                || lowerPath.equals("..") || lowerPath.startsWith("../")) {
            return true;
        }
        return lowerPath.contains("%2e%2e")
                || lowerPath.contains(".%2e")
                || lowerPath.contains("%2e.");
    }

    private static boolean isLoopbackHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        return "localhost".equals(lower)
                || "127.0.0.1".equals(lower)
                || "[::1]".equals(lower)
                || "::1".equals(lower);
    }
}
