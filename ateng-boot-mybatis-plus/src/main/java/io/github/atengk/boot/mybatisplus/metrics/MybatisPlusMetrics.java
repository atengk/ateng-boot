package io.github.atengk.boot.mybatisplus.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/**
 * 基于 Micrometer 的 MyBatis-Plus 低基数指标度量实现
 * 暴露慢 SQL 计数/耗时、数据变更审计计数与物理 SQL 审计派发计数，
 * 标签严格收敛于低基数枚举维度，严禁引入 {@code statementId}、表名或租户标识防止高基数爆炸。
 *
 * @author Ateng
 * @since 2026-12-25
 */
public class MybatisPlusMetrics implements MybatisPlusMetricsRecorder {

    /**
     * 慢 SQL 触发总次数指标名
     */
    public static final String SLOW_SQL_TOTAL_METRIC = "ateng.mybatis.slow_sql.total";

    /**
     * 慢 SQL 执行耗时分布指标名
     */
    public static final String SLOW_SQL_DURATION_METRIC = "ateng.mybatis.slow_sql.duration";

    /**
     * 数据变更 Diff 审计记录数指标名
     */
    public static final String AUDIT_CHANGE_TOTAL_METRIC = "ateng.mybatis.audit_change.total";

    /**
     * 物理 SQL 审计存储派发数指标名
     */
    public static final String SQL_LOG_TOTAL_METRIC = "ateng.mybatis.sql_log.total";

    public static final String TAG_SQL_TYPE = "sql_type";
    public static final String TAG_STATUS = "status";
    public static final String TAG_SUPPRESSED = "suppressed";
    public static final String TAG_CHANGE_TYPE = "change_type";
    public static final String TAG_DEGRADED = "degraded";
    public static final String TAG_OUTCOME = "outcome";

    private final MeterRegistry meterRegistry;

    /**
     * 构造持久层低基数指标记录器
     *
     * @param meterRegistry Micrometer 注册中心（非空）
     */
    public MybatisPlusMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry 不能为空");
    }

    @Override
    public void recordSlowSql(String sqlType, boolean failed, boolean suppressed, Duration duration) {
        String normalizedType = normalizeLowCardinality(sqlType, "OTHER");
        String status = failed ? "error" : "success";
        Counter.builder(SLOW_SQL_TOTAL_METRIC)
                .description("MyBatis-Plus 慢 SQL 命中次数统计")
                .tags(TAG_SQL_TYPE, normalizedType, TAG_STATUS, status, TAG_SUPPRESSED, String.valueOf(suppressed))
                .register(meterRegistry)
                .increment();
        if (duration != null && !duration.isNegative()) {
            Timer.builder(SLOW_SQL_DURATION_METRIC)
                    .description("MyBatis-Plus 慢 SQL 执行耗时分布")
                    .tags(TAG_SQL_TYPE, normalizedType, TAG_STATUS, status)
                    .register(meterRegistry)
                    .record(duration);
        }
    }

    @Override
    public void recordAuditChange(String changeType, boolean degraded, String outcome) {
        String normalizedChange = normalizeLowCardinality(changeType, "UNKNOWN");
        String normalizedOutcome = normalizeLowCardinality(outcome, "dispatched").toLowerCase(Locale.ROOT);
        Counter.builder(AUDIT_CHANGE_TOTAL_METRIC)
                .description("MyBatis-Plus 数据变更 Diff 审计派发统计")
                .tags(TAG_CHANGE_TYPE, normalizedChange, TAG_DEGRADED, String.valueOf(degraded), TAG_OUTCOME, normalizedOutcome)
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordSqlLog(String sqlType, String outcome) {
        String normalizedType = normalizeLowCardinality(sqlType, "OTHER");
        String normalizedOutcome = normalizeLowCardinality(outcome, "dispatched").toLowerCase(Locale.ROOT);
        Counter.builder(SQL_LOG_TOTAL_METRIC)
                .description("MyBatis-Plus 物理 SQL 操作审计派发统计")
                .tags(TAG_SQL_TYPE, normalizedType, TAG_OUTCOME, normalizedOutcome)
                .register(meterRegistry)
                .increment();
    }

    private static String normalizeLowCardinality(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim().toUpperCase(Locale.ROOT);
        // 严格防呆截断，确保即便调用方误传任意串也不会造成标签爆炸
        return trimmed.length() <= 24 ? trimmed : fallback;
    }
}
