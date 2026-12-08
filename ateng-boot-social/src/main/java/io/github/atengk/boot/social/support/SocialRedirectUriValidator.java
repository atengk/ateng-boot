package io.github.atengk.boot.social.support;

import io.github.atengk.boot.social.exception.SocialRedirectUriInvalidException;

import java.net.URI;
import java.util.Collection;
import java.util.Locale;

/**
 * 社交登录 OAuth2 重定向地址安全校验器
 * <p>
 * 提供开放重定向（Open Redirect）双层防卫，并严格区分业务回跳深链（{@code redirectUrl}）与协议级回调地址（{@code callbackRedirectUri}）：
 * 1. {@link #validate(String, Collection)}：面向业务站内回跳深链，放行单斜杠 {@code /} 相对路径，校验绝对 {@code http(s)} 域名白名单；
 * 2. {@link #validateAbsoluteCallbackUri(String, Collection)}：面向发往第三方 IdP 的协议级 {@code redirect_uri}，
 * 拒绝空值、控制字符、危险伪协议、任何相对路径、{@code userinfo} 与 {@code #fragment}（RFC 6749 §3.1.2），仅放行合法绝对 {@code http(s)} 地址并校验域名白名单。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-07
 */
public final class SocialRedirectUriValidator {

    private SocialRedirectUriValidator() {
    }

    /**
     * 校验业务登录完成后的重定向深链地址安全性（允许空值与单斜杠站内相对路径）
     *
     * @param redirectUrl    待校验的目标重定向地址
     * @param allowedDomains 允许的域名白名单集合（为空或 null 表示不限制域名）
     * @throws SocialRedirectUriInvalidException 当重定向地址非法或未在白名单时抛出
     */
    public static void validate(String redirectUrl, Collection<String> allowedDomains) {
        if (redirectUrl == null || redirectUrl.isBlank()) {
            return;
        }

        String trimmed = redirectUrl.trim();
        rejectControlCharacters(trimmed, redirectUrl);

        String lower = trimmed.toLowerCase(Locale.ROOT);
        rejectDangerousProtocols(lower, redirectUrl);
        rejectProtocolRelativePaths(lower, redirectUrl);

        // 单斜杠站内相对路径直接安全放行
        if (lower.startsWith("/")) {
            return;
        }

        URI uri = parseHttpUri(trimmed, redirectUrl);
        validateAllowedDomains(uri.getHost(), allowedDomains, redirectUrl);
    }

    /**
     * 校验按次覆写的 OAuth2 / OIDC 协议级绝对回调地址安全性（RFC 6749 §3.1.2）
     * <p>
     * 对空值、相对路径（含单斜杠 {@code /}）、危险伪协议、CRLF 控制符、{@code userinfo} 与 {@code #fragment} 一律快速失败并抛出
     * {@link SocialRedirectUriInvalidException}；当配置了域名白名单时校验 Host 是否匹配精确域名或 {@code *.domain} 泛域名。
     * </p>
     *
     * @param callbackRedirectUri 待校验的协议级绝对回调地址
     * @param allowedDomains      允许的域名白名单集合（为空或 null 表示不限制域名）
     * @throws SocialRedirectUriInvalidException 当回调地址为空、格式非法、包含禁用成分或未命中白名单时抛出
     */
    public static void validateAbsoluteCallbackUri(String callbackRedirectUri, Collection<String> allowedDomains) {
        if (callbackRedirectUri == null || callbackRedirectUri.isBlank()) {
            throw new SocialRedirectUriInvalidException("协议级回调地址 callbackRedirectUri 不能为空");
        }

        String trimmed = callbackRedirectUri.trim();
        rejectControlCharacters(trimmed, callbackRedirectUri);

        String lower = trimmed.toLowerCase(Locale.ROOT);
        rejectDangerousProtocols(lower, callbackRedirectUri);
        rejectProtocolRelativePaths(lower, callbackRedirectUri);

        if (lower.startsWith("/")) {
            throw new SocialRedirectUriInvalidException(
                    "协议级回调地址 callbackRedirectUri 禁止使用相对路径，必须为绝对 http 或 https 地址: " + callbackRedirectUri);
        }

        URI uri = parseHttpUri(trimmed, callbackRedirectUri);
        if (uri.getRawUserInfo() != null) {
            throw new SocialRedirectUriInvalidException(
                    "协议级回调地址 callbackRedirectUri 禁止包含 userinfo 凭据段: " + callbackRedirectUri);
        }
        if (uri.getRawFragment() != null) {
            throw new SocialRedirectUriInvalidException(
                    "协议级回调地址 callbackRedirectUri 禁止包含 #fragment 片段 (RFC 6749 §3.1.2): " + callbackRedirectUri);
        }

        validateAllowedDomains(uri.getHost(), allowedDomains, callbackRedirectUri);
    }

