package io.github.atengk.boot.satoken.autoconfigure;

import io.github.atengk.boot.satoken.metrics.SaTokenMetrics;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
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
 * Sa-Token 低基数 Micrometer 指标自动装配类
 * <p>
 * 仅当类路径与 Spring 容器同时存在 {@link MeterRegistry} 且模块与指标开关均开启时装配，
 * 对未引入 Actuator/Micrometer 的轻量工程保持零强依赖。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@AutoConfiguration
@AutoConfigureBefore(AtengSaTokenAutoConfiguration.class)
@AutoConfigureAfter(name = {
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration"
})
@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
@ConditionalOnProperty(prefix = "ateng.boot.satoken", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")
public class SaTokenMetricsConfiguration {

    /**
     * 注册基于 Micrometer 的 Sa-Token 低基数指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心
     * @return Sa-Token 指标记录器
     */
    @Bean
    @ConditionalOnMissingBean(SaTokenMetricsRecorder.class)
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.metrics", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SaTokenMetricsRecorder saTokenMetricsRecorder(MeterRegistry meterRegistry) {
        return new SaTokenMetrics(meterRegistry);
    }
}
