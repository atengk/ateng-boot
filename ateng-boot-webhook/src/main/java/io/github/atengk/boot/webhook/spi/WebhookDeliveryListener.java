package io.github.atengk.boot.webhook.spi;

import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;

/**
 * Webhook 单次投递回执非侵入式监听 SPI
 * <p>
 * 容器中存在多个实现 Bean 时将按 {@code @Order} 顺序逐个回调；
 * 单个监听器的任意异常将被受控隔离并记录 WARN 日志，绝不阻断其余监听器或破坏投递主返回。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface WebhookDeliveryListener {

    /**
     * 投递完成回调（涵盖成功、可重试失败与死信终态）
     *
     * @param result 不可变结构化投递回执
     */
    void onDeliveryCompleted(WebhookDeliveryResult result);
}
