package io.github.atengk.boot.webhook.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.ToString;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Webhook 标准化对外事件信封模型
 * <p>
 * 清晰区分跨重试恒定的事件级幂等键 {@code eventId}（映射出站头 {@code X-Webhook-Id}）与单次尝试追踪标识 {@code deliveryId}；
 * {@code tenantId} 仅支持调用方显式指定，绝不隐式读取线程本地租户上下文以防租户信息意外外泄；
 * {@code timestamp} 统一按标准 ISO-8601 UTC 字符串序列化，确保跨语言对接方无歧义解析。
 * </p>
 *
 * @param <T> 业务事件数据载荷泛型
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@ToString
@EqualsAndHashCode
public final class WebhookEventEnvelope<T> {

    /**
     * 事件级全局唯一幂等标识（同时写入请求头 X-Webhook-Id，跨重试保持不变）
     */
    private final String eventId;

    /**
     * 业务事件类型标识（如 order.paid、invoice.issued）
     */
    private final String eventType;

    /**
     * 事件产生时间（UTC ISO-8601 字符串格式序列化）
     */
    @JsonFormat(shape = JsonFormat.Shape.STRING, timezone = "UTC")
    private final Instant timestamp;

    /**
     * 显式声明的租户标识（严禁隐式读取 TenantContextHolder，未显式传入时为 null 并省略序列化）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final String tenantId;

    /**
     * 可选事件 Schema API 版本号（未指定时省略序列化）
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private final String apiVersion;

    /**
     * 业务事件数据体载荷
     */
    private final T data;

    /**
     * 可选扩展元数据字典（空时不序列化）
     */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    private final Map<String, String> metadata;

    @JsonCreator
    private WebhookEventEnvelope(@JsonProperty("eventId") String eventId,
                                 @JsonProperty("eventType") String eventType,
                                 @JsonProperty("timestamp") Instant timestamp,
                                 @JsonProperty("tenantId") String tenantId,
                                 @JsonProperty("apiVersion") String apiVersion,
                                 @JsonProperty("data") T data,
                                 @JsonProperty("metadata") Map<String, String> metadata) {
        if (eventType == null || eventType.isBlank()) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "Webhook 事件类型 eventType 不能为空");
        }
        this.eventId = (eventId != null && !eventId.isBlank()) ? eventId.trim() : IdUtil.fastSimpleUUID();
        this.eventType = eventType.trim();
        this.timestamp = timestamp != null ? timestamp : Instant.now();
        this.tenantId = (tenantId != null && !tenantId.isBlank()) ? tenantId.trim() : null;
        this.apiVersion = (apiVersion != null && !apiVersion.isBlank()) ? apiVersion.trim() : null;
        this.data = data;
        this.metadata = metadata != null && !metadata.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(metadata))
                : Collections.emptyMap();
    }

    /**
     * 快速构造标准事件信封（自动生成 eventId 与当前 UTC 时间，tenantId 为 null）
     *
     * @param eventType 业务事件类型
     * @param data      业务数据载荷
     * @param <T>       载荷类型
     * @return 不可变 {@link WebhookEventEnvelope} 实例
     */
    public static <T> WebhookEventEnvelope<T> of(String eventType, T data) {
        return WebhookEventEnvelope.<T>builder()
                .eventType(eventType)
                .data(data)
                .build();
    }

    /**
     * 快速构造显式携带租户标识的事件信封
     *
     * @param eventType 业务事件类型
     * @param tenantId  显式租户标识（可为 null）
     * @param data      业务数据载荷
     * @param <T>       载荷类型
     * @return 不可变 {@link WebhookEventEnvelope} 实例
     */
    public static <T> WebhookEventEnvelope<T> of(String eventType, String tenantId, T data) {
        return WebhookEventEnvelope.<T>builder()
                .eventType(eventType)
                .tenantId(tenantId)
                .data(data)
                .build();
    }

    /**
     * 获取泛型信封建造者
     *
     * @param <T> 业务数据载荷类型
     * @return {@link Builder}
     */
    public static <T> Builder<T> builder() {
        return new Builder<>();
    }

    /**
     * {@link WebhookEventEnvelope} 建造者
     *
     * @param <T> 业务数据载荷类型
     */
    public static final class Builder<T> {

        private String eventId;
        private String eventType;
        private Instant timestamp;
        private String tenantId;
        private String apiVersion;
        private T data;
        private final Map<String, String> metadata = new LinkedHashMap<>();

        private Builder() {
        }

        /**
         * 指定事件级全局唯一幂等标识（缺省自动生成）
         *
         * @param eventId 事件 ID
         * @return 当前构建器
         */
        public Builder<T> eventId(String eventId) {
            this.eventId = eventId;
            return this;
        }

        /**
         * 指定业务事件类型（必填）
         *
         * @param eventType 事件类型
         * @return 当前构建器
         */
        public Builder<T> eventType(String eventType) {
            this.eventType = eventType;
            return this;
        }

        /**
         * 指定事件产生时间（缺省取当前 UTC 时刻）
         *
         * @param timestamp UTC 时刻
         * @return 当前构建器
         */
        public Builder<T> timestamp(Instant timestamp) {
            this.timestamp = timestamp;
            return this;
        }

        /**
         * 显式指定事件归属租户标识
         *
         * @param tenantId 租户 ID
         * @return 当前构建器
         */
        public Builder<T> tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        /**
         * 指定事件 Schema API 版本号
         *
         * @param apiVersion API 版本
         * @return 当前构建器
         */
        public Builder<T> apiVersion(String apiVersion) {
            this.apiVersion = apiVersion;
            return this;
        }

        /**
         * 设置业务数据载荷
         *
         * @param data 业务数据对象
         * @return 当前构建器
         */
        public Builder<T> data(T data) {
            this.data = data;
            return this;
        }

        /**
         * 追加单条扩展元数据
         *
         * @param key   元数据键
         * @param value 元数据值
         * @return 当前构建器
         */
        public Builder<T> metadata(String key, String value) {
            if (key != null && !key.isBlank() && value != null) {
                this.metadata.put(key, value);
            }
            return this;
        }

        /**
         * 批量追加扩展元数据
         *
         * @param metadata 元数据字典
         * @return 当前构建器
         */
        public Builder<T> metadata(Map<String, String> metadata) {
            if (metadata != null) {
                metadata.forEach(this::metadata);
            }
            return this;
        }

        /**
         * 完成构建不可变事件信封
         *
         * @return {@link WebhookEventEnvelope} 实例
         */
        public WebhookEventEnvelope<T> build() {
            return new WebhookEventEnvelope<>(eventId, eventType, timestamp, tenantId, apiVersion, data, metadata);
        }
    }
}
