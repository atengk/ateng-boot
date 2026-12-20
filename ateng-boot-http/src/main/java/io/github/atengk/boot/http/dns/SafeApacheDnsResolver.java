package io.github.atengk.boot.http.dns;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.springframework.util.Assert;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Apache HttpClient 5 {@link DnsResolver} 安全适配器
 * 将引擎无关的 {@link HttpDnsResolver} 或 {@link SafeDnsResolver} 无缝桥接至 Apache HttpClient 5 连接操作器，
 * 保障 DNS 解析与底层 TCP Socket 建连严格使用同一批通过安全检验的 {@link InetAddress}，彻底消除 DNS Rebinding 窗口
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class SafeApacheDnsResolver implements DnsResolver {

    private final HttpDnsResolver delegate;

    private SafeApacheDnsResolver(HttpDnsResolver delegate) {
        Assert.notNull(delegate, "delegate HttpDnsResolver must not be null");
        this.delegate = delegate;
    }

    /**
     * 获取拦截内网/回环/链路本地/保留地址的默认 Apache HttpClient 5 安全 DNS 解析器
     *
     * @return SafeApacheDnsResolver 实例
     */
    public static SafeApacheDnsResolver blockInternalAddresses() {
        return new SafeApacheDnsResolver(
                SafeDnsResolver.of(SystemDefaultDnsResolver.INSTANCE::resolve, HttpHostAddressValidator.publicOnly())
        );
    }

    /**
     * 将任意引擎无关 {@link HttpDnsResolver} 桥接为 Apache HttpClient 5 {@link DnsResolver}
     *
     * @param delegate HTTP DNS 解析器
     * @return Apache HttpClient 5 {@link DnsResolver} 适配器
     */
    public static SafeApacheDnsResolver from(HttpDnsResolver delegate) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate HttpDnsResolver must not be null");
        }
        return new SafeApacheDnsResolver(delegate);
    }

    /**
     * 使用指定地址校验器包装已有 Apache HttpClient 5 {@link DnsResolver}
     *
     * @param delegate  原始 Apache {@link DnsResolver}
     * @param validator 地址安全校验器
     * @return 带安全过滤的 SafeApacheDnsResolver 实例
     */
    public static SafeApacheDnsResolver wrap(DnsResolver delegate, HttpHostAddressValidator validator) {
        return wrap(delegate, validator, true);
    }

    /**
     * 使用指定地址校验器及阻断策略包装已有 Apache HttpClient 5 {@link DnsResolver}
     *
     * @param delegate           原始 Apache {@link DnsResolver}
     * @param validator          地址安全校验器
     * @param rejectIfAnyBlocked true 表示任一解析 IP 未通过校验即整批拦截，false 表示过滤剔除受限 IP
     * @return 带安全过滤的 SafeApacheDnsResolver 实例
     */
    public static SafeApacheDnsResolver wrap(DnsResolver delegate,
                                             HttpHostAddressValidator validator,
                                             boolean rejectIfAnyBlocked) {
        Assert.notNull(delegate, "delegate DnsResolver must not be null");
        return new SafeApacheDnsResolver(SafeDnsResolver.of(delegate::resolve, validator, rejectIfAnyBlocked));
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        return this.delegate.resolve(host);
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        return this.delegate.resolveCanonicalHostname(host);
    }
}
