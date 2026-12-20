package io.github.atengk.boot.webhook.model;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import lombok.Getter;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Webhook 不可变双态投递请求载体
 * <p>
 * 同时支持强类型事件信封 {@link WebhookEventEnvelope} 与已持久化预序列化 {@code rawPayload} 字节流重放，
 * 使外部补偿调度器在按原 {@code eventId} 重放时免于反序列化漂移，同时支持透传当前重试序号、自定义头与单次超时覆写。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
public final class WebhookDeliveryRequest {

    /**
     * 目标订阅端点配置
     */
    private final WebhookEndpoint endpoint;

    /**
     * 强类型事件信封（与 {@code rawPayload} 二选一）
     */
    private final WebhookEventEnvelope<?> envelope;

    /**
     * 预序列化 UTF-8 JSON 原文字节数组（与 {@code envelope} 二选一）
     */
    private final byte[] rawPayload;

    /**
     * 事件级幂等标识（与 {@code X-Webhook-Id} 对齐）
     */
    private final String eventId;

    /**
     * 业务事件类型（用于日志、事件与回执归档）
     */
    private final String eventType;

    /**
     * 显式租户标识（可为 null）
     */
    private final String tenantId;

    /**
     * 当前尝试序号（从 1 开始，1 表示首次投递）
     */
    private final int attempt;

    /**
     * 本次投递允许的最大尝试次数（为空时回退全局默认上限）
     */
    private final Integer maxAttempts;

    /**
     * 单次请求追加/覆盖的自定义出站请求头
     */
    private final Map<String, String> customHeaders;

    /**
     * 单次请求读取超时覆写（优先级高于端点级配置，仍受全局 maxReadTimeout 封顶）
     */
    private final Duration readTimeout;

