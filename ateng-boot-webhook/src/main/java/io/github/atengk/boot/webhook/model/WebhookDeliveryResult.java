package io.github.atengk.boot.webhook.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.github.atengk.boot.webhook.enums.WebhookDeliveryStatus;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import lombok.Builder;
import lombok.Getter;

import java.time.Duration;
import java.time.Instant;

/**
 * Webhook 单次物理投递不可变结构化回执模型
 * <p>
 * 完整表征单次投递尝试状态、失败分类、响应状态码、安全截断的响应文本片段与后续补偿延迟提示；
 * {@link #toString()} 严禁携带任何密钥且仅暴露脱敏后的目标 URL。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@Builder
public final class WebhookDeliveryResult {

    /**
     * 本次物理投递尝试唯一标识（对应 X-Webhook-Delivery-Id）
     */
    private final String deliveryId;

    /**
     * 事件级全局唯一幂等标识（对应 X-Webhook-Id）
     */
    private final String eventId;

    /**
     * 业务事件类型
     */
    private final String eventType;

    /**
     * 显式租户标识（未传入时为 null）
     */
    private final String tenantId;

    /**
     * 宿主侧订阅端点标识（可为 null）
     */
    private final String endpointId;

    /**
     * 已掩码 userinfo 与查询参数的安全目标 URL
     */
    private final String maskedTargetUrl;

    /**
     * 本次投递终态
     */
    private final WebhookDeliveryStatus status;

    /**
     * 细粒度失败分类（成功时为 {@link WebhookFailureCategory#NONE}）
     */
    private final WebhookFailureCategory failureCategory;

    /**
     * 远端 HTTP 响应状态码（未收到 HTTP 响应时为 null）
     */
    private final Integer httpStatus;

    /**
     * 本次执行尝试序号（从 1 开始）
     */
    private final int attempt;

    /**
     * 本次请求适用的最大尝试次数上限
     */
    private final int maxAttempts;

    /**
     * 失败后是否允许后续调度继续重试
     */
    private final boolean retryable;

    /**
     * 建议下次重试等待间隔（不可重试或已进入死信时为 null）
     */
    private final Duration nextRetryDelay;

    /**
     * 远端返回的原始 Retry-After 响应头（若有）
     */
    private final String retryAfterHeader;

    /**
     * 按 maxResponseBytes 截断后的安全响应体文本片段
     */
    private final String responseBodySnippet;

    /**
     * 响应体是否触发字节上限截断
     */
    private final boolean responseTruncated;

    /**
     * 实际建连使用的解析 IP 地址（若有）
     */
    private final String resolvedIp;

    /**
     * 本次物理投递耗时
     */
    private final Duration duration;

    /**
     * 投递结束时刻（UTC）
     */
    private final Instant occurredAt;

    /**
     * 失败错误摘要说明（成功时为 null）
     */
    private final String errorMessage;

    /**
     * 底层原始异常因果链（不参与 JSON 序列化）
     */
    @JsonIgnore
    private final Throwable cause;

    /**
     * 是否投递成功
     *
     * @return true 表示远端返回 2xx
     */
    public boolean isSuccess() {
        return status == WebhookDeliveryStatus.SUCCESS;
    }

    /**
     * 是否属于可由外部继续补偿重试的失败
     *
     * @return true 表示状态为 {@link WebhookDeliveryStatus#RETRYABLE_FAILURE}
     */
    public boolean isRetryableFailure() {
        return status == WebhookDeliveryStatus.RETRYABLE_FAILURE;
    }

    /**
     * 是否已进入不可继续重试或耗尽尝试次数的死信终态
     *
     * @return true 表示状态为 {@link WebhookDeliveryStatus#DEAD_LETTERED}
     */
    public boolean isDeadLetter() {
        return status == WebhookDeliveryStatus.DEAD_LETTERED;
    }

    @Override
    public String toString() {
        return "WebhookDeliveryResult{"
                + "deliveryId='" + deliveryId + '\''
                + ", eventId='" + eventId + '\''
                + ", eventType='" + eventType + '\''
                + ", tenantId='" + tenantId + '\''
                + ", endpointId='" + endpointId + '\''
                + ", maskedTargetUrl='" + maskedTargetUrl + '\''
                + ", status=" + status
                + ", failureCategory=" + failureCategory
                + ", httpStatus=" + httpStatus
                + ", attempt=" + attempt
                + ", maxAttempts=" + maxAttempts
                + ", retryable=" + retryable
                + ", nextRetryDelay=" + nextRetryDelay
                + ", resolvedIp='" + resolvedIp + '\''
                + ", duration=" + duration
                + ", occurredAt=" + occurredAt
                + ", errorMessage='" + errorMessage + '\''
                + '}';
    }
}
