package io.github.atengk.boot.realtime.websocket;

import io.github.atengk.boot.realtime.enums.BufferOverflowPolicy;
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
 * 使用 {@link ReentrantLock} 替代原生 {@code synchronized} 以彻底杜绝 JDK 21+ 虚拟线程 Carrier Pinning，
 * 并在串行安全写出、杜绝 {@code TEXT_PARTIAL_WRITING} 崩溃的同时，提供慢消费者分级背压治理能力：
 * {@link BufferOverflowPolicy#CLOSE} 保持传统超限即断开语义；{@link BufferOverflowPolicy#DROP_OLDEST_DROPPABLE}
 * 从队列头部精准驱逐低优可丢弃旧帧（例如高频行情、实时进度）以保全关键指令与在线连接，
 * 仅在不可丢弃关键帧自身突破内存硬上限或持续写阻塞超时时熔断关闭连接。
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

    private final ReentrantLock queueLock = new ReentrantLock();
    private final ReentrantLock flushLock = new ReentrantLock();
    private final Deque<QueuedFrame> buffer = new ArrayDeque<>();
    private final AtomicInteger bufferSize = new AtomicInteger(0);
    private final AtomicBoolean limitExceeded = new AtomicBoolean(false);
    private final AtomicLong sendStartTime = new AtomicLong(0);
    private final AtomicLong droppedFramesCount = new AtomicLong(0);

    public AtengWebSocketSessionDecorator(WebSocketSession delegate,
                                          int sendTimeLimit,
                                          int bufferSizeLimit,
                                          BufferOverflowPolicy overflowPolicy) {
        super(delegate);
        this.sendTimeLimit = sendTimeLimit;
        this.bufferSizeLimit = bufferSizeLimit;
        this.overflowPolicy = overflowPolicy != null ? overflowPolicy : BufferOverflowPolicy.CLOSE;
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
     * @throws IOException 当底层物理写发生 I/O 异常时抛出
     */
    public void sendMessage(WebSocketMessage<?> message, boolean droppable) throws IOException {
        Objects.requireNonNull(message, "message must not be null");
        if (limitExceeded.get() || !isOpen()) {
            return;
        }
        int incomingSize = Math.max(0, message.getPayloadLength());
        boolean shouldTriggerLimitExceeded = false;

        queueLock.lock();
        try {
            if (limitExceeded.get() || !isOpen()) {
                return;
            }
            if (isSendTimeLimitExceeded()) {
                shouldTriggerLimitExceeded = true;
            } else if (bufferSizeLimit > 0 && bufferSize.get() + incomingSize > bufferSizeLimit) {
                if (overflowPolicy == BufferOverflowPolicy.DROP_OLDEST_DROPPABLE) {
                    Iterator<QueuedFrame> it = buffer.iterator();
                    while (it.hasNext() && bufferSize.get() + incomingSize > bufferSizeLimit) {
                        QueuedFrame candidate = it.next();
                        if (candidate.droppable()) {
                            it.remove();
                            bufferSize.addAndGet(-candidate.size());
                            droppedFramesCount.incrementAndGet();
                        }
                    }
                    if (bufferSize.get() + incomingSize > bufferSizeLimit) {
                        if (droppable) {
                            droppedFramesCount.incrementAndGet();
                            log.debug("[Realtime] 慢消费者缓冲紧张，丢弃新到可丢弃帧: sessionId={}, incomingBytes={}, bufferSize={}/{}",
                                    getId(), incomingSize, bufferSize.get(), bufferSizeLimit);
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
                bufferSize.addAndGet(incomingSize);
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
    public boolean isOpen() {
        return !limitExceeded.get() && super.isOpen();
    }

    /**
     * 获取当前装饰器积压字节数
     */
    public int getBufferSize() {
        return bufferSize.get();
    }

    /**
     * 获取因慢消费者背压累计丢弃的可丢弃帧总数
     */
    public long getDroppedFramesCount() {
        return droppedFramesCount.get();
    }

    private boolean isSendTimeLimitExceeded() {
        if (sendTimeLimit <= 0) {
            return false;
        }
        long start = sendStartTime.get();
        return start > 0 && (System.currentTimeMillis() - start) > sendTimeLimit;
    }

    private void drainBuffer() throws IOException {
        while (true) {
            if (!flushLock.tryLock()) {
                return;
            }
            boolean unlockRequired = true;
            try {
                while (true) {
                    if (limitExceeded.get() || !isOpen()) {
                        return;
                    }
                    QueuedFrame nextFrame;
                    queueLock.lock();
                    try {
                        nextFrame = buffer.pollFirst();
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
                    sendStartTime.set(System.currentTimeMillis());
                    try {
                        getDelegate().sendMessage(nextFrame.message());
                    } finally {
                        sendStartTime.set(0);
                        bufferSize.addAndGet(-nextFrame.size());
                    }
                }
            } finally {
                if (unlockRequired && flushLock.isHeldByCurrentThread()) {
                    flushLock.unlock();
                }
            }
        }
    }

    private void handleLimitExceeded() {
        if (limitExceeded.compareAndSet(false, true)) {
            queueLock.lock();
            try {
                buffer.clear();
                bufferSize.set(0);
            } finally {
                if (queueLock.isHeldByCurrentThread()) {
                    queueLock.unlock();
                }
            }
            try {
                getDelegate().close(CloseStatus.SESSION_NOT_RELIABLE);
            } catch (Throwable t) {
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
