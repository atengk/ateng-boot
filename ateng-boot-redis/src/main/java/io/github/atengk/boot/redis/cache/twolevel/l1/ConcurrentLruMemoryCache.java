package io.github.atengk.boot.redis.cache.twolevel.l1;

import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import org.springframework.util.Assert;

import java.time.Duration;

/**
 * 原生 JVM 内存 LRU 缓存实现（缺省降级兜底）
 * <p>
 * 内部全面复用 Core 底座 {@link ConcurrentLruCache}（基于 {@link System#nanoTime()} 单调时钟防 NTP 跳变、
 * 零虚拟线程 Pinning 的 {@code ReentrantLock}、支持单条目独立 TTL 裁剪及严格容量上限防 OOM）；
 * 保留对外类名与双参构造器签名 100% 向后兼容 {@code ateng-boot-satoken} 等跨模块调用方。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
public class ConcurrentLruMemoryCache implements L1MemoryCache {

    private final Duration defaultTtl;
    private final ConcurrentLruCache<Object, Object> delegate;

    public ConcurrentLruMemoryCache(long maxSize, Duration ttl) {
        Assert.isTrue(maxSize > 0, "maxSize 必须大于 0");
        int cappedMaxSize = (int) Math.min(maxSize, Integer.MAX_VALUE);
        this.defaultTtl = (ttl != null && !ttl.isZero() && !ttl.isNegative()) ? ttl : null;
        this.delegate = new ConcurrentLruCache<>(cappedMaxSize, this.defaultTtl);
    }

    @Override
    public Object get(Object key) {
        if (key == null) {
            return null;
        }
        return delegate.get(key);
    }

    @Override
    public void put(Object key, Object value) {
        if (key == null) {
            return;
        }
        if (value == null) {
            delegate.remove(key);
            return;
        }
        delegate.put(key, value);
    }

    @Override
    public void put(Object key, Object value, Duration ttl) {
        if (key == null) {
            return;
        }
        if (value == null) {
            delegate.remove(key);
            return;
        }
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            delegate.put(key, value);
            return;
        }
        Duration effectiveTtl = (defaultTtl != null && ttl.compareTo(defaultTtl) > 0) ? defaultTtl : ttl;
        delegate.put(key, value, effectiveTtl);
    }

    @Override
    public void evict(Object key) {
        if (key == null) {
            return;
        }
        delegate.remove(key);
    }

    @Override
    public void clear() {
        delegate.clear();
    }

    @Override
    public long size() {
        return delegate.size();
    }
}
