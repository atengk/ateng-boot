package io.github.atengk.boot.web.ratelimit.store;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.util.Assert;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 基于 StringRedisTemplate 与 1-RTT 原子连续令牌桶 Lua 脚本的分布式接口限流存储实现
 * <p>
 * 使用 Redis 服务端权威时钟 {@code redis.call('TIME')} 彻底消除多节点时钟偏移；亚毫秒窗口保底 {@code 1ms} 防除零 NaN 毒化；
 * 拒流路径零写放大且不续期 TTL；单次脚本执行同时返回 {@code {acquired, remaining, retryAfterMs}} 并支持限流参数变更即时生效。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RedisRateLimiterStore implements RateLimiterStore {

    /**
     * 1-RTT 原子连续令牌桶脚本（Redis/Redisson 共享统一数学语义）
     * 返回三元数组：{acquired(1/0), remaining, retryAfterMs}
     */
    static final String TOKEN_BUCKET_LUA_SCRIPT = """
            if redis.replicate_commands then
                redis.replicate_commands()
            end
            local key = KEYS[1]
            local max_tokens = tonumber(ARGV[1])
            local window_ms = math.max(1, tonumber(ARGV[2]))
            local requested = math.max(1, tonumber(ARGV[3]))
            local idle_ttl_ms = tonumber(ARGV[4])

            local time_arr = redis.call('TIME')
            local now_ms = tonumber(time_arr[1]) * 1000 + math.floor(tonumber(time_arr[2]) / 1000)

            local info = redis.call('HMGET', key, 'tokens', 'last_time')
            local current_tokens = tonumber(info[1])
            local last_time = tonumber(info[2])

            if not current_tokens or not last_time then
                current_tokens = max_tokens
                last_time = now_ms
            else
                if current_tokens > max_tokens then
                    current_tokens = max_tokens
                end
                local elapsed = math.max(0, now_ms - last_time)
                if elapsed > 0 then
                    local generated = elapsed * (max_tokens / window_ms)
                    current_tokens = math.min(max_tokens, current_tokens + generated)
                    last_time = now_ms
                end
            end

            if current_tokens >= requested then
                current_tokens = current_tokens - requested
                redis.call('HMSET', key, 'tokens', string.format('%.6f', current_tokens), 'last_time', tostring(last_time))
                if idle_ttl_ms and idle_ttl_ms > 0 then
                    redis.call('PEXPIRE', key, idle_ttl_ms)
                end
                local remaining = math.max(0, math.floor(current_tokens))
                return {1, remaining, 0}
            else
                local deficit = requested - current_tokens
                local retry_after_ms = math.max(1, math.ceil(deficit * window_ms / max_tokens))
                return {0, 0, retry_after_ms}
            end
            """;

    static final String READ_PERMITS_LUA_SCRIPT = """
            local key = KEYS[1]
            local max_tokens = tonumber(ARGV[1])
            local window_ms = math.max(1, tonumber(ARGV[2]))

            local time_arr = redis.call('TIME')
            local now_ms = tonumber(time_arr[1]) * 1000 + math.floor(tonumber(time_arr[2]) / 1000)

            local info = redis.call('HMGET', key, 'tokens', 'last_time')
            local current_tokens = tonumber(info[1])
            local last_time = tonumber(info[2])

            if not current_tokens or not last_time then
                return max_tokens
            end

            if current_tokens > max_tokens then
                current_tokens = max_tokens
            end
            local elapsed = math.max(0, now_ms - last_time)
            if elapsed > 0 then
                local generated = elapsed * (max_tokens / window_ms)
                current_tokens = math.min(max_tokens, current_tokens + generated)
            end

            return math.max(0, math.floor(current_tokens))
            """;

    private static final Duration DEFAULT_MIN_IDLE_TTL = Duration.ofSeconds(60);

    private final StringRedisTemplate redisTemplate;
    private final Duration configuredIdleTtl;
    private final Duration configuredMinIdleTtl;
    @SuppressWarnings("rawtypes")
    private final RedisScript<List> tokenBucketScript;
    private final RedisScript<Long> readPermitsScript;

    public RedisRateLimiterStore(StringRedisTemplate redisTemplate) {
        this(redisTemplate, null);
    }

    public RedisRateLimiterStore(StringRedisTemplate redisTemplate, RateLimiterProperties properties) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.configuredIdleTtl = properties != null ? properties.getIdleTtl() : null;
        this.configuredMinIdleTtl = properties != null ? properties.getMinIdleTtl() : DEFAULT_MIN_IDLE_TTL;
        this.tokenBucketScript = new DefaultRedisScript<>(TOKEN_BUCKET_LUA_SCRIPT, List.class);
        this.readPermitsScript = new DefaultRedisScript<>(READ_PERMITS_LUA_SCRIPT, Long.class);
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
        long idleTtlMillis = resolveIdleTtlMillis(windowMillis, configuredIdleTtl, configuredMinIdleTtl);

        try {
            List<?> raw = redisTemplate.execute(
                    tokenBucketScript,
                    Collections.singletonList(key),
                    String.valueOf(count),
                    String.valueOf(windowMillis),
                    "1",
                    String.valueOf(idleTtlMillis)
            );
            return parseLuaResult(raw, windowMillis);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redis 限流许可获取失败", e);
        }
    }

    @Override
    public void reset(String key) {
        Assert.hasText(key, "rate limiter key must not be blank");
        try {
            redisTemplate.delete(key);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redis 限流状态重置失败", e);
        }
    }

    @Override
    public long getAvailablePermits(String key, long count, long time, TimeUnit unit) {
        long fullCount = RateLimiterStore.super.getAvailablePermits(key, count, time, unit);
        long windowMillis = Math.max(1L, unit.toMillis(time));

        try {
            Long result = redisTemplate.execute(
                    readPermitsScript,
                    Collections.singletonList(key),
                    String.valueOf(fullCount),
                    String.valueOf(windowMillis)
            );
            if (result == null) {
                return fullCount;
            }
            return Math.max(0L, Math.min(fullCount, result));
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redis 限流剩余配额查询失败", e);
        }
    }

    static RateLimitResult parseLuaResult(List<?> raw, long fallbackWindowMillis) {
        if (raw == null || raw.isEmpty()) {
            return new RateLimitResult(false, 0L, Math.max(1L, fallbackWindowMillis));
        }
        long acquiredFlag = toLong(raw.get(0), 0L);
        long remaining = raw.size() > 1 ? toLong(raw.get(1), 0L) : 0L;
        long retryAfterMs = raw.size() > 2 ? toLong(raw.get(2), 0L) : (acquiredFlag == 1L ? 0L : Math.max(1L, fallbackWindowMillis));
        boolean acquired = acquiredFlag == 1L;
        return new RateLimitResult(acquired, Math.max(0L, remaining), acquired ? 0L : Math.max(1L, retryAfterMs));
    }

    static long resolveIdleTtlMillis(long windowMillis, Duration configuredIdleTtl, Duration configuredMinIdleTtl) {
        if (configuredIdleTtl != null) {
            if (configuredIdleTtl.isZero() || configuredIdleTtl.isNegative()) {
                return 0L;
            }
            long explicitMs = configuredIdleTtl.toMillis();
            return Math.max(windowMillis, explicitMs);
        }
        long floorMs = 0L;
        if (configuredMinIdleTtl != null && !configuredMinIdleTtl.isZero() && !configuredMinIdleTtl.isNegative()) {
            floorMs = configuredMinIdleTtl.toMillis();
        }
        long doubled = windowMillis > Long.MAX_VALUE / 2L ? Long.MAX_VALUE : windowMillis * 2L;
        return Math.max(doubled, floorMs);
    }

    private static long toLong(Object val, long defaultVal) {
        if (val instanceof Number n) {
            return n.longValue();
        }
        if (val instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ignored) {
                return defaultVal;
            }
        }
        return defaultVal;
    }
}
