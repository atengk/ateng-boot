package io.github.atengk.boot.satoken.interceptor;

import io.github.atengk.boot.core.util.CidrMatcher;
import io.github.atengk.boot.core.util.ValidatorUtil;
import io.github.atengk.boot.satoken.enums.SameTokenClientInjectMode;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Locale;

/**
 * 微服务内部零信任调用客户端请求拦截器
 * <p>
 * 基于 Spring 6 原生 {@link ClientHttpRequestInterceptor} 实现。
 * 默认运行于 {@link SameTokenClientInjectMode#ALLOWLIST_OR_LOCAL} 安全边界模式：
 * 仅当出站目标主机命中 {@code client-allowed-hosts} 白名单、本地环回、RFC1918/ULA 私网 IP
 * 或无点号内网服务名（如 {@code order-service}）时，才注入内网 {@code SA-SAME-TOKEN} 凭据，
 * 彻底防止向第三方公网 API 或 Webhook 外泄零信任密钥。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-28
 */
@Slf4j
public class SameTokenClientHttpRequestInterceptor implements ClientHttpRequestInterceptor {

    /**
     * 默认 Same-Token 请求头名称
     */
    public static final String DEFAULT_HEADER_NAME = "SA-SAME-TOKEN";

    private final SaTokenProperties properties;
    private final String headerName;

    public SameTokenClientHttpRequestInterceptor() {
        this((SaTokenProperties) null);
    }

    public SameTokenClientHttpRequestInterceptor(String headerName) {
        this.properties = null;
        this.headerName = headerName;
    }

    public SameTokenClientHttpRequestInterceptor(SaTokenProperties properties) {
        this.properties = properties;
        this.headerName = null;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {
        if (properties != null && properties.getSameToken() != null && !properties.getSameToken().isEnabled()) {
            return execution.execute(request, body);
        }

        URI uri = request != null ? request.getURI() : null;
        if (!shouldInjectForUri(uri)) {
            log.debug("出站目标主机未命中 Same-Token 安全注入边界，已跳过注入以防内网凭据外泄: host={}",
                    uri != null ? uri.getHost() : "<null>");
            return execution.execute(request, body);
        }

        String header = resolveHeaderName();
        if (header != null && !header.isBlank() && !request.getHeaders().containsKey(header)) {
            try {
                String sameToken = resolveTokenValue();
                if (sameToken != null && !sameToken.isBlank()) {
                    request.getHeaders().set(header, sameToken);
                    log.debug("微服务出站请求已成功注入 Same-Token 凭据 [header={}, host={}]",
                            header, uri != null ? uri.getHost() : "<unknown>");
                }
            } catch (Exception ex) {
                log.warn("提取微服务内部 Same-Token 凭据异常: {}", ex.getMessage());
            }
        }

        return execution.execute(request, body);
    }

    /**
     * 判定指定出站请求 URI 是否满足 Same-Token 注入安全边界
     *
     * @param uri 出站目标 URI
     * @return true 表示允许注入内网零信任凭据
     */
    public boolean shouldInjectForUri(URI uri) {
        SameTokenClientInjectMode mode = resolveInjectMode();
        if (mode == SameTokenClientInjectMode.ALL) {
            return true;
        }
        if (uri == null) {
            return false;
        }
        String rawHost = uri.getHost();
        if (rawHost == null || rawHost.isBlank()) {
            return false;
        }
        String host = normalizeHost(rawHost);
        List<String> allowedHosts = resolveAllowedHosts();
        if (matchesAllowedHost(host, allowedHosts)) {
            return true;
        }
        if (mode == SameTokenClientInjectMode.ALLOWLIST_ONLY) {
            return false;
        }
        // ALLOWLIST_OR_LOCAL：放行本地环回、私网/链路本地 IP 及无点号微服务注册名（如 order-service）
        return isInternalOrLocalHost(host);
    }

    /**
     * 解析生效的 Same-Token 凭据值（优先读取静态配置 token-value，未配置时回退至并发安全的动态凭据）
     *
     * @return Same-Token 凭据值
     */
    public String resolveTokenValue() {
        if (properties != null && properties.getSameToken() != null) {
            String configuredToken = properties.getSameToken().getTokenValue();
            if (configuredToken != null && !configuredToken.isBlank()) {
                return configuredToken.trim();
            }
        }
        return SameTokenCheckSupport.getDynamicTokenSafely();
    }

    /**
     * 解析生效的 Same-Token 请求头名称
     *
     * @return 请求头名称
     */
    public String resolveHeaderName() {
        if (this.headerName != null && !this.headerName.isBlank()) {
            return this.headerName;
        }
        if (properties != null && properties.getSameToken() != null && properties.getSameToken().getHeaderName() != null) {
            return properties.getSameToken().getHeaderName();
        }
        return DEFAULT_HEADER_NAME;
    }

    private SameTokenClientInjectMode resolveInjectMode() {
        if (properties != null && properties.getSameToken() != null
                && properties.getSameToken().getClientInjectMode() != null) {
            return properties.getSameToken().getClientInjectMode();
        }
        return SameTokenClientInjectMode.ALLOWLIST_OR_LOCAL;
    }

    private List<String> resolveAllowedHosts() {
        if (properties != null && properties.getSameToken() != null
                && properties.getSameToken().getClientAllowedHosts() != null) {
            return properties.getSameToken().getClientAllowedHosts();
        }
        return List.of();
    }

    private static String normalizeHost(String rawHost) {
        String trimmed = rawHost.trim().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("[") && trimmed.endsWith("]") && trimmed.length() > 2) {
            return trimmed.substring(1, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static boolean matchesAllowedHost(String host, List<String> allowedHosts) {
        if (allowedHosts == null || allowedHosts.isEmpty()) {
            return false;
        }
        for (String rawRule : allowedHosts) {
            if (rawRule == null || rawRule.isBlank()) {
                continue;
            }
            String rule = normalizeHost(rawRule);
            if ("*".equals(rule) || rule.equals(host)) {
                return true;
            }
            if (rule.startsWith("*.")) {
                String suffix = rule.substring(1); // 包含前导 '.'，防止 evil-internal.local 绕过
                if (host.endsWith(suffix) && host.length() > suffix.length()) {
                    return true;
                }
            }
            if (rule.contains("/") || ValidatorUtil.isIp(rule)) {
                if (CidrMatcher.matches(host, rule)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isInternalOrLocalHost(String host) {
        if ("localhost".equals(host) || host.endsWith(".localhost")
                || host.endsWith(".svc.cluster.local") || host.endsWith(".cluster.local")) {
            return true;
        }
        // 纯 IP 字面量：仅放行环回与 RFC1918 / RFC4193 / CGNAT 私有网段（零 DNS 解析，且不放行云元数据地址）
        if (ValidatorUtil.isIp(host)) {
            return CidrMatcher.matchesAny(host,
                    "127.0.0.0/8",
                    "::1/128",
                    "10.0.0.0/8",
                    "172.16.0.0/12",
                    "192.168.0.0/16",
                    "100.64.0.0/10",
                    "fc00::/7",
                    "fe80::/10");
        }
        // 无点号短主机名（如 order-service / user-center，典型 K8s Service / Spring Cloud 服务发现名）
        return host.indexOf('.') < 0 && host.indexOf(':') < 0;
    }
}
