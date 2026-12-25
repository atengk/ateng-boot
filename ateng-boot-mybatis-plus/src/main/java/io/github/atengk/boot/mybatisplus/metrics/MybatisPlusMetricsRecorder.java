package io.github.atengk.boot.mybatisplus.metrics;

import java.time.Duration;

/**
 * MyBatis-Plus 持久层低基数观测指标记录器抽象
 * 隔离 Micrometer 可选依赖，保障类路径无 {@code micrometer-core} 时零异常静默退化为空实现。
 *
 * @author Ateng
 * @since 2026-12-25
 */
public interface MybatisPlusMetricsRecorder {

    /**
     * 空操作兜底实例
     */
    MybatisPlusMetricsRecorder NOOP = new MybatisPlusMetricsRecorder() {
    };

    /**
     * 记录一次慢 SQL 命中与执行耗时
     *
     * @param sqlType    低基数 SQL 类型（SELECT / INSERT / UPDATE / DELETE / OTHER）
     * @param failed     物理 SQL 执行是否抛出异常
     * @param suppressed 本次告警是否因冷却窗口被抑制聚合
     * @param duration   执行耗时
     */
    default void recordSlowSql(String sqlType, boolean failed, boolean suppressed, Duration duration) {
    }

    /**
     * 记录一次数据变更 Diff 审计派发结果
     *
     * @param changeType 变更类型（UPDATE / DELETE）
     * @param degraded   是否触发超限熔断降级
     * @param outcome    派发结果（dispatched / failed / rejected）
     */
    default void recordAuditChange(String changeType, boolean degraded, String outcome) {
    }

    /**
     * 记录一次物理 SQL 操作审计存储流转结果
     *
     * @param sqlType 低基数 SQL 类型
     * @param outcome 派发结果（dispatched / sampled_out / failed / rejected）
     */
    default void recordSqlLog(String sqlType, String outcome) {
    }
}
