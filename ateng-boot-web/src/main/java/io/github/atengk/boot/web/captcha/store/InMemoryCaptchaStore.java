package io.github.atengk.boot.web.captcha.store;

import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 纯 JDK 17 原生单机内存图形验证码存储实现
 * <p>
 * 复用 Core 原生 {@link ConcurrentLruCache} 实现 O(1) 有界 LRU 淘汰、单调时钟 {@link System#nanoTime()} 过期判定、
 * {@link java.util.concurrent.locks.ReentrantLock} 原子单次取删（零虚拟线程 Carrier Pinning）与 CAS 节流定期清理，
 * 彻底消除满容 O(N log N) 排序风暴与墙上时钟跳变缺陷。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-17
 */
public class InMemoryCaptchaStore implements CaptchaStore, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(InMemoryCaptchaStore.class);

    private static final int DEFAULT_MAX_CAPACITY = 100_000;
    private static final Duration DEFAULT_CLEAN_INTERVAL = Duration.ofSeconds(60);
    private static final long MIN_INTERVAL_NANOS = TimeUnit.MILLISECONDS.toNanos(1L);
    private static final long MAX_SAFE_NANOS = Long.MAX_VALUE / 4L;

    private final ConcurrentLruCache<String, String> cache;
    private final long cleanIntervalNanos;
    private final Executor executor;
    private final AtomicLong lastCleanNanos = new AtomicLong(System.nanoTime());

    public InMemoryCaptchaStore() {
        this(DEFAULT_MAX_CAPACITY, DEFAULT_CLEAN_INTERVAL, null);
    }

    public InMemoryCaptchaStore(int maxCapacity, Duration cleanInterval) {
        this(maxCapacity, cleanInterval, null);
    }

    public InMemoryCaptchaStore(int maxCapacity, Duration cleanInterval, Executor executor) {
        int effectiveCap = maxCapacity > 0 ? maxCapacity : DEFAULT_MAX_CAPACITY;
        this.cache = new ConcurrentLruCache<>(effectiveCap);
        Duration interval = cleanInterval != null && !cleanInterval.isZero() && !cleanInterval.isNegative()
                ? cleanInterval
                : DEFAULT_CLEAN_INTERVAL;
        this.cleanIntervalNanos = Math.max(MIN_INTERVAL_NANOS, safeDurationToNanos(interval));
        this.executor = executor;
    }

    @Override
    public void save(String key, String answer, Duration ttl) {
        validateKey(key);
        if (answer == null || answer.isBlank()) {
            throw new IllegalArgumentException("Captcha answer must not be blank");
        }
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("Captcha ttl must be positive");
        }

        triggerLazyCleanup(System.nanoTime());
        Duration safeTtl = ttl.toMillis() < 1L ? Duration.ofMillis(1L) : ttl;
        cache.put(key, answer, safeTtl);
    }

    @Override
    public String getAndDelete(String key) {
        validateKey(key);
        triggerLazyCleanup(System.nanoTime());
        // ConcurrentLruCache#remove 在内部锁中原子完成过期判定、移除并返回有效值，确保严格一次消费
        return cache.remove(key);
    }

    @Override
    public void delete(String key) {
        validateKey(key);
        cache.remove(key);
    }

    /**
     * 返回当前有效缓存条目总数（主要用于运维观测与测试验证）
     *
     * @return 条目数
     */
    public int size() {
        return cache.size();
    }

    private void validateKey(String key) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("Captcha key must not be blank");
        }
    }

    private void triggerLazyCleanup(long nowNanos) {
        long last = lastCleanNanos.get();
        if ((nowNanos - last) > cleanIntervalNanos && lastCleanNanos.compareAndSet(last, nowNanos)) {
            if (executor != null) {
                try {
                    executor.execute(this::cleanExpiredEntries);
                } catch (Exception ex) {
                    log.warn("Failed to dispatch async captcha cleanup task, executing synchronously", ex);
                    cleanExpiredEntries();
                }
            } else {
                cleanExpiredEntries();
            }
        }
    }

    private void cleanExpiredEntries() {
        try {
            cache.cleanUp();
        } catch (Exception ex) {
            log.error("Captcha 内存缓存清理异常: {}", ex.getMessage(), ex);
        }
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
}
