package io.github.atengk.boot.webhook.exception;

import lombok.Getter;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Webhook 目标主机或解析地址触发 SSRF 安全阻断时抛出的受检异常
 * <p>
 * 继承自 {@link UnknownHostException} 以便由 Apache HttpClient 5 {@code DnsResolver} 在建连期原生拦截抛出，
 * 并由传输内核精准映射为不可重试的 {@code SECURITY_BLOCKED} 分类。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
public class WebhookBlockedHostException extends UnknownHostException {

    private static final long serialVersionUID = 1L;

    /**
     * 被安全策略拦截的目标主机名
     */
    private final String host;

    /**
     * 触发拦截的物理 IP 地址（若在解析前或整批为空时拦截则可能为 null）
     */
    private final InetAddress blockedAddress;

    /**
     * 构造安全主机拦截异常
     *
     * @param host           目标主机名
     * @param blockedAddress 被拦截的物理 IP 地址（可为 null）
     * @param message        阻断原因说明
     */
    public WebhookBlockedHostException(String host, InetAddress blockedAddress, String message) {
        super(message);
        this.host = host;
        this.blockedAddress = blockedAddress;
    }
}
