package io.github.atengk.boot.core.concurrent;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 高性能单机内存滑动窗口计数器
 * 基于单调时钟（{@link System#nanoTime()}）、环形不可变桶切换（{@link AtomicReference}）与 {@link LongAdder} 实现，
 * 免疫 NTP 墙上时钟跳变、无旧槽跨周期污染竞态，支持进程内精准平滑限流、防刷与告警去重
 *
 * @author Ateng
 * @since 2026-10-26
 */
public class SlidingWindowCounter {

    private static final long MAX_SAFE_WINDOW_NANOS = Long.MAX_VALUE / 4L;

    private final Duration windowDuration;
    private final long windowNanos;
    private final int sliceCount;
    private final long sliceNanos;
    private final long baseNanos;
    private final Slice[] slices;
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * 构造默认滑动窗口计数器（默认窗口 1 秒，切分为 10 个切片，每个切片 100 毫秒）
     */
    public SlidingWindowCounter() {
        this(Duration.ofSeconds(1), 10);
    }

    /**
     * 自定义窗口时长与切片数量构造滑动窗口计数器
     *
     * @param windowDuration 窗口总时长（必须大于 0）
     * @param sliceCount     切片数量（必须大于 0）
     * @throws IllegalArgumentException 当参数非法时抛出
     */
    public SlidingWindowCounter(Duration windowDuration, int sliceCount) {
        Objects.requireNonNull(windowDuration, "windowDuration 不能为空");
        if (windowDuration.isNegative() || windowDuration.isZero()) {
            throw new IllegalArgumentException("windowDuration 必须大于 0");
        }
        if (sliceCount <= 0) {
            throw new IllegalArgumentException("sliceCount 必须大于 0");
        }

        long rawNanos;
        try {
            rawNanos = windowDuration.toNanos();
        } catch (ArithmeticException ex) {
            rawNanos = MAX_SAFE_WINDOW_NANOS;
        }
        long clampedNanos = Math.min(rawNanos, MAX_SAFE_WINDOW_NANOS);
        // 向上取整计算切片宽度，保证 sliceCount 个环形槽完整覆盖 windowNanos，杜绝高切片丢计数
        long computedSliceNanos = Math.max(1L, (clampedNanos + sliceCount - 1L) / sliceCount);

        this.windowDuration = windowDuration;
        this.sliceCount = sliceCount;
        this.sliceNanos = computedSliceNanos;
        this.windowNanos = clampedNanos;
        this.baseNanos = System.nanoTime();

        this.slices = new Slice[sliceCount];
        for (int i = 0; i < sliceCount; i++) {
            this.slices[i] = new Slice();
        }
    }

    /**
     * 窗口计数器自增 1 并返回当前窗口有效累计总数
     *
     * @return 当前滑动窗口内的新计数值
     */
    public long incrementAndGet() {
        return incrementAndGet(1);
    }

    /**
     * 窗口计数器原子递增指定增量并返回当前窗口有效累计总数
     *
     * @param delta 增加的计数值（必须大于 0）
     * @return 当前滑动窗口内的新计数值
     * @throws IllegalArgumentException 当 delta <= 0 时抛出
     */
    public long incrementAndGet(long delta) {
        if (delta <= 0) {
            throw new IllegalArgumentException("delta 必须大于 0");
        }
        lock.lock();
        try {
            long elapsed = elapsedNanos();
            addToSlice(elapsed, delta);
            return getCount(elapsed);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 尝试获取许可（限流门面）
     * 当窗口内当前计数值加上 1 未超过阈值时允许放行并原子增加计数
     *
     * @param threshold 限流阈值
     * @return 若未超限则返回 true，否则返回 false
     */
    public boolean tryAcquire(long threshold) {
        return tryAcquire(1, threshold);
    }

    /**
     * 尝试获取指定数量许可（限流门面，内置长整型防溢出判断）
     *
     * @param delta     请求的许可数（必须大于 0）
     * @param threshold 限流阈值
     * @return 若未超限则返回 true，否则返回 false
     * @throws IllegalArgumentException 当 delta <= 0 时抛出
     */
    public boolean tryAcquire(long delta, long threshold) {
        if (delta <= 0) {
            throw new IllegalArgumentException("delta 必须大于 0");
        }
        if (threshold < delta) {
            return false;
        }
        lock.lock();
        try {
            long elapsed = elapsedNanos();
            long currentCount = getCount(elapsed);
            if (currentCount <= threshold - delta) {
                addToSlice(elapsed, delta);
                return true;
            }
            return false;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 获取当前滑动窗口内的有效累计总数
     *
     * @return 当前窗口有效计数
     */
    public long getCount() {
        return getCount(elapsedNanos());
    }

    /**
     * 获取在给定阈值下当前窗口的剩余可用配额
     *
     * @param threshold 限流阈值
     * @return 剩余可用配额（最小为 0）
     */
    public long getRemaining(long threshold) {
        if (threshold <= 0L) {
            return 0L;
        }
        long current = getCount();
        return Math.max(0L, threshold - current);
    }

    /**
     * 获取配置的窗口时长
     *
     * @return 窗口时长 Duration
     */
    public Duration getWindowDuration() {
        return windowDuration;
    }

    /**
     * 获取配置的环形时间切片数量
     *
     * @return 切片数
     */
    public int getSliceCount() {
        return sliceCount;
    }

    /**
     * 重置清空所有切片计数
     */
    public void reset() {
        lock.lock();
        try {
            for (Slice slice : slices) {
                slice.reset();
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private long elapsedNanos() {
        return Math.max(0L, System.nanoTime() - baseNanos);
    }

    private void addToSlice(long elapsed, long delta) {
        long bucketIndex = elapsed / sliceNanos;
        long bucketStart = bucketIndex * sliceNanos;
        int slot = (int) Math.floorMod(bucketIndex, sliceCount);
        slices[slot].add(bucketStart, delta);
    }

    private long getCount(long elapsed) {
        long sum = 0L;
        for (Slice slice : slices) {
            sum += slice.getCount(elapsed, windowNanos);
        }
        return sum;
    }

    private record Bucket(long bucketStartNanos, LongAdder counter) {
    }

    private static final class Slice {
        private final AtomicReference<Bucket> ref = new AtomicReference<>();

        void add(long bucketStartNanos, long delta) {
            while (true) {
                Bucket current = ref.get();
                if (current != null && current.bucketStartNanos() == bucketStartNanos) {
                    current.counter().add(delta);
                    return;
                }
                LongAdder fresh = new LongAdder();
                fresh.add(delta);
                Bucket next = new Bucket(bucketStartNanos, fresh);
                if (ref.compareAndSet(current, next)) {
                    return;
                }
            }
        }

        void reset() {
            ref.set(null);
        }

        long getCount(long elapsedNanos, long windowNanos) {
            Bucket current = ref.get();
            if (current == null) {
                return 0L;
            }
            long age = elapsedNanos - current.bucketStartNanos();
            if (age >= 0L && age < windowNanos) {
                return current.counter().sum();
            }
            return 0L;
        }
    }
}
