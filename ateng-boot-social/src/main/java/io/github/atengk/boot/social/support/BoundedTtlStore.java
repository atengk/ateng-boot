package io.github.atengk.boot.social.support;

import java.time.Clock;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 纯 JDK 17 虚拟线程安全的有界 TTL 内存缓存容器
 * <p>
 * 全链路采用 {@link ReentrantLock} 替代 {@code synchronized} 以避免 JDK 21+ 虚拟线程 Carrier Pinning，
 * 支持单条目独立 TTL、可注入 {@link Clock} 消除时间测试抖动以及满容先清过期后淘汰最老条目的有界保护。
 * </p>
 *
 * @param <V> 缓存值类型
 * @author Ateng
 * @since 2026-12-07
 */
public class BoundedTtlStore<V> {

    private final long maxSize;
    private final Duration defaultTtl;
    private final Clock clock;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, CacheEntry<V>> entries = new LinkedHashMap<>(64, 0.75f, true);

    public BoundedTtlStore(long maxSize, Duration defaultTtl) {
        this(maxSize, defaultTtl, Clock.systemUTC());
    }

    public BoundedTtlStore(long maxSize, Duration defaultTtl, Clock clock) {
        this.maxSize = maxSize > 0 ? maxSize : 10_000L;
        this.defaultTtl = defaultTtl != null && !defaultTtl.isNegative() && !defaultTtl.isZero()
                ? defaultTtl : Duration.ofMinutes(5);
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * 写入键值对并指定独立 TTL
     *
     * @param key   键
     * @param value 值
     * @param ttl   有效时长（为空或非正值时回退默认 TTL）
     */
    public void put(String key, V value, Duration ttl) {
        if (key == null || key.isBlank() || value == null) {
            return;
        }
        Duration effectiveTtl = ttl != null && !ttl.isNegative() && !ttl.isZero() ? ttl : defaultTtl;
        long nowMillis = clock.millis();
        long expiresAtMillis = nowMillis + effectiveTtl.toMillis();

        lock.lock();
        try {
            if (!entries.containsKey(key) && entries.size() >= maxSize) {
                evictExpiredLocked(nowMillis);
                while (entries.size() >= maxSize) {
                    Iterator<Map.Entry<String, CacheEntry<V>>> it = entries.entrySet().iterator();
                    if (!it.hasNext()) {
                        break;
                    }
                    it.next();
                    it.remove();
                }
            }
            entries.put(key, new CacheEntry<>(value, expiresAtMillis));
        } finally {
            lock.unlock();
        }
    }

    /**
     * 查询有效值（不删除）
     *
     * @param key 键
     * @return 有效值；不存在或已过期时返回 null
     */
    public V get(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        long nowMillis = clock.millis();
        lock.lock();
        try {
            CacheEntry<V> entry = entries.get(key);
            if (entry == null) {
                return null;
            }
            if (entry.isExpired(nowMillis)) {
                entries.remove(key);
                return null;
            }
            return entry.value;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 原子获取并物理移除（阅后即焚语义）
     *
     * @param key 键
     * @return 有效值；不存在、已过期或已被消费时返回 null
     */
    public V consume(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        long nowMillis = clock.millis();
        lock.lock();
        try {
            CacheEntry<V> entry = entries.remove(key);
            if (entry == null || entry.isExpired(nowMillis)) {
                return null;
            }
            return entry.value;
        } finally {
            lock.unlock();
        }
    }

    /**
     * 判定键是否存在且未过期
     *
     * @param key 键
     * @return true 存在且有效
     */
    public boolean contains(String key) {
        return get(key) != null;
    }

    /**
     * 删除指定键
     *
     * @param key 键
     */
    public void remove(String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        lock.lock();
        try {
            entries.remove(key);
        } finally {
            lock.unlock();
        }
    }

    /**
     * 清空全部缓存条目
     */
    public void clear() {
        lock.lock();
        try {
            entries.clear();
        } finally {
            lock.unlock();
        }
    }

    /**
     * 清理过期条目并返回当前有效条目数量
     *
     * @return 当前未过期条目数
     */
    public int size() {
        long nowMillis = clock.millis();
        lock.lock();
        try {
            evictExpiredLocked(nowMillis);
            return entries.size();
        } finally {
            lock.unlock();
        }
    }

    private void evictExpiredLocked(long nowMillis) {
        Iterator<Map.Entry<String, CacheEntry<V>>> it = entries.entrySet().iterator();
        while (it.hasNext()) {
            if (it.next().getValue().isExpired(nowMillis)) {
                it.remove();
            }
        }
    }

    private record CacheEntry<V>(V value, long expiresAtMillis) {
        boolean isExpired(long nowMillis) {
            return nowMillis >= expiresAtMillis;
        }
    }
}
