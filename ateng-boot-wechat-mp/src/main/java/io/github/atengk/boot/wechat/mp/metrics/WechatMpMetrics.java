package io.github.atengk.boot.wechat.mp.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Objects;

/**
 * 基于可选 Micrometer 的微信小程序低基数指标采集器
 * 所有指标 Tag 键严格限定于 {@code operation}、{@code outcome} 与 {@code app_source}（{@code static}/{@code dynamic}），
 * 严禁将 {@code appId}、{@code appKey} 或 {@code openId} 打入 Tag 防止高基数爆炸
 *
 * @author Ateng
 * @since 2026-12-24
 */
public class WechatMpMetrics implements WechatMpMetricsRecorder {

    public static final String METRIC_REQUESTS = "ateng.wechat.mp.requests";
    public static final String METRIC_REQUEST_DURATION = "ateng.wechat.mp.request.duration";
    public static final String METRIC_CONFIG_CACHE = "ateng.wechat.mp.config.cache";

    public static final String TAG_OPERATION = "operation";
    public static final String TAG_OUTCOME = "outcome";
    public static final String TAG_APP_SOURCE = "app_source";

    private static final String SOURCE_STATIC = "static";
    private static final String SOURCE_DYNAMIC = "dynamic";

    private final MeterRegistry meterRegistry;

    public WechatMpMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry 不能为空");
    }

    @Override
    public void recordOperation(String operation, String outcome, String appSource, Duration duration) {
        String opTag = normalizeText(operation, "unknown");
        String outcomeTag = normalizeText(outcome, "failure");
        String sourceTag = normalizeAppSource(appSource);

        Counter.builder(METRIC_REQUESTS)
                .tag(TAG_OPERATION, opTag)
                .tag(TAG_OUTCOME, outcomeTag)
                .tag(TAG_APP_SOURCE, sourceTag)
                .description("Total count of WeChat Mini Program protocol invocations")
                .register(meterRegistry)
                .increment();

        if (duration != null && !duration.isNegative()) {
            Timer.builder(METRIC_REQUEST_DURATION)
                    .tag(TAG_OPERATION, opTag)
                    .tag(TAG_OUTCOME, outcomeTag)
                    .tag(TAG_APP_SOURCE, sourceTag)
                    .description("Duration of WeChat Mini Program protocol invocations")
                    .register(meterRegistry)
                    .record(duration);
        }
    }

    @Override
    public void recordConfigCache(String outcome, String appSource) {
        String outcomeTag = normalizeText(outcome, "miss");
        String sourceTag = normalizeAppSource(appSource);

        Counter.builder(METRIC_CONFIG_CACHE)
                .tag(TAG_OPERATION, "config_resolve")
                .tag(TAG_OUTCOME, outcomeTag)
                .tag(TAG_APP_SOURCE, sourceTag)
                .description("Total count of WeChat Mini Program config cache outcomes")
                .register(meterRegistry)
                .increment();
    }

    private static String normalizeAppSource(String appSource) {
        return SOURCE_DYNAMIC.equalsIgnoreCase(appSource) ? SOURCE_DYNAMIC : SOURCE_STATIC;
    }

    private static String normalizeText(String value, String fallback) {
        return (value != null && !value.isBlank()) ? value.trim() : fallback;
    }
}
