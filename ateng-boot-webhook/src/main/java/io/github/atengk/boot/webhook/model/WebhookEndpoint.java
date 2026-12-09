package io.github.atengk.boot.webhook.model;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.core.WebhookUrlMasker;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import lombok.EqualsAndHashCode;
import lombok.Getter;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Webhook 不可变订阅端点配置载体
 * <p>
 * 封装目标 URL、签名双密钥、可选端点标识、自定义出站请求头及单端点读取超时覆盖；
 * {@link #toString()} 强制脱敏 URL 凭据/查询参数、屏蔽密钥且仅输出自定义头键名以防敏感头值泄漏。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Getter
@EqualsAndHashCode
public final class WebhookEndpoint {

    /**
     * 可选宿主侧订阅端点业务标识（便于日志与死信关联）
     */
    private final String endpointId;

    /**
     * 目标回调 URL
     */
    private final String url;

    /**
     * 签名密钥载体（永不为 null）
     */
    private final WebhookSecret secret;

    /**
     * 端点级附加自定义出站请求头（只读不可变视图）
     */
    private final Map<String, String> customHeaders;

    /**
     * 可选单端点读取超时覆盖时长（受全局 maxReadTimeout 封顶）
     */
    private final Duration readTimeout;

    private WebhookEndpoint(String endpointId,
                            String url,
                            WebhookSecret secret,
                            Map<String, String> customHeaders,
                            Duration readTimeout) {
        this.endpointId = endpointId;
        this.url = url;
        this.secret = secret != null ? secret : WebhookSecret.empty();
        this.customHeaders = customHeaders != null && !customHeaders.isEmpty()
                ? Collections.unmodifiableMap(new LinkedHashMap<>(customHeaders))
                : Collections.emptyMap();
        this.readTimeout = readTimeout;
    }

    /**
     * 快速构建带单主密钥的 Webhook 端点
     *
     * @param url           目标回调 URL
     * @param primarySecret 主签名密钥
     * @return 不可变 {@link WebhookEndpoint} 实例
     */
    public static WebhookEndpoint of(String url, String primarySecret) {
        return builder().url(url).secret(WebhookSecret.of(primarySecret)).build();
    }

    /**
     * 快速构建带双密钥轮换凭据的 Webhook 端点
     *
     * @param url    目标回调 URL
     * @param secret 签名密钥载体
     * @return 不可变 {@link WebhookEndpoint} 实例
     */
    public static WebhookEndpoint of(String url, WebhookSecret secret) {
        return builder().url(url).secret(secret).build();
    }

    /**
     * 构建无签名密钥的 Webhook 端点（仅当 {@code require-secret=false} 时允许投递）
     *
     * @param url 目标回调 URL
     * @return 不可变 {@link WebhookEndpoint} 实例
     */
    public static WebhookEndpoint unsigned(String url) {
        return builder().url(url).secret(WebhookSecret.empty()).build();
    }

    /**
     * 获取构建器实例
     *
     * @return {@link Builder}
     */
    public static Builder builder() {
        return new Builder();
    }

    @Override
    public String toString() {
        return "WebhookEndpoint{"
                + "endpointId='" + endpointId + '\''
                + ", url='" + WebhookUrlMasker.maskUrl(url) + '\''
                + ", secret=" + secret
                + ", customHeaderKeys=" + customHeaders.keySet()
                + ", readTimeout=" + readTimeout
                + '}';
    }

    /**
     * {@link WebhookEndpoint} 建造者
     */
    public static final class Builder {

        private String endpointId;
        private String url;
        private WebhookSecret secret = WebhookSecret.empty();
        private final Map<String, String> customHeaders = new LinkedHashMap<>();
        private Duration readTimeout;

        private Builder() {
        }

        /**
         * 设置宿主侧订阅端点标识
         *
         * @param endpointId 端点 ID
         * @return 当前构建器
         */
        public Builder endpointId(String endpointId) {
            this.endpointId = (endpointId != null && !endpointId.isBlank()) ? endpointId.trim() : null;
            return this;
        }

        /**
         * 设置目标回调 URL
         *
         * @param url 回调 URL
         * @return 当前构建器
         */
        public Builder url(String url) {
            this.url = url;
            return this;
        }

        /**
         * 设置主签名密钥
         *
         * @param primarySecret 主签名密钥
         * @return 当前构建器
         */
        public Builder secret(String primarySecret) {
            this.secret = WebhookSecret.of(primarySecret);
            return this;
        }

        /**
         * 设置双密钥凭据载体
         *
         * @param secret 密钥载体
         * @return 当前构建器
         */
        public Builder secret(WebhookSecret secret) {
            this.secret = secret != null ? secret : WebhookSecret.empty();
            return this;
        }

        /**
         * 追加单条自定义出站请求头
         *
         * @param name  请求头名称
         * @param value 请求头取值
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
         * 批量追加自定义出站请求头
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
         * 设置单端点读取超时时间（受全局 maxReadTimeout 封顶）
         *
         * @param readTimeout 读取超时时长（必须为正数）
         * @return 当前构建器
         */
        public Builder readTimeout(Duration readTimeout) {
            if (readTimeout != null && (readTimeout.isZero() || readTimeout.isNegative())) {
                throw new BusinessException(WebhookResultCode.INVALID_PARAMETER, "readTimeout 必须为正数");
            }
            this.readTimeout = readTimeout;
            return this;
        }

        /**
         * 完成构建不可变端点对象
         *
         * @return {@link WebhookEndpoint} 实例
         */
        public WebhookEndpoint build() {
            return new WebhookEndpoint(endpointId, url, secret, customHeaders, readTimeout);
        }
    }
}
