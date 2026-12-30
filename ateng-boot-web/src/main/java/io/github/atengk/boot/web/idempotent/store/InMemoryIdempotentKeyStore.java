package io.github.atengk.boot.web.idempotent.store;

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

/**
 * 纯 JDK 原生单机内存幂等键存储引擎
 * <p>
 * 核心加固：
 * 1. 全程使用单调时钟 {@link System#nanoTime()}，彻底免疫 NTP 墙上时钟回拨与跳变；
 * 2. 原生支持持有者令牌（ownerToken）原子比对释放，杜绝超时后前序请求误删后序请求锁；
 * 3. 亚毫秒超时保底 {@code 1ms} 防止 0ms 瞬时失效，容量淘汰采用 {@link AtomicBoolean} 单并发门闩防止满容排序风暴。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class InMemoryIdempotentKeyStore implements IdempotentKeyStore, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(InMemoryIdempotentKeyStore.class);

    private static final int DEFAULT_MAX_CAPACITY = 100_000;
    private static final Duration DEFAULT_CLEAN_INTERVAL = Duration.ofSeconds(60);
    private static final long MIN_TTL_NANOS = TimeUnit.MILLISECONDS.toNanos(1L);
    private static final long MAX_SAFE_TTL_NANOS = Long.MAX_VALUE / 4L;
    private static final String DEFAULT_OWNER_TOKEN = "1";

    private final ConcurrentMap<String, LockEntry> cache = new ConcurrentHashMap<>();
    private final int maxCapacity;
    private final long cleanIntervalNanos;
    private final Executor executor;
    private final AtomicLong lastCleanNanos = new AtomicLong(System.nanoTime());
    private final AtomicBoolean evicting = new AtomicBoolean(false);

    /**
     * 默认构造器，使用默认最大容量 100,000 与默认扫描周期 60 秒
     */
    public InMemoryIdempotentKeyStore() {
        this(DEFAULT_MAX_CAPACITY, DEFAULT_CLEAN_INTERVAL, null);
    }

    /**
     * 指定最大容量与清理周期的构造器
     *
     * @param maxCapacity   内存元素最大容量软上限
     * @param cleanInterval 节流清理扫描周期
     */
    public InMemoryIdempotentKeyStore(int maxCapacity, Duration cleanInterval) {
        this(maxCapacity, cleanInterval, null);
    }

    /**
     * 支持注入受管异步任务执行器的完整构造器
     *
     * @param maxCapacity   内存元素最大容量软上限
     * @param cleanInterval 节流清理扫描周期
     * @param executor      受管异步执行器（可为 null，为 null 时在触发线程就地轻量清理）
     */
    public InMemoryIdempotentKeyStore(int maxCapacity, Duration cleanInterval, Executor executor) {
        this.maxCapacity = maxCapacity > 0 ? maxCapacity : DEFAULT_MAX_CAPACITY;
        Duration interval = cleanInterval != null && !cleanInterval.isZero() && !cleanInterval.isNegative()
                ? cleanInterval : DEFAULT_CLEAN_INTERVAL;
        this.cleanIntervalNanos = Math.max(MIN_TTL_NANOS, safeDurationToNanos(interval));
        this.executor = executor;
    }

    @Override
    public boolean supportsOwnerToken() {
        return true;
    }

    @Override
    public boolean tryLock(String key, long timeout, TimeUnit unit) {
        return tryLock(key, DEFAULT_OWNER_TOKEN, timeout, unit);
    }

    @Override
    public boolean tryLock(String key, String ownerToken, long timeout, TimeUnit unit) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Idempotent key must not be blank");
        }
        Objects.requireNonNull(unit, "TimeUnit must not be null");
        if (timeout <= 0) {
            throw new IllegalArgumentException("Idempotent timeout must be positive");
        }
        String effectiveToken = (ownerToken != null && !ownerToken.isBlank()) ? ownerToken : DEFAULT_OWNER_TOKEN;

        long nowNanos = System.nanoTime();
        triggerLazyCleanup(nowNanos);

        long ttlNanos = Math.max(MIN_TTL_NANOS, safeToNanos(timeout, unit));
        long expireAtNanos = nowNanos + ttlNanos;
        AtomicBoolean locked = new AtomicBoolean(false);

        cache.compute(key, (k, existing) -> {
            if (existing == null || existing.isExpired(nowNanos)) {
                locked.set(true);
                return new LockEntry(effectiveToken, expireAtNanos);
            }
            return existing;
        });

        if (locked.get()) {
            ensureCapacityLimit(nowNanos);
            return true;
        }
        return false;
    }

    @Override
    public void unlock(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Idempotent key must not be blank");
        }
        cache.remove(key);
    }

    @Override
    public void unlock(String key, String ownerToken) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Idempotent key must not be blank");
        }
        if (ownerToken == null || ownerToken.isBlank()) {
            cache.remove(key);
            return;
        }
        cache.computeIfPresent(key, (k, existing) ->
                Objects.equals(existing.ownerToken(), ownerToken) ? null : existing);
    }

    @Override
    public boolean isLocked(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Idempotent key must not be blank");
        }
        long nowNanos = System.nanoTime();
        LockEntry entry = cache.get(key);
        if (entry == null) {
            return false;
        }
        if (entry.isExpired(nowNanos)) {
            cache.remove(key, entry);
            return false;
        }
        return true;
    }

    /**
     * 清空内存中所有幂等锁键（主要用于测试复位或运维管理）
     */
    public void clear() {
        cache.clear();
    }

    /**
     * CAS 节流触发过期键清理，杜绝后台常驻未托管单线程轮询
     */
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

    /**
     * 软容量上限防爆检查与淘汰（AtomicBoolean 单并发门闩彻底阻断高并发满容全表排序风暴）
     */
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
            // 1. 先进行一次过期扫描（条件移除避免误删并发新写入条目）
            cache.entrySet().removeIf(entry -> entry.getValue().isExpired(nowNanos));

            // 2. 若依然超过软上限，按剩余存活时间升序剔除最早过期的溢出条目
            int excess = cache.size() - maxCapacity;
            if (excess > 0) {
                cache.entrySet().stream()
                        .sorted(Comparator.comparingLong(e -> e.getValue().remainingNanos(nowNanos)))
                        .limit(excess)
                        .forEach(entry -> cache.remove(entry.getKey(), entry.getValue()));
                log.warn("InMemoryIdempotentKeyStore reached capacity threshold [{}], evicted [{}] excess entries",
                        maxCapacity, excess);
            }
        } finally {
            evicting.set(false);
        }
    }

    /**
     * 全量过期清理
     */
    private void cleanExpiredEntries() {
        try {
            long nowNanos = System.nanoTime();
            cache.entrySet().removeIf(entry -> entry.getValue().isExpired(nowNanos));
        } catch (Exception e) {
            log.error("Failed to clean expired idempotent keys in memory store", e);
        }
    }

    private static long safeToNanos(long timeout, TimeUnit unit) {
        long nanos = unit.toNanos(timeout);
        return Math.min(nanos, MAX_SAFE_TTL_NANOS);
    }

    private static long safeDurationToNanos(Duration duration) {
        try {
            return Math.min(duration.toNanos(), MAX_SAFE_TTL_NANOS);
        } catch (ArithmeticException ex) {
            return MAX_SAFE_TTL_NANOS;
        }
    }

    @Override
    public void destroy() {
        cache.clear();
    }

    private record LockEntry(String ownerToken, long expireAtNanos) {
        boolean isExpired(long nowNanos) {
            return (nowNanos - expireAtNanos) >= 0L;
        }

        long remainingNanos(long nowNanos) {
            return expireAtNanos - nowNanos;
        }
    }
}
