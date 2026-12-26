package io.github.atengk.boot.redis.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RedisMetrics 低基数 Micrometer 指标单元测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("RedisMetrics 单元测试")
class RedisMetricsTest {

    @Test
    @DisplayName("验证全子域低基数指标采集与异常长标签自动归一化防爆炸")
    void shouldRecordLowCardinalityMetricsAcrossAllDomains() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        RedisMetrics metrics = new RedisMetrics(registry);

        metrics.recordLock("REENTRANT", "acquired", true, Duration.ofMillis(120));
        metrics.recordIdempotent("duplicate_success");
        metrics.recordSemaphore("EXPIRABLE", "acquired");
        metrics.recordRateLimit("rejected");
        metrics.recordCache("L1", "hit");
        metrics.recordBloom("warn", "triggered");
        metrics.recordDelayQueue("dlq");
        metrics.recordStream("poison_dlq");
        metrics.recordPubSub("self_ignored");

        // 超长动态标签必须归一化回退防高基数爆炸
        metrics.recordCache("very-long-dynamic-business-key-that-must-be-dropped", "hit");

        assertThat(registry.get(RedisMetrics.LOCK_TOTAL_METRIC)
                .tags("mode", "reentrant", "outcome", "acquired", "slow", "true")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get(RedisMetrics.LOCK_DURATION_METRIC)
                .tags("mode", "reentrant", "outcome", "acquired")
                .timer().count()).isEqualTo(1L);
        assertThat(registry.get(RedisMetrics.IDEMPOTENT_TOTAL_METRIC)
                .tag("outcome", "duplicate_success").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(RedisMetrics.SEMAPHORE_TOTAL_METRIC)
                .tags("mode", "expirable", "outcome", "acquired").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(RedisMetrics.RATELIMIT_TOTAL_METRIC)
                .tag("outcome", "rejected").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(RedisMetrics.CACHE_TOTAL_METRIC)
                .tags("tier", "l1", "result", "hit").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(RedisMetrics.CACHE_TOTAL_METRIC)
                .tags("tier", "unknown", "result", "hit").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(RedisMetrics.BLOOM_TOTAL_METRIC)
                .tags("action", "warn", "result", "triggered").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(RedisMetrics.DELAY_TOTAL_METRIC)
                .tag("event", "dlq").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(RedisMetrics.STREAM_TOTAL_METRIC)
                .tag("event", "poison_dlq").counter().count()).isEqualTo(1.0);
        assertThat(registry.get(RedisMetrics.PUBSUB_TOTAL_METRIC)
                .tag("event", "self_ignored").counter().count()).isEqualTo(1.0);
    }
}
