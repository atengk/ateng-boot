package io.github.atengk.boot.webhook.model;

import io.github.atengk.boot.webhook.enums.WebhookVerifyFailureReason;

/**
 * Webhook 对称验签结构化不可变结果模型
 *
 * @param valid          是否验签通过
 * @param failureReason  结果原因枚举（通过时为 {@link WebhookVerifyFailureReason#NONE}）
 * @param timestamp      解析得到的签名时间戳 Unix 秒数（不可解析时为 null）
 * @param matchedVersion 命中的签名版本标签（{@code v1} 或 {@code v0}，未通过时为 null）
 * @author Ateng
 * @since 2026-12-09
 */
public record WebhookVerifyResult(
        boolean valid,
        WebhookVerifyFailureReason failureReason,
        Long timestamp,
        String matchedVersion
) {

    /**
     * 构造验签通过结果
     *
     * @param timestamp      验证通过的 Unix 秒级时间戳
     * @param matchedVersion 命中的签名版本（{@code v1} 或 {@code v0}）
     * @return 成功结果实例
     */
    public static WebhookVerifyResult success(long timestamp, String matchedVersion) {
        return new WebhookVerifyResult(true, WebhookVerifyFailureReason.NONE, timestamp, matchedVersion);
    }

    /**
     * 构造验签失败结果
     *
     * @param reason 失败原因枚举（非 {@link WebhookVerifyFailureReason#NONE}）
     * @return 失败结果实例
     */
    public static WebhookVerifyResult failure(WebhookVerifyFailureReason reason) {
        return failure(reason, null);
    }

    /**
     * 构造携带解析时间戳的验签失败结果
     *
     * @param reason    失败原因枚举
     * @param timestamp 已解析出的签名时间戳（可为 null）
     * @return 失败结果实例
     */
    public static WebhookVerifyResult failure(WebhookVerifyFailureReason reason, Long timestamp) {
        WebhookVerifyFailureReason effective = (reason == null || reason == WebhookVerifyFailureReason.NONE)
                ? WebhookVerifyFailureReason.SIGNATURE_MISMATCH
                : reason;
        return new WebhookVerifyResult(false, effective, timestamp, null);
    }
}
