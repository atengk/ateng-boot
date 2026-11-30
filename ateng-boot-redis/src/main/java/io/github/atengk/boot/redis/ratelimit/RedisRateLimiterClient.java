package io.github.atengk.boot.redis.ratelimit;

import org.redisson.api.RFuture;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateIntervalUnit;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 业务级分布式并发限流客户端
 * 基于 Redisson 原生令牌桶算法（RRateLimiter）实现，支持在定时任务、异步批处理与 RPC 外部调用中提供高平滑度限流保障，
 * 并在限流操作后自动异步刷新键族空闲过期时间（Idle TTL）
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RedisRateLimiterClient {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiterClient.class);
    private static final Duration DEFAULT_MIN_IDLE_TTL = Duration.ofSeconds(60);

    private final RedissonClient redissonClient;
    private final io.github.atengk.boot.redis.properties.RedisProperties redisProperties;

    public RedisRateLimiterClient(RedissonClient redissonClient) {
        this(redissonClient, null);
    }

    public RedisRateLimiterClient(RedissonClient redissonClient, io.github.atengk.boot.redis.properties.RedisProperties redisProperties) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.redisProperties = redisProperties;
    }

    /**
     * 解析并附加全局键名前缀（若配置）
     *
     * @param key 原始键名
     * @return 附加全局前缀后的完整键名
     */
    private String resolveKey(String key) {
        Assert.hasText(key, "key must not be blank");
        return redisProperties != null ? redisProperties.buildKey(key) : key;
    }

    /**
     * 尝试获取 1 个令牌（非阻塞，基于 Duration 窗口）
     *
     * @param key 限流键
     * @param rate 窗口速率（令牌数）
     * @param rateInterval 窗口时长
     * @return 是否成功获取令牌
     */
    public boolean tryAcquire(String key, long rate, Duration rateInterval) {
        return tryAcquire(key, rate, rateInterval, 1L);
    }

    /**
     * 尝试获取指定数量令牌（非阻塞，基于 Duration 窗口）
     *
     * @param key 限流键
     * @param rate 窗口速率（令牌数）
     * @param rateInterval 窗口时长
     * @param permits 请求令牌数量
     * @return 是否成功获取令牌
     */
    public boolean tryAcquire(String key, long rate, Duration rateInterval, long permits) {
        Assert.notNull(rateInterval, "rateInterval must not be null");
        String resolvedKey = resolveKey(key);
        RRateLimiter rateLimiter = initRateLimiter(resolvedKey, rate, rateInterval, RateType.OVERALL);
        boolean acquired = rateLimiter.tryAcquire(permits);
        refreshIdleTtl(rateLimiter, resolvedKey, rateInterval);
        return acquired;
    }

    /**
     * 尝试在指定超时时间内获取令牌（阻塞等待）
     *
     * @param key 限流键
     * @param rate 窗口速率（令牌数）
     * @param rateInterval 窗口时长
     * @param permits 请求令牌数量
     * @param timeout 最大等待超时时长
     * @return 是否在超时时间内成功获取令牌
     */
    public boolean tryAcquire(String key, long rate, Duration rateInterval, long permits, Duration timeout) {
        Assert.notNull(rateInterval, "rateInterval must not be null");
        Assert.notNull(timeout, "timeout must not be null");
        String resolvedKey = resolveKey(key);
        RRateLimiter rateLimiter = initRateLimiter(resolvedKey, rate, rateInterval, RateType.OVERALL);
        boolean acquired = rateLimiter.tryAcquire(permits, timeout);
        refreshIdleTtl(rateLimiter, resolvedKey, rateInterval);
        return acquired;
    }

    /**
     * 尝试在指定超时时间内获取令牌（兼容 TimeUnit）
     *
     * @param key 限流键
     * @param rate 窗口速率（令牌数）
     * @param rateInterval 窗口时长
     * @param permits 请求令牌数量
     * @param timeout 最大等待数值
     * @param timeUnit 超时单位
     * @return 是否在超时时间内成功获取令牌
     */
    public boolean tryAcquire(String key, long rate, Duration rateInterval, long permits, long timeout, TimeUnit timeUnit) {
        Assert.notNull(timeUnit, "timeUnit must not be null");
        return tryAcquire(key, rate, rateInterval, permits, Duration.ofMillis(timeUnit.toMillis(timeout)));
    }

    /**
     * 尝试获取 1 个令牌（兼容传统 RateIntervalUnit）
     */
    @SuppressWarnings("deprecation")
    public boolean tryAcquire(String key, long rate, long rateInterval, RateIntervalUnit intervalUnit) {
        Assert.notNull(intervalUnit, "intervalUnit must not be null");
        return tryAcquire(key, rate, Duration.ofMillis(intervalUnit.toMillis(rateInterval)), 1L);
    }

    /**
     * 尝试获取指定数量令牌（兼容传统 RateIntervalUnit）
     */
    @SuppressWarnings("deprecation")
    public boolean tryAcquire(String key, long rate, long rateInterval, RateIntervalUnit intervalUnit, long permits) {
        Assert.notNull(intervalUnit, "intervalUnit must not be null");
        return tryAcquire(key, rate, Duration.ofMillis(intervalUnit.toMillis(rateInterval)), permits);
    }

    /**
     * 阻塞获取 1 个令牌（基于 Duration 窗口）
     *
     * @param key 限流键
     * @param rate 窗口速率（令牌数）
     * @param rateInterval 窗口时长
     */
    public void acquire(String key, long rate, Duration rateInterval) {
        acquire(key, rate, rateInterval, 1L);
    }

    /**
     * 阻塞获取指定数量令牌（基于 Duration 窗口）
     *
     * @param key 限流键
     * @param rate 窗口速率（令牌数）
     * @param rateInterval 窗口时长
     * @param permits 请求令牌数量
     */
    public void acquire(String key, long rate, Duration rateInterval, long permits) {
        Assert.notNull(rateInterval, "rateInterval must not be null");
        String resolvedKey = resolveKey(key);
        RRateLimiter rateLimiter = initRateLimiter(resolvedKey, rate, rateInterval, RateType.OVERALL);
        rateLimiter.acquire(permits);
        refreshIdleTtl(rateLimiter, resolvedKey, rateInterval);
    }

    /**
     * 阻塞获取 1 个令牌（兼容传统 RateIntervalUnit）
     */
    @SuppressWarnings("deprecation")
    public void acquire(String key, long rate, long rateInterval, RateIntervalUnit intervalUnit) {
        Assert.notNull(intervalUnit, "intervalUnit must not be null");
        acquire(key, rate, Duration.ofMillis(intervalUnit.toMillis(rateInterval)), 1L);
    }

    /**
     * 阻塞获取指定数量令牌（兼容传统 RateIntervalUnit）
     */
    @SuppressWarnings("deprecation")
    public void acquire(String key, long rate, long rateInterval, RateIntervalUnit intervalUnit, long permits) {
        Assert.notNull(intervalUnit, "intervalUnit must not be null");
        acquire(key, rate, Duration.ofMillis(intervalUnit.toMillis(rateInterval)), permits);
    }

    /**
     * 获取当前可用剩余令牌数
     *
     * @param key 限流键
     * @return 可用令牌数
     */
    public long getAvailablePermits(String key) {
        String resolvedKey = resolveKey(key);
        return redissonClient.getRateLimiter(resolvedKey).availablePermits();
    }

    /**
     * 删除限流器状态配置
     *
     * @param key 限流键
     * @return 是否成功删除
     */
    public boolean delete(String key) {
        String resolvedKey = resolveKey(key);
        return redissonClient.getRateLimiter(resolvedKey).delete();
    }

    /**
     * 重置/清除限流器状态与令牌桶配置
     *
     * @param key 限流键
     * @return 是否成功重置
     */
    public boolean reset(String key) {
        return delete(key);
    }

    /**
     * 重置限流器状态并以新速率与时间窗口重新初始化
     *
     * @param key 限流键
     * @param rate 窗口速率（令牌数）
     * @param rateInterval 窗口时长
     * @return 是否成功设置新速率
     */
    public boolean reset(String key, long rate, Duration rateInterval) {
        Assert.hasText(key, "key must not be blank");
        Assert.isTrue(rate > 0, "rate must be greater than 0");
        Assert.notNull(rateInterval, "rateInterval must not be null");
        Assert.isTrue(!rateInterval.isZero() && !rateInterval.isNegative(), "rateInterval must be positive");

        delete(key);
        String resolvedKey = resolveKey(key);
        RRateLimiter rateLimiter = redissonClient.getRateLimiter(resolvedKey);
        boolean updated = rateLimiter.trySetRate(RateType.OVERALL, rate, rateInterval);
        if (updated) {
            refreshIdleTtl(rateLimiter, resolvedKey, rateInterval);
        }
        return updated;
    }

    /**
     * 获取或初始化底层 RRateLimiter 实例（基于 Duration）
     *
     * @param key 限流键
     * @param rate 窗口速率
     * @param rateInterval 时间区间 Duration
     * @param rateType 限流模式
     * @return RRateLimiter 实例
     */
    public RRateLimiter getRateLimiter(String key, long rate, Duration rateInterval, RateType rateType) {
        Assert.hasText(key, "key must not be blank");
        String resolvedKey = resolveKey(key);
        return initRateLimiter(resolvedKey, rate, rateInterval, rateType);
    }

    /**
     * 获取或初始化底层 RRateLimiter 实例（兼容传统 RateIntervalUnit）
     */
    @SuppressWarnings("deprecation")
    public RRateLimiter getRateLimiter(String key, long rate, long rateInterval,
                                       RateIntervalUnit intervalUnit, RateType rateType) {
        Assert.notNull(intervalUnit, "intervalUnit must not be null");
        return getRateLimiter(key, rate, Duration.ofMillis(intervalUnit.toMillis(rateInterval)), rateType);
    }

    private RRateLimiter initRateLimiter(String resolvedKey, long rate, Duration rateInterval, RateType rateType) {
        Assert.isTrue(rate > 0, "rate must be greater than 0");
        Assert.notNull(rateInterval, "rateInterval must not be null");
        Assert.isTrue(!rateInterval.isZero() && !rateInterval.isNegative(), "rateInterval must be positive");
        Assert.notNull(rateType, "rateType must not be null");

        RRateLimiter rateLimiter = redissonClient.getRateLimiter(resolvedKey);
        rateLimiter.trySetRate(rateType, rate, rateInterval);
        return rateLimiter;
    }

    private void refreshIdleTtl(RRateLimiter rateLimiter, String resolvedKey, Duration window) {
        Duration idleTtl = resolveIdleTtl(window);
        if (idleTtl == null || idleTtl.isZero() || idleTtl.isNegative()) {
            return;
        }
        try {
            RFuture<Boolean> future = rateLimiter.expireAsync(idleTtl);
            if (future != null) {
                future.whenComplete((res, ex) -> {
                    if (ex != null) {
                        log.debug("Async idle TTL refresh failed for rate limiter key [{}]: {}",
                                resolvedKey, ex.getMessage(), ex);
                    }
                });
            }
        } catch (Exception ex) {
            log.warn("Failed to schedule idle TTL refresh for rate limiter key [{}]: {}",
                    resolvedKey, ex.getMessage());
        }
    }

    private Duration resolveIdleTtl(Duration window) {
        io.github.atengk.boot.redis.properties.RedisProperties.RateLimitProperties rateLimitProps =
                redisProperties != null ? redisProperties.getRatelimit() : null;
        Duration configuredIdleTtl = rateLimitProps != null ? rateLimitProps.getIdleTtl() : null;
        if (configuredIdleTtl != null) {
            if (configuredIdleTtl.isZero() || configuredIdleTtl.isNegative()) {
                return null;
            }
            return (window != null && window.compareTo(configuredIdleTtl) > 0) ? window : configuredIdleTtl;
        }
        Duration configuredMinIdleTtl = rateLimitProps != null ? rateLimitProps.getMinIdleTtl() : DEFAULT_MIN_IDLE_TTL;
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
}
