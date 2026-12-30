package io.github.atengk.boot.mybatisplus.autoconfigure;

import io.github.atengk.boot.mybatisplus.metrics.MybatisPlusMetrics;
import io.github.atengk.boot.mybatisplus.metrics.MybatisPlusMetricsRecorder;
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
 * MyBatis-Plus 低基数 Micrometer 指标自动装配类
 * 仅在类路径与 Spring 容器同时存在 {@link MeterRegistry} 且模块及指标开关均开启时装配，零强依赖。
 *
 * @author Ateng
 * @since 2026-12-25
 */
@AutoConfiguration
@AutoConfigureBefore(AtengMybatisPlusAutoConfiguration.class)
@AutoConfigureAfter(name = {
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration"
})
@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
@ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")
public class MybatisPlusMetricsConfiguration {

    /**
     * 注册基于 Micrometer 的持久层低基数指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心
     * @return 持久层指标记录器
     */
    @Bean
    @ConditionalOnMissingBean(MybatisPlusMetricsRecorder.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.metrics", name = "enabled", havingValue = "true", matchIfMissing = true)
    public MybatisPlusMetricsRecorder mybatisPlusMetricsRecorder(MeterRegistry meterRegistry) {
        return new MybatisPlusMetrics(meterRegistry);
    }
}
