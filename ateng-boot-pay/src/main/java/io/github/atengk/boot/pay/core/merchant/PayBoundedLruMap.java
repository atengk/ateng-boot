package io.github.atengk.boot.pay.core.merchant;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * 基于 {@link ReentrantLock} 的虚拟线程安全有界 LRU 缓存容器
 * <p>
 * 在容量触顶写入时优先惰性清理过期条目，随后按 LRU 访问顺序淘汰最久未访问条目，
 * 避免高并发多租户动态加载场景下的内存无界增长与虚拟线程 Carrier Pinning。
 * </p>
 *
 * @param <K> 键类型
 * @param <V> 值类型
 * @author Ateng
 * @since 2026-12-16
 */
final class PayBoundedLruMap<K, V> {

    private static final int FULL_SWEEP_SIZE_THRESHOLD = 512;
    private static final int BOUNDED_SWEEP_LIMIT = 256;

    private final int maxEntries;
    private final ReentrantLock lock = new ReentrantLock();
    private final LinkedHashMap<K, V> storage = new LinkedHashMap<>(16, 0.75f, true);

    PayBoundedLruMap(int maxEntries) {
        this.maxEntries = maxEntries > 0 ? maxEntries : 1024;
    }

    <R> R withLock(Function<StorageView<K, V>, R> action) {
        lock.lock();
        try {
            return action.apply(new StorageView<>() {
                @Override
                public V get(K key) {
                    return storage.get(key);
                }

                @Override
                public V put(K key, V value, Predicate<V> expiredPredicate) {
                    return putWithEvict(key, value, expiredPredicate);
                }

                @Override
                public V remove(K key) {
                    return storage.remove(key);
                }

                @Override
                public void clear() {
                    storage.clear();
                }

                @Override
                public int size() {
                    return storage.size();
                }
            });
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    V remove(K key) {
        return withLock(view -> view.remove(key));
    }

    void clear() {
        withLock(view -> {
            view.clear();
            return null;
        });
    }

    int size() {
        return withLock(StorageView::size);
    }

    private V putWithEvict(K key, V value, Predicate<V> expiredPredicate) {
        V previous = storage.put(key, value);
        if (storage.size() <= maxEntries) {
            return previous;
        }
        if (expiredPredicate != null) {
            int remainingChecks = storage.size() <= FULL_SWEEP_SIZE_THRESHOLD
                    ? storage.size()
                    : BOUNDED_SWEEP_LIMIT;
            Iterator<Map.Entry<K, V>> iterator = storage.entrySet().iterator();
            while (iterator.hasNext() && remainingChecks > 0 && storage.size() > maxEntries) {
                Map.Entry<K, V> entry = iterator.next();
                remainingChecks--;
                if (!entry.getKey().equals(key) && expiredPredicate.test(entry.getValue())) {
                    iterator.remove();
                }
            }
        }
        Iterator<Map.Entry<K, V>> lruIterator = storage.entrySet().iterator();
        while (storage.size() > maxEntries && lruIterator.hasNext()) {
            Map.Entry<K, V> eldest = lruIterator.next();
            if (!eldest.getKey().equals(key)) {
                lruIterator.remove();
            } else if (storage.size() == 1) {
                break;
            }
        }
        return previous;
    }

    interface StorageView<K, V> {
        V get(K key);

        V put(K key, V value, Predicate<V> expiredPredicate);

        V remove(K key);

        void clear();

        int size();
    }
}
