package io.github.atengk.boot.workflow.autoconfigure;

import io.github.atengk.boot.workflow.metrics.WorkflowMetrics;
import io.github.atengk.boot.workflow.metrics.WorkflowMetricsRecorder;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Micrometer 低基数指标条件装配配置类（类路径与容器同时存在 MeterRegistry 且开关开启时启用）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
@ConditionalOnProperty(prefix = "ateng.boot.workflow.metrics", name = "enabled", havingValue = "true", matchIfMissing = true)
@ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")
class WorkflowMetricsConfiguration {

    /**
     * 注册基于 Micrometer 的低基数工作流度量记录器
     *
     * @param meterRegistry Micrometer 指标注册表
     * @return 工作流度量记录器
     */
    @Bean
    @ConditionalOnMissingBean(WorkflowMetricsRecorder.class)
    public WorkflowMetricsRecorder workflowMetricsRecorder(MeterRegistry meterRegistry) {
        return new WorkflowMetrics(meterRegistry);
    }
}
