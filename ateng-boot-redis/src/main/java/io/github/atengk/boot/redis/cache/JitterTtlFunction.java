package io.github.atengk.boot.redis.cache;

import org.springframework.cache.support.NullValue;
import org.springframework.data.redis.cache.RedisCacheWriter;
import org.springframework.util.Assert;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 带有随机抖动的 TTL 计算函数
 * <p>
 * 基于 Spring Data Redis 原生 {@link RedisCacheWriter.TtlFunction} 规范实现：
 * <ul>
 *     <li>精确识别 {@code null} 与 Spring {@link NullValue} 占位符，固定使用短 {@code nullTtl} 防穿透且不叠加长抖动；</li>
 *     <li>对非空业务值在基准 {@code baseTtl} 之上附加防溢出的 {@code [1ms, maxJitter]} 随机抖动，打散热点批量过期雪崩；</li>
 *     <li>当基准 TTL 为 {@link Duration#ZERO}（永不过期）时不注入抖动，严守 Spring Cache 语义。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class JitterTtlFunction implements RedisCacheWriter.TtlFunction {

    public static final Duration DEFAULT_NULL_TTL = Duration.ofMinutes(5);

    private final Duration baseTtl;
    private final Duration nullTtl;
    private final Duration maxJitter;
    private final boolean jitterEnabled;

    public JitterTtlFunction(Duration baseTtl, Duration maxJitter, boolean jitterEnabled) {
        this(baseTtl, DEFAULT_NULL_TTL, maxJitter, jitterEnabled);
    }

    public JitterTtlFunction(Duration baseTtl, Duration nullTtl, Duration maxJitter, boolean jitterEnabled) {
        if (baseTtl != null) {
            Assert.isTrue(!baseTtl.isNegative(), "baseTtl 不能为负数");
        }
        if (nullTtl != null) {
            Assert.isTrue(!nullTtl.isNegative(), "nullTtl 不能为负数");
        }
        if (maxJitter != null) {
            Assert.isTrue(!maxJitter.isNegative(), "maxJitter 不能为负数");
        }
        this.baseTtl = baseTtl != null ? baseTtl : Duration.ofMinutes(30);
        this.nullTtl = nullTtl != null ? nullTtl : DEFAULT_NULL_TTL;
        this.maxJitter = maxJitter != null ? maxJitter : Duration.ofSeconds(60);
        this.jitterEnabled = jitterEnabled;
    }

    @Override
    public Duration getTimeToLive(Object key, Object value) {
        // 1. 精确识别空值与 Spring Cache NullValue 占位符（不依赖易碰撞的 SimpleName），分流短 TTL 且不加长抖动
        boolean isNullValue = (value == null || value instanceof NullValue);
        if (isNullValue) {
            return nullTtl;
        }

        Duration targetTtl = baseTtl;
        if (!jitterEnabled || maxJitter == null || maxJitter.isZero() || maxJitter.isNegative()
                || targetTtl == null || targetTtl.isZero() || targetTtl.isNegative()) {
            return targetTtl;
        }

        long maxJitterMillis = maxJitter.toMillis();
        if (maxJitterMillis <= 0L) {
            return targetTtl;
        }
        // 防溢出随机区间 [1, maxJitterMillis]
        long bound = maxJitterMillis == Long.MAX_VALUE ? Long.MAX_VALUE : maxJitterMillis + 1L;
        long jitterMillis = ThreadLocalRandom.current().nextLong(1L, Math.max(2L, bound));
        return targetTtl.plusMillis(jitterMillis);
    }

    public Duration getBaseTtl() {
        return baseTtl;
    }

    public Duration getNullTtl() {
        return nullTtl;
    }

    public Duration getMaxJitter() {
        return maxJitter;
    }

    public boolean isJitterEnabled() {
        return jitterEnabled;
    }
}
