package io.github.atengk.boot.storage.properties;

import lombok.Data;
import org.springframework.beans.InvalidPropertyException;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 存储基础设施顶层配置属性
 * <p>
 * 支持单源极简平铺模式与多源 {@code sources} 层次化自动升阶；同时实现纯 Spring 原生 {@link Validator} 契约，
 * 在属性绑定阶段零 Hibernate Validator 依赖地对激活存储源及全局安全/超时/容量配置执行 Fail-Fast 校验。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.storage")
public class StorageProperties implements Validator {

    private static final long MIN_S3_PART_BYTES = DataSize.ofMegabytes(5).toBytes();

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
     * 低基数 Micrometer 可观测性指标配置
     */
    @NestedConfigurationProperty
    private StorageMetricsProperties metrics = new StorageMetricsProperties();

    /**
     * 独立模式内置健康探针配置
     */
    @NestedConfigurationProperty
    private StorageHealthProperties health = new StorageHealthProperties();

    /**
     * 分片上传单个分片允许的最大容量上限（默认 100MB，防未知长度流导致磁盘爆盘或 OOM）
     */
    private DataSize maxChunkSize = DataSize.ofMegabytes(100);

    /**
     * 预签名外链允许签发的最大有效时长上限（默认 7 天，双驱动一致 Fail-Fast 对齐 AWS SigV4 协议上限）
     */
    private Duration maxPresignDuration = Duration.ofDays(7);

    /**
     * 全量列举方法（{@code list} / {@code listPage}）允许返回的最大对象数量安全护栏（默认 10000）
     * 超过该上限时抛出异常并提示改用游标分页 {@code listCursor} 或流式消费 {@code forEachObject}；配置 {@code <= 0} 表示关闭上限
     */
    private int maxListKeys = 10_000;

    @Override
    public boolean supports(Class<?> clazz) {
        return StorageProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        StorageProperties props = (StorageProperties) target;
        if (!props.enabled) {
            return;
        }

        // 1. 校验全局容量与预签名上限
        if (props.maxChunkSize == null || props.maxChunkSize.toBytes() <= 0) {
            reject(errors, "maxChunkSize", "storage.maxChunkSize.invalid",
                    "ateng.boot.storage.max-chunk-size 必须大于 0");
        }
        if (props.maxPresignDuration == null || props.maxPresignDuration.isZero() || props.maxPresignDuration.isNegative()) {
            reject(errors, "maxPresignDuration", "storage.maxPresignDuration.invalid",
                    "ateng.boot.storage.max-presign-duration 必须大于 0");
        }

        // 2. 校验安全防卫、后台守护与健康探针基础配置
        if (props.guard != null) {
            if (props.guard.getMaxFileSize() != null && props.guard.getMaxFileSize().toBytes() <= 0) {
                reject(errors, "guard.maxFileSize", "storage.guard.maxFileSize.invalid",
                        "ateng.boot.storage.guard.max-file-size 若已配置则必须大于 0");
            }
            if (props.guard.getMaxSvgInspectSize() == null || props.guard.getMaxSvgInspectSize().toBytes() <= 0) {
                reject(errors, "guard.maxSvgInspectSize", "storage.guard.maxSvgInspectSize.invalid",
                        "ateng.boot.storage.guard.max-svg-inspect-size 必须大于 0");
            }
        }
        if (props.chunkCleaner != null && props.chunkCleaner.isEnabled()) {
            validatePositiveDuration(props.chunkCleaner.getInterval(), "chunkCleaner.interval",
                    "ateng.boot.storage.chunk-cleaner.interval", errors);
            validatePositiveDuration(props.chunkCleaner.getMaxAge(), "chunkCleaner.maxAge",
                    "ateng.boot.storage.chunk-cleaner.max-age", errors);
        }
        if (props.lifecycleCleaner != null) {
            validatePositiveDuration(props.lifecycleCleaner.getInterval(), "lifecycleCleaner.interval",
                    "ateng.boot.storage.lifecycle-cleaner.interval", errors);
            if (props.lifecycleCleaner.getInitialDelay() == null || props.lifecycleCleaner.getInitialDelay().isNegative()) {
                reject(errors, "lifecycleCleaner.initialDelay", "storage.lifecycleCleaner.initialDelay.invalid",
                        "ateng.boot.storage.lifecycle-cleaner.initial-delay 不能为负数");
            }
            validatePositiveDuration(props.lifecycleCleaner.getLockLeaseTime(), "lifecycleCleaner.lockLeaseTime",
                    "ateng.boot.storage.lifecycle-cleaner.lock-lease-time", errors);
            if (props.lifecycleCleaner.getDefaultBatchSize() <= 0) {
                reject(errors, "lifecycleCleaner.defaultBatchSize", "storage.lifecycleCleaner.defaultBatchSize.invalid",
                        "ateng.boot.storage.lifecycle-cleaner.default-batch-size 必须大于 0");
            }
        }
        if (props.health != null) {
            if (props.health.getCacheTtl() == null || props.health.getCacheTtl().isNegative()) {
                reject(errors, "health.cacheTtl", "storage.health.cacheTtl.invalid",
                        "ateng.boot.storage.health.cache-ttl 不能为负数");
            }
        }

        // 3. 仅强校验实际激活的存储源（纯 Local 工程绝不校验未启用的 S3 字段）
        String normalizedPrimary = (props.primary != null && !props.primary.isBlank())
                ? props.primary.trim()
                : "primary";
        boolean hasPrimaryInSources = false;
        if (props.sources != null && !props.sources.isEmpty()) {
            for (Map.Entry<String, StorageSourceProperties> entry : props.sources.entrySet()) {
                String sourceKey = entry.getKey();
                if (sourceKey == null || sourceKey.isBlank()) {
                    errors.reject("storage.sources.key.blank", "ateng.boot.storage.sources 存储源名称不能为空白");
                    continue;
                }
                if (normalizedPrimary.equals(sourceKey.trim())) {
                    hasPrimaryInSources = true;
                }
                StorageSourceProperties sourceProps = entry.getValue();
                String fieldPrefix = "sources[" + sourceKey + "]";
                String propPrefix = "ateng.boot.storage.sources." + sourceKey;
                if (sourceProps == null) {
                    reject(errors, fieldPrefix, "storage.sources.null", propPrefix + " 配置不能为空");
                    continue;
                }
                validateSource(sourceProps.getType(), sourceProps.getLocal(), sourceProps.getS3(),
                        fieldPrefix, propPrefix, errors);
            }
        }

        if (!hasPrimaryInSources) {
            validateSource(props.type, props.local, props.s3, "", "ateng.boot.storage", errors);
        }
    }

