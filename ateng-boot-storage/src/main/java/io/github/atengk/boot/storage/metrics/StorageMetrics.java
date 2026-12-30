package io.github.atengk.boot.storage.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/**
 * 基于 Micrometer 的存储基础设施低基数可观测性指标实现
 * <p>
 * 严格约束全部指标标签为低基数受控枚举值（绝不将对象路径、文件名、租户 ID 或无界存储源名注入标签），
 * 防止在 Prometheus / Micrometer 监控后端引发时间序列基数爆炸。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class StorageMetrics implements StorageMetricsRecorder {

    /**
     * 核心存储操作耗时与吞吐计时指标名
     */
    public static final String OPERATION_DURATION_METRIC = "ateng.storage.operation.duration";

    /**
     * 上传/下载累计字节吞吐计数指标名
     */
    public static final String BYTES_TOTAL_METRIC = "ateng.storage.bytes.total";

    /**
     * 安全防线拦截事件计数指标名
     */
    public static final String SECURITY_BLOCKED_METRIC = "ateng.storage.security.blocked.total";

    /**
     * 后台孤儿分片与生命周期对象清理计数指标名
     */
    public static final String CLEANUP_OBJECTS_METRIC = "ateng.storage.cleanup.objects.total";

    public static final String TAG_OP = "op";
    public static final String TAG_DRIVER = "driver";
    public static final String TAG_OUTCOME = "outcome";
    public static final String TAG_DIRECTION = "direction";
    public static final String TAG_REASON = "reason";
    public static final String TAG_KIND = "kind";

    private final MeterRegistry meterRegistry;

    /**
     * 构造存储低基数 Micrometer 指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心（非空）
     */
    public StorageMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry 不能为空");
    }

    @Override
    public void recordOperation(String operation, String driver, String outcome, Duration duration) {
        Duration effective = (duration != null && !duration.isNegative()) ? duration : Duration.ZERO;
        Timer.builder(OPERATION_DURATION_METRIC)
                .description("存储核心操作执行耗时")
                .tags(
                        TAG_OP, normalizeTag(operation, "unknown"),
                        TAG_DRIVER, normalizeDriver(driver),
                        TAG_OUTCOME, normalizeTag(outcome, "unknown")
                )
                .register(meterRegistry)
                .record(effective);
    }

    @Override
    public void recordBytes(String direction, String driver, long bytes) {
        if (bytes <= 0L) {
            return;
        }
        Counter.builder(BYTES_TOTAL_METRIC)
                .description("存储对象上传与下载累计传输字节数")
                .baseUnit("bytes")
                .tags(
                        TAG_DIRECTION, normalizeTag(direction, "unknown"),
                        TAG_DRIVER, normalizeDriver(driver)
                )
                .register(meterRegistry)
                .increment(bytes);
    }

    @Override
    public void recordSecurityBlocked(String reason) {
        Counter.builder(SECURITY_BLOCKED_METRIC)
                .description("存储安全防线拦截次数（扩展名/魔数/SVG/超限/路径/签名/哈希）")
                .tags(TAG_REASON, normalizeTag(reason, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordCleanup(String kind, String outcome, long count) {
        if (count <= 0L) {
            return;
        }
        Counter.builder(CLEANUP_OBJECTS_METRIC)
                .description("存储后台孤儿分片与过期对象清理计数")
                .tags(
                        TAG_KIND, normalizeTag(kind, "unknown"),
                        TAG_OUTCOME, normalizeTag(outcome, "unknown")
                )
                .register(meterRegistry)
                .increment(count);
    }

    /**
     * 将驱动类型标签收敛为受控枚举（local / s3 / custom）
     */
    private static String normalizeDriver(String driver) {
        if (driver == null || driver.isBlank()) {
            return "custom";
        }
        String lower = driver.trim().toLowerCase(Locale.ROOT);
        if ("local".equals(lower) || "s3".equals(lower)) {
            return lower;
        }
        return "custom";
    }

    /**
     * 规范化低基数受控标签值，防止异常动态字符串注入
     */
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
