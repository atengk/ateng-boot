package io.github.atengk.boot.http.dns;

import io.github.atengk.boot.core.util.NetUtil;

import java.net.InetAddress;

/**
 * HTTP 出站目标网络地址安全校验器函数式 SPI
 * 用于在域名解析完成后、物理建连之前判定目标 {@link InetAddress} 是否允许访问，协同消除 SSRF 与 DNS Rebinding 风险
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface HttpHostAddressValidator {

    /**
     * 判定指定主机名解析出的网络地址是否允许建立出站连接
     *
     * @param host    目标请求主机名
     * @param address 解析得到的物理网络地址
     * @return true 允许建连，false 拒绝并中止连接
     */
    boolean isAllowed(String host, InetAddress address);

    /**
     * 获取仅放行公网可达单播地址的内建默认安全校验器
     * 底层直接委派 {@link NetUtil#isInternalOrReservedAddress(InetAddress)} 执行 Fail-Closed 拦截（覆盖回环、RFC1918 私网、链路本地与保留网段）
     *
     * @return 公网安全地址校验器
     */
    static HttpHostAddressValidator publicOnly() {
        return (host, address) -> address != null && !NetUtil.isInternalOrReservedAddress(address);
    }
}
