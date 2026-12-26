package io.github.atengk.boot.storage.properties;

import lombok.Data;

/**
 * 存储基础设施低基数可观测性指标配置属性
 * <p>
 * 仅在类路径与 Spring 容器同时存在 {@code MeterRegistry} 时生效，未引入 Micrometer 依赖时平滑跳过。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
public class StorageMetricsProperties {

    /**
     * 是否启用存储低基数 Micrometer 指标采集（默认 {@code true}）
     */
    private boolean enabled = true;
}
