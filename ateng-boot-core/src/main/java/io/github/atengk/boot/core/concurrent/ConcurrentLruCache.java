package io.github.atengk.boot.core.concurrent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

/**
 * 纯原生有界 LRU 缓存容器
 * 100% 依托 JDK 17 原生能力，基于 {@link HashMap} + 双向 LRU 链表与 {@link ReentrantLock} 构建：
 * <ul>
 *     <li>采用单调时钟 {@link System#nanoTime()} 计算 TTL，免疫 NTP 墙上时钟跳变与亚毫秒截断；</li>
 *     <li>支持全局默认 TTL、单条目独立 TTL（{@link #put(Object, Object, Duration)}）与锁外异步安全淘汰回调（{@link EvictionListener}）；</li>
 *     <li>{@link #computeIfAbsent} 采用按 Key 单飞（Single-Flight）锁外计算模型，彻底消除持全局锁阻塞与同键递归死锁；</li>
 *     <li>{@link #containsKey} 探活不污染 LRU 访问顺序，{@link #size()} 返回真实有效条目数。</li>
 * </ul>
 *
 * @param <K> 键类型
 * @param <V> 值类型
 * @author Ateng
 * @since 2026-10-27
 */
public class ConcurrentLruCache<K, V> {

    private static final Logger log = LoggerFactory.getLogger(ConcurrentLruCache.class);

    private static final long MAX_SAFE_TTL_NANOS = Long.MAX_VALUE / 4L;

    /**
     * 缓存条目淘汰原因枚举
     */
    public enum EvictionReason {
        /**
         * 达到最大容量上限触发 LRU 淘汰
         */
        CAPACITY,
        /**
         * 条目到达 TTL 过期淘汰
         */
        EXPIRED,
        /**
         * 显式调用 remove / clear 移除
         */
        EXPLICIT,
        /**
         * 同一键写入新值覆盖旧值
         */
        REPLACED
    }

    /**
     * 缓存条目淘汰回调监听器（总在释放内部缓存锁后执行，杜绝死锁风险）
     *
     * @param <K> 键类型
     * @param <V> 值类型
     */
    @FunctionalInterface
    public interface EvictionListener<K, V> {
        /**
         * 条目被淘汰或移除后触发
         *
         * @param key    缓存键
         * @param value  被淘汰的值
         * @param reason 淘汰原因
         */
        void onEvict(K key, V value, EvictionReason reason);
    }

    private final int maxCapacity;
    private final Duration ttl;
    private final long defaultTtlNanos;
    private final EvictionListener<K, V> evictionListener;
    private final Map<K, Node<K, V>> index;
    private final ConcurrentHashMap<K, InFlightComputation<V>> inFlight = new ConcurrentHashMap<>();
    private final ReentrantLock lock = new ReentrantLock();

    /**
     * 双向链表哨兵：head.next 为最近最少使用（最老），tail.prev 为最近刚访问（最新）
     */
    private final Node<K, V> head = new Node<>(null, null, 0L, false);
    private final Node<K, V> tail = new Node<>(null, null, 0L, false);
    private int expiringNodeCount = 0;

    /**
     * 构造指定容量上限的 LRU 缓存（条目永不过期，仅由容量上限触发淘汰）
     *
     * @param maxCapacity 最大缓存条目容量（必须大于 0）
     */
    public ConcurrentLruCache(int maxCapacity) {
        this(maxCapacity, null, null);
    }

    /**
     * 构造指定容量上限与可选存活时间（TTL）的 LRU 缓存
     *
     * @param maxCapacity 最大缓存条目容量（必须大于 0）
     * @param ttl         条目默认存活时间（为 null 或 isZero 时表示不过期）
     */
    public ConcurrentLruCache(int maxCapacity, Duration ttl) {
        this(maxCapacity, ttl, null);
    }

    /**
     * 构造指定容量上限、可选 TTL 与淘汰回调监听器的 LRU 缓存
     *
     * @param maxCapacity      最大缓存条目容量（必须大于 0）
     * @param ttl              条目默认存活时间（为 null 或 isZero 时表示不过期）
     * @param evictionListener 淘汰回调监听器（可为 null）
     */
    public ConcurrentLruCache(int maxCapacity, Duration ttl, EvictionListener<K, V> evictionListener) {
        if (maxCapacity <= 0) {
            throw new IllegalArgumentException("maxCapacity 必须大于 0");
        }
        if (ttl != null && ttl.isNegative()) {
            throw new IllegalArgumentException("ttl 不能为负数");
        }

        this.maxCapacity = maxCapacity;
        this.ttl = (ttl == null || ttl.isZero()) ? null : ttl;
        this.defaultTtlNanos = this.ttl != null ? safeDurationToNanos(this.ttl) : 0L;
        this.evictionListener = evictionListener;
        this.index = new HashMap<>(Math.min(maxCapacity, 16), 0.75f);
        this.head.next = this.tail;
        this.tail.prev = this.head;
    }

