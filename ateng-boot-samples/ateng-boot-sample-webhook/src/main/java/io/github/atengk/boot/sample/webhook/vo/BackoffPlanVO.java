package io.github.atengk.boot.sample.webhook.vo;

import io.github.atengk.boot.webhook.enums.WebhookJitterMode;
import lombok.Builder;
import lombok.Value;

import java.time.Instant;
import java.util.List;

/**
 * 退避阶梯演算计划视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class BackoffPlanVO {

    int maxAttempts;
    WebhookJitterMode jitterMode;
    Long retryAfterParsedSeconds;
    List<BackoffStepVO> steps;

    /**
     * 单步重试退避延迟明细
     */
    @Value
    @Builder
    public static class BackoffStepVO {
        int attempt;
        Long delayMillis;
        Instant nextRetryAt;
        boolean exhausted;
    }
}
