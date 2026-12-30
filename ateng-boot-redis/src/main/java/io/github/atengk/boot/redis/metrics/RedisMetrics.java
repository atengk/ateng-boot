package io.github.atengk.boot.redis.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/**
 * 基于 Micrometer 的 Redis 基础设施低基数指标实现
 * <p>
 * 所有标签均经严格低基数归一化截断，严禁引入动态键名、cacheName、queueName、streamName 等高基数维度。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class RedisMetrics implements RedisMetricsRecorder {

    public static final String LOCK_TOTAL_METRIC = "ateng.redis.lock.total";
    public static final String LOCK_DURATION_METRIC = "ateng.redis.lock.duration";
    public static final String IDEMPOTENT_TOTAL_METRIC = "ateng.redis.idempotent.total";
    public static final String SEMAPHORE_TOTAL_METRIC = "ateng.redis.semaphore.total";
    public static final String RATELIMIT_TOTAL_METRIC = "ateng.redis.ratelimit.total";
    public static final String CACHE_TOTAL_METRIC = "ateng.redis.cache.total";
    public static final String BLOOM_TOTAL_METRIC = "ateng.redis.bloom.total";
    public static final String DELAY_TOTAL_METRIC = "ateng.redis.delay.total";
    public static final String STREAM_TOTAL_METRIC = "ateng.redis.stream.total";
    public static final String PUBSUB_TOTAL_METRIC = "ateng.redis.pubsub.total";

    public static final String TAG_MODE = "mode";
    public static final String TAG_OUTCOME = "outcome";
    public static final String TAG_SLOW = "slow";
    public static final String TAG_TIER = "tier";
    public static final String TAG_RESULT = "result";
    public static final String TAG_ACTION = "action";
    public static final String TAG_EVENT = "event";

    private final MeterRegistry meterRegistry;

    /**
     * 构造 Redis 低基数指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心（非空）
     */
    public RedisMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry 不能为空");
    }

    @Override
    public void recordLock(String mode, String outcome, boolean slow, Duration holdDuration) {
        String normalizedMode = normalizeTag(mode, "reentrant");
        String normalizedOutcome = normalizeTag(outcome, "acquired");
        Counter.builder(LOCK_TOTAL_METRIC)
                .description("分布式锁操作次数统计")
                .tags(TAG_MODE, normalizedMode, TAG_OUTCOME, normalizedOutcome, TAG_SLOW, String.valueOf(slow))
                .register(meterRegistry)
                .increment();
        if (holdDuration != null && !holdDuration.isNegative()) {
            Timer.builder(LOCK_DURATION_METRIC)
                    .description("分布式锁持锁耗时分布")
                    .tags(TAG_MODE, normalizedMode, TAG_OUTCOME, normalizedOutcome)
                    .register(meterRegistry)
                    .record(holdDuration);
        }
    }

    @Override
    public void recordIdempotent(String outcome) {
        Counter.builder(IDEMPOTENT_TOTAL_METRIC)
                .description("分布式防重幂等拦截与放行统计")
                .tags(TAG_OUTCOME, normalizeTag(outcome, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordSemaphore(String mode, String outcome) {
        Counter.builder(SEMAPHORE_TOTAL_METRIC)
                .description("分布式信号量许可获取统计")
                .tags(TAG_MODE, normalizeTag(mode, "expirable"), TAG_OUTCOME, normalizeTag(outcome, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordRateLimit(String outcome) {
        Counter.builder(RATELIMIT_TOTAL_METRIC)
                .description("分布式限流放行与拦截统计")
                .tags(TAG_OUTCOME, normalizeTag(outcome, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordCache(String tier, String result) {
        Counter.builder(CACHE_TOTAL_METRIC)
                .description("Redis 单级/防卫/两级缓存命中与淘汰统计")
                .tags(TAG_TIER, normalizeTag(tier, "unknown"), TAG_RESULT, normalizeTag(result, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordBloom(String action, String result) {
        Counter.builder(BLOOM_TOTAL_METRIC)
                .description("分布式布隆过滤器操作与容量预警统计")
                .tags(TAG_ACTION, normalizeTag(action, "unknown"), TAG_RESULT, normalizeTag(result, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordDelayQueue(String event) {
        Counter.builder(DELAY_TOTAL_METRIC)
                .description("分布式延时队列投递消费与死信事件统计")
                .tags(TAG_EVENT, normalizeTag(event, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordStream(String event) {
        Counter.builder(STREAM_TOTAL_METRIC)
                .description("Redis Stream 消息流消费认领与死信事件统计")
                .tags(TAG_EVENT, normalizeTag(event, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    @Override
    public void recordPubSub(String event) {
        Counter.builder(PUBSUB_TOTAL_METRIC)
                .description("Redis Pub/Sub 集群广播事件统计")
                .tags(TAG_EVENT, normalizeTag(event, "unknown"))
                .register(meterRegistry)
                .increment();
    }

    private static String normalizeTag(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        return trimmed.length() <= 24 ? trimmed : fallback;
    }
}
