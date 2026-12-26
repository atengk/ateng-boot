package io.github.atengk.boot.redis.ratelimit;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.ratelimit.model.RateLimitResult;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RScript;
import org.redisson.api.RateIntervalUnit;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 业务级分布式并发限流客户端
 * <p>
 * 全面升级为 1-RTT 单 Key Hash 连续令牌桶 Lua 引擎（与 {@code ateng-boot-web} 统一数学模型）：
 * <ul>
 *     <li>单次 {@code EVALSHA} 原子完成服务端权威时钟（{@code redis.call('TIME')}）令牌补充、扣减、自适应 Idle TTL 续期与精确结果返回；</li>
 *     <li>限流速率与窗口随每次请求传入脚本，配置变更即时生效（彻底根治旧 {@code RRateLimiter.trySetRate} 永不生效缺陷）；</li>
 *     <li>拒流路径零写放大且不延长空闲 TTL，精准返回 {@link RateLimitResult}（含 {@code remaining}、{@code retryAfterMillis} 与 {@code resetEpochMillis}）；</li>
 *     <li>阻塞 {@code acquire} 强制绑定 {@code maxAcquireWait} 上限防线程无界挂起，全链路 SDK 异常统一因果转译为 {@link BusinessException}；</li>
 *     <li>保留 {@link #getRateLimiter} 原生 Redisson 逃生舱保障高级场景向后兼容。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RedisRateLimiterClient {

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiterClient.class);
    private static final Duration DEFAULT_MIN_IDLE_TTL = Duration.ofSeconds(60);
    private static final Duration DEFAULT_MAX_ACQUIRE_WAIT = Duration.ofSeconds(30);
    private static final String DEFAULT_LIMIT_MESSAGE = "请求过于频繁，请稍后再试";

    /**
     * 1-RTT 单键 Hash 原子连续令牌桶 Lua 脚本
     * 返回五元数组：{acquired(1/0), remaining, limit, retryAfterMs, resetEpochMs}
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
                redis.call('HMSET', key, 'tokens', string.format('%.6f', current_tokens), 'last_time', tostring(last_time), 'rate', tostring(max_tokens), 'interval_ms', tostring(window_ms))
                if idle_ttl_ms and idle_ttl_ms > 0 then
                    redis.call('PEXPIRE', key, idle_ttl_ms)
                end
                local remaining = math.max(0, math.floor(current_tokens))
                local missing = math.max(0, max_tokens - current_tokens)
                local refill_ms = math.ceil(missing * window_ms / max_tokens)
                return {1, remaining, max_tokens, 0, now_ms + refill_ms}
            else
                local deficit = requested - current_tokens
                local retry_after_ms = math.max(1, math.ceil(deficit * window_ms / max_tokens))
                local missing = math.max(0, max_tokens - current_tokens)
                local refill_ms = math.ceil(missing * window_ms / max_tokens)
                return {0, math.max(0, math.floor(current_tokens)), max_tokens, retry_after_ms, now_ms + refill_ms}
            end
            """;

    /**
     * 只读探查当前可用令牌数 Lua 脚本（支持不传 rate/interval 时读取桶内最近持久化参数）
     */
    static final String READ_PERMITS_LUA_SCRIPT = """
            local key = KEYS[1]
            local arg_rate = tonumber(ARGV[1])
            local arg_window = tonumber(ARGV[2])

            local info = redis.call('HMGET', key, 'tokens', 'last_time', 'rate', 'interval_ms')
            local current_tokens = tonumber(info[1])
            local last_time = tonumber(info[2])
            local stored_rate = tonumber(info[3])
            local stored_window = tonumber(info[4])

            local max_tokens = (arg_rate and arg_rate > 0) and arg_rate or stored_rate
            local window_ms = (arg_window and arg_window > 0) and arg_window or stored_window

            if not max_tokens or not window_ms or window_ms <= 0 then
                return 0
            end
            if not current_tokens or not last_time then
                return max_tokens
            end

            local time_arr = redis.call('TIME')
            local now_ms = tonumber(time_arr[1]) * 1000 + math.floor(tonumber(time_arr[2]) / 1000)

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

    /**
     * 原子重置/更新限流参数脚本（满桶写入新速率与窗口并刷新空闲 TTL）
     */
    static final String RESET_BUCKET_LUA_SCRIPT = """
            if redis.replicate_commands then
                redis.replicate_commands()
            end
            local key = KEYS[1]
            local max_tokens = tonumber(ARGV[1])
            local window_ms = math.max(1, tonumber(ARGV[2]))
            local idle_ttl_ms = tonumber(ARGV[3])

            local time_arr = redis.call('TIME')
            local now_ms = tonumber(time_arr[1]) * 1000 + math.floor(tonumber(time_arr[2]) / 1000)
            redis.call('HMSET', key, 'tokens', string.format('%.6f', max_tokens), 'last_time', tostring(now_ms), 'rate', tostring(max_tokens), 'interval_ms', tostring(window_ms))
            if idle_ttl_ms and idle_ttl_ms > 0 then
                redis.call('PEXPIRE', key, idle_ttl_ms)
            end
            return 1
            """;

    private final RedissonClient redissonClient;
    private final RedisProperties redisProperties;
    private final RedisMetricsRecorder metricsRecorder;

    public RedisRateLimiterClient(RedissonClient redissonClient) {
        this(redissonClient, null, RedisMetricsRecorder.NOOP);
    }

    public RedisRateLimiterClient(RedissonClient redissonClient, RedisProperties redisProperties) {
        this(redissonClient, redisProperties, RedisMetricsRecorder.NOOP);
    }

    public RedisRateLimiterClient(RedissonClient redissonClient,
                                  RedisProperties redisProperties,
                                  RedisMetricsRecorder metricsRecorder) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
        this.redisProperties = redisProperties;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
    }

    /**
     * 解析并附加全局 key-prefix 与限流模块前缀（默认 {@code ratelimit:}）
     */
    public String resolveKey(String key) {
        Assert.hasText(key, "key must not be blank");
        String trimmed = key.trim();
        if (redisProperties == null) {
            return trimmed;
        }
        String modulePrefix = redisProperties.getRatelimit() != null
                ? redisProperties.getRatelimit().getPrefix()
                : RedisProperties.RateLimitProperties.DEFAULT_PREFIX;
        return redisProperties.buildKey(modulePrefix, trimmed);
    }

    // ==================== 1. 核心 1-RTT 令牌桶判定 API ====================

    /**
     * 1-RTT 非阻塞原子获取 1 枚令牌并返回完整限流结果
     */
    public RateLimitResult tryAcquireWithResult(String key, long rate, Duration rateInterval) {
        return tryAcquireWithResult(key, rate, rateInterval, 1L);
    }

    /**
     * 1-RTT 非阻塞原子获取指定数量令牌并返回完整限流结果（含剩余配额与精确 Retry-After）
     */
    public RateLimitResult tryAcquireWithResult(String key, long rate, Duration rateInterval, long permits) {
        validateRateArgs(key, rate, rateInterval, permits);
        String resolvedKey = resolveKey(key);
        long windowMillis = validateWindowMillis(rateInterval);
        long idleTtlMillis = resolveIdleTtlMillis(windowMillis);

        try {
            List<Object> raw = redissonClient.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_WRITE,
                    TOKEN_BUCKET_LUA_SCRIPT,
                    RScript.ReturnType.MULTI,
                    Collections.singletonList(resolvedKey),
                    String.valueOf(rate),
                    String.valueOf(windowMillis),
                    String.valueOf(permits),
                    String.valueOf(idleTtlMillis)
            );
            RateLimitResult result = parseLuaResult(raw, rate, windowMillis);
            metricsRecorder.recordRateLimit(result.acquired() ? "allowed" : "rejected");
            return result;
        } catch (Exception e) {
            metricsRecorder.recordRateLimit("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 限流许可获取底层异常: key=" + resolvedKey + ", error=" + e.getMessage(), e);
        }
    }

    public boolean tryAcquire(String key, long rate, Duration rateInterval) {
        return tryAcquireWithResult(key, rate, rateInterval, 1L).acquired();
    }

    public boolean tryAcquire(String key, long rate, Duration rateInterval, long permits) {
        return tryAcquireWithResult(key, rate, rateInterval, permits).acquired();
    }

    /**
     * 带最大等待超时的平滑等待令牌获取（依据脚本返回的精确 retryAfterMillis 智能短睡，不浪费额外 RTT）
     */
    public boolean tryAcquire(String key, long rate, Duration rateInterval, long permits, Duration timeout) {
        validateRateArgs(key, rate, rateInterval, permits);
        Assert.notNull(timeout, "timeout must not be null");
        Assert.isTrue(!timeout.isNegative(), "timeout must not be negative");

        if (timeout.isZero()) {
            return tryAcquireWithResult(key, rate, rateInterval, permits).acquired();
        }

        long deadlineNanos = System.nanoTime() + timeout.toNanos();
        while (true) {
            RateLimitResult result = tryAcquireWithResult(key, rate, rateInterval, permits);
            if (result.acquired()) {
                return true;
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0L) {
                return false;
            }
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(remainingNanos);
            if (remainingMs <= 0L) {
                return false;
            }
            long waitMs = Math.min(Math.max(1L, result.retryAfterMillis()), remainingMs);
            if (result.retryAfterMillis() > remainingMs) {
                // 下一次补足令牌所需时间已超出剩余等待预算，提前终止避免无意义空等
                return false;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(waitMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                metricsRecorder.recordRateLimit("error");
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                        "等待分布式限流令牌被线程中断: key=" + key, e);
            }
        }
    }

    public boolean tryAcquire(String key, long rate, Duration rateInterval, long permits, long timeout, TimeUnit timeUnit) {
        Assert.notNull(timeUnit, "timeUnit must not be null");
        Assert.isTrue(timeout >= 0, "timeout must not be negative");
        return tryAcquire(key, rate, rateInterval, permits, Duration.ofMillis(timeUnit.toMillis(timeout)));
    }

    @SuppressWarnings("deprecation")
    public boolean tryAcquire(String key, long rate, long rateInterval, RateIntervalUnit intervalUnit) {
        Assert.notNull(intervalUnit, "intervalUnit must not be null");
        Assert.isTrue(rateInterval > 0, "rateInterval must be positive");
        return tryAcquire(key, rate, Duration.ofMillis(intervalUnit.toMillis(rateInterval)), 1L);
    }

    @SuppressWarnings("deprecation")
    public boolean tryAcquire(String key, long rate, long rateInterval, RateIntervalUnit intervalUnit, long permits) {
        Assert.notNull(intervalUnit, "intervalUnit must not be null");
        Assert.isTrue(rateInterval > 0, "rateInterval must be positive");
        return tryAcquire(key, rate, Duration.ofMillis(intervalUnit.toMillis(rateInterval)), permits);
    }

    /**
     * 有界阻塞获取 1 枚令牌（受 {@code ateng.boot.redis.ratelimit.max-acquire-wait} 上限保护，超时抛出 429 业务异常防线程挂死）
     */
    public void acquire(String key, long rate, Duration rateInterval) {
        acquire(key, rate, rateInterval, 1L);
    }

    /**
     * 有界阻塞获取指定数量令牌（受 {@code maxAcquireWait} 上限保护，超时抛出 429 业务异常杜绝无界挂起）
     */
    public void acquire(String key, long rate, Duration rateInterval, long permits) {
        Duration maxWait = resolveMaxAcquireWait();
        boolean acquired = tryAcquire(key, rate, rateInterval, permits, maxWait);
        if (!acquired) {
            throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS,
                    "阻塞等待限流令牌超时（上限 " + maxWait.toMillis() + "ms）: key=" + key);
        }
    }

    @SuppressWarnings("deprecation")
    public void acquire(String key, long rate, long rateInterval, RateIntervalUnit intervalUnit) {
        Assert.notNull(intervalUnit, "intervalUnit must not be null");
        Assert.isTrue(rateInterval > 0, "rateInterval must be positive");
        acquire(key, rate, Duration.ofMillis(intervalUnit.toMillis(rateInterval)), 1L);
    }

    @SuppressWarnings("deprecation")
    public void acquire(String key, long rate, long rateInterval, RateIntervalUnit intervalUnit, long permits) {
        Assert.notNull(intervalUnit, "intervalUnit must not be null");
        Assert.isTrue(rateInterval > 0, "rateInterval must be positive");
        acquire(key, rate, Duration.ofMillis(intervalUnit.toMillis(rateInterval)), permits);
    }

    // ==================== 2. 函数式受管执行门面 (execute) ====================

    public <T, E extends Throwable> T execute(String key, long rate, Duration rateInterval,
                                              RateLimitSupplier<T, E> supplier) throws E {
        return execute(key, rate, rateInterval, 1L, Duration.ZERO, null, supplier, null);
    }

    public <T, E extends Throwable> T execute(String key, long rate, Duration rateInterval,
                                              RateLimitSupplier<T, E> supplier,
                                              RateLimitSupplier<T, E> fallback) throws E {
        return execute(key, rate, rateInterval, 1L, Duration.ZERO, null, supplier, fallback);
    }

    public <E extends Throwable> void execute(String key, long rate, Duration rateInterval,
                                              RateLimitAction<E> action) throws E {
        Assert.notNull(action, "action must not be null");
        execute(key, rate, rateInterval, 1L, Duration.ZERO, null, () -> {
            action.run();
            return null;
        }, null);
    }

    /**
     * 全参数带返回值受管限流执行闭包（支持超时排队、自定义拒绝提示与降级兜底）
     */
    public <T, E extends Throwable> T execute(String key, long rate, Duration rateInterval, long permits,
                                              Duration timeout, String message,
                                              RateLimitSupplier<T, E> supplier,
                                              RateLimitSupplier<T, E> fallback) throws E {
        Assert.notNull(supplier, "supplier must not be null");
        Duration effectiveTimeout = timeout != null ? timeout : Duration.ZERO;
        boolean acquired = effectiveTimeout.isZero()
                ? tryAcquire(key, rate, rateInterval, permits)
                : tryAcquire(key, rate, rateInterval, permits, effectiveTimeout);
        if (!acquired) {
            if (fallback != null) {
                metricsRecorder.recordRateLimit("fallback");
                return fallback.get();
            }
            String errMsg = StringUtils.hasText(message) ? message : DEFAULT_LIMIT_MESSAGE;
            throw new BusinessException(CommonResultCode.TOO_MANY_REQUESTS, errMsg);
        }
        return supplier.get();
    }

    // ==================== 3. 状态观测、动态调速与对称清理 ====================

    /**
     * 只读查询当前桶内可用剩余令牌数（自动按桶内最近生效速率与窗口实时换算，零写副作用）
     */
    public long getAvailablePermits(String key) {
        Assert.hasText(key, "key must not be blank");
        String resolvedKey = resolveKey(key);
        try {
            Number available = redissonClient.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_ONLY,
                    READ_PERMITS_LUA_SCRIPT,
                    RScript.ReturnType.INTEGER,
                    Collections.singletonList(resolvedKey),
                    "0",
                    "0"
            );
            return available != null ? Math.max(0L, available.longValue()) : 0L;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 查询限流剩余令牌底层异常: key=" + resolvedKey, e);
        }
    }

    /**
     * 按给定速率与窗口只读查询指定限流键的可用剩余令牌数（尚未初始化过时返回满桶 rate）
     */
    public long getAvailablePermits(String key, long rate, Duration rateInterval) {
        Assert.hasText(key, "key must not be blank");
        Assert.isTrue(rate > 0, "rate must be greater than 0");
        long windowMillis = validateWindowMillis(rateInterval);
        String resolvedKey = resolveKey(key);
        try {
            Number available = redissonClient.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_ONLY,
                    READ_PERMITS_LUA_SCRIPT,
                    RScript.ReturnType.INTEGER,
                    Collections.singletonList(resolvedKey),
                    String.valueOf(rate),
                    String.valueOf(windowMillis)
            );
            return available != null ? Math.max(0L, Math.min(rate, available.longValue())) : rate;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 查询限流剩余令牌底层异常: key=" + resolvedKey, e);
        }
    }

    /**
     * 删除限流器状态键
     */
    public boolean delete(String key) {
        String resolvedKey = resolveKey(key);
        try {
            return redissonClient.getBucket(resolvedKey, StringCodec.INSTANCE).delete();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 删除限流状态底层异常: key=" + resolvedKey, e);
        }
    }

    /**
     * 清除限流器状态
     */
    public boolean reset(String key) {
        return delete(key);
    }

    /**
     * 原子重置限流器并以新的速率与窗口满桶初始化（即时生效，消除 delete + init 竞态）
     */
    public boolean reset(String key, long rate, Duration rateInterval) {
        return updateRate(key, rate, rateInterval);
    }

    /**
     * 动态更新限流器速率与窗口并重置为满桶状态
     */
    public boolean updateRate(String key, long rate, Duration rateInterval) {
        Assert.hasText(key, "key must not be blank");
        Assert.isTrue(rate > 0, "rate must be greater than 0");
        long windowMillis = validateWindowMillis(rateInterval);
        long idleTtlMillis = resolveIdleTtlMillis(windowMillis);
        String resolvedKey = resolveKey(key);
        try {
            Number ok = redissonClient.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_WRITE,
                    RESET_BUCKET_LUA_SCRIPT,
                    RScript.ReturnType.INTEGER,
                    Collections.singletonList(resolvedKey),
                    String.valueOf(rate),
                    String.valueOf(windowMillis),
                    String.valueOf(idleTtlMillis)
            );
            return ok != null && ok.longValue() == 1L;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 重置限流速率底层异常: key=" + resolvedKey, e);
        }
    }

    // ==================== 4. 原生 Redisson 逃生舱（向后兼容） ====================

    /**
     * 获取底层原生 Redisson {@link RRateLimiter} 逃生舱实例（基于 Duration）
     */
    public RRateLimiter getRateLimiter(String key, long rate, Duration rateInterval, RateType rateType) {
        Assert.hasText(key, "key must not be blank");
        Assert.isTrue(rate > 0, "rate must be greater than 0");
        validateWindowMillis(rateInterval);
        Assert.notNull(rateType, "rateType must not be null");
        String resolvedKey = resolveKey(key);
        try {
            RRateLimiter rateLimiter = redissonClient.getRateLimiter(resolvedKey);
            rateLimiter.trySetRate(rateType, rate, rateInterval);
            return rateLimiter;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "初始化底层 Redisson RRateLimiter 失败: key=" + resolvedKey, e);
        }
    }

    @SuppressWarnings("deprecation")
    public RRateLimiter getRateLimiter(String key, long rate, long rateInterval,
                                       RateIntervalUnit intervalUnit, RateType rateType) {
        Assert.notNull(intervalUnit, "intervalUnit must not be null");
        Assert.isTrue(rateInterval > 0, "rateInterval must be positive");
        return getRateLimiter(key, rate, Duration.ofMillis(intervalUnit.toMillis(rateInterval)), rateType);
    }

    // ==================== 5. 内部校验与解析 ====================

    private static void validateRateArgs(String key, long rate, Duration rateInterval, long permits) {
        Assert.hasText(key, "key must not be blank");
        Assert.isTrue(rate > 0, "rate must be greater than 0");
        Assert.isTrue(permits > 0, "permits must be greater than 0");
        Assert.isTrue(permits <= rate, "permits must not exceed rate");
        validateWindowMillis(rateInterval);
    }

    private static long validateWindowMillis(Duration rateInterval) {
        Assert.notNull(rateInterval, "rateInterval must not be null");
        Assert.isTrue(!rateInterval.isZero() && !rateInterval.isNegative(), "rateInterval must be positive");
        long millis = rateInterval.toMillis();
        Assert.isTrue(millis >= 1L, "rateInterval must be at least 1ms");
        return millis;
    }

    private Duration resolveMaxAcquireWait() {
        if (redisProperties != null && redisProperties.getRatelimit() != null
                && redisProperties.getRatelimit().getMaxAcquireWait() != null) {
            Duration configured = redisProperties.getRatelimit().getMaxAcquireWait();
            if (!configured.isZero() && !configured.isNegative()) {
                return configured;
            }
        }
        return DEFAULT_MAX_ACQUIRE_WAIT;
    }

    long resolveIdleTtlMillis(long windowMillis) {
        RedisProperties.RateLimitProperties rateLimitProps =
                redisProperties != null ? redisProperties.getRatelimit() : null;
        Duration configuredIdleTtl = rateLimitProps != null ? rateLimitProps.getIdleTtl() : null;
        if (configuredIdleTtl != null) {
            if (configuredIdleTtl.isZero() || configuredIdleTtl.isNegative()) {
                return 0L;
            }
            return Math.max(windowMillis, configuredIdleTtl.toMillis());
        }
        Duration configuredMinIdleTtl = rateLimitProps != null ? rateLimitProps.getMinIdleTtl() : DEFAULT_MIN_IDLE_TTL;
        long floorMs = (configuredMinIdleTtl != null && !configuredMinIdleTtl.isZero() && !configuredMinIdleTtl.isNegative())
                ? configuredMinIdleTtl.toMillis()
                : 0L;
        long doubled = windowMillis > Long.MAX_VALUE / 2L ? Long.MAX_VALUE : windowMillis * 2L;
        return Math.max(doubled, floorMs);
    }

    static RateLimitResult parseLuaResult(List<Object> raw, long limit, long fallbackWindowMillis) {
        long now = System.currentTimeMillis();
        if (raw == null || raw.isEmpty()) {
            return new RateLimitResult(false, 0L, limit, Math.max(1L, fallbackWindowMillis), now + fallbackWindowMillis);
        }
        boolean acquired = toLong(raw.get(0), 0L) == 1L;
        long remaining = raw.size() > 1 ? Math.max(0L, toLong(raw.get(1), 0L)) : 0L;
        long effectiveLimit = raw.size() > 2 ? Math.max(1L, toLong(raw.get(2), limit)) : limit;
        long retryAfter = raw.size() > 3
                ? toLong(raw.get(3), acquired ? 0L : Math.max(1L, fallbackWindowMillis))
                : (acquired ? 0L : Math.max(1L, fallbackWindowMillis));
        long resetEpoch = raw.size() > 4
                ? toLong(raw.get(4), now + fallbackWindowMillis)
                : now + fallbackWindowMillis;
        return new RateLimitResult(acquired, remaining, effectiveLimit,
                acquired ? 0L : Math.max(1L, retryAfter), resetEpoch);
    }

    private static long toLong(Object val, long defaultVal) {
        if (val instanceof Number n) {
            return n.longValue();
        }
        if (val != null) {
            try {
                return Long.parseLong(String.valueOf(val).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return defaultVal;
    }
}
