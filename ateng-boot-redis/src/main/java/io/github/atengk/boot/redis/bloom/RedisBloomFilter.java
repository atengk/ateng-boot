package io.github.atengk.boot.redis.bloom;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.BatchSliceUtil;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 生产级分布式布隆过滤器操作门面
 * <p>
 * 针对 Redisson {@link RBloomFilter} 字节码级瓶颈实施四项工业级加固：
 * <ul>
 *     <li><b>有界句柄缓存</b>：依托 Core {@link ConcurrentLruCache} 缓存已初始化 {@code RBloomFilter} 句柄，消除高频 {@code getBloomFilter()} 重复触发 {@code HGETALL} 读取元数据；</li>
 *     <li><b>采样防雪崩水位监测 + 告警冷却窗</b>：按 {@code warnCheckIntervalOps}（默认每 1000 次写入）采样触发 {@code BITCOUNT} 并配合 {@code warnCooldown}（默认 5m）防日志风暴，彻底杜绝每次 {@code add} 全位图扫描雪崩；</li>
 *     <li><b>原生批量与无中断重建</b>：{@link #addAll} 优先走 Redisson 原生批量接口按切片写入；新增 {@link #expire} 与 {@link #rebuild}（临时键灌数 + {@code RENAME} 原子切换）；</li>
 *     <li><b>全链路 SDK 异常因果转译与生命周期复位</b>：实现 {@link DisposableBean} 在容器销毁时对称清理静态单例与句柄缓存。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
public class RedisBloomFilter implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(RedisBloomFilter.class);

    private static final int FILTER_CACHE_CAPACITY = 256;
    private static final int BATCH_SLICE_SIZE = 500;
    private static final RedisProperties DEFAULT_PROPERTIES = new RedisProperties();

    private static volatile RedisBloomFilter instance;

    private final RedissonClient redissonClient;
    private final RedisProperties redisProperties;
    private final RedisMetricsRecorder metricsRecorder;
    private final ConcurrentLruCache<String, RBloomFilter<?>> filterHandleCache = new ConcurrentLruCache<>(FILTER_CACHE_CAPACITY);
    private final ConcurrentLruCache<String, AtomicLong> writeCounters = new ConcurrentLruCache<>(FILTER_CACHE_CAPACITY);
    private final ConcurrentLruCache<String, AtomicLong> lastWarnNanosMap = new ConcurrentLruCache<>(FILTER_CACHE_CAPACITY);

    public RedisBloomFilter(RedissonClient redissonClient, RedisProperties redisProperties) {
        this(redissonClient, redisProperties, RedisMetricsRecorder.NOOP);
    }

    public RedisBloomFilter(RedissonClient redissonClient,
                            RedisProperties redisProperties,
                            RedisMetricsRecorder metricsRecorder) {
        Assert.notNull(redissonClient, "RedissonClient 不能为空");
        this.redissonClient = redissonClient;
        this.redisProperties = redisProperties != null ? redisProperties : new RedisProperties();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
        instance = this;
    }

    public static void init(RedisBloomFilter bloomFilter) {
        instance = bloomFilter;
    }

    public static void init(RedissonClient client, RedisProperties properties) {
        if (client == null) {
            instance = null;
        } else {
            instance = new RedisBloomFilter(client, properties);
        }
    }

    /**
     * 容器销毁期对称复位静态门面引用
     */
    public static void reset() {
        instance = null;
    }

    public static RedisBloomFilter getInstance() {
        RedisBloomFilter inst = instance;
        if (inst == null) {
            throw new IllegalStateException("RedisBloomFilter 尚未完成初始化，请确认 Spring 上下文已启动且 RedissonClient 已装配。");
        }
        return inst;
    }

    // ==================== 1. 键构建与句柄缓存 ====================

    public String buildKey(String filterName) {
        Assert.hasText(filterName, "filterName 不能为空");
        RedisProperties props = redisProperties != null ? redisProperties : DEFAULT_PROPERTIES;
        return props.buildKey("bloom:", filterName.trim());
    }

    @SuppressWarnings("unchecked")
    public <T> RBloomFilter<T> getFilter(String filterName) {
        String realKey = buildKey(filterName);
        return (RBloomFilter<T>) filterHandleCache.computeIfAbsent(realKey, redissonClient::getBloomFilter);
    }

    // ==================== 2. 初始化、写入、查询与容量治理 ====================

    public boolean tryInit(String filterName, long expectedInsertions, double falseProbability) {
        Assert.hasText(filterName, "filterName 不能为空");
        Assert.isTrue(expectedInsertions > 0, "expectedInsertions 必须大于 0");
        Assert.isTrue(falseProbability > 0.0 && falseProbability < 1.0, "falseProbability 必须处于 (0, 1) 区间");

        String realKey = buildKey(filterName);
        try {
            RBloomFilter<Object> filter = getFilter(filterName);
            boolean created = filter.tryInit(expectedInsertions, falseProbability);
            if (!created) {
                // Redisson tryInit 返回 false 时实例内部可能残留本次试算的 size/hashIterations，立即失效句柄强制下次从 Redis 元数据重载
                filterHandleCache.remove(realKey);
                warnIfConfigDrifted(filterName, getFilter(filterName), expectedInsertions, falseProbability);
            }
            return created;
        } catch (Exception e) {
            metricsRecorder.recordBloom("init", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "初始化分布式布隆过滤器底层异常: filterName=" + filterName, e);
        }
    }

    public <T> boolean add(String filterName, T value) {
        Assert.hasText(filterName, "filterName 不能为空");
        if (value == null) {
            return false;
        }
        try {
            RBloomFilter<T> filter = getFilter(filterName);
            boolean added;
            try {
                added = filter.add(value);
            } catch (Exception firstEx) {
                if (!isConfigChangedException(firstEx)) {
                    throw firstEx;
                }
                filter = reloadFilterHandle(filterName);
                added = filter.add(value);
            }
            metricsRecorder.recordBloom("add", "success");
            maybeCheckCapacityWarn(filterName, filter, 1L);
            return added;
        } catch (Exception e) {
            metricsRecorder.recordBloom("add", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "写入分布式布隆过滤器底层异常: filterName=" + filterName, e);
        }
    }

    /**
     * 批量写入元素（自动过滤 null、按切片分批写入，优先采用 Redisson 原生批量 {@code add(Collection)} 避免 N-RTT，
     * 集群其他节点执行 {@link #rebuild} 导致配置变更时自动驱逐陈旧句柄透明重载重试）
     */
    public <T> long addAll(String filterName, Collection<T> values) {
        Assert.hasText(filterName, "filterName 不能为空");
        if (CollectionUtils.isEmpty(values)) {
            return 0L;
        }
        List<T> nonNullValues = new ArrayList<>(values.size());
        for (T val : values) {
            if (val != null) {
                nonNullValues.add(val);
            }
        }
        if (nonNullValues.isEmpty()) {
            return 0L;
        }

        try {
            RBloomFilter<T> filter = getFilter(filterName);
            long totalAdded = 0L;
            for (List<T> slice : BatchSliceUtil.slice(nonNullValues, BATCH_SLICE_SIZE)) {
                try {
                    totalAdded += filter.add(slice);
                } catch (Exception firstEx) {
                    if (!isConfigChangedException(firstEx)) {
                        throw firstEx;
                    }
                    filter = reloadFilterHandle(filterName);
                    totalAdded += filter.add(slice);
                }
            }
            metricsRecorder.recordBloom("add", "success");
            maybeCheckCapacityWarn(filterName, filter, nonNullValues.size());
            return totalAdded;
        } catch (Exception e) {
            metricsRecorder.recordBloom("add", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "批量写入分布式布隆过滤器底层异常: filterName=" + filterName, e);
        }
    }

    public <T> boolean contains(String filterName, T value) {
        Assert.hasText(filterName, "filterName 不能为空");
        if (value == null) {
            return false;
        }
        try {
            boolean hit;
            try {
                hit = getFilter(filterName).contains(value);
            } catch (Exception firstEx) {
                if (!isConfigChangedException(firstEx)) {
                    throw firstEx;
                }
                hit = this.<T>reloadFilterHandle(filterName).contains(value);
            }
            metricsRecorder.recordBloom("contains", hit ? "hit" : "miss");
            return hit;
        } catch (Exception e) {
            metricsRecorder.recordBloom("contains", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "查询分布式布隆过滤器底层异常: filterName=" + filterName, e);
        }
    }

    public <T> List<Boolean> containsAll(String filterName, Collection<T> values) {
        Assert.hasText(filterName, "filterName 不能为空");
        if (CollectionUtils.isEmpty(values)) {
            return Collections.emptyList();
        }
        try {
            RBloomFilter<T> filter = getFilter(filterName);
            List<Boolean> results = new ArrayList<>(values.size());
            for (T value : values) {
                if (value == null) {
                    results.add(false);
                } else {
                    boolean hit;
                    try {
                        hit = filter.contains(value);
                    } catch (Exception firstEx) {
                        if (!isConfigChangedException(firstEx)) {
                            throw firstEx;
                        }
                        filter = reloadFilterHandle(filterName);
                        hit = filter.contains(value);
                    }
                    results.add(hit);
                }
            }
            return results;
        } catch (Exception e) {
            metricsRecorder.recordBloom("contains", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "批量查询分布式布隆过滤器底层异常: filterName=" + filterName, e);
        }
    }

    public long count(String filterName) {
        Assert.hasText(filterName, "filterName 不能为空");
        try {
            return getFilter(filterName).count();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "统计分布式布隆过滤器数量底层异常: filterName=" + filterName, e);
        }
    }

    public long getExpectedInsertions(String filterName) {
        Assert.hasText(filterName, "filterName 不能为空");
        try {
            return getFilter(filterName).getExpectedInsertions();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取布隆过滤器预期容量底层异常: filterName=" + filterName, e);
        }
    }

    public double getFalseProbability(String filterName) {
        Assert.hasText(filterName, "filterName 不能为空");
        try {
            return getFilter(filterName).getFalseProbability();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "获取布隆过滤器误判率底层异常: filterName=" + filterName, e);
        }
    }

    public double getUsageRate(String filterName) {
        Assert.hasText(filterName, "filterName 不能为空");
        try {
            RBloomFilter<?> filter = getFilter(filterName);
            long expected = filter.getExpectedInsertions();
            if (expected <= 0) {
                return 0.0;
            }
            return (double) filter.count() / expected;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "计算布隆过滤器填充率底层异常: filterName=" + filterName, e);
        }
    }

    public boolean isOverCapacity(String filterName, double thresholdRate) {
        Assert.isTrue(thresholdRate > 0.0 && thresholdRate <= 1.0, "thresholdRate 必须处于 (0, 1] 区间");
        return getUsageRate(filterName) >= thresholdRate;
    }

    public boolean isExists(String filterName) {
        Assert.hasText(filterName, "filterName 不能为空");
        try {
            return getFilter(filterName).isExists();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "检查布隆过滤器存在性底层异常: filterName=" + filterName, e);
        }
    }

    /**
     * 为分布式布隆过滤器设置存活过期时间（适用于按日/周期轮换的黑名单或防重集合）
     *
     * @param filterName 过滤器名称
     * @param ttl        过期时长（必须大于 0）
     * @return 是否设置成功
     */
    public boolean expire(String filterName, Duration ttl) {
        Assert.hasText(filterName, "filterName 不能为空");
        Assert.notNull(ttl, "ttl 不能为空");
        Assert.isTrue(!ttl.isZero() && !ttl.isNegative(), "ttl 必须大于 0");
        try {
            return getFilter(filterName).expire(ttl);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "设置布隆过滤器过期时间底层异常: filterName=" + filterName, e);
        }
    }

    /**
     * 扩容并平滑无中断重建布隆过滤器（临时键初始化灌数 -> {@code RENAME} 原子替换原键，避免删除再建空窗期穿透）
     *
     * @param filterName         过滤器名称
     * @param expectedInsertions 新的预估容量（必须大于 0）
     * @param falseProbability   新的误判率（(0, 1)）
     * @param elements           需要灌入新过滤器的全量基线元素集合（可为空）
     * @param <T>                元素泛型
     * @return 灌入新过滤器的元素数量
     */
    public <T> long rebuild(String filterName, long expectedInsertions, double falseProbability, Collection<T> elements) {
        Assert.hasText(filterName, "filterName 不能为空");
        Assert.isTrue(expectedInsertions > 0, "expectedInsertions 必须大于 0");
        Assert.isTrue(falseProbability > 0.0 && falseProbability < 1.0, "falseProbability 必须处于 (0, 1) 区间");

        String targetKey = buildKey(filterName);
        String tempKey = targetKey + ":rebuild:" + IdUtil.fastSimpleUUID();
        RBloomFilter<T> tempFilter = redissonClient.getBloomFilter(tempKey);

        try {
            tempFilter.tryInit(expectedInsertions, falseProbability);
            long loaded = 0L;
            if (!CollectionUtils.isEmpty(elements)) {
                List<T> nonNull = new ArrayList<>(elements.size());
                for (T el : elements) {
                    if (el != null) {
                        nonNull.add(el);
                    }
                }
                for (List<T> slice : BatchSliceUtil.slice(nonNull, BATCH_SLICE_SIZE)) {
                    loaded += tempFilter.add(slice);
                }
            }
            tempFilter.rename(targetKey);
            // 失效旧句柄缓存，确保后续读取立即加载新容量元数据
            filterHandleCache.remove(targetKey);
            writeCounters.remove(targetKey);
            lastWarnNanosMap.remove(targetKey);
            metricsRecorder.recordBloom("rebuild", "success");
            log.info("分布式布隆过滤器 [{}] 平滑重建切换成功: expectedInsertions={}, falseProbability={}, loaded={}",
                    filterName, expectedInsertions, falseProbability, loaded);
            return loaded;
        } catch (Exception e) {
            try {
                tempFilter.delete();
            } catch (Exception cleanupEx) {
                log.warn("布隆过滤器重建失败后清理临时键异常: tempKey={}", tempKey, cleanupEx);
            }
            metricsRecorder.recordBloom("rebuild", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "平滑重建分布式布隆过滤器失败: filterName=" + filterName, e);
        }
    }

    public boolean delete(String filterName) {
        Assert.hasText(filterName, "filterName 不能为空");
        String realKey = buildKey(filterName);
        try {
            boolean deleted = getFilter(filterName).delete();
            filterHandleCache.remove(realKey);
            writeCounters.remove(realKey);
            lastWarnNanosMap.remove(realKey);
            return deleted;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "删除分布式布隆过滤器底层异常: filterName=" + filterName, e);
        }
    }

    @Override
    public void destroy() {
        filterHandleCache.clear();
        writeCounters.clear();
        lastWarnNanosMap.clear();
        if (instance == this) {
            instance = null;
        }
    }

    // ==================== 内部句柄自愈重载、水位采样与配置漂移告警 ====================

    @SuppressWarnings("unchecked")
    private <T> RBloomFilter<T> reloadFilterHandle(String filterName) {
        String realKey = buildKey(filterName);
        filterHandleCache.remove(realKey);
        log.info("检测到分布式布隆过滤器 [{}] 远端配置已变更（可能已触发 rebuild 扩容），自动驱逐陈旧句柄并重新加载", filterName);
        return (RBloomFilter<T>) filterHandleCache.computeIfAbsent(realKey, redissonClient::getBloomFilter);
    }

    private static boolean isConfigChangedException(Throwable ex) {
        Throwable current = ex;
        int depth = 0;
        while (current != null && depth < 10) {
            String msg = current.getMessage();
            if (msg != null && (msg.contains("Bloom filter config has been changed")
                    || msg.contains("Bloom filter is not initialized"))) {
                return true;
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }

    private void maybeCheckCapacityWarn(String filterName, RBloomFilter<?> filter, long deltaOps) {
        RedisProperties.BloomProperties bp = redisProperties != null ? redisProperties.getBloom() : null;
        int intervalOps = (bp != null && bp.getWarnCheckIntervalOps() > 0) ? bp.getWarnCheckIntervalOps() : 1000;
        String realKey = buildKey(filterName);
        AtomicLong counter = writeCounters.computeIfAbsent(realKey, k -> new AtomicLong(0L));
        long previous = counter.getAndAdd(deltaOps);
        long current = previous + deltaOps;
        if (current / intervalOps <= previous / intervalOps) {
            return;
        }

        // 冷却窗门禁防告警风暴
        Duration cooldown = (bp != null && bp.getWarnCooldown() != null) ? bp.getWarnCooldown() : Duration.ofMinutes(5);
        long cooldownNanos = Math.max(0L, cooldown.toNanos());
        long nowNanos = System.nanoTime();
        AtomicLong lastWarnRef = lastWarnNanosMap.computeIfAbsent(realKey, k -> new AtomicLong(Long.MIN_VALUE));
        long lastWarn = lastWarnRef.get();
        if (lastWarn != Long.MIN_VALUE && (nowNanos - lastWarn) < cooldownNanos) {
            return;
        }

        double threshold = (bp != null && bp.getWarnThreshold() > 0.0 && bp.getWarnThreshold() <= 1.0)
                ? bp.getWarnThreshold()
                : 0.8;
        try {
            long expected = filter.getExpectedInsertions();
            if (expected <= 0L) {
                return;
            }
            long currentCount = filter.count();
            double usage = (double) currentCount / expected;
            if (usage >= threshold && lastWarnRef.compareAndSet(lastWarn, nowNanos)) {
                metricsRecorder.recordBloom("warn", "triggered");
                String usagePercent = String.format("%.2f%%", usage * 100);
                log.warn("分布式布隆过滤器 [{}] 容量逼近告警: 当前估计元素数 {}，预估容量 {}，填充率 {}（阈值 {}%，建议规划调用 rebuild 扩容重建）",
                        filterName, currentCount, expected, usagePercent, String.format("%.0f", threshold * 100));
            }
        } catch (Exception e) {
            log.debug("布隆过滤器 [{}] 容量采样检查异常（忽略）: {}", filterName, e.getMessage());
        }
    }

    private void warnIfConfigDrifted(String filterName, RBloomFilter<?> filter,
                                     long configuredInsertions, double configuredFpp) {
        try {
            long actualInsertions = filter.getExpectedInsertions();
            double actualFpp = filter.getFalseProbability();
            if (actualInsertions > 0
                    && (actualInsertions != configuredInsertions || Math.abs(actualFpp - configuredFpp) > 1e-9)) {
                log.warn("分布式布隆过滤器 [{}] 参数漂移告警: Redis 现有配置 (expectedInsertions={}, fpp={}) 与新配置 ({}, {}) 不一致，需调用 rebuild 重建生效",
                        filterName, actualInsertions, actualFpp, configuredInsertions, configuredFpp);
            }
        } catch (Exception ignored) {
        }
    }
}
