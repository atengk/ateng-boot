package io.github.atengk.boot.webhook.exception;

import io.github.atengk.boot.core.code.IResultCode;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * Webhook 安全出站基础设施专属业务状态码枚举（64001 ~ 64020）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@AllArgsConstructor
public enum WebhookResultCode implements IResultCode {

    /**
     * Webhook 请求参数非法
     */
    INVALID_PARAMETER(64001, "Webhook 请求参数非法"),

    /**
     * Webhook 参数配置非法
     */
    CONFIG_INVALID(64002, "Webhook 参数配置非法"),

    /**
     * Webhook 签名密钥缺失或格式非法
     */
    SECRET_INVALID(64003, "Webhook 签名密钥缺失或格式非法"),

    /**
     * Webhook 目标端点 URL 格式非法
     */
    ENDPOINT_URL_INVALID(64004, "Webhook 目标端点 URL 格式非法"),

    /**
     * Webhook 自定义请求头包含受限或非法内容
     */
    HEADER_FORBIDDEN(64005, "Webhook 自定义请求头包含受限或非法内容"),

    /**
     * Webhook 出站载荷超过最大允许字节上限
     */
    PAYLOAD_TOO_LARGE(64006, "Webhook 出站载荷超过最大允许字节上限"),

    /**
     * Webhook 目标地址被 SSRF 安全策略拦截
     */
    SSRF_BLOCKED(64007, "Webhook 目标地址被 SSRF 安全策略拦截"),

    /**
     * Webhook 目标端点返回 3xx 重定向，已禁止跟随跳转
     */
    REDIRECT_BLOCKED(64008, "Webhook 目标端点返回 3xx 重定向，已禁止跟随跳转"),

    /**
     * Webhook 签名请求头缺失或格式非法
     */
    SIGNATURE_HEADER_INVALID(64009, "Webhook 签名请求头缺失或格式非法"),

    /**
     * Webhook 时间戳头与签名内时间戳不一致
     */
    TIMESTAMP_MISMATCH(64010, "Webhook 时间戳头与签名内时间戳不一致"),

    /**
     * Webhook 时间戳超出允许防重放时间窗口
     */
    TIMESTAMP_EXPIRED(64011, "Webhook 时间戳超出允许防重放时间窗口"),

    /**
     * Webhook 签名校验未通过
     */
    SIGNATURE_INVALID(64012, "Webhook 签名校验未通过"),

    /**
     * Webhook 远端投递超时
     */
    DELIVERY_TIMEOUT(64013, "Webhook 远端投递超时"),

    /**
     * Webhook 远端网络通信异常
     */
    DELIVERY_NETWORK_ERROR(64014, "Webhook 远端网络通信异常"),

    /**
     * Webhook 远端 TLS 握手或证书校验失败
     */
    DELIVERY_TLS_ERROR(64015, "Webhook 远端 TLS 握手或证书校验失败"),

    /**
     * Webhook 目标端点返回 4xx 客户端错误
     */
    DELIVERY_CLIENT_ERROR(64016, "Webhook 目标端点返回 4xx 客户端错误"),

    /**
     * Webhook 目标端点返回 5xx 服务端错误
     */
    DELIVERY_SERVER_ERROR(64017, "Webhook 目标端点返回 5xx 服务端错误"),

    /**
     * Webhook 目标端点触发限流 (HTTP 429)
     */
    DELIVERY_RATE_LIMITED(64018, "Webhook 目标端点触发限流 (HTTP 429)"),

    /**
     * Webhook 批量投递端点数量超过最大上限
     */
    BATCH_LIMIT_EXCEEDED(64019, "Webhook 批量投递端点数量超过最大上限"),

    /**
     * Webhook 投递执行失败
     */
    DELIVERY_FAILED(64020, "Webhook 投递执行失败");

    private final Integer code;
    private final String msg;
}