    private void validateSource(String rawType,
                                LocalStorageProperties localProps,
                                S3StorageProperties s3Props,
                                String fieldPrefix,
                                String propPrefix,
                                Errors errors) {
        String normalizedType = (rawType == null || rawType.isBlank()) ? "local" : rawType.trim();
        if ("local".equalsIgnoreCase(normalizedType)) {
            validateLocal(localProps, joinField(fieldPrefix, "local"), propPrefix + ".local", errors);
        } else if ("s3".equalsIgnoreCase(normalizedType)) {
            validateS3(s3Props, joinField(fieldPrefix, "s3"), propPrefix + ".s3", errors);
        } else {
            reject(errors, joinField(fieldPrefix, "type"), "storage.type.invalid",
                    propPrefix + ".type 仅支持 local 或 s3，当前值: " + rawType);
        }
    }

    private void validateLocal(LocalStorageProperties localProps,
                               String fieldPrefix,
                               String propPrefix,
                               Errors errors) {
        if (localProps == null) {
            return;
        }
        if (containsControlChars(localProps.getBasePath())) {
            reject(errors, fieldPrefix + ".basePath", "storage.local.basePath.invalid",
                    propPrefix + ".base-path 不能包含空字符或换行符");
        }
        if (containsControlChars(localProps.getDownloadEndpoint())) {
            reject(errors, fieldPrefix + ".downloadEndpoint", "storage.local.downloadEndpoint.invalid",
                    propPrefix + ".download-endpoint 不能包含空字符或换行符");
        }
        if (containsControlChars(localProps.getUploadEndpoint())) {
            reject(errors, fieldPrefix + ".uploadEndpoint", "storage.local.uploadEndpoint.invalid",
                    propPrefix + ".upload-endpoint 不能包含空字符或换行符");
        }
        if (localProps.getMetadataCacheMaxSize() <= 0) {
            reject(errors, fieldPrefix + ".metadataCacheMaxSize", "storage.local.metadataCacheMaxSize.invalid",
                    propPrefix + ".metadata-cache-max-size 必须大于 0");
        }
        if (localProps.getListEtagMaxFileSize() == null || localProps.getListEtagMaxFileSize().toBytes() < 0) {
            reject(errors, fieldPrefix + ".listEtagMaxFileSize", "storage.local.listEtagMaxFileSize.invalid",
                    propPrefix + ".list-etag-max-file-size 不能为负数");
        }
    }

