package io.github.atengk.boot.realtime.cluster;

import io.github.atengk.boot.realtime.enums.ClusterBroadcastType;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * 集群 Pub/Sub 远端报文分片有序异步派发器（Striped Cluster Dispatcher）
 * <p>
 * 将远端 Redis Pub/Sub 消费逻辑彻底移出 Redisson I/O 回调线程并卸载至 Core 受管执行器，
 * 通过 64 槽位按 {@code targetKey} 哈希的单槽 FIFO 串行队列保障同一用户/群组/租户的连续报文严格保序；
 * 单槽内置有界容量防风暴 OOM，满载时优先驱逐可丢弃报文（{@code droppable=true}）并记录低基数指标。
 * 全程使用 {@link ReentrantLock} 杜绝虚拟线程 Pinning。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Slf4j
final class StripedClusterPacketDispatcher {

    private static final int STRIPE_COUNT = 64;
    private static final int DEFAULT_MAX_QUEUE_PER_STRIPE = 256;

    private final Executor executor;
    private final RealtimeMetricsRecorder metricsRecorder;
    private final Stripe[] stripes;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    StripedClusterPacketDispatcher(Executor executor, RealtimeMetricsRecorder metricsRecorder) {
        this(executor, DEFAULT_MAX_QUEUE_PER_STRIPE, metricsRecorder);
    }

    StripedClusterPacketDispatcher(Executor executor, int maxQueuePerStripe, RealtimeMetricsRecorder metricsRecorder) {
        this.executor = executor;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RealtimeMetricsRecorder.NOOP;
        int bound = Math.max(16, maxQueuePerStripe);
        this.stripes = new Stripe[STRIPE_COUNT];
        for (int i = 0; i < STRIPE_COUNT; i++) {
            this.stripes[i] = new Stripe(bound);
        }
    }

    /**
     * 提交远端集群报文执行有序异步派发（未注入外部执行器时同步保底直通，兼容单测）
     */
    void dispatch(RealtimeClusterPacket packet, Consumer<RealtimeClusterPacket> deliveryAction) {
        Objects.requireNonNull(packet, "packet must not be null");
        Objects.requireNonNull(deliveryAction, "deliveryAction must not be null");
        if (closed.get()) {
            return;
        }
        if (executor == null) {
            deliveryAction.accept(packet);
            return;
        }

        int stripeIdx = selectStripeIndex(packet);
        Stripe stripe = stripes[stripeIdx];
        boolean droppable = Boolean.TRUE.equals(packet.getDroppable());
        String typeCode = packet.getBroadcastType() != null ? packet.getBroadcastType().getCode() : "unknown";
        boolean scheduleDrain = false;

        stripe.lock.lock();
        try {
            if (closed.get()) {
                return;
            }
            if (stripe.queue.size() >= stripe.maxSize) {
                if (droppable) {
                    metricsRecorder.recordClusterPacket("consume", typeCode, "dropped");
                    log.debug("[Realtime-Cluster] 远端消费槽位满载，丢弃新到可丢弃报文: stripe={}, type={}, target={}",
                            stripeIdx, typeCode, packet.getTargetKey());
                    return;
                }
                // 非可丢弃关键报文：优先驱逐队头首个可丢弃旧包腾出空间
                boolean evicted = false;
                Iterator<QueuedTask> it = stripe.queue.iterator();
                while (it.hasNext()) {
                    if (it.next().droppable()) {
                        it.remove();
                        evicted = true;
                        metricsRecorder.recordClusterPacket("consume", "droppable", "dropped");
                        break;
                    }
                }
                if (!evicted) {
                    // 全队列均为不可丢弃包：丢弃最旧一帧并告警，防止无界堆积引发 OOM
                    stripe.queue.pollFirst();
                    metricsRecorder.recordClusterPacket("consume", typeCode, "dropped");
                    log.warn("[Realtime-Cluster] 远端消费槽位持续饱和，逐出最旧关键报文防 OOM: stripe={}, type={}, target={}",
                            stripeIdx, typeCode, packet.getTargetKey());
                }
            }
            stripe.queue.addLast(new QueuedTask(packet, droppable, deliveryAction));
            if (!stripe.draining) {
                stripe.draining = true;
                scheduleDrain = true;
            }
        } finally {
            if (stripe.lock.isHeldByCurrentThread()) {
                stripe.lock.unlock();
            }
        }

        if (scheduleDrain) {
            try {
                executor.execute(() -> drainStripe(stripe));
            } catch (Throwable t) {
                if (t instanceof VirtualMachineError err) {
                    throw err;
                }
                log.warn("[Realtime-Cluster] 受管执行器拒绝异步派发任务，降级当前线程排空: error={}", t.getMessage());
                drainStripe(stripe);
            }
        }
    }

    void shutdown() {
        closed.set(true);
        for (Stripe stripe : stripes) {
            stripe.lock.lock();
            try {
                stripe.queue.clear();
            } finally {
                if (stripe.lock.isHeldByCurrentThread()) {
                    stripe.lock.unlock();
                }
            }
        }
    }

    private void drainStripe(Stripe stripe) {
        while (true) {
            QueuedTask task;
            stripe.lock.lock();
            try {
                if (closed.get() || stripe.queue.isEmpty()) {
                    stripe.draining = false;
                    return;
                }
                task = stripe.queue.pollFirst();
            } finally {
                if (stripe.lock.isHeldByCurrentThread()) {
                    stripe.lock.unlock();
                }
            }
            if (task != null) {
                try {
                    task.deliveryAction().accept(task.packet());
                } catch (Throwable t) {
                    if (t instanceof VirtualMachineError err) {
                        throw err;
                    }
                    log.error("[Realtime-Cluster] 分片异步消费远端报文异常: type={}, target={}, error={}",
                            task.packet().getBroadcastType(), task.packet().getTargetKey(), t.getMessage(), t);
                }
            }
        }
    }

    private static int selectStripeIndex(RealtimeClusterPacket packet) {
        ClusterBroadcastType type = packet.getBroadcastType();
        if (type == ClusterBroadcastType.ALL) {
            return 0;
        }
        String key = packet.getTargetKey();
        if (key == null || key.isEmpty()) {
            return 0;
        }
        return (key.hashCode() & Integer.MAX_VALUE) % STRIPE_COUNT;
    }

    private static final class Stripe {
        private final int maxSize;
        private final ReentrantLock lock = new ReentrantLock();
        private final Deque<QueuedTask> queue = new ArrayDeque<>();
        private boolean draining = false;

        private Stripe(int maxSize) {
            this.maxSize = maxSize;
        }
    }

    private record QueuedTask(RealtimeClusterPacket packet,
                              boolean droppable,
                              Consumer<RealtimeClusterPacket> deliveryAction) {
    }
}
