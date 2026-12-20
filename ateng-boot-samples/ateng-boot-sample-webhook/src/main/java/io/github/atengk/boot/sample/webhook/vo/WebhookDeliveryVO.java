package io.github.atengk.boot.sample.webhook.vo;

import io.github.atengk.boot.webhook.enums.WebhookDeliveryStatus;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;
import lombok.Builder;
import lombok.Value;

import java.time.Instant;

/**
 * Webhook 单次物理投递回执视图对象（不含异常堆栈与签名密钥）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class WebhookDeliveryVO {

    String deliveryId;
    String eventId;
    String eventType;
    String tenantId;
    String endpointId;
    String maskedTargetUrl;
    WebhookDeliveryStatus status;
    WebhookFailureCategory failureCategory;
    Integer httpStatus;
    int attempt;
    int maxAttempts;
    boolean retryable;
    Long nextRetryDelayMillis;
    String retryAfterHeader;
    String responseBodySnippet;
    boolean responseTruncated;
    String resolvedIp;
    Long durationMillis;
    Instant occurredAt;
    String errorMessage;

    /**
     * 将框架回执模型转换为只读视图对象
     *
     * @param result 框架投递回执
     * @return {@link WebhookDeliveryVO}
     */
    public static WebhookDeliveryVO from(WebhookDeliveryResult result) {
        if (result == null) {
            return null;
        }
        return WebhookDeliveryVO.builder()
                .deliveryId(result.getDeliveryId())
                .eventId(result.getEventId())
                .eventType(result.getEventType())
                .tenantId(result.getTenantId())
                .endpointId(result.getEndpointId())
                .maskedTargetUrl(result.getMaskedTargetUrl())
                .status(result.getStatus())
                .failureCategory(result.getFailureCategory())
                .httpStatus(result.getHttpStatus())
                .attempt(result.getAttempt())
                .maxAttempts(result.getMaxAttempts())
                .retryable(result.isRetryable())
                .nextRetryDelayMillis(result.getNextRetryDelay() != null ? result.getNextRetryDelay().toMillis() : null)
                .retryAfterHeader(result.getRetryAfterHeader())
                .responseBodySnippet(result.getResponseBodySnippet())
                .responseTruncated(result.isResponseTruncated())
                .resolvedIp(result.getResolvedIp())
                .durationMillis(result.getDuration() != null ? result.getDuration().toMillis() : null)
                .occurredAt(result.getOccurredAt())
                .errorMessage(result.getErrorMessage())
                .build();
    }
}
