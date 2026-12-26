package io.github.atengk.boot.realtime.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * 基于 Micrometer 的实时通信低基数可观测性指标实现
 * <p>
 * 严格约束 10 项黄金指标的所有标签为受控低基数枚举值（严禁将 {@code userId}、{@code sessionId}、
 * {@code groupId}、{@code clientId} 或动态路径注入标签），防止监控时序库基数爆炸。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class RealtimeMetrics implements RealtimeMetricsRecorder {

    public static final String ACTIVE_CONNECTIONS_METRIC = "ateng.realtime.connections.active";
    public static final String HANDSHAKES_TOTAL_METRIC = "ateng.realtime.handshakes.total";
    public static final String SESSIONS_CLOSED_TOTAL_METRIC = "ateng.realtime.sessions.closed.total";
    public static final String MESSAGES_INBOUND_TOTAL_METRIC = "ateng.realtime.messages.inbound.total";
    public static final String MESSAGES_OUTBOUND_TOTAL_METRIC = "ateng.realtime.messages.outbound.total";
    public static final String ACTIONS_DURATION_METRIC = "ateng.realtime.actions.duration";
    public static final String CLUSTER_PACKETS_TOTAL_METRIC = "ateng.realtime.cluster.packets.total";
    public static final String OFFLINE_OPERATIONS_TOTAL_METRIC = "ateng.realtime.offline.operations.total";
    public static final String TICKETS_OPERATIONS_TOTAL_METRIC = "ateng.realtime.tickets.operations.total";
    public static final String COALESCE_FLUSHES_TOTAL_METRIC = "ateng.realtime.coalesce.flushes.total";

    public static final String TAG_CHANNEL = "channel";
    public static final String TAG_RESULT = "result";
    public static final String TAG_REASON = "reason";
    public static final String TAG_TYPE = "type";
    public static final String TAG_DIRECTION = "direction";
    public static final String TAG_OPERATION = "operation";
    public static final String TAG_MODE = "mode";

    private final MeterRegistry meterRegistry;
    private final AtomicBoolean activeGaugesBound = new AtomicBoolean(false);

    public RealtimeMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry 不能为空");
    }

    @Override
    public void bindActiveConnections(Supplier<Number> websocketCountSupplier, Supplier<Number> sseCountSupplier) {
        if (!activeGaugesBound.compareAndSet(false, true)) {
            return;
        }
        if (websocketCountSupplier != null) {
            Gauge.builder(ACTIVE_CONNECTIONS_METRIC, websocketCountSupplier)
                    .description("当前节点实时通信活跃长连接数")
                    .tag(TAG_CHANNEL, "websocket")
                    .register(meterRegistry);
        }
        if (sseCountSupplier != null) {
            Gauge.builder(ACTIVE_CONNECTIONS_METRIC, sseCountSupplier)
                    .description("当前节点实时通信活跃长连接数")
                    .tag(TAG_CHANNEL, "sse")
                    .register(meterRegistry);
        }
    }

    @Override
    public void recordHandshake(String channel, String result, String reason) {
        Counter.builder(HANDSHAKES_TOTAL_METRIC)
                .description("实时通信握手建连计数")
                .tags(
                        TAG_CHANNEL, normalizeChannel(channel),
                        TAG_RESULT, normalizeTag(result, "unknown"),
                        TAG_REASON, normalizeTag(reason, "unknown")
                )
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordSessionClosed(String channel, String reason) {
        Counter.builder(SESSIONS_CLOSED_TOTAL_METRIC)
                .description("实时通信会话关闭与驱逐计数")
                .tags(
                        TAG_CHANNEL, normalizeChannel(channel),
                        TAG_REASON, normalizeTag(reason, "unknown")
                )
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordInboundMessage(String channel, String type) {
        Counter.builder(MESSAGES_INBOUND_TOTAL_METRIC)
                .description("实时通信上行消息与心跳接收计数")
                .tags(
                        TAG_CHANNEL, normalizeChannel(channel),
                        TAG_TYPE, normalizeTag(type, "unknown")
                )
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordOutboundMessage(String channel, String result) {
        Counter.builder(MESSAGES_OUTBOUND_TOTAL_METRIC)
                .description("实时通信下行消息投递、背压丢弃与失败计数")
                .tags(
                        TAG_CHANNEL, normalizeChannel(channel),
                        TAG_RESULT, normalizeTag(result, "unknown")
                )
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordActionDuration(String result, Duration duration) {
        Duration effective = (duration != null && !duration.isNegative()) ? duration : Duration.ZERO;
        Timer.builder(ACTIONS_DURATION_METRIC)
                .description("@RealtimeAction 上行动作调度执行耗时")
                .tag(TAG_RESULT, normalizeTag(result, "unknown"))
                .register(meterRegistry)
                .record(effective);
    }

    @Override
    public void recordClusterPacket(String direction, String type, String result) {
        Counter.builder(CLUSTER_PACKETS_TOTAL_METRIC)
                .description("实时集群广播报文发布与消费计数")
                .tags(
                        TAG_DIRECTION, normalizeTag(direction, "unknown"),
                        TAG_TYPE, normalizeTag(type, "unknown"),
                        TAG_RESULT, normalizeTag(result, "unknown")
                )
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordOfflineOperation(String operation, String result) {
        Counter.builder(OFFLINE_OPERATIONS_TOTAL_METRIC)
                .description("离线消息写入、拉取、重放与回存操作计数")
                .tags(
                        TAG_OPERATION, normalizeTag(operation, "unknown"),
                        TAG_RESULT, normalizeTag(result, "unknown")
                )
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordTicketOperation(String operation, String result) {
        Counter.builder(TICKETS_OPERATIONS_TOTAL_METRIC)
                .description("一次性握手短票据签发、核销与撤销操作计数")
                .tags(
                        TAG_OPERATION, normalizeTag(operation, "unknown"),
                        TAG_RESULT, normalizeTag(result, "unknown")
                )
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordCoalesceFlush(String mode, String result, long count) {
        if (count <= 0L) {
            return;
        }
        Counter.builder(COALESCE_FLUSHES_TOTAL_METRIC)
                .description("高频群组合流窗口冲刷与溢出驱逐计数")
                .tags(
                        TAG_MODE, normalizeTag(mode, "unknown"),
                        TAG_RESULT, normalizeTag(result, "unknown")
                )
                .register(meterRegistry)
                .increment(count);
    }

    private static String normalizeChannel(String channel) {
        if (channel == null || channel.isBlank()) {
            return "unknown";
        }
        String lower = channel.trim().toLowerCase(Locale.ROOT);
        if ("websocket".equals(lower) || "sse".equals(lower)) {
            return lower;
        }
        return "unknown";
    }

    private static String normalizeTag(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.length() > 32) {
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
