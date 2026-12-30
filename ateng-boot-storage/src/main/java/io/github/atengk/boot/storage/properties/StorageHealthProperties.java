package io.github.atengk.boot.storage.properties;

import lombok.Data;

import java.time.Duration;

/**
 * 存储健康探针配置属性
 * <p>
 * 面向独立部署场景下的内置 {@code StorageHealthIndicator} 提供轻量探活防刷缓存配置。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
public class StorageHealthProperties {

    /**
     * 内置健康探针结果缓存有效时长（默认 {@code 0s} 表示每次实时探测；生产高频探活可配置为 {@code 10s}~{@code 30s}）
     */
    private Duration cacheTtl = Duration.ZERO;
}
