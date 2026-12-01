package io.github.atengk.boot.web.ratelimit.store;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties;
import org.redisson.api.RFuture;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 基于 RedissonClient 的分布式接口限流存储实现
 * 使用 RRateLimiter 原生集群令牌桶，并在令牌操作后异步刷新键族空闲过期时间（Idle TTL）
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RedissonRateLimiterStore implements RateLimiterStore {

    private static final Logger log = LoggerFactory.getLogger(RedissonRateLimiterStore.class);
    private static final Duration DEFAULT_MIN_IDLE_TTL = Duration.ofSeconds(60);

    private final RedissonClient redissonClient;
    private final Duration configuredIdleTtl;
    private final Duration configuredMinIdleTtl;

    public RedissonRateLimiterStore(RedissonClient redissonClient) {
        this(redissonClient, null);
    }

    public RedissonRateLimiterStore(RedissonClient redissonClient, RateLimiterProperties properties) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.configuredIdleTtl = properties != null ? properties.getIdleTtl() : null;
        this.configuredMinIdleTtl = properties != null ? properties.getMinIdleTtl() : DEFAULT_MIN_IDLE_TTL;
    }

    @Override
    public boolean tryAcquire(String key, long count, long time, TimeUnit unit) {
        Assert.hasText(key, "rate limiter key must not be blank");
        Objects.requireNonNull(unit, "time unit must not be null");
        if (count <= 0 || time <= 0) {
            return true;
        }

        Duration window = Duration.ofMillis(unit.toMillis(time));
        try {
            RRateLimiter rateLimiter = redissonClient.getRateLimiter(key);
            rateLimiter.trySetRate(RateType.OVERALL, count, window);
            boolean acquired = rateLimiter.tryAcquire(1);
            refreshIdleTtl(rateLimiter, key, resolveIdleTtl(window));
            return acquired;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson rate limiter tryAcquire failed: " + e.getMessage(), e);
        }
    }

    private Duration resolveIdleTtl(Duration window) {
        if (configuredIdleTtl != null) {
            if (configuredIdleTtl.isZero() || configuredIdleTtl.isNegative()) {
                return null;
            }
            return (window != null && window.compareTo(configuredIdleTtl) > 0) ? window : configuredIdleTtl;
        }
        Duration effectiveMin = configuredMinIdleTtl != null ? configuredMinIdleTtl : DEFAULT_MIN_IDLE_TTL;
        Duration floor = (effectiveMin.isZero() || effectiveMin.isNegative()) ? Duration.ZERO : effectiveMin;
        if (window == null || window.isZero() || window.isNegative()) {
            return floor.isZero() ? null : floor;
        }
        Duration doubled = window.toMillis() > Long.MAX_VALUE / 2
                ? Duration.ofMillis(Long.MAX_VALUE)
                : window.multipliedBy(2);
        Duration resolved = doubled.compareTo(floor) >= 0 ? doubled : floor;
        return resolved.isZero() ? null : resolved;
    }

    private void refreshIdleTtl(RRateLimiter rateLimiter, String key, Duration idleTtl) {
        if (idleTtl == null || idleTtl.isZero() || idleTtl.isNegative()) {
            return;
        }
        try {
            RFuture<Boolean> future = rateLimiter.expireAsync(idleTtl);
            if (future != null) {
                future.whenComplete((res, ex) -> {
                    if (ex != null) {
                        log.debug("Async idle TTL refresh failed for rate limiter key [{}]: {}", key, ex.getMessage(), ex);
                    }
                });
            }
        } catch (Exception ex) {
            log.warn("Failed to schedule idle TTL refresh for rate limiter key [{}]: {}", key, ex.getMessage());
        }
    }

    @Override
    public void reset(String key) {
        Assert.hasText(key, "rate limiter key must not be blank");
        try {
            RRateLimiter rateLimiter = redissonClient.getRateLimiter(key);
            rateLimiter.delete();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson rate limiter reset failed: " + e.getMessage(), e);
        }
    }

    @Override
    public long getAvailablePermits(String key, long count, long time, TimeUnit unit) {
        long fullCount = RateLimiterStore.super.getAvailablePermits(key, count, time, unit);
        try {
            RRateLimiter rateLimiter = redissonClient.getRateLimiter(key);
            if (!rateLimiter.isExists()) {
                return fullCount;
            }
            long available = rateLimiter.availablePermits();
            return Math.max(0L, Math.min(fullCount, available));
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson rate limiter getAvailablePermits failed: " + e.getMessage(), e);
        }
    }
}
