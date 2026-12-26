package io.github.atengk.boot.redis.autoconfigure;

import io.github.atengk.boot.redis.metrics.RedisMetrics;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * Redis 低基数 Micrometer 指标自动装配类
 * <p>
 * 仅在类路径与 Spring 容器同时存在 {@link MeterRegistry} 且模块及指标总开关开启时装配，对未引入 Actuator/Micrometer 的轻量工程零强依赖。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@AutoConfiguration
@AutoConfigureBefore(AtengRedisAutoConfiguration.class)
@AutoConfigureAfter(name = {
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration"
})
@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
@ConditionalOnProperty(prefix = "ateng.boot.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")
public class RedisMetricsConfiguration {

    /**
     * 注册基于 Micrometer 的 Redis 低基数指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心
     * @return Redis 指标记录器
     */
    @Bean
    @ConditionalOnMissingBean(RedisMetricsRecorder.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.metrics", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisMetricsRecorder redisMetricsRecorder(MeterRegistry meterRegistry) {
        return new RedisMetrics(meterRegistry);
    }
}
