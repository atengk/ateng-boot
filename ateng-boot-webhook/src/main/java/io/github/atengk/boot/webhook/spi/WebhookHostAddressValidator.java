package io.github.atengk.boot.webhook.spi;

import io.github.atengk.boot.core.util.NetUtil;

import java.net.InetAddress;

/**
 * Webhook 出站目标物理网络地址安全校验器 SPI
 * <p>
 * 在域名解析完成后、TCP Socket 建连之前判定解析出的 {@link InetAddress} 是否允许出站访问，
 * 默认联动 {@link NetUtil#isInternalOrReservedAddress(InetAddress)} 实施 Fail-Closed 拦截。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface WebhookHostAddressValidator {

    /**
     * 判定指定主机名解析得到的物理地址是否允许建立出站 TCP 连接
     *
     * @param host    目标主机名
     * @param address 解析得到的物理 IP 地址
     * @return true 表示允许建连，false 表示拒绝并阻断整批解析结果
     */
    boolean isAllowed(String host, InetAddress address);

    /**
     * 获取仅放行公网可达单播地址的内建默认安全校验器
     *
     * @return 公网安全地址校验器
     */
    static WebhookHostAddressValidator publicOnly() {
        return (host, address) -> address != null && !NetUtil.isInternalOrReservedAddress(address);
    }
}
