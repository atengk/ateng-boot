package io.github.atengk.boot.sample.webhook.vo;

import io.github.atengk.boot.webhook.enums.WebhookVerifyFailureReason;
import io.github.atengk.boot.webhook.model.WebhookVerifyResult;
import lombok.Builder;
import lombok.Value;

/**
 * 对称无状态验签结果视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class WebhookVerifyVO {

    boolean valid;
    WebhookVerifyFailureReason failureReason;
    Long timestamp;
    String matchedVersion;

    /**
     * 转换验签结果模型
     *
     * @param result {@link WebhookVerifyResult}
     * @return {@link WebhookVerifyVO}
     */
    public static WebhookVerifyVO from(WebhookVerifyResult result) {
        return WebhookVerifyVO.builder()
                .valid(result.valid())
                .failureReason(result.failureReason())
                .timestamp(result.timestamp())
                .matchedVersion(result.matchedVersion())
                .build();
    }
}
