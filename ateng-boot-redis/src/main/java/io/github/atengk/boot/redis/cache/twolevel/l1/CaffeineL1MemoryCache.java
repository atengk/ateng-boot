package io.github.atengk.boot.redis.cache.twolevel.l1;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import org.springframework.util.Assert;

import java.time.Duration;

/**
 * 基于 Caffeine 的高性能 L1 本地内存缓存实现
 * <p>
 * 依托 W-TinyLFU 高命中淘汰算法与高性能并发环形缓冲区，通过自定义 {@link Expiry} 策略同时支持
 * 空间默认写入过期与单条目独立 TTL 裁剪（用于 L2 回填按 Redis 剩余 PTTL 精准控时）。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
public class CaffeineL1MemoryCache implements L1MemoryCache {

    private final long defaultTtlNanos;
    private final Cache<Object, TimedEntry> cache;

    public CaffeineL1MemoryCache(long maxSize, Duration ttl) {
        Assert.isTrue(maxSize > 0, "maxSize 必须大于 0");
        this.defaultTtlNanos = (ttl != null && !ttl.isZero() && !ttl.isNegative())
                ? safeToNanos(ttl)
                : Long.MAX_VALUE;
        this.cache = Caffeine.newBuilder()
                .maximumSize(maxSize)
                .expireAfter(new Expiry<Object, TimedEntry>() {
                    @Override
                    public long expireAfterCreate(Object key, TimedEntry value, long currentTime) {
                        return value.ttlNanos();
                    }

                    @Override
                    public long expireAfterUpdate(Object key, TimedEntry value, long currentTime, long currentDuration) {
                        return value.ttlNanos();
                    }

                    @Override
                    public long expireAfterRead(Object key, TimedEntry value, long currentTime, long currentDuration) {
                        return currentDuration;
                    }
                })
                .build();
    }

    @Override
    public Object get(Object key) {
        if (key == null) {
            return null;
        }
        TimedEntry entry = cache.getIfPresent(key);
        return entry != null ? entry.value() : null;
    }

    @Override
    public void put(Object key, Object value) {
        if (key == null) {
            return;
        }
        if (value == null) {
            cache.invalidate(key);
            return;
        }
        cache.put(key, new TimedEntry(value, defaultTtlNanos));
    }

    @Override
    public void put(Object key, Object value, Duration ttl) {
        if (key == null) {
            return;
        }
        if (value == null) {
            cache.invalidate(key);
            return;
        }
        long entryNanos = defaultTtlNanos;
        if (ttl != null && !ttl.isZero() && !ttl.isNegative()) {
            long customNanos = safeToNanos(ttl);
            entryNanos = Math.min(defaultTtlNanos, customNanos);
        }
        cache.put(key, new TimedEntry(value, entryNanos));
    }

    @Override
    public void evict(Object key) {
        if (key == null) {
            return;
        }
        cache.invalidate(key);
    }

    @Override
    public void clear() {
        cache.invalidateAll();
    }

    @Override
    public long size() {
        return cache.estimatedSize();
    }

    private static long safeToNanos(Duration duration) {
        try {
            return Math.max(1L, duration.toNanos());
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    private record TimedEntry(Object value, long ttlNanos) {
    }
}
