package io.github.atengk.boot.http.dns;

import lombok.Getter;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * 目标主机安全策略拦截异常
 * 当出站请求目标主机名缺失、解析结果命中内网/保留地址或未通过自定义地址安全校验器时抛出，
 * 继承自 {@link UnknownHostException} 以无缝兼容 Apache HttpClient 5 与 JDK HttpClient 传输异常契约
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
public class BlockedHostException extends UnknownHostException {

    /**
     * 被拦截的目标主机名（可为 null）
     */
    private final String host;

    /**
     * 触发安全拦截的目标网络地址（可为 null）
     */
    private final InetAddress blockedAddress;

    /**
     * 基于描述信息构建受限主机异常
     *
     * @param message 异常详细描述
     */
    public BlockedHostException(String message) {
        this(null, null, message);
    }

    /**
     * 基于目标主机名、命中受限地址与描述信息构建受限主机异常
     *
     * @param host           目标主机名（可为 null）
     * @param blockedAddress 触发拦截的地址实例（可为 null）
     * @param message        异常详细描述
     */
    public BlockedHostException(String host, InetAddress blockedAddress, String message) {
        super(message);
        this.host = host;
        this.blockedAddress = blockedAddress;
    }
}
