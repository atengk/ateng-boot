package io.github.atengk.boot.webhook.spi;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 引擎无关的 Webhook 出站域名解析 SPI
 * <p>
 * 用于自定义 DNS 解析链路（如绑定特定解析器、缓存或离线安全单测模拟 DNS Rebinding 场景），
 * 解析结果将立即接受 {@link WebhookHostAddressValidator} 原子安全核验并直接用于底层 TCP Socket IP Pinning。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface WebhookDnsResolver {

    /**
     * 解析目标主机名为全部物理网络地址记录
     *
     * @param host 目标主机名
     * @return 解析得到的 {@link InetAddress} 数组（非空）
     * @throws UnknownHostException 无法解析目标主机或被安全策略拦截时抛出
     */
    InetAddress[] resolve(String host) throws UnknownHostException;

    /**
     * 解析目标主机名的规范主机名
     *
     * @param host 目标主机名
     * @return 规范主机名
     * @throws UnknownHostException 无法解析或被安全策略拦截时抛出
     */
    default String resolveCanonicalHostname(String host) throws UnknownHostException {
        InetAddress[] addresses = resolve(host);
        return (addresses != null && addresses.length > 0) ? addresses[0].getCanonicalHostName() : host;
    }

    /**
     * 获取基于 JDK 系统默认 DNS 解析的默认解析器实例
     *
     * @return 系统默认 {@link WebhookDnsResolver}
     */
    static WebhookDnsResolver systemDefault() {
        return InetAddress::getAllByName;
    }
}
