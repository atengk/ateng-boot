package io.github.atengk.boot.storage.autoconfigure;

import io.github.atengk.boot.storage.metrics.StorageMetrics;
import io.github.atengk.boot.storage.metrics.StorageMetricsRecorder;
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
 * 存储基础设施低基数 Micrometer 指标自动装配类
 * <p>
 * 仅当类路径与 Spring 容器同时存在 {@link MeterRegistry} 且存储模块与指标开关均开启时装配，
 * 对未引入 Actuator / Micrometer 的轻量应用保持零强依赖与零静态状态污染。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@AutoConfiguration
@AutoConfigureBefore(AtengStorageAutoConfiguration.class)
@AutoConfigureAfter(name = {
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration"
})
@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
@ConditionalOnProperty(prefix = "ateng.boot.storage", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")
public class StorageMetricsConfiguration {

    /**
     * 注册基于 Micrometer 的存储低基数指标记录器
     *
     * @param meterRegistry Micrometer 指标注册中心
     * @return 存储指标记录器实例
     */
    @Bean
    @ConditionalOnMissingBean(StorageMetricsRecorder.class)
    @ConditionalOnProperty(prefix = "ateng.boot.storage.metrics", name = "enabled", havingValue = "true", matchIfMissing = true)
    public StorageMetricsRecorder storageMetricsRecorder(MeterRegistry meterRegistry) {
        return new StorageMetrics(meterRegistry);
    }
}
