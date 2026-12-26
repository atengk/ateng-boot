package io.github.atengk.boot.redis.bloom;

import io.github.atengk.boot.redis.properties.RedisProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;

import java.time.Duration;
import java.util.Map;

/**
 * 分布式布隆过滤器声明式预热生命周期调度器
 * <p>
 * 在 Spring Boot 单例实例化就绪后，依据 YAML 配置 {@code ateng.boot.redis.bloom-filters.*} 自动触发
 * {@link RedisBloomFilter#tryInit} 完成预热、可选 TTL 绑定及参数漂移检测；支持通过
 * {@code ateng.boot.redis.bloom.fail-fast-on-startup} 控制启动失败快速阻断或容错告警。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
public class BloomFilterBootstrap implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(BloomFilterBootstrap.class);

    private final RedisBloomFilter redisBloomFilter;
    private final RedisProperties redisProperties;

    public BloomFilterBootstrap(RedisBloomFilter redisBloomFilter, RedisProperties redisProperties) {
        Assert.notNull(redisBloomFilter, "RedisBloomFilter 不能为空");
        this.redisBloomFilter = redisBloomFilter;
        this.redisProperties = redisProperties != null ? redisProperties : new RedisProperties();
    }

    @Override
    public void afterSingletonsInstantiated() {
        Map<String, RedisProperties.BloomFilterConfig> configs = redisProperties.getBloomFilters();
        if (CollectionUtils.isEmpty(configs)) {
            return;
        }

        boolean failFast = redisProperties.getBloom() != null && redisProperties.getBloom().isFailFastOnStartup();

        for (Map.Entry<String, RedisProperties.BloomFilterConfig> entry : configs.entrySet()) {
            String filterName = entry.getKey();
            RedisProperties.BloomFilterConfig config = entry.getValue();
            if (config == null) {
                config = new RedisProperties.BloomFilterConfig();
            }

            long expectedInsertions = config.getExpectedInsertions();
            double falseProbability = config.getFalseProbability();
            Assert.isTrue(expectedInsertions > 0,
                    "bloomFilters[" + filterName + "].expectedInsertions 必须大于 0: " + expectedInsertions);
            Assert.isTrue(falseProbability > 0.0 && falseProbability < 1.0,
                    "bloomFilters[" + filterName + "].falseProbability 必须位于 (0, 1): " + falseProbability);

            try {
                boolean created = redisBloomFilter.tryInit(filterName, expectedInsertions, falseProbability);
                if (created) {
                    Duration ttl = config.getTtl();
                    if (ttl != null && !ttl.isZero() && !ttl.isNegative()) {
                        redisBloomFilter.expire(filterName, ttl);
                    }
                    log.info("分布式布隆过滤器 [{}] 声明式预热初始化成功: expectedInsertions={}, falseProbability={}, ttl={}",
                            filterName, expectedInsertions, falseProbability, ttl);
                } else {
                    log.debug("分布式布隆过滤器 [{}] 已在 Redis 中存在，跳过初始化", filterName);
                }
            } catch (Exception e) {
                if (failFast) {
                    throw new IllegalStateException("分布式布隆过滤器 [" + filterName + "] 声明式预热初始化失败", e);
                }
                log.error("分布式布隆过滤器 [{}] 声明式预热初始化失败: {}", filterName, e.getMessage(), e);
            }
        }
    }
}
