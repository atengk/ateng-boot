package io.github.atengk.boot.redis.bloom;

import org.redisson.api.RBloomFilter;

import java.time.Duration;
import java.util.Collection;
import java.util.List;

/**
 * 生产级分布式布隆过滤器全局静态操作门面
 * 底层统一委托受管单例 {@link RedisBloomFilter}，支持初始化、批量写入查询、过期控制、无中断平滑重建与容器销毁复位
 *
 * @author Ateng
 * @since 2026-10-19
 */
public final class RedisBloomUtil {

    private RedisBloomUtil() {
    }

    public static void init(RedisBloomFilter bloomFilter) {
        RedisBloomFilter.init(bloomFilter);
    }

    /**
     * 容器销毁期对称复位静态门面引用
     */
    public static void reset() {
        RedisBloomFilter.reset();
    }

    private static RedisBloomFilter getFilter() {
        return RedisBloomFilter.getInstance();
    }

    public static String buildKey(String filterName) {
        return getFilter().buildKey(filterName);
    }

    public static <T> RBloomFilter<T> getFilter(String filterName) {
        return getFilter().getFilter(filterName);
    }

    public static boolean tryInit(String filterName, long expectedInsertions, double falseProbability) {
        return getFilter().tryInit(filterName, expectedInsertions, falseProbability);
    }

    public static <T> boolean add(String filterName, T value) {
        return getFilter().add(filterName, value);
    }

    public static <T> long addAll(String filterName, Collection<T> values) {
        return getFilter().addAll(filterName, values);
    }

    public static <T> boolean contains(String filterName, T value) {
        return getFilter().contains(filterName, value);
    }

    public static <T> List<Boolean> containsAll(String filterName, Collection<T> values) {
        return getFilter().containsAll(filterName, values);
    }

    public static long count(String filterName) {
        return getFilter().count(filterName);
    }

    public static long getExpectedInsertions(String filterName) {
        return getFilter().getExpectedInsertions(filterName);
    }

    public static double getFalseProbability(String filterName) {
        return getFilter().getFalseProbability(filterName);
    }

    public static double getUsageRate(String filterName) {
        return getFilter().getUsageRate(filterName);
    }

    public static boolean isOverCapacity(String filterName, double thresholdRate) {
        return getFilter().isOverCapacity(filterName, thresholdRate);
    }

    public static boolean isExists(String filterName) {
        return getFilter().isExists(filterName);
    }

    public static boolean expire(String filterName, Duration ttl) {
        return getFilter().expire(filterName, ttl);
    }

    public static <T> long rebuild(String filterName, long expectedInsertions, double falseProbability, Collection<T> elements) {
        return getFilter().rebuild(filterName, expectedInsertions, falseProbability, elements);
    }

    public static boolean delete(String filterName) {
        return getFilter().delete(filterName);
    }
}
