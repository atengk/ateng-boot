package io.github.atengk.boot.ai.quota;

/**
 * AI 用量消费结算回调扩展点 SPI
 * <p>
 * 在大模型调用记账完成（或流式连接被客户端中断取消触发估算记账）后，
 * 默认依托 Core 受管异步线程池并透传四维上下文安全回调，供上层应用对账落库；内部异常隔离绝不阻塞主流程。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@FunctionalInterface
public interface AiUsageSettlementListener {

    /**
     * 消费记账完成后接收结算事件
     *
     * @param event 结算领域事件
     */
    void onSettled(AiUsageSettlementEvent event);
}