    private void validateS3(S3StorageProperties s3Props,
                            String fieldPrefix,
                            String propPrefix,
                            Errors errors) {
        if (s3Props == null) {
            reject(errors, fieldPrefix, "storage.s3.null", propPrefix + " 配置不能为空");
            return;
        }
        if (s3Props.getBucket() == null || s3Props.getBucket().isBlank()) {
            reject(errors, fieldPrefix + ".bucket", "storage.s3.bucket.blank",
                    propPrefix + ".bucket 不能为空");
        }
        if (s3Props.getEndpoint() != null && !s3Props.getEndpoint().isBlank()) {
            validateHttpUri(s3Props.getEndpoint(), fieldPrefix + ".endpoint", propPrefix + ".endpoint", errors);
        }
        if (s3Props.getPresignEndpoint() != null && !s3Props.getPresignEndpoint().isBlank()) {
            validateHttpUri(s3Props.getPresignEndpoint(), fieldPrefix + ".presignEndpoint", propPrefix + ".presign-endpoint", errors);
        }
        if (s3Props.getMaxConnections() < 1) {
            reject(errors, fieldPrefix + ".maxConnections", "storage.s3.maxConnections.invalid",
                    propPrefix + ".max-connections 必须大于等于 1");
        }
        if (s3Props.getConnectTimeout() != null) {
            validatePositiveDuration(s3Props.getConnectTimeout(), fieldPrefix + ".connectTimeout", propPrefix + ".connect-timeout", errors);
        }
        if (s3Props.getSocketTimeout() != null) {
            validatePositiveDuration(s3Props.getSocketTimeout(), fieldPrefix + ".socketTimeout", propPrefix + ".socket-timeout", errors);
        }
        if (s3Props.getApiCallTimeout() != null) {
            validatePositiveDuration(s3Props.getApiCallTimeout(), fieldPrefix + ".apiCallTimeout", propPrefix + ".api-call-timeout", errors);
        }
        if (s3Props.getConnectionAcquisitionTimeout() != null) {
            validatePositiveDuration(s3Props.getConnectionAcquisitionTimeout(), fieldPrefix + ".connectionAcquisitionTimeout",
                    propPrefix + ".connection-acquisition-timeout", errors);
        }
        if (s3Props.getConnectionMaxIdleTime() != null) {
            validatePositiveDuration(s3Props.getConnectionMaxIdleTime(), fieldPrefix + ".connectionMaxIdleTime",
                    propPrefix + ".connection-max-idle-time", errors);
        }
        if (s3Props.getConnectionTimeToLive() != null) {
            validatePositiveDuration(s3Props.getConnectionTimeToLive(), fieldPrefix + ".connectionTimeToLive",
                    propPrefix + ".connection-time-to-live", errors);
        }
        if (s3Props.getMultipartPartSize() != null && s3Props.getMultipartPartSize().toBytes() < MIN_S3_PART_BYTES) {
            reject(errors, fieldPrefix + ".multipartPartSize", "storage.s3.multipartPartSize.invalid",
                    propPrefix + ".multipart-part-size 不能小于 5MB（S3 协议分片下限）");
        }
        if (s3Props.getMultipartCopyThreshold() != null && s3Props.getMultipartCopyThreshold().toBytes() < MIN_S3_PART_BYTES) {
            reject(errors, fieldPrefix + ".multipartCopyThreshold", "storage.s3.multipartCopyThreshold.invalid",
                    propPrefix + ".multipart-copy-threshold 不能小于 5MB");
        }
        if (s3Props.getMultipartCopyPartSize() != null && s3Props.getMultipartCopyPartSize().toBytes() < MIN_S3_PART_BYTES) {
            reject(errors, fieldPrefix + ".multipartCopyPartSize", "storage.s3.multipartCopyPartSize.invalid",
                    propPrefix + ".multipart-copy-part-size 不能小于 5MB（S3 协议分片下限）");
        }
    }

    private void validatePositiveDuration(Duration duration, String field, String propName, Errors errors) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            reject(errors, field, "storage.duration.invalid", propName + " 必须大于 0");
        }
    }

    private void validateHttpUri(String rawUri, String field, String propName, Errors errors) {
        String trimmed = rawUri.trim();
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null
                    || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))
                    || host == null || host.isBlank()) {
                reject(errors, field, "storage.s3.uri.invalid",
                        propName + " 必须是合法的 http/https 绝对 URI（含主机名）: " + trimmed);
            }
        } catch (IllegalArgumentException ex) {
            reject(errors, field, "storage.s3.uri.invalid",
                    propName + " 地址语法非法: " + trimmed);
        }
    }

    private static boolean containsControlChars(String value) {
        if (value == null || value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\0' || c == '\r' || c == '\n') {
                return true;
            }
        }
        return false;
    }

    private static String joinField(String prefix, String field) {
        return (prefix == null || prefix.isEmpty()) ? field : prefix + "." + field;
    }

    private static void reject(Errors errors, String field, String code, String message) {
        if (field == null || field.isBlank()) {
            errors.reject(code, message);
            return;
        }
        try {
            errors.rejectValue(field, code, message);
        } catch (InvalidPropertyException ex) {
            errors.reject(code, message);
        }
    }
}
