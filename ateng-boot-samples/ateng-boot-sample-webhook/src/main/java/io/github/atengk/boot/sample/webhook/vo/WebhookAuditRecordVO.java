package io.github.atengk.boot.sample.webhook.vo;

import io.github.atengk.boot.webhook.enums.WebhookDeliveryStatus;
import io.github.atengk.boot.webhook.enums.WebhookFailureCategory;
import lombok.Builder;
import lombok.Value;

import java.time.Instant;

/**
 * 单条投递监听审计流水视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class WebhookAuditRecordVO {

    String deliveryId;
    String eventId;
    String eventType;
    String endpointId;
    String maskedTargetUrl;
    WebhookDeliveryStatus status;
    WebhookFailureCategory failureCategory;
    Integer httpStatus;
    int attempt;
    int maxAttempts;
    String localTraceId;
    Instant occurredAt;
}
