package io.github.atengk.boot.social.provider;

import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;

/**
 * 基于 {@link StringRedisTemplate} 的分布式企业微信 {@code access_token} 缓存实现
 *
 * @author Ateng
 * @since 2026-12-07
 */
public class RedisWecomAccessTokenStore implements WecomAccessTokenStore {

    private static final String DEFAULT_KEY_PREFIX = "social:wecom:access_token:";

    private final StringRedisTemplate redisTemplate;
    private final String keyPrefix;

    public RedisWecomAccessTokenStore(StringRedisTemplate redisTemplate) {
        this(redisTemplate, DEFAULT_KEY_PREFIX);
    }

    public RedisWecomAccessTokenStore(StringRedisTemplate redisTemplate, String keyPrefix) {
        if (redisTemplate == null) {
            throw new IllegalArgumentException("StringRedisTemplate 不能为空");
        }
        this.redisTemplate = redisTemplate;
        this.keyPrefix = (keyPrefix != null && !keyPrefix.isBlank()) ? keyPrefix : DEFAULT_KEY_PREFIX;
    }

    @Override
    public String get(String cacheKey) {
        if (cacheKey == null || cacheKey.isBlank()) {
            return null;
        }
        return redisTemplate.opsForValue().get(buildKey(cacheKey));
    }

    @Override
    public void put(String cacheKey, String accessToken, Duration ttl) {
        if (cacheKey == null || cacheKey.isBlank()
                || accessToken == null || accessToken.isBlank()
                || ttl == null || ttl.isNegative() || ttl.isZero()) {
            return;
        }
        redisTemplate.opsForValue().set(buildKey(cacheKey), accessToken, ttl);
    }

    @Override
    public void evict(String cacheKey) {
        if (cacheKey == null || cacheKey.isBlank()) {
            return;
        }
        redisTemplate.delete(buildKey(cacheKey));
    }

    private String buildKey(String cacheKey) {
        return keyPrefix + cacheKey;
    }
}
