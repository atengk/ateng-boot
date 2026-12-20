package io.github.atengk.boot.ai.quota;

import java.time.Instant;

/**
 * 不可变 AI 用量消费结算领域事件契约模型
 *
 * @param tenantId         租户标识
 * @param userId           用户标识（可为 null）
 * @param modelName        模型标识名称
 * @param promptTokens     输入 Token 消耗量
 * @param completionTokens 输出 Token 消耗量
 * @param totalTokens      本次累计总 Token 消耗量
 * @param cancelled        是否因客户端主动断连/流式取消触发保底估算结算
 * @param timestamp        结算事件产生时间
 *
 * @author Ateng
 * @since 2026-12-16
 */
public record AiUsageSettlementEvent(
        String tenantId,
        String userId,
        String modelName,
        int promptTokens,
        int completionTokens,
        int totalTokens,
        boolean cancelled,
        Instant timestamp
) {

    public static AiUsageSettlementEvent of(
            String tenantId,
            String userId,
            String modelName,
            int promptTokens,
            int completionTokens,
            int totalTokens,
            boolean cancelled) {
        return new AiUsageSettlementEvent(
                tenantId,
                userId,
                modelName,
                Math.max(0, promptTokens),
                Math.max(0, completionTokens),
                Math.max(0, totalTokens),
                cancelled,
                Instant.now()
        );
    }
}
