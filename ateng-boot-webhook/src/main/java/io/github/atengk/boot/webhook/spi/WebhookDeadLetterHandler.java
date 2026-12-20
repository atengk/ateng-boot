package io.github.atengk.boot.webhook.spi;

import io.github.atengk.boot.webhook.model.WebhookDeadLetter;

/**
 * Webhook 死信归档与告警处理 SPI
 * <p>
 * 当单次投递落入 {@code DEAD_LETTERED} 终态时回调；
 * 容器未注册自定义 Bean 时自动回退为结构化告警日志兜底实现。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface WebhookDeadLetterHandler {

    /**
     * 处理进入死信终态的 Webhook 投递记录
     *
     * @param deadLetter 不可变死信快照（包含脱敏 URL 与精确 {@code payloadJson}）
     */
    void handleDeadLetter(WebhookDeadLetter deadLetter);

    /**
     * 获取默认结构化日志告警兜底处理器
     *
     * @return 默认 {@link WebhookDeadLetterHandler} 实例
     */
    static WebhookDeadLetterHandler loggingDefault() {
        return LoggingWebhookDeadLetterHandler.INSTANCE;
    }
}
