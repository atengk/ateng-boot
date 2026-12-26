package io.github.atengk.boot.excel.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/**
 * 基于 Micrometer 的 Excel 低基数可观测性指标实现
 * <p>
 * 严格约束所有标签为受控低基数枚举值，杜绝高基数维度导致 Prometheus / Micrometer 序列基数爆炸。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class ExcelMetrics implements ExcelMetricsRecorder {

    public static final String OPERATION_DURATION_METRIC = "ateng.excel.operation.duration";
    public static final String ROWS_TOTAL_METRIC = "ateng.excel.rows.total";
    public static final String VALIDATION_EVENTS_METRIC = "ateng.excel.validation.events.total";
    public static final String SECURITY_BLOCKED_METRIC = "ateng.excel.security.blocked.total";
    public static final String ASYNC_TASKS_METRIC = "ateng.excel.async.tasks.total";

    public static final String TAG_OP = "op";
    public static final String TAG_OUTCOME = "outcome";
    public static final String TAG_STATUS = "status";
    public static final String TAG_TYPE = "type";
    public static final String TAG_REASON = "reason";
    public static final String TAG_BACKEND = "backend";

    private final MeterRegistry meterRegistry;

    /**
     * 构造 Excel 低基数指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心（非空）
     */
    public ExcelMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry 不能为空");
    }

    @Override
    public void recordOperation(String operation, String outcome, Duration duration) {
        Duration effective = (duration != null && !duration.isNegative()) ? duration : Duration.ZERO;
        Timer.builder(OPERATION_DURATION_METRIC)
                .description("Excel 与 CSV 导入导出操作执行耗时")
                .tags(TAG_OP, normalizeTag(operation, "unknown"), TAG_OUTCOME, normalizeTag(outcome, "unknown"))
                .register(meterRegistry)
                .record(effective);
    }

    @Override
    public void recordRows(String operation, String status, long count) {
        if (count <= 0L) {
            return;
        }
        Counter.builder(ROWS_TOTAL_METRIC)
                .description("Excel 与 CSV 处理数据总行数")
                .tags(TAG_OP, normalizeTag(operation, "unknown"), TAG_STATUS, normalizeTag(status, "unknown"))
                .register(meterRegistry)
                .increment(count);
    }

    @Override
    public void recordValidationEvent(String type) {
        Counter.builder(VALIDATION_EVENTS_METRIC)
                .description("Excel 导入校验异常、转换失败与熔断事件计数")
                .tags(TAG_TYPE, normalizeTag(type, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordSecurityBlocked(String reason) {
        Counter.builder(SECURITY_BLOCKED_METRIC)
                .description("Excel 安全防线（SSRF/压缩炸弹/公式/越权）拦截计数")
                .tags(TAG_REASON, normalizeTag(reason, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordAsyncTask(String backend, String outcome) {
        Counter.builder(ASYNC_TASKS_METRIC)
                .description("Excel 异步导出任务生命周期状态跃迁计数")
                .tags(TAG_BACKEND, normalizeTag(backend, "unknown"), TAG_OUTCOME, normalizeTag(outcome, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    private static String normalizeTag(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.length() > 24) {
            return fallback;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-';
            if (!allowed) {
                return fallback;
            }
        }
        return trimmed;
    }
}