    /**
     * 根据键获取缓存值（自动刷新访问顺序；若已过期则惰性清理并返回 null）
     *
     * @param key 缓存键（非空）
     * @return 缓存值；若不存在或已过期则返回 null
     */
    public V get(K key) {
        Objects.requireNonNull(key, "key 不能为空");
        EvictedEvent<K, V> evicted = null;
        V result = null;

        lock.lock();
        try {
            Node<K, V> node = index.get(key);
            if (node != null) {
                if (node.isExpired(System.nanoTime())) {
                    unlinkAndRemove(node);
                    evicted = new EvictedEvent<>(key, node.value, EvictionReason.EXPIRED);
                } else {
                    moveToTail(node);
                    result = node.value;
                }
            }
        } finally {
            unlockDefensively();
        }
        notifyEviction(evicted);
        return result;
    }

    /**
     * 写入或更新缓存条目（使用缓存默认 TTL）
     *
     * @param key   缓存键（非空）
     * @param value 缓存值（非空）
     * @return 该键原本关联的历史有效值；若之前无值或旧值已过期则返回 null
     */
    public V put(K key, V value) {
        return putInternal(key, value, defaultTtlNanos);
    }

    /**
     * 写入或更新缓存条目并指定该条目独立存活时间（TTL）
     *
     * @param key      缓存键（非空）
     * @param value    缓存值（非空）
     * @param entryTtl 当前条目独立存活时间（null 或 zero 表示永不过期；负数抛异常）
     * @return 该键原本关联的历史有效值；若之前无值或旧值已过期则返回 null
     */
    public V put(K key, V value, Duration entryTtl) {
        if (entryTtl != null && entryTtl.isNegative()) {
            throw new IllegalArgumentException("entryTtl 不能为负数");
        }
        long ttlNanos = (entryTtl == null || entryTtl.isZero()) ? 0L : safeDurationToNanos(entryTtl);
        return putInternal(key, value, ttlNanos);
    }

    /**
     * 仅在键不存在或已过期时写入新值（原子防覆盖）
     *
     * @param key   缓存键（非空）
     * @param value 缓存值（非空）
     * @return 若已存在有效旧值则返回旧值；若成功写入新值则返回 null
     */
    public V putIfAbsent(K key, V value) {
        return putIfAbsentInternal(key, value, defaultTtlNanos);
    }

    /**
     * 仅在键不存在或已过期时按独立 TTL 写入新值（原子防覆盖）
     *
     * @param key      缓存键（非空）
     * @param value    缓存值（非空）
     * @param entryTtl 当前条目独立存活时间（null 或 zero 表示永不过期）
     * @return 若已存在有效旧值则返回旧值；若成功写入新值则返回 null
     */
    public V putIfAbsent(K key, V value, Duration entryTtl) {
        if (entryTtl != null && entryTtl.isNegative()) {
            throw new IllegalArgumentException("entryTtl 不能为负数");
        }
        long ttlNanos = (entryTtl == null || entryTtl.isZero()) ? 0L : safeDurationToNanos(entryTtl);
        return putIfAbsentInternal(key, value, ttlNanos);
    }

    /**
     * 当键不存在或已过期时，采用按 Key 单飞（Single-Flight）锁外计算模型执行映射函数并写入缓存；
     * 缓存命中路径零额外分配，锁外执行回调避免阻塞其他键读写，并在计算完成后按最新单调时钟计算 TTL
     *
     * @param key             缓存键（非空）
     * @param mappingFunction 计算函数（非空）
     * @return 当前有效值或新计算出的值；若计算函数返回 null 则不写入且返回 null
     */
    public V computeIfAbsent(K key, Function<? super K, ? extends V> mappingFunction) {
        return computeIfAbsentInternal(key, defaultTtlNanos, mappingFunction);
    }

