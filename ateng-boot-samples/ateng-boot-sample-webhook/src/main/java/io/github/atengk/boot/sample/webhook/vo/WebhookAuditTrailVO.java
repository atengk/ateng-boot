package io.github.atengk.boot.sample.webhook.vo;

import lombok.Builder;
import lombok.Value;

import java.util.List;

/**
 * 投递审计流水与领域事件统计总览视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class WebhookAuditTrailVO {

    int deliveredEventCount;
    int deadLetterEventCount;
    int totalDeadLetters;
    List<WebhookAuditRecordVO> records;
}
