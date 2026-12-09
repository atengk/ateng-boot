package io.github.atengk.boot.webhook.security;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.NetUtil;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import io.github.atengk.boot.webhook.properties.WebhookProperties;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Webhook 全链路 SSRF 安全策略评估引擎
 * <p>
 * 集中执行零 DNS 阻塞的静态 URI 安全校验，涵盖内嵌 userinfo 拦截、HTTPS 强制策略、
 * 三类正交主机列表（{@code allowed-hosts} / {@code http-allowed-hosts} / {@code private-address-allowed-hosts}）、
 * 目标端口白名单与 IPv4/IPv6/十进制/十六进制/八进制/localhost 字面量拦截。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class WebhookSecurityPolicy {

    private static final Pattern IPV4_NUMERIC_SEGMENT = Pattern.compile("^(?:0[xX][0-9a-fA-F]+|[0-9]+)$");

    private final WebhookProperties properties;

    /**
     * 基于强类型配置构建 SSRF 安全策略引擎
     *
     * @param properties Webhook 配置属性
     */
    public WebhookSecurityPolicy(WebhookProperties properties) {
        if (properties == null) {
            throw new BusinessException(WebhookResultCode.CONFIG_INVALID, "WebhookProperties 不能为空");
        }
        this.properties = properties;
    }

    /**
     * 在零 DNS 阻塞前提下校验目标 URI 是否符合全部出站安全策略
     *
     * @param targetUri 已解析的合法 HTTP/HTTPS 目标 URI
     * @return 安全检查结果 {@link SecurityCheckResult}
     */
    public SecurityCheckResult checkTargetUri(URI targetUri) {
        if (targetUri == null) {
            return SecurityCheckResult.blocked("", -1, "Webhook 目标 URI 不能为空");
        }
        if (targetUri.getRawUserInfo() != null) {
            return SecurityCheckResult.blocked(
                    normalizeHost(targetUri.getHost()),
                    targetUri.getPort(),
                    "Webhook 目标 URL 不允许包含 userinfo 凭据");
        }

        String rawHost = targetUri.getHost();
        String normalizedHost = normalizeHost(rawHost);
        if (normalizedHost.isEmpty()) {
            return SecurityCheckResult.blocked("", targetUri.getPort(), "Webhook 目标 URL 缺少合法主机名");
        }

        String scheme = targetUri.getScheme() != null ? targetUri.getScheme().toLowerCase(Locale.ROOT) : "";
        int effectivePort = resolveEffectivePort(targetUri, scheme);
        if (effectivePort < 1 || effectivePort > 65535) {
            return SecurityCheckResult.blocked(normalizedHost, effectivePort,
                    "Webhook 目标端口号超出合法范围 [1, 65535]: " + effectivePort);
        }

        WebhookProperties.SecurityProperties security = properties.getSecurity();
        List<Integer> allowedPorts = security.getAllowedPorts();
        if (allowedPorts != null && !allowedPorts.isEmpty() && !allowedPorts.contains(effectivePort)) {
            return SecurityCheckResult.blocked(normalizedHost, effectivePort,
                    "Webhook 目标端口未在 allowed-ports 白名单内: " + effectivePort);
        }

        List<String> allowedHosts = security.getAllowedHosts();
        if (allowedHosts != null && !allowedHosts.isEmpty()
                && !matchesAnyHostPattern(normalizedHost, allowedHosts)) {
            return SecurityCheckResult.blocked(normalizedHost, effectivePort,
                    "Webhook 目标主机未在 allowed-hosts 严格出站白名单内: " + normalizedHost);
        }

        if ("http".equals(scheme) && security.isRequireHttps()
                && !matchesAnyHostPattern(normalizedHost, security.getHttpAllowedHosts())) {
            return SecurityCheckResult.blocked(normalizedHost, effectivePort,
                    "安全策略强制使用 HTTPS，已拦截明文 HTTP 目标: " + normalizedHost);
        }

        if (security.isBlockPrivateAddresses() && !isPrivateAddressAllowed(normalizedHost)
                && isIpOrLocalhostLiteral(normalizedHost)
                && NetUtil.isInternalOrReservedAddress(rawHost)) {
            return SecurityCheckResult.blocked(normalizedHost, effectivePort,
                    "安全策略已拦截内网、回环或保留地址目标: " + normalizedHost);
        }

        return SecurityCheckResult.pass(normalizedHost, effectivePort);
    }

    /**
     * 判断目标主机是否被允许解析或建连至私有/回环地址
     *
     * @param host 目标主机名
     * @return true 表示全局关闭私网拦截或主机命中 {@code private-address-allowed-hosts}
     */
    public boolean isPrivateAddressAllowed(String host) {
        WebhookProperties.SecurityProperties security = properties.getSecurity();
        if (!security.isBlockPrivateAddresses()) {
            return true;
        }
        String normalizedHost = normalizeHost(host);
        if (normalizedHost.isEmpty()) {
            return false;
        }
        return matchesAnyHostPattern(normalizedHost, security.getPrivateAddressAllowedHosts());
    }

    /**
     * 判断指定主机名是否为已启用的出口正向代理主机自身（仅用于豁免代理网关自身的本地私网解析）
     *
     * @param host 待解析主机名
     * @return true 表示启用了正向代理且主机名与代理配置一致
     */
    public boolean isProxyHost(String host) {
        WebhookProperties.ProxyProperties proxy = properties.getProxy();
        if (proxy == null || !proxy.isEnabled() || proxy.getHost() == null) {
            return false;
        }
        String normalizedTarget = normalizeHost(host);
        String normalizedProxy = normalizeHost(proxy.getHost());
        return !normalizedTarget.isEmpty() && normalizedTarget.equals(normalizedProxy);
    }

    /**
     * 判断目标主机当前是否配置了走出口正向代理而非本地直连
     *
     * @param host 目标主机名
     * @return true 表示该请求将路由至正向代理
     */
    public boolean routesThroughProxy(String host) {
        WebhookProperties.ProxyProperties proxy = properties.getProxy();
        if (proxy == null || !proxy.isEnabled()) {
            return false;
        }
        return !proxy.isNonProxyHost(normalizeHost(host));
    }

    /**
     * 规范化主机名（去除 IPv6 方括号、末尾根域名点并统一转为 ROOT 小写）
     *
     * @param rawHost 原始主机名
     * @return 规范化小写主机名；为空时返回空串
     */
    public static String normalizeHost(String rawHost) {
        if (rawHost == null || rawHost.isBlank()) {
            return "";
        }
        String candidate = rawHost.trim();
        if (candidate.startsWith("[") && candidate.endsWith("]") && candidate.length() > 2) {
            candidate = candidate.substring(1, candidate.length() - 1).trim();
        }
        int end = candidate.length();
        while (end > 0 && candidate.charAt(end - 1) == '.') {
            end--;
        }
        return candidate.substring(0, end).toLowerCase(Locale.ROOT);
    }

    /**
     * 判断规范化主机名是否匹配主机白名单模式列表（支持精确匹配与前导 {@code .} / {@code *.} 后缀边界匹配）
     *
     * @param normalizedHost 规范化小写主机名
     * @param patterns       白名单模式列表
     * @return true 表示命中任意规则
     */
    public static boolean matchesAnyHostPattern(String normalizedHost, List<String> patterns) {
        if (normalizedHost == null || normalizedHost.isEmpty() || patterns == null || patterns.isEmpty()) {
            return false;
        }
        for (String rawPattern : patterns) {
            if (rawPattern == null || rawPattern.isBlank()) {
                continue;
            }
            String pattern = normalizeHost(rawPattern);
            if (pattern.isEmpty()) {
                continue;
            }
            if (pattern.startsWith("*.")) {
                String suffix = pattern.substring(1);
                if (suffix.length() > 1 && normalizedHost.endsWith(suffix)) {
                    return true;
                }
            } else if (pattern.startsWith(".")) {
                if (pattern.length() > 1 && normalizedHost.endsWith(pattern)) {
                    return true;
                }
            } else if (normalizedHost.equals(pattern)) {
                return true;
            }
        }
        return false;
    }

    private static int resolveEffectivePort(URI uri, String scheme) {
        int port = uri.getPort();
        if (port != -1) {
            return port;
        }
        if ("https".equals(scheme)) {
            return 443;
        }
        if ("http".equals(scheme)) {
            return 80;
        }
        return -1;
    }

    private static boolean isIpOrLocalhostLiteral(String normalizedHost) {
        if (normalizedHost.contains(":")) {
            return true;
        }
        if ("localhost".equals(normalizedHost) || normalizedHost.endsWith(".localhost")) {
            return true;
        }
        String[] parts = normalizedHost.split("\\.", -1);
        if (parts.length < 1 || parts.length > 4) {
            return false;
        }
        for (String part : parts) {
            if (!IPV4_NUMERIC_SEGMENT.matcher(part).matches()) {
                return false;
            }
        }
        return true;
    }

    /**
     * URI 静态安全检查结果
     *
     * @param allowed        是否通过静态 SSRF 策略校验
     * @param normalizedHost 规范化目标主机名
     * @param effectivePort  目标有效端口
     * @param blockReason    拦截原因说明（通过时为 null）
     */
    public record SecurityCheckResult(
            boolean allowed,
            String normalizedHost,
            int effectivePort,
            String blockReason
    ) {

        static SecurityCheckResult pass(String normalizedHost, int effectivePort) {
            return new SecurityCheckResult(true, normalizedHost, effectivePort, null);
        }

        static SecurityCheckResult blocked(String normalizedHost, int effectivePort, String blockReason) {
            return new SecurityCheckResult(false, normalizedHost, effectivePort, blockReason);
        }
    }
}
