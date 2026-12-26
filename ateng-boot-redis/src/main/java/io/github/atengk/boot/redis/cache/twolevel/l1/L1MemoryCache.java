package io.github.atengk.boot.redis.cache.twolevel.l1;

import java.time.Duration;

/**
 * L1 本地内存缓存基础抽象契约
 * 统一屏蔽 Caffeine 与 JVM LRU 原生内存数据结构的实现差异，并支持单条目独立 TTL 裁剪（对齐 L2 剩余 PTTL）
 *
 * @author Ateng
 * @since 2026-10-19
 */
public interface L1MemoryCache {

    /**
     * 获取本地缓存对象
     *
     * @param key 缓存键
     * @return 缓存值，不存在或已过期返回 null
     */
    Object get(Object key);

    /**
     * 写入本地缓存（使用缓存空间默认 TTL）
     *
     * @param key   缓存键
     * @param value 缓存值（null 时执行淘汰）
     */
    void put(Object key, Object value);

    /**
     * 写入本地缓存并指定单条目独立过期时长（用于 L2 命中回填时按 Redis 剩余 PTTL 裁剪防超期脏读）
     *
     * @param key   缓存键
     * @param value 缓存值（null 时执行淘汰）
     * @param ttl   单条目独立存活时长（null 或非正数时退化为默认 TTL）
     */
    default void put(Object key, Object value, Duration ttl) {
        put(key, value);
    }

    /**
     * 淘汰指定的本地缓存键
     *
     * @param key 缓存键
     */
    void evict(Object key);

    /**
     * 清空当前所有本地缓存
     */
    void clear();

    /**
     * 当前缓存条目估算数量
     *
     * @return 条目数
     */
    long size();
}