    /**
     * 判断是否至少配置了一个有效的非空白域名白名单规则
     *
     * @param allowedDomains 允许的域名白名单集合
     * @return true 表示存在至少一项非空白域名配置
     */
    public static boolean hasConfiguredAllowedDomains(Collection<String> allowedDomains) {
        if (allowedDomains == null || allowedDomains.isEmpty()) {
            return false;
        }
        for (String domainPattern : allowedDomains) {
            if (domainPattern != null && !domainPattern.isBlank()) {
                return true;
            }
        }
        return false;
    }

    private static void rejectControlCharacters(String trimmed, String rawUrl) {
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == '\r' || c == '\n' || c == '\t' || c < 0x20) {
                throw new SocialRedirectUriInvalidException("重定向地址包含非法控制字符: " + rawUrl);
            }
        }
    }

    private static void rejectDangerousProtocols(String lower, String rawUrl) {
        if (lower.startsWith("javascript:") || lower.startsWith("data:") || lower.startsWith("vbscript:")) {
            throw new SocialRedirectUriInvalidException("重定向地址包含危险伪协议: " + rawUrl);
        }
    }

    private static void rejectProtocolRelativePaths(String lower, String rawUrl) {
        if (lower.startsWith("//") || lower.startsWith("/\\") || lower.startsWith("\\\\") || lower.startsWith("\\")) {
            throw new SocialRedirectUriInvalidException("禁止使用协议相对路径或异常斜杠格式重定向地址: " + rawUrl);
        }
        if (lower.startsWith("/") && lower.length() > 1 && (lower.charAt(1) == '/' || lower.charAt(1) == '\\')) {
            throw new SocialRedirectUriInvalidException("禁止使用协议相对路径重定向地址: " + rawUrl);
        }
    }

    private static URI parseHttpUri(String trimmed, String rawUrl) {
        URI uri;
        try {
            uri = URI.create(trimmed);
        } catch (Exception ex) {
            throw new SocialRedirectUriInvalidException("重定向地址 URI 格式非法: " + rawUrl, ex);
        }

        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new SocialRedirectUriInvalidException("重定向地址必须使用 http 或 https 协议: " + rawUrl);
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new SocialRedirectUriInvalidException("重定向地址缺少有效主机名 (Host): " + rawUrl);
        }
        return uri;
    }

    private static void validateAllowedDomains(String host, Collection<String> allowedDomains, String rawUrl) {
        if (allowedDomains == null || allowedDomains.isEmpty()) {
            return;
        }
        boolean matched = false;
        String hostLower = host.toLowerCase(Locale.ROOT);
        for (String domainPattern : allowedDomains) {
            if (domainPattern == null || domainPattern.isBlank()) {
                continue;
            }
            String pattern = domainPattern.trim().toLowerCase(Locale.ROOT);
            if (pattern.startsWith("*.")) {
                String baseDomain = pattern.substring(2);
                if (hostLower.equals(baseDomain) || hostLower.endsWith("." + baseDomain)) {
                    matched = true;
                    break;
                }
            } else if (hostLower.equals(pattern)) {
                matched = true;
                break;
            }
        }
        if (!matched) {
            throw new SocialRedirectUriInvalidException("重定向地址域名 [" + host + "] 不在允许的白名单列表中: " + rawUrl);
        }
    }
}
