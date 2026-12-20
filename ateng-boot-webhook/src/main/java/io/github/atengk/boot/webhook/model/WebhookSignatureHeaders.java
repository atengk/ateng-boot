package io.github.atengk.boot.webhook.model;

import io.github.atengk.boot.webhook.constant.WebhookHeaderConstants;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Webhook 线缆签名标准请求头集合快照
 *
 * @param webhookId       事件幂等标识（写入 {@code X-Webhook-Id}）
 * @param deliveryId      单次尝试追踪标识（写入 {@code X-Webhook-Delivery-Id}）
 * @param timestamp       Unix 秒级签名时间戳（写入 {@code X-Webhook-Timestamp}）
 * @param signatureHeader 签名摘要串（{@code t=<ts>,v1=<hex>[,v0=<hex>]}；未签名兼容模式时为 null）
 * @author Ateng
 * @since 2026-12-09
 */
public record WebhookSignatureHeaders(
        String webhookId,
        String deliveryId,
        long timestamp,
        String signatureHeader
) {

    /**
     * 导出可直接挂载于 HTTP 出站请求的标准化只读请求头映射
     *
     * @return 不可变请求头键值对
     */
    public Map<String, String> toHeaderMap() {
        Map<String, String> headers = new LinkedHashMap<>(4);
        headers.put(WebhookHeaderConstants.WEBHOOK_ID, webhookId);
        headers.put(WebhookHeaderConstants.WEBHOOK_DELIVERY_ID, deliveryId);
        headers.put(WebhookHeaderConstants.WEBHOOK_TIMESTAMP, String.valueOf(timestamp));
        if (signatureHeader != null && !signatureHeader.isBlank()) {
            headers.put(WebhookHeaderConstants.WEBHOOK_SIGNATURE, signatureHeader);
        }
        return Collections.unmodifiableMap(headers);
    }
}
