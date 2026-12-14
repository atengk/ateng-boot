package io.github.atengk.boot.storage.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 存储基础设施顶层配置属性
 * 支持单源极简平铺模式与多源 sources 层次化自动升阶
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.storage")
public class StorageProperties {

    /**
     * 是否启用存储基础设施自动装配
     */
    private boolean enabled = true;

    /**
     * 单源模式默认存储驱动类型（默认 local，可选 local / s3）
     */
    private String type = "local";

    /**
     * 默认主存储源标识（多源模式下生效，默认 primary）
     */
    private String primary = "primary";

    /**
     * 本地磁盘存储配置
     */
    @NestedConfigurationProperty
    private LocalStorageProperties local = new LocalStorageProperties();

    /**
     * S3 兼容协议存储配置
     */
    @NestedConfigurationProperty
    private S3StorageProperties s3 = new S3StorageProperties();

    /**
     * 命名多存储源配置字典（配置 sources 时自动激活多源拓扑）
     */
    private Map<String, StorageSourceProperties> sources = new LinkedHashMap<>();

    /**
     * 存储安全防卫与魔数特征嗅探配置
     */
    @NestedConfigurationProperty
    private StorageGuardProperties guard = new StorageGuardProperties();

    /**
     * 孤儿分片碎片生命周期治理与后台清理配置
     */
    @NestedConfigurationProperty
    private ChunkCleanerProperties chunkCleaner = new ChunkCleanerProperties();

    /**
     * 通用可配置前缀对象 TTL 过期清理调度配置（默认关闭）
     */
    @NestedConfigurationProperty
    private LifecycleCleanerProperties lifecycleCleaner = new LifecycleCleanerProperties();

    /**
     * 分片上传单个分片允许的最大容量上限（默认 100MB，防未知长度流导致磁盘爆盘或 OOM）
     */
    private DataSize maxChunkSize = DataSize.ofMegabytes(100);
}
