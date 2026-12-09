package io.github.atengk.boot.webhook.properties;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

/**
 * Webhook 安全出站基础设施强类型配置属性类
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.webhook")
public class WebhookProperties {

    /**
     * 是否启用 Webhook 自动装配（默认开启）
     */
    private boolean enabled = true;

    /**
     * 自定义出站 User-Agent 请求头（为空时回退至 ateng-boot-webhook/&lt;version&gt;）
     */
    private String userAgent;

    /**
     * 物理隔离 Apache HttpClient 5 连接池与超时治理配置
     */
    @NestedConfigurationProperty
    private PoolProperties pool = new PoolProperties();

    /**
     * 签名密钥、防重放窗口与载荷容量安全治理配置
     */
    @NestedConfigurationProperty
    private SecurityProperties security = new SecurityProperties();

    /**
     * 启动期或手工构造期主动校验全部配置边界（Fail-Fast）
     */
    public void validate() {
        if (userAgent != null) {
            if (userAgent.isBlank()) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                        "ateng.boot.webhook.user-agent 若显式配置则不能为空白字符");
            }
            if (containsControlChar(userAgent)) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                        "ateng.boot.webhook.user-agent 不允许包含控制字符或换行符");
            }
        }
        if (pool == null) {
            throw new BusinessException(WebhookResultCode.CONFIG_INVALID, "ateng.boot.webhook.pool 配置不能为空");
        }
        pool.validate();
        if (security == null) {
            throw new BusinessException(WebhookResultCode.CONFIG_INVALID, "ateng.boot.webhook.security 配置不能为空");
        }
        security.validate();
    }

    /**
     * 判断文本是否包含 ASCII 控制字符（含 CR/LF/NUL）
     *
     * @param text 待检查文本
     * @return 若包含控制字符返回 true
     */
    public static boolean containsControlChar(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c <= 0x1F || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    /**
     * 物理隔离 HttpClient 5 连接池与超时治理配置
     */
    @Data
    public static class PoolProperties {

        /**
         * TCP 建连超时时间（默认 3s）
         */
        private Duration connectTimeout = Duration.ofSeconds(3);

        /**
         * 从连接池租借连接超时时间（默认 2s）
         */
        private Duration connectionRequestTimeout = Duration.ofSeconds(2);

        /**
         * 默认 Socket 响应读取超时时间（默认 10s）
         */
        private Duration readTimeout = Duration.ofSeconds(10);

        /**
         * 单端点/单次请求覆写读取超时的硬封顶上限（默认 30s）
         */
        private Duration maxReadTimeout = Duration.ofSeconds(30);

        /**
         * 连接池全局最大总连接数（默认 200）
         */
        private int maxConnections = 200;

        /**
         * 单路由最大并发连接数（默认 20）
         */
        private int maxPerRoute = 20;

        /**
         * 空闲连接驱逐超时时间（默认 30s）
         */
        private Duration idleTimeout = Duration.ofSeconds(30);

        /**
         * 空闲后重新借出前的保活探活阈值（默认 5s）
         */
        private Duration validateAfterInactivity = Duration.ofSeconds(5);

        /**
         * 校验连接池与超时边界
         */
        public void validate() {
            requirePositive(connectTimeout, "ateng.boot.webhook.pool.connect-timeout");
            requirePositive(connectionRequestTimeout, "ateng.boot.webhook.pool.connection-request-timeout");
            requirePositive(readTimeout, "ateng.boot.webhook.pool.read-timeout");
            requirePositive(maxReadTimeout, "ateng.boot.webhook.pool.max-read-timeout");
            if (maxReadTimeout.compareTo(readTimeout) < 0) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                        "ateng.boot.webhook.pool.max-read-timeout 不得小于 read-timeout");
            }
            if (maxConnections < 1) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                        "ateng.boot.webhook.pool.max-connections 必须大于或等于 1");
            }
            if (maxPerRoute < 1 || maxPerRoute > maxConnections) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                        "ateng.boot.webhook.pool.max-per-route 必须在 [1, max-connections] 范围内");
            }
            requirePositive(idleTimeout, "ateng.boot.webhook.pool.idle-timeout");
            if (validateAfterInactivity == null || validateAfterInactivity.isNegative()) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                        "ateng.boot.webhook.pool.validate-after-inactivity 不能为空且不能为负数");
            }
        }

        private static void requirePositive(Duration duration, String key) {
            if (duration == null || duration.isZero() || duration.isNegative()) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID, key + " 必须为正数");
            }
        }
    }

    /**
     * 签名密钥、防重放窗口与载荷容量安全治理配置
     */
    @Data
    public static class SecurityProperties {

        /**
         * 是否强制要求配置非空主签名密钥（默认 true，显式设为 false 时允许无签名投递）
         */
        private boolean requireSecret = true;

        /**
         * 对称验签允许的时间戳防重放及未来时钟偏移容差（默认 5m，设为 0s 时跳过时间窗检查）
         */
        private Duration signatureTolerance = Duration.ofMinutes(5);

        /**
         * 出站事件载荷允许的最大字节上限（默认 1MB）
         */
        private DataSize maxPayloadBytes = DataSize.ofMegabytes(1);

        /**
         * 远端 HTTP 响应体允许读取的最大字节上限（默认 16KB，超限立即截断并中止读取）
         */
        private DataSize maxResponseBytes = DataSize.ofKilobytes(16);

        /**
         * 校验安全子配置边界
         */
        public void validate() {
            if (signatureTolerance == null || signatureTolerance.isNegative()) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                        "ateng.boot.webhook.security.signature-tolerance 不能为空且不能为负数");
            }
            if (maxPayloadBytes == null || maxPayloadBytes.toBytes() <= 0) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                        "ateng.boot.webhook.security.max-payload-bytes 必须大于 0");
            }
            if (maxResponseBytes == null || maxResponseBytes.toBytes() <= 0) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                        "ateng.boot.webhook.security.max-response-bytes 必须大于 0");
            }
        }
    }
}
