package io.github.atengk.boot.webhook.metrics;

import io.github.atengk.boot.webhook.model.WebhookDeliveryResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Objects;

/**
 * 基于 Micrometer 的低基数 Webhook 出站投递度量指标实现
 * <p>
 * 对外暴露计数器 {@value #DELIVERIES_METRIC} 与耗时分布计时器 {@value #DELIVERY_DURATION_METRIC}；
 * 标签严格收敛于高内聚低基数枚举字段（{@value #TAG_STATUS} 与 {@value #TAG_FAILURE_CATEGORY}），
 * 严禁将目标 URL、租户标识或事件类型写入时序标签以防 Prometheus 高基数爆炸。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public class WebhookMetrics implements WebhookMetricsRecorder {

    /**
     * Webhook 出站投递总次数指标名
     */
    public static final String DELIVERIES_METRIC = "ateng.webhook.deliveries";

    /**
     * Webhook 出站物理投递耗时分布指标名
     */
    public static final String DELIVERY_DURATION_METRIC = "ateng.webhook.delivery.duration";

    /**
     * 投递终态低基数标签键
     */
    public static final String TAG_STATUS = "status";

    /**
     * 失败分类低基数标签键
     */
    public static final String TAG_FAILURE_CATEGORY = "failure_category";

    private final MeterRegistry meterRegistry;

    /**
     * 构造 Webhook 低基数 Micrometer 指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心（非空）
     */
    public WebhookMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry 不能为空");
    }

    @Override
    public void recordDelivery(WebhookDeliveryResult result) {
        if (result == null) {
            return;
        }
        String statusTag = result.getStatus() != null ? result.getStatus().getCode() : "UNKNOWN";
        String failureCategoryTag = result.getFailureCategory() != null ? result.getFailureCategory().getCode() : "NONE";
        Duration duration = (result.getDuration() != null && !result.getDuration().isNegative())
                ? result.getDuration()
                : Duration.ZERO;

        Counter.builder(DELIVERIES_METRIC)
                .description("Webhook 出站投递次数统计")
                .tags(TAG_STATUS, statusTag, TAG_FAILURE_CATEGORY, failureCategoryTag)
                .register(meterRegistry)
                .increment();

        Timer.builder(DELIVERY_DURATION_METRIC)
                .description("Webhook 出站物理投递耗时分布")
                .tags(TAG_STATUS, statusTag, TAG_FAILURE_CATEGORY, failureCategoryTag)
                .register(meterRegistry)
                .record(duration);
    }
}
