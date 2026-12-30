package io.github.atengk.boot.web.ratelimit.store;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;

import java.time.Duration;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 纯 JDK 17 原生单机内存连续令牌桶限流存储引擎
 * <p>
 * 核心加固：
 * 1. 全程采用单调时钟 {@link System#nanoTime()}，免疫 NTP 墙上时钟跳变；
 * 2. 亚毫秒窗口保底 {@code 1ms} 彻底杜绝除零；单次加锁同步返回 {@link RateLimitResult}（含精确 {@code remaining} 与 {@code retryAfterMillis}）；
 * 3. 拒流路径不写不续期；支持配置变更即时生效；满容淘汰引入 {@link AtomicBoolean} 单并发门闩与条件移除消除排序风暴与竞态。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class InMemoryRateLimiterStore implements RateLimiterStore, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(InMemoryRateLimiterStore.class);

    private static final int DEFAULT_MAX_CAPACITY = 100_000;
    private static final Duration DEFAULT_CLEAN_INTERVAL = Duration.ofSeconds(60);
    private static final long MIN_WINDOW_NANOS = TimeUnit.MILLISECONDS.toNanos(1L);
    private static final long MAX_SAFE_NANOS = Long.MAX_VALUE / 4L;

    private final ConcurrentMap<String, TokenBucket> cache = new ConcurrentHashMap<>();
    private final int maxCapacity;
    private final long cleanIntervalNanos;
    private final Executor executor;
    private final AtomicLong lastCleanNanos = new AtomicLong(System.nanoTime());
    private final AtomicBoolean evicting = new AtomicBoolean(false);

    public InMemoryRateLimiterStore() {
        this(DEFAULT_MAX_CAPACITY, DEFAULT_CLEAN_INTERVAL, null);
    }

    public InMemoryRateLimiterStore(int maxCapacity, Duration cleanInterval) {
        this(maxCapacity, cleanInterval, null);
    }

    public InMemoryRateLimiterStore(int maxCapacity, Duration cleanInterval, Executor executor) {
        this.maxCapacity = maxCapacity > 0 ? maxCapacity : DEFAULT_MAX_CAPACITY;
        Duration interval = cleanInterval != null && !cleanInterval.isZero() && !cleanInterval.isNegative()
                ? cleanInterval : DEFAULT_CLEAN_INTERVAL;
        this.cleanIntervalNanos = Math.max(MIN_WINDOW_NANOS, safeDurationToNanos(interval));
        this.executor = executor;
    }

    @Override
    public boolean supportsAtomicResult() {
        return true;
    }

    @Override
    public boolean tryAcquire(String key, long count, long time, TimeUnit unit) {
        return tryAcquireWithResult(key, count, time, unit).acquired();
    }

    @Override
    public RateLimitResult tryAcquireWithResult(String key, long count, long time, TimeUnit unit) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("RateLimiter key must not be blank");
        }
        Objects.requireNonNull(unit, "TimeUnit must not be null");
        if (count <= 0 || time <= 0) {
            return new RateLimitResult(true, Math.max(0L, count), 0L);
        }

        long nowNanos = System.nanoTime();
        triggerLazyCleanup(nowNanos);

        long windowNanos = Math.max(MIN_WINDOW_NANOS, safeToNanos(time, unit));
        TokenBucket bucket = cache.computeIfAbsent(key, k -> new TokenBucket(count, windowNanos, nowNanos));
        RateLimitResult result = bucket.tryAcquire(count, windowNanos, nowNanos);
        if (result.acquired()) {
            ensureCapacityLimit(nowNanos);
        }
        return result;
    }

    @Override
    public void reset(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("RateLimiter key must not be blank");
        }
        cache.remove(key);
    }

    @Override
    public long getAvailablePermits(String key, long count, long time, TimeUnit unit) {
        long fullCount = RateLimiterStore.super.getAvailablePermits(key, count, time, unit);
        TokenBucket bucket = cache.get(key);
        if (bucket == null) {
            return fullCount;
        }
        long windowNanos = Math.max(MIN_WINDOW_NANOS, safeToNanos(time, unit));
        return bucket.getAvailablePermits(fullCount, windowNanos, System.nanoTime());
    }

    /**
     * 清空内存中所有限流令牌桶（主要用于测试复位或运维管理）
     */
    public void clear() {
        cache.clear();
    }

    private void triggerLazyCleanup(long nowNanos) {
        long last = lastCleanNanos.get();
        if ((nowNanos - last) > cleanIntervalNanos && lastCleanNanos.compareAndSet(last, nowNanos)) {
            if (executor != null) {
                try {
                    executor.execute(this::cleanExpiredEntries);
                } catch (Exception e) {
                    log.warn("Failed to dispatch async cleanup task, executing synchronously", e);
                    cleanExpiredEntries();
                }
            } else {
                cleanExpiredEntries();
            }
        }
    }

    private void ensureCapacityLimit(long nowNanos) {
        if (cache.size() <= maxCapacity) {
            return;
        }
        if (!evicting.compareAndSet(false, true)) {
            return;
        }
        try {
            if (cache.size() <= maxCapacity) {
                return;
            }
            // 1. 先进行一次过期扫描
            cache.entrySet().removeIf(entry -> entry.getValue().isExpired(nowNanos));

            // 2. 若仍然超标，按最久未活跃顺序条件淘汰最冷 10% 的元素（防止并发替换误删）
            if (cache.size() > maxCapacity) {
                int toRemove = Math.max(1, (int) (maxCapacity * 0.1));
                cache.entrySet().stream()
                        .sorted(Comparator.<Map.Entry<String, TokenBucket>>comparingLong(
                                e -> e.getValue().getIdleNanos(nowNanos)).reversed())
                        .limit(toRemove)
                        .forEach(entry -> cache.remove(entry.getKey(), entry.getValue()));
                log.warn("RateLimiter 内存缓存达到软上限 [{}]，已主动淘汰最冷 [{}] 个元素", maxCapacity, toRemove);
            }
        } finally {
            evicting.set(false);
        }
    }

    private void cleanExpiredEntries() {
        try {
            long nowNanos = System.nanoTime();
            cache.entrySet().removeIf(entry -> entry.getValue().isExpired(nowNanos));
        } catch (Exception e) {
            log.error("RateLimiter 内存缓存清理异常: {}", e.getMessage(), e);
        }
    }

    private static long safeToNanos(long time, TimeUnit unit) {
        long nanos = unit.toNanos(time);
        return Math.min(nanos, MAX_SAFE_NANOS);
    }

    private static long safeDurationToNanos(Duration duration) {
        try {
            return Math.min(duration.toNanos(), MAX_SAFE_NANOS);
        } catch (ArithmeticException ex) {
            return MAX_SAFE_NANOS;
        }
    }

    @Override
    public void destroy() {
        cache.clear();
    }

    /**
     * 单个 Key 粒度的连续令牌桶，基于 ReentrantLock 杜绝虚拟线程 Carrier Pinning
     */
    private static class TokenBucket {
        private final ReentrantLock lock = new ReentrantLock();
        private double tokens;
        private long lastRefillNanos;
        private long windowNanos;

        TokenBucket(long capacity, long windowNanos, long nowNanos) {
            this.tokens = capacity;
            this.windowNanos = windowNanos;
            this.lastRefillNanos = nowNanos;
        }

        RateLimitResult tryAcquire(long capacity, long windowNanos, long nowNanos) {
            lock.lock();
            try {
                this.windowNanos = windowNanos;
                double effectiveTokens = computeRefilledTokens(capacity, windowNanos, nowNanos);
                if (effectiveTokens >= 1.0) {
                    this.tokens = effectiveTokens - 1.0;
                    this.lastRefillNanos = nowNanos;
                    long remaining = Math.max(0L, Math.min(capacity, (long) Math.floor(this.tokens)));
                    return new RateLimitResult(true, remaining, 0L);
                }
                // 拒流时不更新 lastRefillNanos，仅精确计算补足 1 个令牌所需毫秒数
                double deficit = 1.0 - effectiveTokens;
                double windowMillis = windowNanos / 1_000_000.0;
                long retryAfterMs = Math.max(1L, (long) Math.ceil(deficit * windowMillis / capacity));
                return new RateLimitResult(false, 0L, retryAfterMs);
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }

        long getAvailablePermits(long capacity, long windowNanos, long nowNanos) {
            lock.lock();
            try {
                double effectiveTokens = computeRefilledTokens(capacity, windowNanos, nowNanos);
                return Math.max(0L, Math.min(capacity, (long) Math.floor(effectiveTokens)));
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }

        private double computeRefilledTokens(long capacity, long windowNanos, long nowNanos) {
            double clampedCurrent = Math.min(capacity, this.tokens);
            long elapsedNanos = Math.max(0L, nowNanos - lastRefillNanos);
            if (elapsedNanos == 0L) {
                return clampedCurrent;
            }
            double generated = (double) elapsedNanos * capacity / windowNanos;
            return Math.min(capacity, clampedCurrent + generated);
        }

        boolean isExpired(long nowNanos) {
            lock.lock();
            try {
                long expireThreshold = windowNanos > Long.MAX_VALUE / 2L ? Long.MAX_VALUE : windowNanos * 2L;
                return (nowNanos - lastRefillNanos) > expireThreshold;
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }

        long getIdleNanos(long nowNanos) {
            lock.lock();
            try {
                return Math.max(0L, nowNanos - lastRefillNanos);
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }
    }
}
