package io.github.atengk.boot.webhook.spi;

import io.github.atengk.boot.webhook.model.WebhookDeadLetter;
import lombok.extern.slf4j.Slf4j;

/**
 * Webhook 默认结构化日志死信兜底处理器（无状态单例）
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
final class LoggingWebhookDeadLetterHandler implements WebhookDeadLetterHandler {

    static final LoggingWebhookDeadLetterHandler INSTANCE = new LoggingWebhookDeadLetterHandler();

    private LoggingWebhookDeadLetterHandler() {
    }

    @Override
    public void handleDeadLetter(WebhookDeadLetter deadLetter) {
        if (deadLetter == null) {
            return;
        }
        log.warn("Webhook 投递已进入死信终态: eventId={}, deliveryId={}, eventType={}, endpointId={}, maskedTargetUrl={}, attempt={}/{}, failureCategory={}, httpStatus={}, error={}",
                deadLetter.getEventId(),
                deadLetter.getDeliveryId(),
                deadLetter.getEventType(),
                deadLetter.getEndpointId(),
                deadLetter.getMaskedTargetUrl(),
                deadLetter.getAttempt(),
                deadLetter.getMaxAttempts(),
                deadLetter.getFailureCategory(),
                deadLetter.getHttpStatus(),
                deadLetter.getErrorMessage());
    }
}
