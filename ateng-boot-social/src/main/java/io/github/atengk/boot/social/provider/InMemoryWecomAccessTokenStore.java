package io.github.atengk.boot.social.provider;

import io.github.atengk.boot.social.support.BoundedTtlStore;

import java.time.Clock;
import java.time.Duration;

/**
 * 基于纯 JDK 17 {@link BoundedTtlStore} 的单机内存企业微信 {@code access_token} 缓存实现
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class InMemoryWecomAccessTokenStore implements WecomAccessTokenStore {

    private static final long DEFAULT_MAX_SIZE = 10_000L;
    private static final Duration DEFAULT_TTL = Duration.ofMinutes(115);

    private final BoundedTtlStore<String> store;

    public InMemoryWecomAccessTokenStore() {
        this(DEFAULT_MAX_SIZE, Clock.systemUTC());
    }

    public InMemoryWecomAccessTokenStore(long maxSize) {
        this(maxSize, Clock.systemUTC());
    }

    public InMemoryWecomAccessTokenStore(long maxSize, Clock clock) {
        this.store = new BoundedTtlStore<>(maxSize > 0 ? maxSize : DEFAULT_MAX_SIZE, DEFAULT_TTL, clock);
    }

    @Override
    public String get(String cacheKey) {
        return store.get(cacheKey);
    }

    @Override
    public void put(String cacheKey, String accessToken, Duration ttl) {
        if (cacheKey == null || cacheKey.isBlank()
                || accessToken == null || accessToken.isBlank()
                || ttl == null || ttl.isNegative() || ttl.isZero()) {
            return;
        }
        store.put(cacheKey, accessToken, ttl);
    }

    @Override
    public void evict(String cacheKey) {
        store.remove(cacheKey);
    }

    /**
     * 清空全部企业微信令牌缓存条目
     */
    public void clear() {
        store.clear();
    }

    /**
     * 获取当前未过期的缓存条目数量
     *
     * @return 当前有效缓存条目数
     */
    public int size() {
        return store.size();
    }
}
