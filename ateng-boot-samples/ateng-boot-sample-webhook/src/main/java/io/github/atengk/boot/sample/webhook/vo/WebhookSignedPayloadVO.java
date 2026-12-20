package io.github.atengk.boot.sample.webhook.vo;

import lombok.Builder;
import lombok.Value;

import java.util.Map;

/**
 * 双密钥线缆加签输出结果视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class WebhookSignedPayloadVO {

    String webhookId;
    String deliveryId;
    long timestamp;
    String signatureHeader;
    Map<String, String> headers;
    String rawBody;
}
