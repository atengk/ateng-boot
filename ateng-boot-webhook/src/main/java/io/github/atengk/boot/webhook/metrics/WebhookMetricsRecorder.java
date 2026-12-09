package io.github.atengk.boot.webhook.metrics;

import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;

/**
 * Webhook 出站投递度量指标记录器 SPI
 * <p>
 * 接口定义刻意保持零 Micrometer 类引用，实现缺失 {@code micrometer-core} 运行时环境下的物理类隔离；
 * 容器未检测到指标组件时默认回退为 {@link #noop()}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@FunctionalInterface
public interface WebhookMetricsRecorder {

    /**
     * 记录单次 Webhook 物理投递指标（计数与耗时）
     *
     * @param result 投递结构化回执
     */
    void recordDelivery(WebhookDeliveryResult result);

    /**
     * 获取空操作（No-Op）指标记录器兜底实现
     *
     * @return 空操作记录器
     */
    static WebhookMetricsRecorder noop() {
        return result -> {
        };
    }
}
