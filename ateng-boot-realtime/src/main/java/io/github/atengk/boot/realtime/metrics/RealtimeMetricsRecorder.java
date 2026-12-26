package io.github.atengk.boot.realtime.metrics;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * 实时通信底座低基数可观测性指标记录器抽象契约
 * <p>
 * 隔离底层 Micrometer 依赖，默认通过 {@link #NOOP} 实现纯依赖注入与零全局静态状态污染，
 * 保障无 Actuator / Micrometer 依赖的轻量服务及多上下文并行测试场景零开销运行。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public interface RealtimeMetricsRecorder {

    /**
     * 缺省空操作记录器（未装配 Micrometer 或显式禁用指标时使用）
     */
    RealtimeMetricsRecorder NOOP = new RealtimeMetricsRecorder() {
    };

    /**
     * 绑定按通道区分的本节点活跃连接数 Gauge
     *
     * @param websocketCountSupplier WebSocket 活跃连接数提供者
     * @param sseCountSupplier       SSE 活跃连接数提供者
     */
    default void bindActiveConnections(Supplier<Number> websocketCountSupplier, Supplier<Number> sseCountSupplier) {
    }

    /**
     * 记录握手建连结果
     *
     * @param channel 通道类型（{@code websocket} / {@code sse}）
     * @param result  结果枚举（{@code success} / {@code rejected} / {@code error}）
     * @param reason  低基数原因枚举（{@code ok} / {@code unauthorized} / {@code forbidden} / {@code quota_exceeded} / {@code draining} / {@code origin_rejected} / {@code error}）
     */
    default void recordHandshake(String channel, String result, String reason) {
    }

    /**
     * 记录会话关闭与驱逐事件
     *
     * @param channel 通道类型（{@code websocket} / {@code sse}）
     * @param reason  关闭原因枚举（{@code normal} / {@code idle} / {@code rate_limit} / {@code kickout} / {@code evicted} / {@code shutdown} / {@code error}）
     */
    default void recordSessionClosed(String channel, String reason) {
    }

    /**
     * 记录上行消息与心跳接收计数
     *
     * @param channel 通道类型（{@code websocket} / {@code sse}）
     * @param type    上行帧类型（{@code action} / {@code subscribe} / {@code ping} / {@code binary} / {@code rejected}）
     */
    default void recordInboundMessage(String channel, String type) {
    }

    /**
     * 记录下行消息投递、背压丢弃与失败计数
     *
     * @param channel 通道类型（{@code websocket} / {@code sse}）
     * @param result  投递结果（{@code sent} / {@code dropped} / {@code failed}）
     */
    default void recordOutboundMessage(String channel, String result) {
    }

    /**
     * 记录 {@code @RealtimeAction} 调度执行耗时与结果
     *
     * @param result   执行结果（{@code success} / {@code business_error} / {@code validation_error} / {@code system_error}）
     * @param duration 执行耗时
     */
    default void recordActionDuration(String result, Duration duration) {
    }

    /**
     * 记录集群广播包发布、消费、背压丢弃与超限计数
     *
     * @param direction 方向（{@code publish} / {@code consume}）
     * @param type      广播类型编码（如 {@code user} / {@code group} / {@code kickout}）
     * @param result    结果（{@code ok} / {@code dropped} / {@code oversize} / {@code error}）
     */
    default void recordClusterPacket(String direction, String type, String result) {
    }

    /**
     * 记录离线消息存储与续传操作计数
     *
     * @param operation 操作类型（{@code save} / {@code pull} / {@code replay} / {@code restore} / {@code reject}）
     * @param result    结果（{@code ok} / {@code error}）
     */
    default void recordOfflineOperation(String operation, String result) {
    }

    /**
     * 记录一次性握手短票据签发、核销与撤销操作计数
     *
     * @param operation 操作类型（{@code issue} / {@code consume} / {@code revoke}）
     * @param result    结果（{@code ok} / {@code invalid} / {@code error}）
     */
    default void recordTicketOperation(String operation, String result) {
    }

    /**
     * 记录合流窗口冲刷与桶容量溢出计数
     *
     * @param mode   合流模式（{@code latest_only} / {@code micro_batch}）
     * @param result 结果（{@code flushed} / {@code evicted}）
     * @param count  本次统计增量（大于 0 生效）
     */
    default void recordCoalesceFlush(String mode, String result, long count) {
    }
}
