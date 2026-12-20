package io.github.atengk.boot.realtime.template;

import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import io.github.atengk.boot.realtime.enums.CoalesceMode;
import io.github.atengk.boot.realtime.model.RealtimeMessage;
import io.github.atengk.boot.realtime.properties.RealtimeProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.TaskScheduler;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;

/**
 * 有界高频群组推流窗口合流与微批合并器
 * <p>
 * 面向行情/大屏/高频传感器场景，按 {@code (groupId, coalesceKey, mode)} 在内存有界桶中聚合高频推送：
 * <ul>
 *     <li>{@link CoalesceMode#LATEST_ONLY}：同一时间窗口内执行 LWW（Last-Write-Wins）覆盖，仅推送最后一帧；</li>
 *     <li>{@link CoalesceMode#MICRO_BATCH}：收集同一窗口内的负载列表，达到 {@code maxBatchSize} 提前或到期合并为单帧 {@code List&lt;Object&gt;} 下发。</li>
 * </ul>
 * 内部全程使用 {@link ReentrantLock} 杜绝虚拟线程 Carrier Pinning，
 * 优先复用容器现有 {@link TaskScheduler}（缺省启用受控单线程 {@link NamedThreadFactory} 生命周期管理），
 * 强制以 {@code maxPendingKeys} 执行最旧键驱逐防 OOM 并在停机前同步冲刷挂起数据。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class RealtimeCoalescer implements SmartLifecycle {

    private final RealtimeProperties properties;
    private final ObjectProvider<RealtimeTemplate> templateProvider;
    private final BiConsumer<String, RealtimeMessage<?>> explicitSender;
    private final ObjectProvider<TaskScheduler> schedulerProvider;
    private final TaskScheduler explicitScheduler;

    private final ReentrantLock lock = new ReentrantLock();
    private final LinkedHashMap<BucketKey, CoalesceBucket> buckets = new LinkedHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile ScheduledFuture<?> externalScheduledFuture;
    private volatile ScheduledThreadPoolExecutor ownedExecutor;

    public RealtimeCoalescer(RealtimeProperties properties,
                             ObjectProvider<RealtimeTemplate> templateProvider,
                             ObjectProvider<TaskScheduler> schedulerProvider) {
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.templateProvider = templateProvider;
        this.explicitSender = null;
        this.schedulerProvider = schedulerProvider;
        this.explicitScheduler = null;
    }

    public RealtimeCoalescer(RealtimeProperties properties,
                             BiConsumer<String, RealtimeMessage<?>> groupSender,
                             TaskScheduler explicitScheduler) {
        this.properties = properties != null ? properties : new RealtimeProperties();
        this.templateProvider = null;
        this.explicitSender = Objects.requireNonNull(groupSender, "groupSender must not be null");
        this.schedulerProvider = null;
        this.explicitScheduler = explicitScheduler;
    }

    /**
     * 提交待合流消息至目标群组桶
     *
     * @param groupId     目标群组标识
     * @param coalesceKey 同群组内合流键（为空时回退消息 event）
     * @param message     待推流消息
     * @param mode        合流策略
     */
    public void submit(String groupId,
                       String coalesceKey,
                       RealtimeMessage<?> message,
                       CoalesceMode mode) {
        if (groupId == null || groupId.isBlank() || message == null || mode == null) {
            return;
        }
        String normalizedGroup = groupId.trim();
        String normalizedKey = (coalesceKey != null && !coalesceKey.isBlank())
                ? coalesceKey.trim()
                : (message.getEvent() != null && !message.getEvent().isBlank() ? message.getEvent().trim() : "default");

        RealtimeProperties.CoalesceProperties cfg = resolveCoalesceProperties();
        int maxPendingKeys = Math.max(1, cfg.getMaxPendingKeys());
        int maxBatchSize = Math.max(1, cfg.getMaxBatchSize());

        BucketKey bucketKey = new BucketKey(normalizedGroup, normalizedKey, mode);
        CoalesceBucket earlyFlushBucket = null;

        lock.lock();
        try {
            CoalesceBucket bucket = buckets.get(bucketKey);
            if (bucket == null) {
                while (buckets.size() >= maxPendingKeys) {
                    Iterator<Map.Entry<BucketKey, CoalesceBucket>> it = buckets.entrySet().iterator();
                    if (!it.hasNext()) {
                        break;
                    }
                    Map.Entry<BucketKey, CoalesceBucket> eldest = it.next();
                    it.remove();
                    log.warn("[Realtime] 合流队列已达上限 maxPendingKeys={}，强制逐出最旧待合流键: groupId={}, coalesceKey={}, mode={}",
                            maxPendingKeys, eldest.getKey().groupId(), eldest.getKey().coalesceKey(), eldest.getKey().mode());
                }
                bucket = new CoalesceBucket(normalizedGroup, mode);
                buckets.put(bucketKey, bucket);
            }
            bucket.append(message);
            if (mode == CoalesceMode.MICRO_BATCH && bucket.batchSize() >= maxBatchSize) {
                buckets.remove(bucketKey);
                earlyFlushBucket = bucket;
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }

        if (earlyFlushBucket != null) {
            emitBucket(earlyFlushBucket);
        }
    }

    /**
     * 立即同步排空并发射当前所有挂起的合流桶
     *
     * @return 本次实际冲刷发射的桶数量
     */
    public int flushAll() {
        List<CoalesceBucket> snapshot;
        lock.lock();
        try {
            if (buckets.isEmpty()) {
                return 0;
            }
            snapshot = new ArrayList<>(buckets.values());
            buckets.clear();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
        int emittedCount = 0;
        for (CoalesceBucket bucket : snapshot) {
            emitBucket(bucket);
            emittedCount++;
        }
        return emittedCount;
    }

    /**
     * 获取当前尚待冲刷的合流键数量（可观测度量）
     */
    public int getPendingKeyCount() {
        lock.lock();
        try {
            return buckets.size();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        RealtimeProperties.CoalesceProperties cfg = resolveCoalesceProperties();
        Duration rawWindow = cfg.getWindow();
        long windowMillis = (rawWindow != null && !rawWindow.isZero() && !rawWindow.isNegative())
                ? Math.max(10L, rawWindow.toMillis())
                : 100L;
        Duration effectiveWindow = Duration.ofMillis(windowMillis);

        TaskScheduler scheduler = resolveExternalScheduler();
        if (scheduler != null) {
            this.externalScheduledFuture = scheduler.scheduleAtFixedRate(this::flushAllSafely, effectiveWindow);
            log.info("[Realtime] 有界推流合流器已启动（复用 Spring TaskScheduler）: window={}ms, maxBatchSize={}, maxPendingKeys={}",
                    windowMillis, cfg.getMaxBatchSize(), cfg.getMaxPendingKeys());
            return;
        }

        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(
                1,
                new NamedThreadFactory("realtime-coalescer-", true)
        );
        executor.setRemoveOnCancelPolicy(true);
        this.ownedExecutor = executor;
        this.ownedExecutor.scheduleAtFixedRate(
                this::flushAllSafely,
                windowMillis,
                windowMillis,
                TimeUnit.MILLISECONDS
        );
        log.info("[Realtime] 有界推流合流器已启动（受管单线程调度器）: window={}ms, maxBatchSize={}, maxPendingKeys={}",
                windowMillis, cfg.getMaxBatchSize(), cfg.getMaxPendingKeys());
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        ScheduledFuture<?> future = this.externalScheduledFuture;
        this.externalScheduledFuture = null;
        if (future != null) {
            future.cancel(false);
        }
        ScheduledThreadPoolExecutor executor = this.ownedExecutor;
        this.ownedExecutor = null;
        if (executor != null) {
            executor.shutdownNow();
        }
        flushAllSafely();
        log.info("[Realtime] 有界推流合流器已安全停止并排空残留桶");
    }

    @Override
    public void stop(Runnable callback) {
        stop();
        if (callback != null) {
            callback.run();
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 500;
    }

    private void flushAllSafely() {
        try {
            flushAll();
        } catch (Throwable t) {
            log.warn("[Realtime] 合流定时冲刷任务执行异常: error={}", t.getMessage(), t);
        }
    }

    private void emitBucket(CoalesceBucket bucket) {
        if (bucket == null || bucket.latestMessage == null) {
            return;
        }
        RealtimeMessage<?> outMsg;
        if (bucket.mode == CoalesceMode.LATEST_ONLY) {
            outMsg = bucket.latestMessage;
        } else {
            RealtimeMessage<?> base = bucket.latestMessage;
            RealtimeMessage<List<Object>> merged = RealtimeMessage.of(
                    base.getEvent(),
                    List.copyOf(bucket.batchData)
            );
            merged.setTenantId(base.getTenantId());
            merged.setTraceId(base.getTraceId());
            if (base.getTimestamp() != null) {
                merged.setTimestamp(base.getTimestamp());
            }
            outMsg = merged;
        }
        try {
            if (explicitSender != null) {
                explicitSender.accept(bucket.groupId, outMsg);
                return;
            }
            RealtimeTemplate template = templateProvider != null ? templateProvider.getIfAvailable() : null;
            if (template != null) {
                template.sendToGroup(bucket.groupId, outMsg);
            }
        } catch (Throwable t) {
            log.warn("[Realtime] 合流消息发送群组失败: groupId={}, mode={}, error={}",
                    bucket.groupId, bucket.mode, t.getMessage());
        }
    }

    private TaskScheduler resolveExternalScheduler() {
        if (explicitScheduler != null) {
            return explicitScheduler;
        }
        if (schedulerProvider != null) {
            return schedulerProvider.orderedStream().findFirst().orElse(null);
        }
        return null;
    }

    private RealtimeProperties.CoalesceProperties resolveCoalesceProperties() {
        return properties.getCoalesce() != null
                ? properties.getCoalesce()
                : new RealtimeProperties.CoalesceProperties();
    }

    private record BucketKey(String groupId, String coalesceKey, CoalesceMode mode) {
    }

    private static final class CoalesceBucket {
        private final String groupId;
        private final CoalesceMode mode;
        private final List<Object> batchData;
        private RealtimeMessage<?> latestMessage;

        private CoalesceBucket(String groupId, CoalesceMode mode) {
            this.groupId = groupId;
            this.mode = mode;
            this.batchData = (mode == CoalesceMode.MICRO_BATCH) ? new ArrayList<>() : null;
        }

        private void append(RealtimeMessage<?> message) {
            this.latestMessage = message;
            if (this.batchData != null) {
                this.batchData.add(message.getData());
            }
        }

        private int batchSize() {
            return this.batchData != null ? this.batchData.size() : 0;
        }
    }
}
