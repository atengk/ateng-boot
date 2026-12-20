package io.github.atengk.boot.realtime.model;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.realtime.sse.SseStreamHelper;
import lombok.Getter;

import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 预序列化实时消息载体（Single-Serialization Read-Only Flyweight）
 * <p>
 * 面向高频组播/全员广播场景将同一逻辑消息的 Jackson 序列化开销从 {@code O(N 个会话)} 降至 {@code O(1)}，
 * 线程安全（基于 {@link ReentrantLock} 避免 JDK 21+ 虚拟线程 Carrier Pinning）地按通道懒缓存
 * WebSocket 完整 JSON 文本帧与 SSE {@code data} 字段字符串，并透传可丢弃标记以支持慢消费者背压降级。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
public final class PreparedRealtimeMessage {

    @Getter
    private final RealtimeMessage<?> sourceMessage;

    @Getter
    private final String id;

    @Getter
    private final String event;

    @Getter
    private final boolean droppable;

    private volatile String wsJson;
    private volatile String sseDataPayload;
    private final ReentrantLock serializeLock = new ReentrantLock();

    private PreparedRealtimeMessage(RealtimeMessage<?> sourceMessage,
                                    String id,
                                    String event,
                                    boolean droppable,
                                    String preSerializedWsJson,
                                    String preSerializedSseData) {
        this.sourceMessage = sourceMessage;
        this.id = id;
        this.event = event;
        this.droppable = droppable;
        this.wsJson = preSerializedWsJson;
        this.sseDataPayload = preSerializedSseData;
    }

    /**
     * 显式预序列化包装标准业务消息（立即完成 WS 完整帧序列化，SSE 载荷按需懒构建缓存）
     *
     * @param message 标准实时业务消息
     * @return 不可变语义的预序列化载体
     */
    public static PreparedRealtimeMessage prepare(RealtimeMessage<?> message) {
        Objects.requireNonNull(message, "message must not be null");
        String ws = JsonUtil.toJsonString(message);
        return new PreparedRealtimeMessage(
                message,
                message.getId(),
                message.getEvent(),
                message.isDroppableFlag(),
                ws,
                null
        );
    }

    /**
     * 显式预序列化包装标准业务消息（携带可丢弃标记）
     */
    public static PreparedRealtimeMessage prepare(RealtimeMessage<?> message, boolean droppable) {
        Objects.requireNonNull(message, "message must not be null");
        String ws = JsonUtil.toJsonString(message);
        return new PreparedRealtimeMessage(
                message,
                message.getId(),
                message.getEvent(),
                droppable,
                ws,
                null
        );
    }

    /**
     * 按通道按需单次预序列化包装（用于内部扇出派发：纯 WS 群仅触发 1 次 WS 序列化，混合群各至多 1 次）
     */
    public static PreparedRealtimeMessage lazy(RealtimeMessage<?> message) {
        Objects.requireNonNull(message, "message must not be null");
        return lazy(message, message.isDroppableFlag());
    }

    /**
     * 按通道按需单次预序列化包装（携带可丢弃标记）
     */
    public static PreparedRealtimeMessage lazy(RealtimeMessage<?> message, boolean droppable) {
        Objects.requireNonNull(message, "message must not be null");
        return new PreparedRealtimeMessage(
                message,
                message.getId(),
                message.getEvent(),
                droppable,
                null,
                null
        );
    }

    /**
     * 从已经外部序列化完毕的原始 JSON 文本构建预序列化载体（零 Jackson 解析/序列化开销）
     *
     * @param rawJson 原始 JSON 字符串
     * @return 预序列化载体
     */
    public static PreparedRealtimeMessage ofRawJson(String rawJson) {
        return ofRawJson(rawJson, false);
    }

    /**
     * 从原始 JSON 文本构建预序列化载体（支持标记可丢弃帧）
     */
    public static PreparedRealtimeMessage ofRawJson(String rawJson, boolean droppable) {
        Objects.requireNonNull(rawJson, "rawJson must not be null");
        return new PreparedRealtimeMessage(
                null,
                null,
                null,
                droppable,
                rawJson,
                rawJson
        );
    }

    /**
     * 获取 WebSocket 通道所需完整 JSON 文本帧（并发安全且至多计算 1 次）
     */
    public String getWsJson() {
        String cached = this.wsJson;
        if (cached != null) {
            return cached;
        }
        serializeLock.lock();
        try {
            if (this.wsJson == null) {
                this.wsJson = sourceMessage != null ? JsonUtil.toJsonString(sourceMessage) : "";
            }
            return this.wsJson;
        } finally {
            if (serializeLock.isHeldByCurrentThread()) {
                serializeLock.unlock();
            }
        }
    }

    /**
     * 获取 SSE 通道所需 data 载荷字符串（并发安全且至多计算 1 次）
     */
    public String getSseDataPayload() {
        String cached = this.sseDataPayload;
        if (cached != null) {
            return cached;
        }
        serializeLock.lock();
        try {
            if (this.sseDataPayload == null) {
                this.sseDataPayload = sourceMessage != null
                        ? SseStreamHelper.formatDataPayload(sourceMessage.getData())
                        : "";
            }
            return this.sseDataPayload;
        } finally {
            if (serializeLock.isHeldByCurrentThread()) {
                serializeLock.unlock();
            }
        }
    }
}
