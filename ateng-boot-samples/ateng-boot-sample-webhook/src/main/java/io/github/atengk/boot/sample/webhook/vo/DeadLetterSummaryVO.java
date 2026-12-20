package io.github.atengk.boot.sample.webhook.vo;

import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import io.github.atengk.boot.webhook.model.WebhookDeadLetter;
import lombok.Builder;
import lombok.Value;

import java.time.Instant;

/**
 * 死信归档快照摘要视图对象（含已固化 {@code payloadJson} 原文，零密钥）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class DeadLetterSummaryVO {

    String deliveryId;
    String eventId;
    String eventType;
    String tenantId;
    String endpointId;
    String maskedTargetUrl;
    int attempt;
    int maxAttempts;
    WebhookFailureCategory failureCategory;
    Integer httpStatus;
    String errorMessage;
    String responseBodySnippet;
    boolean responseTruncated;
    String payloadJson;
    Instant occurredAt;

    /**
     * 将不可变死信模型转换为展示视图对象
     *
     * @param dlq {@link WebhookDeadLetter}
     * @return {@link DeadLetterSummaryVO}
     */
    public static DeadLetterSummaryVO from(WebhookDeadLetter dlq) {
        if (dlq == null) {
            return null;
        }
        return DeadLetterSummaryVO.builder()
                .deliveryId(dlq.getDeliveryId())
                .eventId(dlq.getEventId())
                .eventType(dlq.getEventType())
                .tenantId(dlq.getTenantId())
                .endpointId(dlq.getEndpointId())
                .maskedTargetUrl(dlq.getMaskedTargetUrl())
                .attempt(dlq.getAttempt())
                .maxAttempts(dlq.getMaxAttempts())
                .failureCategory(dlq.getFailureCategory())
                .httpStatus(dlq.getHttpStatus())
                .errorMessage(dlq.getErrorMessage())
                .responseBodySnippet(dlq.getResponseBodySnippet())
                .responseTruncated(dlq.isResponseTruncated())
                .payloadJson(dlq.getPayloadJson())
                .occurredAt(dlq.getOccurredAt())
                .build();
    }
}
