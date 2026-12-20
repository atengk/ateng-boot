package io.github.atengk.boot.realtime.enums;

/**
 * WebSocket 慢消费者发送缓冲区溢出治理策略枚举
 *
 * @author Ateng
 * @since 2026-12-09
 */
public enum BufferOverflowPolicy {

    /**
     * 严格关闭模式（默认，向下兼容）：超出缓冲区或写超时上限后立即关闭会话并抛出 {@code SessionLimitExceededException}
     */
    CLOSE,

    /**
     * 分级智能丢弃模式（慢消费者保护）：优先从队列头部驱逐已标记为 {@code droppable=true} 的可丢弃旧帧，
     * 完整保活关键业务消息并维持长连接不断开；仅当不可丢弃的关键帧自身仍击穿硬上限时才执行关闭防 OOM
     */
    DROP_OLDEST_DROPPABLE
}
