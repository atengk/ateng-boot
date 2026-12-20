package io.github.atengk.boot.http.dns;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 引擎无关的 HTTP DNS 解析器扩展 SPI
 * 作为统一域名解析抽象，既可在 Apache HttpClient 5 中桥接为底层 {@code DnsResolver}，
 * 也可在 JDK 17 {@code HttpClient} 建连前执行目标主机地址安全解析与校验
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface HttpDnsResolver {

    /**
     * 根据目标主机名解析对应的全部网络地址数组
     *
     * @param host 目标主机名或 IP 字面量
     * @return 非空网络地址数组
     * @throws UnknownHostException 当主机名无法解析或命中安全拦截策略时抛出
     */
    InetAddress[] resolve(String host) throws UnknownHostException;

    /**
     * 解析目标主机的规范化主机名
     * 默认先触发 {@link #resolve(String)} 保障安全校验闭环生效，随后取首个受检地址的规范主机名
     *
     * @param host 目标主机名
     * @return 规范化主机名
     * @throws UnknownHostException 当主机名解析失败或被安全策略拦截时抛出
     */
    default String resolveCanonicalHostname(String host) throws UnknownHostException {
        InetAddress[] addresses = resolve(host);
        if (addresses != null && addresses.length > 0 && addresses[0] != null) {
            return addresses[0].getCanonicalHostName();
        }
        return host;
    }
}
