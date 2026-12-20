package io.github.atengk.boot.webhook.spi;

import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;

/**
 * Webhook 单次投递失败可重试判定策略 SPI
 * <p>
 * 用于自定义哪些失败分类或 HTTP 状态码允许交由外部补偿调度继续重试；
 * 默认实现将 {@code 408}/{@code 429}/{@code 5xx}、超时、网络及 TLS 异常判为可重试，
 * 将 {@code 3xx} 重定向阻断、SSRF 安全拦截与常规 {@code 4xx} 客户端错误判为不可重试直接进入死信。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface WebhookRetryPolicy {

    /**
     * 判断本次投递失败是否允许后续调度重试
     *
     * @param failureCategory 失败细粒度分类
     * @param httpStatus      远端 HTTP 响应状态码（网络/超时/安全拦截未收到响应时为 null）
     * @return true 表示可重试；false 表示立即判定为不可重试终态并转入死信
     */
    boolean isRetryable(WebhookFailureCategory failureCategory, Integer httpStatus);

    /**
     * 获取生产默认可重试判定策略
     *
     * @return 默认 {@link WebhookRetryPolicy} 实例
     */
    static WebhookRetryPolicy defaultPolicy() {
        return (failureCategory, httpStatus) -> {
            if (failureCategory == null) {
                return false;
            }
            return switch (failureCategory) {
                case TIMEOUT, RATE_LIMITED, SERVER_ERROR, NETWORK_ERROR, TLS_ERROR -> true;
                case NONE, CLIENT_ERROR, REDIRECT_BLOCKED, SECURITY_BLOCKED -> false;
            };
        };
    }
}
