package io.github.atengk.boot.webhook.security;

import io.github.atengk.boot.webhook.exception.WebhookBlockedHostException;
import io.github.atengk.boot.webhook.spi.WebhookDnsResolver;
import io.github.atengk.boot.webhook.spi.WebhookHostAddressValidator;
import org.apache.hc.client5.http.DnsResolver;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 具备原子 SSRF 地址核验与 TCP 连接期 IP Pinning 能力的 Apache HttpClient 5 {@link DnsResolver}
 * <p>
 * 单次解析目标域名全部 {@link InetAddress} 记录并执行 Fail-Closed 校验：
 * 任意一条记录命中内网、回环、链路本地或保留地址即整批阻断并抛出 {@link WebhookBlockedHostException}；
 * 通过校验的地址数组直接交由 HttpClient 5 Socket 建连器复用，彻底消除解析与建连间的 DNS Rebinding TOCTOU 窗口。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class WebhookSafeApacheDnsResolver implements DnsResolver {

    private final WebhookDnsResolver delegate;
    private final WebhookHostAddressValidator validator;
    private final WebhookSecurityPolicy securityPolicy;
    private final ThreadLocal<String> lastResolvedIp = new ThreadLocal<>();

    /**
     * 构建安全 Apache HttpClient 5 DNS 解析适配器
     *
     * @param delegate       引擎无关 DNS 解析器 SPI
     * @param validator      物理地址安全校验器 SPI
     * @param securityPolicy SSRF 安全策略引擎
     */
    public WebhookSafeApacheDnsResolver(WebhookDnsResolver delegate,
                                        WebhookHostAddressValidator validator,
                                        WebhookSecurityPolicy securityPolicy) {
        this.delegate = delegate != null ? delegate : WebhookDnsResolver.systemDefault();
        this.validator = validator != null ? validator : WebhookHostAddressValidator.publicOnly();
        this.securityPolicy = securityPolicy;
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        if (host == null || host.isBlank()) {
            throw new WebhookBlockedHostException(host, null, "目标主机名不能为空");
        }
        String normalizedHost = WebhookSecurityPolicy.normalizeHost(host);
        if (normalizedHost.isEmpty()) {
            throw new WebhookBlockedHostException(host, null, "目标主机名非法: " + host);
        }

        // 若启用出口正向代理，允许代理服务器主机本身解析为企业内网地址
        if (securityPolicy != null && securityPolicy.isProxyHost(normalizedHost)) {
            InetAddress[] proxyAddresses = delegate.resolve(normalizedHost);
            if (proxyAddresses == null || proxyAddresses.length == 0) {
                throw new UnknownHostException("无法解析代理主机地址: " + normalizedHost);
            }
            return proxyAddresses;
        }

        InetAddress[] resolved = delegate.resolve(normalizedHost);
        if (resolved == null || resolved.length == 0) {
            throw new UnknownHostException("无法解析目标主机地址: " + normalizedHost);
        }

        boolean skipPrivateCheck = securityPolicy != null && securityPolicy.isPrivateAddressAllowed(normalizedHost);
        if (!skipPrivateCheck) {
            for (InetAddress address : resolved) {
                if (address == null || !validator.isAllowed(normalizedHost, address)) {
                    throw new WebhookBlockedHostException(
                            normalizedHost,
                            address,
                            "目标主机解析到受限或内网保留地址，已阻断 TCP 建连: host=" + normalizedHost
                                    + (address != null ? ", ip=" + address.getHostAddress() : "")
                    );
                }
            }
        }

        lastResolvedIp.set(resolved[0].getHostAddress());
        return resolved;
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        InetAddress[] addresses = resolve(host);
        return addresses[0].getCanonicalHostName();
    }

    /**
     * 清理当前线程暂存的最近一次解析 IP（在单次请求执行前调用防线程复用残留）
     */
    public void clearLastResolvedIp() {
        lastResolvedIp.remove();
    }

    /**
     * 提取并清除当前线程在建连期解析并固定的首个 IP 地址
     *
     * @return 解析 IP 字符串；连接复用未触发重新解析或被拦截时返回 null
     */
    public String pollLastResolvedIp() {
        String ip = lastResolvedIp.get();
        lastResolvedIp.remove();
        return ip;
    }
}
