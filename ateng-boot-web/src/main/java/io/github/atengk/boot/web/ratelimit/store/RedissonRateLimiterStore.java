package io.github.atengk.boot.web.ratelimit.store;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.util.Assert;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 基于 RedissonClient {@link RScript} 与 1-RTT 原子连续令牌桶 Lua 脚本的分布式接口限流存储实现
 * <p>
 * 与 Tier 2（{@link RedisRateLimiterStore}）和 Tier 3（{@link InMemoryRateLimiterStore}）完全对齐连续令牌桶数学模型：
 * 1. 单次 1-RTT 原子完成配额计算、扣减、自适应 Idle TTL 刷新与精确 {@code Retry-After} 返回（彻底消除旧 RRateLimiter 5-RTT 与竞态）；
 * 2. 限流速率参数随每次请求传入脚本，配置变更即时生效（彻底解决 {@code trySetRate} 永不生效缺陷）；
 * 3. 显式绑定 {@link StringCodec#INSTANCE} 杜绝编解码错配，拒流零写放大。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RedissonRateLimiterStore implements RateLimiterStore {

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
    public boolean supportsAtomicResult() {
        return true;
    }

    @Override
    public boolean tryAcquire(String key, long count, long time, TimeUnit unit) {
        return tryAcquireWithResult(key, count, time, unit).acquired();
    }

    @Override
    public RateLimitResult tryAcquireWithResult(String key, long count, long time, TimeUnit unit) {
        Assert.hasText(key, "rate limiter key must not be blank");
        Objects.requireNonNull(unit, "time unit must not be null");
        if (count <= 0 || time <= 0) {
            return new RateLimitResult(true, Math.max(0L, count), 0L);
        }

        long windowMillis = Math.max(1L, unit.toMillis(time));
        long idleTtlMillis = RedisRateLimiterStore.resolveIdleTtlMillis(
                windowMillis, configuredIdleTtl, configuredMinIdleTtl);

        try {
            List<Object> raw = redissonClient.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_WRITE,
                    RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT,
                    RScript.ReturnType.MULTI,
                    Collections.singletonList(key),
                    String.valueOf(count),
                    String.valueOf(windowMillis),
                    "1",
                    String.valueOf(idleTtlMillis)
            );
            return RedisRateLimiterStore.parseLuaResult(raw, windowMillis);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 限流许可获取失败", e);
        }
    }

    @Override
    public void reset(String key) {
        Assert.hasText(key, "rate limiter key must not be blank");
        try {
            redissonClient.getBucket(key, StringCodec.INSTANCE).delete();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 限流状态重置失败", e);
        }
    }

    @Override
    public long getAvailablePermits(String key, long count, long time, TimeUnit unit) {
        long fullCount = RateLimiterStore.super.getAvailablePermits(key, count, time, unit);
        long windowMillis = Math.max(1L, unit.toMillis(time));
        try {
            Number available = redissonClient.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_ONLY,
                    RedisRateLimiterStore.READ_PERMITS_LUA_SCRIPT,
                    RScript.ReturnType.INTEGER,
                    Collections.singletonList(key),
                    String.valueOf(fullCount),
                    String.valueOf(windowMillis)
            );
            if (available == null) {
                return fullCount;
            }
            return Math.max(0L, Math.min(fullCount, available.longValue()));
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 限流剩余配额查询失败", e);
        }
    }
}