    /**
     * 当键不存在或已过期时，按独立条目 TTL 执行按 Key 单飞（Single-Flight）锁外计算并写入缓存
     *
     * @param key             缓存键（非空）
     * @param entryTtl        当前条目独立存活时间（null 或 zero 表示永不过期）
     * @param mappingFunction 计算函数（非空）
     * @return 当前有效值或新计算出的值；若计算函数返回 null 则不写入且返回 null
     */
    public V computeIfAbsent(K key, Duration entryTtl, Function<? super K, ? extends V> mappingFunction) {
        if (entryTtl != null && entryTtl.isNegative()) {
            throw new IllegalArgumentException("entryTtl 不能为负数");
        }
        long ttlNanos = (entryTtl == null || entryTtl.isZero()) ? 0L : safeDurationToNanos(entryTtl);
        return computeIfAbsentInternal(key, ttlNanos, mappingFunction);
    }

    private V computeIfAbsentInternal(K key, long ttlNanos, Function<? super K, ? extends V> mappingFunction) {
        Objects.requireNonNull(key, "key 不能为空");
        Objects.requireNonNull(mappingFunction, "mappingFunction 不能为空");

        // 1. 快路径：命中缓存直接返回（无任何额外对象分配）
        V existing = get(key);
        if (existing != null) {
            return existing;
        }

        // 2. 按 Key 单飞竞争占位（防高并发击穿 + 检测同线程递归重入死锁）
        Thread currentThread = Thread.currentThread();
        while (true) {
            InFlightComputation<V> created = new InFlightComputation<>(currentThread);
            InFlightComputation<V> prior = inFlight.putIfAbsent(key, created);
            if (prior != null) {
                if (prior.ownerThread == currentThread) {
                    throw new IllegalStateException("检测到同一键 [" + key + "] 的递归 computeIfAbsent 调用，已快速失败防止死锁");
                }
                return awaitInFlight(prior);
            }

            // 占位成功后二次检查缓存（防止与前序单飞写回的微小竞态）
            V rechecked = get(key);
            if (rechecked != null) {
                inFlight.remove(key, created);
                created.future.complete(rechecked);
                return rechecked;
            }

            try {
                // 在全局锁之外执行耗时或 I/O 回调，绝不阻塞其余 Key 访问
                V computed = mappingFunction.apply(key);
                if (computed != null) {
                    // 回调完成后以最新单调时钟计算过期时间，防止长耗时回调导致写入即过期
                    putInternal(key, computed, ttlNanos);
                }
                inFlight.remove(key, created);
                created.future.complete(computed);
                return computed;
            } catch (Throwable ex) {
                inFlight.remove(key, created);
                created.future.completeExceptionally(ex);
                rethrowUnchecked(ex);
                return null;
            }
        }
    }

    private V awaitInFlight(InFlightComputation<V> flight) {
        try {
            return flight.future.get();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待同键并发缓存计算被中断", ie);
        } catch (ExecutionException ee) {
            Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
            rethrowUnchecked(cause);
            return null;
        }
    }

    private V putInternal(K key, V value, long ttlNanos) {
        Objects.requireNonNull(key, "key 不能为空");
        Objects.requireNonNull(value, "value 不能为空");

        List<EvictedEvent<K, V>> events = null;
        V previousValid = null;

        lock.lock();
        try {
            long now = System.nanoTime();
            boolean hasTtl = ttlNanos > 0L;
            long expireAt = hasTtl ? now + ttlNanos : 0L;

            Node<K, V> existing = index.get(key);
            if (existing != null) {
                boolean wasExpired = existing.isExpired(now);
                V oldValue = existing.value;
                if (!wasExpired) {
                    previousValid = oldValue;
                }
                if (existing.hasTtl) {
                    expiringNodeCount--;
                }
                existing.value = value;
                existing.hasTtl = hasTtl;
                existing.expireAtNanos = expireAt;
                if (hasTtl) {
                    expiringNodeCount++;
                }
                moveToTail(existing);
                if (evictionListener != null) {
                    events = new ArrayList<>(1);
                    events.add(new EvictedEvent<>(key, oldValue, wasExpired ? EvictionReason.EXPIRED : EvictionReason.REPLACED));
                }
            } else {
                Node<K, V> node = new Node<>(key, value, expireAt, hasTtl);
                index.put(key, node);
                appendToTail(node);
                if (hasTtl) {
                    expiringNodeCount++;
                }
                while (index.size() > maxCapacity) {
                    Node<K, V> eldest = head.next;
                    if (eldest == tail) {
                        break;
                    }
                    unlinkAndRemove(eldest);
                    if (evictionListener != null) {
                        if (events == null) {
                            events = new ArrayList<>(2);
                        }
                        EvictionReason reason = eldest.isExpired(now) ? EvictionReason.EXPIRED : EvictionReason.CAPACITY;
                        events.add(new EvictedEvent<>(eldest.key, eldest.value, reason));
                    }
                }
            }
        } finally {
            unlockDefensively();
        }
        notifyEvictions(events);
        return previousValid;
    }