    private WebhookDeliveryRequest(WebhookEndpoint endpoint,
                                   WebhookEventEnvelope<?> envelope,
                                   byte[] rawPayload,
                                   String eventId,
                                   String eventType,
                                   String tenantId,
                                   int attempt,
                                   Integer maxAttempts,
                                   Map<String, String> customHeaders,
                                   Duration readTimeout) {
        if (endpoint == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "目标 WebhookEndpoint 不能为空");
        }
        if (envelope == null && rawPayload == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "envelope 与 rawPayload 不能同时为空");
        }
        if (envelope != null && rawPayload != null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "envelope 与 rawPayload 仅允许二选一");
        }
        if (attempt < 1) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "attempt 必须大于或等于 1，实际值: " + attempt);
        }
        if (maxAttempts != null && maxAttempts < 1) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "maxAttempts 必须大于或等于 1，实际值: " + maxAttempts);
        }
        if (readTimeout != null && (readTimeout.isZero() || readTimeout.isNegative())) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "readTimeout 必须为正数");
        }

        String resolvedEventId = envelope != null
                ? envelope.getEventId()
                : (eventId != null && !eventId.isBlank() ? eventId.trim() : null);
        if (resolvedEventId == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "使用 rawPayload 投递时 eventId 不能为空");
        }

        String resolvedEventType = envelope != null
                ? envelope.getEventType()
                : (eventType != null && !eventType.isBlank() ? eventType.trim() : null);
        if (resolvedEventType == null) {
            throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "使用 rawPayload 投递时 eventType 不能为空");
        }

        String resolvedTenantId = (tenantId != null && !tenantId.isBlank())
                ? tenantId.trim()
                : (envelope != null ? envelope.getTenantId() : null);

        this.endpoint = endpoint;
        this.envelope = envelope;
        this.rawPayload = rawPayload != null ? rawPayload.clone() : null;
        this.eventId = resolvedEventId;
        this.eventType = resolvedEventType;
        this.tenantId = resolvedTenantId;
        this.attempt = attempt;
        this.maxAttempts = maxAttempts;
        this.customHeaders = customHeaders != null && !customHeaders.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(customHeaders))
                : Collections.emptyMap();
        this.readTimeout = readTimeout;
    }

    /**
     * 基于强类型事件信封构建首次投递请求
     *
     * @param endpoint 目标端点
     * @param envelope 事件信封
     * @return {@link WebhookDeliveryRequest} 实例
     */
    public static WebhookDeliveryRequest of(WebhookEndpoint endpoint, WebhookEventEnvelope<?> envelope) {
        return builder().endpoint(endpoint).envelope(envelope).build();
    }

    /**
     * 基于预序列化 UTF-8 JSON 文本构建无损重放投递请求
     *
     * @param endpoint   目标端点
     * @param eventId    原事件幂等标识
     * @param eventType  业务事件类型
     * @param rawPayload 预序列化 JSON 文本
     * @return {@link WebhookDeliveryRequest} 实例
     */
    public static WebhookDeliveryRequest ofRaw(WebhookEndpoint endpoint,
                                               String eventId,
                                               String eventType,
                                               String rawPayload) {
        return builder()
                .endpoint(endpoint)
                .eventId(eventId)
                .eventType(eventType)
                .rawPayload(rawPayload)
                .build();
    }

    /**
     * 基于预序列化 UTF-8 JSON 字节数组构建无损重放投递请求
     *
     * @param endpoint   目标端点
     * @param eventId    原事件幂等标识
     * @param eventType  业务事件类型
     * @param rawPayload 预序列化 JSON 字节数组
     * @return {@link WebhookDeliveryRequest} 实例
     */
    public static WebhookDeliveryRequest ofRaw(WebhookEndpoint endpoint,
                                               String eventId,
                                               String eventType,
                                               byte[] rawPayload) {
        return builder()
                .endpoint(endpoint)
                .eventId(eventId)
                .eventType(eventType)
                .rawPayload(rawPayload)
                .build();
    }

    /**
     * 获取构建器实例
     *
     * @return {@link Builder}
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * 是否使用预序列化原始字节载荷模式
     *
     * @return true 表示使用预序列化载荷
     */
    public boolean hasRawPayload() {
        return rawPayload != null;
    }

    /**
     * 获取预序列化载荷字节数组的防御拷贝
     *
     * @return UTF-8 字节数组副本，信封模式时返回 null
     */
    public byte[] getRawPayload() {
        return rawPayload != null ? rawPayload.clone() : null;
    }

    @Override
    public String toString() {
        return "WebhookDeliveryRequest{"
                + "endpoint=" + endpoint
                + ", eventId='" + eventId + '\''
                + ", eventType='" + eventType + '\''
                + ", tenantId='" + tenantId + '\''
                + ", attempt=" + attempt
                + ", maxAttempts=" + maxAttempts
                + ", rawPayloadBytes=" + (rawPayload != null ? rawPayload.length : null)
                + ", customHeaderKeys=" + customHeaders.keySet()
                + ", readTimeout=" + readTimeout
                + '}';
    }

    /**
     * {@link WebhookDeliveryRequest} 建造者
     */
    public static final class Builder {

        private WebhookEndpoint endpoint;
        private WebhookEventEnvelope<?> envelope;
        private byte[] rawPayload;
        private String eventId;
        private String eventType;
        private String tenantId;
        private int attempt = 1;
        private Integer maxAttempts;
        private final Map<String, String> customHeaders = new LinkedHashMap<>();
        private Duration readTimeout;

        private Builder() {
        }

        /**
         * 设置目标订阅端点
         *
         * @param endpoint 订阅端点
         * @return 当前构建器
         */
        public Builder endpoint(WebhookEndpoint endpoint) {
            this.endpoint = endpoint;
            return this;
        }

        /**
         * 设置强类型事件信封（与 {@code rawPayload} 互斥）
         *
         * @param envelope 事件信封
         * @return 当前构建器
         */
        public Builder envelope(WebhookEventEnvelope<?> envelope) {
            this.envelope = envelope;
            return this;
        }

        /**
         * 设置预序列化 JSON 字符串载荷（按 UTF-8 编码固化）
         *
         * @param rawPayload 预序列化 JSON 字符串
         * @return 当前构建器
         */
        public Builder rawPayload(String rawPayload) {
            if (rawPayload == null) {
                throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "rawPayload 不能为空");
            }
            this.rawPayload = rawPayload.getBytes(StandardCharsets.UTF_8);
            return this;
        }

        /**
         * 设置预序列化 JSON 字节数组载荷（内部执行防御拷贝）
         *
         * @param rawPayload 预序列化 UTF-8 字节数组
         * @return 当前构建器
         */
        public Builder rawPayload(byte[] rawPayload) {
            if (rawPayload == null) {
                throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "rawPayload 不能为空");
            }
            this.rawPayload = rawPayload.clone();
            return this;
        }

        /**
         * 指定事件标识（rawPayload 模式下必填）
         *
         * @param eventId 事件 ID
         * @return 当前构建器
         */
        public Builder eventId(String eventId) {
            this.eventId = eventId;
            return this;
        }

        /**
         * 指定业务事件类型（rawPayload 模式下必填）
         *
         * @param eventType 事件类型
         * @return 当前构建器
         */
        public Builder eventType(String eventType) {
            this.eventType = eventType;
            return this;
        }

        /**
         * 显式指定租户标识
         *
         * @param tenantId 租户 ID
         * @return 当前构建器
         */
        public Builder tenantId(String tenantId) {
            this.tenantId = tenantId;
            return this;
        }

        /**
         * 指定当前投递尝试序号（从 1 开始）
         *
         * @param attempt 尝试序号
         * @return 当前构建器
         */
        public Builder attempt(int attempt) {
            this.attempt = attempt;
            return this;
        }

        /**
         * 指定最大允许尝试次数上限
         *
         * @param maxAttempts 最大尝试次数
         * @return 当前构建器
         */
        public Builder maxAttempts(Integer maxAttempts) {
            this.maxAttempts = maxAttempts;
            return this;
        }

        /**
         * 追加单条单次覆盖自定义请求头
         *
         * @param name  请求头名称
         * @param value 请求头值
         * @return 当前构建器
         */
        public Builder customHeader(String name, String value) {
            if (name == null || name.isBlank()) {
                throw new BusinessException(WebhookResultCode.HEADER_FORBIDDEN, "自定义请求头名称不能为空");
            }
            if (value == null) {
                throw new BusinessException(WebhookResultCode.HEADER_FORBIDDEN, "自定义请求头值不能为 null: " + name);
            }
            this.customHeaders.put(name, value);
            return this;
        }

        /**
         * 批量追加单次覆盖自定义请求头
         *
         * @param headers 请求头字典
         * @return 当前构建器
         */
        public Builder customHeaders(Map<String, String> headers) {
            if (headers != null) {
                headers.forEach(this::customHeader);
            }
            return this;
        }

        /**
         * 指定单次读取超时覆盖时长
         *
         * @param readTimeout 读取超时时长
         * @return 当前构建器
         */
        public Builder readTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
            return this;
        }

        /**
         * 构建不可变投递请求
         *
         * @return {@link WebhookDeliveryRequest} 实例
         */
        public WebhookDeliveryRequest build() {
            return new WebhookDeliveryRequest(
                    endpoint,
                    envelope,
                    rawPayload,
                    eventId,
                    eventType,
                    tenantId,
                    attempt,
                    maxAttempts,
                    customHeaders,
                    readTimeout
            );
        }
    }
}
