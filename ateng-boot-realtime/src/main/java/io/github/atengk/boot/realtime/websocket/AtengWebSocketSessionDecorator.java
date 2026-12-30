package io.github.atengk.boot.realtime.websocket;

import io.github.atengk.boot.realtime.enums.BufferOverflowPolicy;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.SessionLimitExceededException;
import org.springframework.web.socket.handler.WebSocketSessionDecorator;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 模块原生并发安全 WebSocket 会话装饰器
 * <p>
 * 使用 {@link ReentrantLock} 替代原生 {@code synchronized} 彻底杜绝 JDK 21+ 虚拟线程 Carrier Pinning；
 * 通过分离 {@code queuedBytes}（队列内字节，受 {@code queueLock} 严格守恒保护）与 {@code inFlightBytes}（在途写出字节）
 * 保证缓冲字节数在并发熔断/关闭场景下永不出现负数或 {@code int} 溢出；
 * 覆写 {@link #close()} / {@link #close(CloseStatus)} 确定性清空积压队列，并对已关闭会话显式抛出 {@link IOException}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class AtengWebSocketSessionDecorator extends WebSocketSessionDecorator {

    private final int sendTimeLimit;
    private final int bufferSizeLimit;
    private final BufferOverflowPolicy overflowPolicy;
    private final RealtimeMetricsRecorder metricsRecorder;

    private final ReentrantLock queueLock = new ReentrantLock();
    private final ReentrantLock flushLock = new ReentrantLock();
    private final Deque<QueuedFrame> buffer = new ArrayDeque<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean limitExceeded = new AtomicBoolean(false);
    private final AtomicLong sendStartNanos = new AtomicLong(0L);
    private final AtomicInteger inFlightBytes = new AtomicInteger(0);
    private final AtomicLong droppedFramesCount = new AtomicLong(0L);
    private volatile long queuedBytes = 0L;

    public AtengWebSocketSessionDecorator(WebSocketSession delegate,
                                          int sendTimeLimit,
                                          int bufferSizeLimit,
                                          BufferOverflowPolicy overflowPolicy) {
        this(delegate, sendTimeLimit, bufferSizeLimit, overflowPolicy, RealtimeMetricsRecorder.NOOP);
    }

    public AtengWebSocketSessionDecorator(WebSocketSession delegate,
                                          int sendTimeLimit,
                                          int bufferSizeLimit,
                                          BufferOverflowPolicy overflowPolicy,
                                          RealtimeMetricsRecorder metricsRecorder) {
        super(delegate);
        this.sendTimeLimit = sendTimeLimit;
        this.bufferSizeLimit = bufferSizeLimit;
        this.overflowPolicy = overflowPolicy != null ? overflowPolicy : BufferOverflowPolicy.CLOSE;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
    }

    @Override
    public void sendMessage(WebSocketMessage<?> message) throws IOException {
        sendMessage(message, false);
    }

    /**
     * 携带可丢弃优先级的并发安全消息下发方法
     *
     * @param message   WebSocket 消息帧
     * @param droppable 是否允许在缓冲区积压时被优先丢弃
     * @throws IOException                   当底层物理写失败或会话已关闭时抛出
     * @throws SessionLimitExceededException 当缓冲区超限或写超时触发熔断时抛出
     */
    public void sendMessage(WebSocketMessage<?> message, boolean droppable) throws IOException {
        Objects.requireNonNull(message, "message must not be null");
        if (limitExceeded.get()) {
            throw new SessionLimitExceededException(
                    "Session limit already exceeded for session " + getId(),
                    CloseStatus.SESSION_NOT_RELIABLE
            );
        }
        if (closed.get() || !super.isOpen()) {
            throw new IOException("WebSocket session is closed: " + getId());
        }

        int incomingSize = Math.max(0, message.getPayloadLength());
        boolean shouldTriggerLimitExceeded = false;

        queueLock.lock();
        try {
            if (limitExceeded.get()) {
                throw new SessionLimitExceededException(
                        "Session limit already exceeded for session " + getId(),
                        CloseStatus.SESSION_NOT_RELIABLE
                );
            }
            if (closed.get() || !super.isOpen()) {
                throw new IOException("WebSocket session is closed: " + getId());
            }
            if (isSendTimeLimitExceeded()) {
                shouldTriggerLimitExceeded = true;
            } else if (bufferSizeLimit > 0 && (totalBufferedBytesLocked() + incomingSize) > (long) bufferSizeLimit) {
                if (overflowPolicy == BufferOverflowPolicy.DROP_OLDEST_DROPPABLE) {
                    Iterator<QueuedFrame> it = buffer.iterator();
                    while (it.hasNext() && (totalBufferedBytesLocked() + incomingSize) > (long) bufferSizeLimit) {
                        QueuedFrame candidate = it.next();
                        if (candidate.droppable()) {
                            it.remove();
                            queuedBytes = Math.max(0L, queuedBytes - candidate.size());
                            droppedFramesCount.incrementAndGet();
                            metricsRecorder.recordOutboundMessage("websocket", "dropped");
                        }
                    }
                    if ((totalBufferedBytesLocked() + incomingSize) > (long) bufferSizeLimit) {
                        if (droppable) {
                            droppedFramesCount.incrementAndGet();
                            metricsRecorder.recordOutboundMessage("websocket", "dropped");
                            log.debug("[Realtime] 慢消费者缓冲紧张，丢弃新到可丢弃帧: sessionId={}, incomingBytes={}, bufferSize={}/{}",
                                    getId(), incomingSize, totalBufferedBytesLocked(), bufferSizeLimit);
                            return;
                        }
                        shouldTriggerLimitExceeded = true;
                    }
                } else {
                    shouldTriggerLimitExceeded = true;
                }
            }
            if (!shouldTriggerLimitExceeded) {
                buffer.addLast(new QueuedFrame(message, droppable, incomingSize));
                queuedBytes += incomingSize;
            }
        } finally {
            if (queueLock.isHeldByCurrentThread()) {
                queueLock.unlock();
            }
        }

        if (shouldTriggerLimitExceeded) {
            handleLimitExceeded();
            return;
        }

        drainBuffer();
    }

    @Override
    public void close() throws IOException {
        close(CloseStatus.NORMAL);
    }

    @Override
    public void close(CloseStatus status) throws IOException {
        closed.set(true);
        clearQueuedBuffer();
        super.close(status != null ? status : CloseStatus.NORMAL);
    }

    @Override
    public boolean isOpen() {
        return !closed.get() && !limitExceeded.get() && super.isOpen();
    }

    /**
     * 获取当前装饰器积压字节数（队列待发字节 + 在途写出字节，严格非负守恒）
     */
    public int getBufferSize() {
        long total = Math.max(0L, queuedBytes) + Math.max(0, inFlightBytes.get());
        return (int) Math.min(Integer.MAX_VALUE, total);
    }

    /**
     * 获取因慢消费者背压累计丢弃的可丢弃帧总数
     */
    public long getDroppedFramesCount() {
        return droppedFramesCount.get();
    }

    private long totalBufferedBytesLocked() {
        return Math.max(0L, queuedBytes) + Math.max(0, inFlightBytes.get());
    }

    private boolean isSendTimeLimitExceeded() {
        if (sendTimeLimit <= 0) {
            return false;
        }
        long startNanos = sendStartNanos.get();
        return startNanos > 0L && (System.nanoTime() - startNanos) > (long) sendTimeLimit * 1_000_000L;
    }

    private void drainBuffer() throws IOException {
        while (true) {
            if (!flushLock.tryLock()) {
                return;
            }
            boolean unlockRequired = true;
            try {
                while (true) {
                    if (closed.get() || limitExceeded.get() || !super.isOpen()) {
                        clearQueuedBuffer();
                        return;
                    }
                    QueuedFrame nextFrame;
                    queueLock.lock();
                    try {
                        nextFrame = buffer.pollFirst();
                        if (nextFrame != null) {
                            queuedBytes = Math.max(0L, queuedBytes - nextFrame.size());
                            inFlightBytes.set(nextFrame.size());
                        }
                    } finally {
                        if (queueLock.isHeldByCurrentThread()) {
                            queueLock.unlock();
                        }
                    }
                    if (nextFrame == null) {
                        // 在释放写锁后复查入队状态，避免生产者与消费者交错导致尾部消息漏发
                        flushLock.unlock();
                        unlockRequired = false;
                        queueLock.lock();
                        try {
                            if (buffer.isEmpty()) {
                                return;
                            }
                        } finally {
                            if (queueLock.isHeldByCurrentThread()) {
                                queueLock.unlock();
                            }
                        }
                        break;
                    }
                    long start = System.nanoTime();
                    sendStartNanos.set(start);
                    try {
                        getDelegate().sendMessage(nextFrame.message());
                    } finally {
                        long elapsedNanos = System.nanoTime() - start;
                        sendStartNanos.set(0L);
                        inFlightBytes.set(0);
                        if (sendTimeLimit > 0 && elapsedNanos > (long) sendTimeLimit * 1_000_000L && !limitExceeded.get()) {
                            log.warn("[Realtime] 单次物理写耗时超过 sendTimeLimit ({}ms > {}ms)，触发慢消费者熔断: sessionId={}",
                                    elapsedNanos / 1_000_000L, sendTimeLimit, getId());
                            handleLimitExceeded();
                        }
                    }
                }
            } finally {
                if (unlockRequired && flushLock.isHeldByCurrentThread()) {
                    flushLock.unlock();
                }
            }
        }
    }

    private void clearQueuedBuffer() {
        queueLock.lock();
        try {
            buffer.clear();
            queuedBytes = 0L;
        } finally {
            if (queueLock.isHeldByCurrentThread()) {
                queueLock.unlock();
            }
        }
    }

    private void handleLimitExceeded() {
        if (limitExceeded.compareAndSet(false, true)) {
            closed.set(true);
            clearQueuedBuffer();
            try {
                getDelegate().close(CloseStatus.SESSION_NOT_RELIABLE);
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.debug("[Realtime] 缓冲上限关闭慢消费者会话异常: sessionId={}, error={}", getId(), t.getMessage());
            }
        }
        throw new SessionLimitExceededException(
                "Send buffer size limit or send time limit exceeded for session " + getId(),
                CloseStatus.SESSION_NOT_RELIABLE
        );
    }

    private record QueuedFrame(WebSocketMessage<?> message, boolean droppable, int size) {
    }
}