    private V putIfAbsentInternal(K key, V value, long ttlNanos) {
        Objects.requireNonNull(key, "key 不能为空");
        Objects.requireNonNull(value, "value 不能为空");

        List<EvictedEvent<K, V>> events = null;
        V existingValid = null;

        lock.lock();
        try {
            long now = System.nanoTime();
            Node<K, V> existing = index.get(key);
            if (existing != null) {
                if (!existing.isExpired(now)) {
                    moveToTail(existing);
                    existingValid = existing.value;
                } else {
                    unlinkAndRemove(existing);
                    if (evictionListener != null) {
                        events = new ArrayList<>(2);
                        events.add(new EvictedEvent<>(key, existing.value, EvictionReason.EXPIRED));
                    }
                }
            }
            if (existingValid == null) {
                boolean hasTtl = ttlNanos > 0L;
                long expireAt = hasTtl ? now + ttlNanos : 0L;
                Node<K, V> node = new Node<>(key, value, expireAt, hasTtl);
                index.put(key, node);
                appendToTail(node);
                if (hasTtl) {
                    expiringNodeCount++;
                }
                while (index.size() > maxCapacity) {
                    Node<K, V> eldest = head.next;
                    if (eldest == tail) {
                        break;
                    }
                    unlinkAndRemove(eldest);
                    if (evictionListener != null) {
                        if (events == null) {
                            events = new ArrayList<>(2);
                        }
                        EvictionReason reason = eldest.isExpired(now) ? EvictionReason.EXPIRED : EvictionReason.CAPACITY;
                        events.add(new EvictedEvent<>(eldest.key, eldest.value, reason));
                    }
                }
            }
        } finally {
            unlockDefensively();
        }
        notifyEvictions(events);
        return existingValid;
    }

    /**
     * 移除指定键的缓存条目
     *
     * @param key 缓存键（非空）
     * @return 被移除的有效值；若之前不存在或已过期则返回 null
     */
    public V remove(K key) {
        Objects.requireNonNull(key, "key 不能为空");
        EvictedEvent<K, V> evicted = null;
        V validValue = null;

        lock.lock();
        try {
            Node<K, V> node = index.get(key);
            if (node != null) {
                boolean expired = node.isExpired(System.nanoTime());
                unlinkAndRemove(node);
                if (!expired) {
                    validValue = node.value;
                }
                if (evictionListener != null) {
                    evicted = new EvictedEvent<>(key, node.value, expired ? EvictionReason.EXPIRED : EvictionReason.EXPLICIT);
                }
            }
        } finally {
            unlockDefensively();
        }
        notifyEviction(evicted);
        return validValue;
    }

    /**
     * 清空当前所有缓存条目
     */
    public void clear() {
        List<EvictedEvent<K, V>> events = null;
        lock.lock();
        try {
            if (evictionListener != null && !index.isEmpty()) {
                long now = System.nanoTime();
                events = new ArrayList<>(index.size());
                for (Node<K, V> cur = head.next; cur != tail; cur = cur.next) {
                    EvictionReason reason = cur.isExpired(now) ? EvictionReason.EXPIRED : EvictionReason.EXPLICIT;
                    events.add(new EvictedEvent<>(cur.key, cur.value, reason));
                }
            }
            index.clear();
            head.next = tail;
            tail.prev = head;
            expiringNodeCount = 0;
        } finally {
            unlockDefensively();
        }
        notifyEvictions(events);
    }

    /**
     * 获取当前有效缓存条目数量（当存在带 TTL 条目时自动剔除已过期条目后统计）
     *
     * @return 当前有效条目数
     */
    public int size() {
        List<EvictedEvent<K, V>> events = null;
        int currentSize;
        lock.lock();
        try {
            if (expiringNodeCount > 0) {
                events = purgeExpiredLocked(System.nanoTime());
            }
            currentSize = index.size();
        } finally {
            unlockDefensively();
        }
        notifyEvictions(events);
        return currentSize;
    }

    /**
     * 判断缓存是否为空
     *
     * @return 为空返回 true，否则返回 false
     */
    public boolean isEmpty() {
        return size() == 0;
    }

    /**
     * 判断指定键是否存在且未过期（不刷新 LRU 访问顺序）
     *
     * @param key 缓存键（非空）
     * @return 存在且有效返回 true，否则返回 false
     */
    public boolean containsKey(K key) {
        Objects.requireNonNull(key, "key 不能为空");
        EvictedEvent<K, V> evicted = null;
        boolean exists = false;
        lock.lock();
        try {
            Node<K, V> node = index.get(key);
            if (node != null) {
                if (node.isExpired(System.nanoTime())) {
                    unlinkAndRemove(node);
                    if (evictionListener != null) {
                        evicted = new EvictedEvent<>(key, node.value, EvictionReason.EXPIRED);
                    }
                } else {
                    exists = true;
                }
            }
        } finally {
            unlockDefensively();
        }
        notifyEviction(evicted);
        return exists;
    }

