package io.github.atengk.boot.realtime.autoconfigure;

import io.github.atengk.boot.realtime.metrics.RealtimeMetrics;
import io.github.atengk.boot.realtime.metrics.RealtimeMetricsRecorder;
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
 * 实时通信低基数 Micrometer 指标自动装配类
 * <p>
 * 仅当类路径与 Spring 容器同时存在 {@link MeterRegistry} 且实时底座与指标开关均开启时装配，
 * 对未引入 Actuator / Micrometer 的轻量应用保持零强依赖与零静态状态污染。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@AutoConfiguration
@AutoConfigureBefore(AtengRealtimeAutoConfiguration.class)
@AutoConfigureAfter(name = {
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration"
})
@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
@ConditionalOnProperty(prefix = "ateng.boot.realtime", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")
public class RealtimeMetricsConfiguration {

    /**
     * 注册基于 Micrometer 的实时通信低基数指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心
     * @return 实时指标记录器实例
     */
    @Bean
    @ConditionalOnMissingBean(RealtimeMetricsRecorder.class)
    @ConditionalOnProperty(prefix = "ateng.boot.realtime.metrics", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RealtimeMetricsRecorder realtimeMetricsRecorder(MeterRegistry meterRegistry) {
        return new RealtimeMetrics(meterRegistry);
    }
}
