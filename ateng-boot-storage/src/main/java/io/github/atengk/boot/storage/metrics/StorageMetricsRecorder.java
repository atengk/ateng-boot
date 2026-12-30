package io.github.atengk.boot.storage.metrics;

import java.time.Duration;

/**
 * 存储基础设施低基数可观测性指标记录器抽象契约
 * <p>
 * 隔离底层 Micrometer 依赖，默认通过 {@link #NOOP} 实现纯依赖注入与零全局静态状态污染，
 * 保障无 Actuator / Micrometer 依赖的轻量服务及多 Spring 上下文并行测试场景零开销运行。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public interface StorageMetricsRecorder {

    /**
     * 缺省空操作记录器（未装配 Micrometer 或显式禁用指标时使用）
     */
    StorageMetricsRecorder NOOP = new StorageMetricsRecorder() {
    };

    /**
     * 记录一次存储核心操作耗时与执行结果
     *
     * @param operation 标准化操作枚举（如 {@code upload} / {@code download} / {@code delete} / {@code copy} / {@code move} / {@code list} / {@code chunk_complete} / {@code presign}）
     * @param driver    驱动类型枚举（{@code local} / {@code s3} / {@code custom}）
     * @param outcome   执行结果枚举（{@code success} / {@code error}）
     * @param duration  操作执行耗时
     */
    default void recordOperation(String operation, String driver, String outcome, Duration duration) {
    }

    /**
     * 记录上传或下载累计传输字节数
     *
     * @param direction 传输方向枚举（{@code upload} / {@code download}）
     * @param driver    驱动类型枚举（{@code local} / {@code s3} / {@code custom}）
     * @param bytes     传输字节数（小于等于 0 时忽略）
     */
    default void recordBytes(String direction, String driver, long bytes) {
    }

    /**
     * 记录安全防线拦截次数（扩展名、魔数伪装、恶意 SVG、体积超限、路径穿越、签名校验失败等）
     *
     * @param reason 受控低基数拦截原因枚举（如 {@code extension} / {@code magic} / {@code active_svg} / {@code size_exceeded} / {@code path_traversal} / {@code signature} / {@code hash_mismatch}）
     */
    default void recordSecurityBlocked(String reason) {
    }

    /**
     * 记录后台清理任务（孤儿分片清理、前缀生命周期过期清理）回收的对象或会话数量
     *
     * @param kind    清理类型枚举（{@code chunk} / {@code lifecycle}）
     * @param outcome 清理结果枚举（{@code deleted} / {@code failed}）
     * @param count   本次统计增量（小于等于 0 时忽略）
     */
    default void recordCleanup(String kind, String outcome, long count) {
    }
}
