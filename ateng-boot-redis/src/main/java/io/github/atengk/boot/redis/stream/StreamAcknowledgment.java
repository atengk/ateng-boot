package io.github.atengk.boot.redis.stream;

import org.springframework.data.redis.connection.stream.RecordId;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Redis Stream 消费手动确认（XACK）幂等句柄
 * <p>
 * 配合 {@code @RedisStreamListener(autoAck = false)} 注入监听器方法形参，
 * 由业务在事务提交或关键落库完成后显式调用 {@link #acknowledge()} 确认应答；
 * 内置原子幂等防重保护，若单次确认底层异常会自动复位状态以允许安全重试。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public final class StreamAcknowledgment {

    private final RedisStreamTemplate streamTemplate;
    private final String stream;
    private final String group;
    private final RecordId recordId;
    private final AtomicBoolean acknowledged = new AtomicBoolean(false);

    public StreamAcknowledgment(RedisStreamTemplate streamTemplate,
                                String stream,
                                String group,
                                RecordId recordId) {
        this.streamTemplate = Objects.requireNonNull(streamTemplate, "streamTemplate must not be null");
        this.stream = Objects.requireNonNull(stream, "stream must not be null");
        this.group = Objects.requireNonNull(group, "group must not be null");
        this.recordId = Objects.requireNonNull(recordId, "recordId must not be null");
    }

    /**
     * 幂等执行单次 XACK 确认应答；重复调用直接忽略
     */
    public void acknowledge() {
        if (acknowledged.compareAndSet(false, true)) {
            try {
                streamTemplate.acknowledge(stream, group, recordId);
            } catch (RuntimeException ex) {
                acknowledged.set(false);
                throw ex;
            }
        }
    }

    /**
     * 查询当前消息是否已完成确认
     *
     * @return true 表示已成功确认
     */
    public boolean isAcknowledged() {
        return acknowledged.get();
    }

    public String getStream() {
        return stream;
    }

    public String getGroup() {
        return group;
    }

    public RecordId getRecordId() {
        return recordId;
    }
}
