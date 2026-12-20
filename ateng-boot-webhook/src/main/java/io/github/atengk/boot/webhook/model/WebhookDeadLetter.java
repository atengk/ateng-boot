package io.github.atengk.boot.webhook.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;

/**
 * Webhook 不可变死信归档快照模型
 * <p>
 * 当单次投递遭遇不可重试终态失败或达到 {@code maxAttempts} 上限时构造并投递至 {@code WebhookDeadLetterHandler}；
 * 携带可供人工或补偿台通过 {@link WebhookDeliveryRequest#ofRaw} 原文重放的 {@code payloadJson} 与脱敏目标 URL，
 * 且 {@link #toString()} 严禁包含任何签名密钥或敏感凭据原文。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@Builder
public final class WebhookDeadLetter {

    /**
     * 末次物理投递尝试唯一标识
     */
    private final String deliveryId;

    /**
     * 事件级全局唯一幂等标识
     */
    private final String eventId;

    /**
     * 业务事件类型
     */
    private final String eventType;

    /**
     * 显式租户标识（可为 null）
     */
    private final String tenantId;

    /**
     * 宿主侧订阅端点标识（可为 null）
     */
    private final String endpointId;

    /**
     * 已脱敏 userinfo 与查询参数的安全目标 URL
     */
    private final String maskedTargetUrl;

    /**
     * 触发死信时的尝试序号
     */
    private final int attempt;

    /**
     * 适用的最大尝试次数上限
     */
    private final int maxAttempts;

    /**
     * 失败细粒度分类
     */
    private final WebhookFailureCategory failureCategory;

    /**
     * 远端 HTTP 响应状态码（未收到响应时为 null）
     */
    private final Integer httpStatus;

    /**
     * 失败错误摘要说明
     */
    private final String errorMessage;

    /**
     * 按 maxResponseBytes 安全截断的远端响应体文本片段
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
     * 与出站线缆签名一致的精确 UTF-8 JSON 原文，支持直接调用 {@link WebhookDeliveryRequest#ofRaw} 无损重放
     */
    private final String payloadJson;

    /**
     * 进入死信的 UTC 时刻
     */
    private final Instant occurredAt;

    /**
     * 底层原始异常因果链（不参与 JSON 序列化）
     */
    @JsonIgnore
    private final Throwable cause;

    /**
     * 基于死信投递回执与已固化 JSON 原文构建不可变死信快照
     *
     * @param result      投递回执（非空）
     * @param payloadJson 出站 UTF-8 JSON 原文
     * @return {@link WebhookDeadLetter} 实例
     */
    public static WebhookDeadLetter from(WebhookDeliveryResult result, String payloadJson) {
        if (result == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "WebhookDeliveryResult 不能为空");
        }
        return WebhookDeadLetter.builder()
                .deliveryId(result.getDeliveryId())
                .eventId(result.getEventId())
                .eventType(result.getEventType())
                .tenantId(result.getTenantId())
                .endpointId(result.getEndpointId())
                .maskedTargetUrl(result.getMaskedTargetUrl())
                .attempt(result.getAttempt())
                .maxAttempts(result.getMaxAttempts())
                .failureCategory(result.getFailureCategory())
                .httpStatus(result.getHttpStatus())
                .errorMessage(result.getErrorMessage())
                .responseBodySnippet(result.getResponseBodySnippet())
                .responseTruncated(result.isResponseTruncated())
                .resolvedIp(result.getResolvedIp())
                .payloadJson(payloadJson)
                .occurredAt(result.getOccurredAt())
                .cause(result.getCause())
                .build();
    }

    @Override
    public String toString() {
        return "WebhookDeadLetter{"
                + "deliveryId='" + deliveryId + '\''
                + ", eventId='" + eventId + '\''
                + ", eventType='" + eventType + '\''
                + ", tenantId='" + tenantId + '\''
                + ", endpointId='" + endpointId + '\''
                + ", maskedTargetUrl='" + maskedTargetUrl + '\''
                + ", attempt=" + attempt
                + ", maxAttempts=" + maxAttempts
                + ", failureCategory=" + failureCategory
                + ", httpStatus=" + httpStatus
                + ", payloadLength=" + (payloadJson != null ? payloadJson.length() : 0)
                + ", occurredAt=" + occurredAt
                + ", errorMessage='" + errorMessage + '\''
                + '}';
    }
}