    /**
     * 主动全量扫描并清理已过期的条目
     *
     * @return 本次清理的过期条目数
     */
    public int cleanUp() {
        List<EvictedEvent<K, V>> events;
        int removedCount;
        lock.lock();
        try {
            if (expiringNodeCount == 0) {
                return 0;
            }
            events = purgeExpiredLocked(System.nanoTime());
            removedCount = events != null ? events.size() : 0;
        } finally {
            unlockDefensively();
        }
        notifyEvictions(events);
        return removedCount;
    }

    /**
     * 获取最大容量上限
     *
     * @return 最大容量
     */
    public int getMaxCapacity() {
        return maxCapacity;
    }

    /**
     * 获取配置的默认存活时间
     *
     * @return 存活时间 Duration；无默认 TTL 时返回 null
     */
    public Duration getTtl() {
        return ttl;
    }

    private List<EvictedEvent<K, V>> purgeExpiredLocked(long now) {
        List<EvictedEvent<K, V>> expiredEvents = null;
        Node<K, V> cur = head.next;
        while (cur != tail) {
            Node<K, V> next = cur.next;
            if (cur.isExpired(now)) {
                unlinkAndRemove(cur);
                if (expiredEvents == null) {
                    expiredEvents = new ArrayList<>();
                }
                expiredEvents.add(new EvictedEvent<>(cur.key, cur.value, EvictionReason.EXPIRED));
            }
            cur = next;
        }
        return expiredEvents;
    }

    private void unlinkAndRemove(Node<K, V> node) {
        index.remove(node.key);
        if (node.hasTtl) {
            expiringNodeCount--;
        }
        node.prev.next = node.next;
        node.next.prev = node.prev;
        node.prev = null;
        node.next = null;
    }

    private void appendToTail(Node<K, V> node) {
        Node<K, V> last = tail.prev;
        last.next = node;
        node.prev = last;
        node.next = tail;
        tail.prev = node;
    }

    private void moveToTail(Node<K, V> node) {
        if (node.next == tail) {
            return;
        }
        node.prev.next = node.next;
        node.next.prev = node.prev;
        appendToTail(node);
    }

    private void notifyEviction(EvictedEvent<K, V> event) {
        if (event == null || evictionListener == null) {
            return;
        }
        try {
            evictionListener.onEvict(event.key(), event.value(), event.reason());
        } catch (Exception | LinkageError ex) {
            log.warn("ateng-boot: ConcurrentLruCache 淘汰回调执行异常，已受控隔离: key={}, reason={}",
                    event.key(), event.reason(), ex);
        }
    }

    private void notifyEvictions(List<EvictedEvent<K, V>> events) {
        if (events == null || evictionListener == null) {
            return;
        }
        for (EvictedEvent<K, V> event : events) {
            notifyEviction(event);
        }
    }

    private static long safeDurationToNanos(Duration duration) {
        try {
            long nanos = duration.toNanos();
            return Math.min(nanos, MAX_SAFE_TTL_NANOS);
        } catch (ArithmeticException ex) {
            return MAX_SAFE_TTL_NANOS;
        }
    }

    private void unlockDefensively() {
        if (lock.isHeldByCurrentThread()) {
            lock.unlock();
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void rethrowUnchecked(Throwable ex) throws E {
        throw (E) ex;
    }

    private record EvictedEvent<K, V>(K key, V value, EvictionReason reason) {
    }

    private static final class InFlightComputation<V> {
        private final Thread ownerThread;
        private final CompletableFuture<V> future = new CompletableFuture<>();

        private InFlightComputation(Thread ownerThread) {
            this.ownerThread = ownerThread;
        }
    }

    private static final class Node<K, V> {
        private final K key;
        private V value;
        private long expireAtNanos;
        private boolean hasTtl;
        private Node<K, V> prev;
        private Node<K, V> next;

        private Node(K key, V value, long expireAtNanos, boolean hasTtl) {
            this.key = key;
            this.value = value;
            this.expireAtNanos = expireAtNanos;
            this.hasTtl = hasTtl;
        }

        private boolean isExpired(long nowNanos) {
            return hasTtl && (nowNanos - expireAtNanos) >= 0L;
        }
    }
}
