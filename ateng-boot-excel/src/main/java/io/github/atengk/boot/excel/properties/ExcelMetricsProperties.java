package io.github.atengk.boot.excel.properties;

import lombok.Data;

/**
 * Excel 低基数可观测性指标配置属性
 * <p>
 * 仅当类路径与 Spring 容器存在 Micrometer {@code MeterRegistry} 时按需装配，未引入时零强依赖自动降级为 NOOP。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
public class ExcelMetricsProperties {

    /**
     * 是否启用 {@code ateng.excel.*} 低基数 Micrometer 指标采集（默认 true）
     */
    private boolean enabled = true;
}
