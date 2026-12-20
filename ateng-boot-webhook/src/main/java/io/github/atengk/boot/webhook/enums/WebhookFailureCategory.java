package io.github.atengk.boot.webhook.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * Webhook 投递失败细粒度分类枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@AllArgsConstructor
public enum WebhookFailureCategory implements IBaseEnum<String> {

    /**
     * 投递成功，无失败分类
     */
    NONE("NONE", "无失败"),

    /**
     * 目标端点返回不可重试的 4xx 客户端错误（除 408 与 429 外）
     */
    CLIENT_ERROR("CLIENT_ERROR", "客户端错误"),

    /**
     * 目标端点返回 5xx 服务端错误
     */
    SERVER_ERROR("SERVER_ERROR", "服务端错误"),

    /**
     * 目标端点返回 429 Too Many Requests 限流响应
     */
    RATE_LIMITED("RATE_LIMITED", "限流"),

    /**
     * 目标端点返回 3xx 重定向且被安全策略阻断跟随
     */
    REDIRECT_BLOCKED("REDIRECT_BLOCKED", "重定向已阻断"),

    /**
     * 目标地址或端口触发 SSRF/安全白名单拦截
     */
    SECURITY_BLOCKED("SECURITY_BLOCKED", "安全策略拦截"),

    /**
     * 建连、读取超时或目标返回 408 Request Timeout
     */
    TIMEOUT("TIMEOUT", "调用超时"),

    /**
     * 底层 TCP 网络通信或域名解析失败
     */
    NETWORK_ERROR("NETWORK_ERROR", "网络通信异常"),

    /**
     * TLS 握手或证书/主机名校验失败
     */
    TLS_ERROR("TLS_ERROR", "TLS 握手失败");

    private final String code;
    private final String label;
}
