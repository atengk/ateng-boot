package io.github.atengk.boot.excel.metrics;

import java.time.Duration;

/**
 * Excel 低基数可观测性指标记录器 SPI
 * <p>
 * 面向未引入 Micrometer / Actuator 的轻量应用提供零依赖 {@link #NOOP} 降级实现；
 * 所有指标标签严禁写入 {@code taskId}、{@code fileName}、{@code userId}、{@code tenantId} 等高基数维度。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public interface ExcelMetricsRecorder {

    /**
     * 默认无操作空实现
     */
    ExcelMetricsRecorder NOOP = new ExcelMetricsRecorder() {
    };

    /**
     * 记录 Excel / CSV 导入导出核心操作耗时与结果
     *
     * @param operation 操作类型（export / import / fill / csv_export / csv_import）
     * @param outcome   执行结果（success / error / cancelled）
     * @param duration  执行耗时
     */
    default void recordOperation(String operation, String outcome, Duration duration) {
    }

    /**
     * 累加读写或校验处理的数据行数
     *
     * @param operation 操作类型（export / import / fill / csv_export / csv_import）
     * @param status    行状态（valid / error / exported）
     * @param count     行数增量（{@code <= 0} 时忽略）
     */
    default void recordRows(String operation, String status, long count) {
    }

    /**
     * 记录导入校验与熔断关键事件
     *
     * @param type 事件类型（jsr303 / convert_error / header_error / row_validator / circuit_broken）
     */
    default void recordValidationEvent(String type) {
    }

    /**
     * 记录安全防线拦截事件
     *
     * @param reason 拦截原因（ssrf / zip_bomb / size_limit / sheet_limit / encrypted / formula / owner_denied / path_traversal）
     */
    default void recordSecurityBlocked(String reason) {
    }

    /**
     * 记录异步导出任务生命周期跃迁事件
     *
     * @param backend 后端引擎（memory / redis）
     * @param outcome 状态事件（submitted / rejected / success / failed / cancelled / timeout）
     */
    default void recordAsyncTask(String backend, String outcome) {
    }

    /**
     * 静态工具门面与处理器访问当前受管指标记录器的轻量桥接持有者，
     * 由 {@code ExcelStaticFacadesLifecycle} 在容器关闭时对称复位
     */
    final class Holder {

        private static volatile ExcelMetricsRecorder active = NOOP;

        private Holder() {
        }

        public static ExcelMetricsRecorder get() {
            return active;
        }

        public static void set(ExcelMetricsRecorder recorder) {
            active = recorder != null ? recorder : NOOP;
        }

        public static void reset() {
            active = NOOP;
        }
    }
}
