package io.github.atengk.boot.redis.ratelimit;

import io.github.atengk.boot.redis.ratelimit.model.RateLimitResult;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateType;
import org.springframework.util.Assert;

import java.time.Duration;

/**
 * 业务级分布式令牌桶限流全局静态操作门面
 * 静态委托给受管单例 {@link RedisRateLimiterClient}，补齐静态门面体系对称性
 *
 * @author Ateng
 * @since 2026-12-26
 */
public final class RedisRateLimiterUtil {

    private static volatile RedisRateLimiterClient staticClient;

    private RedisRateLimiterUtil() {
    }

    /**
     * 容器初始化绑定受管限流客户端实例
     *
     * @param client 受管限流客户端
     */
    public static void init(RedisRateLimiterClient client) {
        Assert.notNull(client, "RedisRateLimiterClient must not be null");
        staticClient = client;
    }

    /**
     * 容器销毁时对称复位静态门面引用
     */
    public static void reset() {
        staticClient = null;
    }

    public static RateLimitResult tryAcquireWithResult(String key, long rate, Duration rateInterval) {
        return getClient().tryAcquireWithResult(key, rate, rateInterval);
    }

    public static RateLimitResult tryAcquireWithResult(String key, long rate, Duration rateInterval, long permits) {
        return getClient().tryAcquireWithResult(key, rate, rateInterval, permits);
    }

    public static boolean tryAcquire(String key, long rate, Duration rateInterval) {
        return getClient().tryAcquire(key, rate, rateInterval);
    }

    public static boolean tryAcquire(String key, long rate, Duration rateInterval, long permits) {
        return getClient().tryAcquire(key, rate, rateInterval, permits);
    }

    public static boolean tryAcquire(String key, long rate, Duration rateInterval, long permits, Duration timeout) {
        return getClient().tryAcquire(key, rate, rateInterval, permits, timeout);
    }

    public static void acquire(String key, long rate, Duration rateInterval) {
        getClient().acquire(key, rate, rateInterval);
    }

    public static void acquire(String key, long rate, Duration rateInterval, long permits) {
        getClient().acquire(key, rate, rateInterval, permits);
    }

    public static <T, E extends Throwable> T execute(String key, long rate, Duration rateInterval,
                                                     RateLimitSupplier<T, E> supplier) throws E {
        return getClient().execute(key, rate, rateInterval, supplier);
    }

    public static <T, E extends Throwable> T execute(String key, long rate, Duration rateInterval,
                                                     RateLimitSupplier<T, E> supplier,
                                                     RateLimitSupplier<T, E> fallback) throws E {
        return getClient().execute(key, rate, rateInterval, supplier, fallback);
    }

    public static <E extends Throwable> void execute(String key, long rate, Duration rateInterval,
                                                     RateLimitAction<E> action) throws E {
        getClient().execute(key, rate, rateInterval, action);
    }

    public static long getAvailablePermits(String key) {
        return getClient().getAvailablePermits(key);
    }

    public static long getAvailablePermits(String key, long rate, Duration rateInterval) {
        return getClient().getAvailablePermits(key, rate, rateInterval);
    }

    public static boolean updateRate(String key, long rate, Duration rateInterval) {
        return getClient().updateRate(key, rate, rateInterval);
    }

    public static boolean reset(String key) {
        return getClient().reset(key);
    }

    public static boolean reset(String key, long rate, Duration rateInterval) {
        return getClient().reset(key, rate, rateInterval);
    }

    public static boolean delete(String key) {
        return getClient().delete(key);
    }

    public static RRateLimiter getRateLimiter(String key, long rate, Duration rateInterval, RateType rateType) {
        return getClient().getRateLimiter(key, rate, rateInterval, rateType);
    }

    public static RedisRateLimiterClient getClient() {
        RedisRateLimiterClient client = staticClient;
        Assert.state(client != null,
                "RedisRateLimiterClient has not been initialized. Ensure AtengRedisAutoConfiguration is loaded.");
        return client;
    }
}
