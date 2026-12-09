package io.github.atengk.boot.webhook.properties;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.webhook.exception.WebhookResultCode;
import lombok.Data;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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
     * 签名密钥、防重放窗口、SSRF 防卫与载荷容量安全治理配置
     */
    @NestedConfigurationProperty
    private SecurityProperties security = new SecurityProperties();

    /**
     * 出口正向代理治理配置
     */
    @NestedConfigurationProperty
    private ProxyProperties proxy = new ProxyProperties();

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
        if (proxy == null) {
            throw new BusinessException(WebhookResultCode.CONFIG_INVALID, "ateng.boot.webhook.proxy 配置不能为空");
        }
        proxy.validate();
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
         * 是否强制目标端点必须使用 HTTPS 协议（默认 true）
         */
        private boolean requireHttps = true;

        /**
         * 是否拦截内网、回环、链路本地（含云元数据）及保留地址（默认 true）
         */
        private boolean blockPrivateAddresses = true;

        /**
         * 严格出站目标主机白名单（支持精确主机名与 .suffix 后缀；为空表示不限公网主机，非空表示仅允许投递至列表内主机）
         */
        private List<String> allowedHosts = new ArrayList<>();

        /**
         * 允许使用明文 HTTP 协议的例外主机列表（仅放行协议本身，不绕过私有/保留地址阻断）
         */
        private List<String> httpAllowedHosts = new ArrayList<>();

        /**
         * 允许解析或建连至私有/回环地址的例外主机列表（供私有化回调或本地回环测试使用）
         */
        private List<String> privateAddressAllowedHosts = new ArrayList<>();

        /**
         * 允许出站的目标端口白名单（为空表示允许全部 1~65535 合法端口）
         */
        private List<Integer> allowedPorts = new ArrayList<>();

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
            validateHostPatterns(allowedHosts, "ateng.boot.webhook.security.allowed-hosts");
            validateHostPatterns(httpAllowedHosts, "ateng.boot.webhook.security.http-allowed-hosts");
            validateHostPatterns(privateAddressAllowedHosts, "ateng.boot.webhook.security.private-address-allowed-hosts");
            if (allowedPorts != null) {
                for (Integer port : allowedPorts) {
                    if (port == null || port < 1 || port > 65535) {
                        throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                                "ateng.boot.webhook.security.allowed-ports 包含非法端口号: " + port);
                    }
                }
            }
        }

        private static void validateHostPatterns(List<String> patterns, String key) {
            if (patterns == null) {
                return;
            }
            for (String pattern : patterns) {
                if (pattern == null || pattern.isBlank()) {
                    throw new BusinessException(WebhookResultCode.CONFIG_INVALID, key + " 不允许包含空白主机项");
                }
                String trimmed = pattern.trim();
                if (containsControlChar(trimmed) || containsWhitespace(trimmed) || trimmed.contains("://")) {
                    throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                            key + " 包含非法主机模式: " + trimmed);
                }
            }
        }
    }

    /**
     * 出口正向代理安全配置
     */
    @Data
    @ToString(exclude = "password")
    public static class ProxyProperties {

        /**
         * 是否启用出口正向代理（默认 false）
         */
        private boolean enabled = false;

        /**
         * 代理服务器主机名或 IP
         */
        private String host;

        /**
         * 代理服务器端口号（默认 8080）
         */
        private int port = 8080;

        /**
         * 代理认证用户名（可选）
         */
        private String username;

        /**
         * 代理认证密码（可选，已从 toString 排除）
         */
        private String password;

        /**
         * 不经过代理直连的主机规则列表（支持精确主机名、*.domain 与 10.* 通配符）
         */
        private List<String> nonProxyHosts = new ArrayList<>();

        /**
         * 校验代理子配置边界
         */
        public void validate() {
            if (enabled) {
                if (host == null || host.isBlank()) {
                    throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                            "启用代理时 ateng.boot.webhook.proxy.host 不能为空");
                }
                String trimmedHost = host.trim();
                if (containsControlChar(trimmedHost) || containsWhitespace(trimmedHost) || trimmedHost.contains("://")) {
                    throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                            "ateng.boot.webhook.proxy.host 格式非法: " + trimmedHost);
                }
                if (port < 1 || port > 65535) {
                    throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                            "ateng.boot.webhook.proxy.port 必须在 [1, 65535] 范围内，实际值: " + port);
                }
            }
            if (username != null && containsControlChar(username)) {
                throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                        "ateng.boot.webhook.proxy.username 不允许包含控制字符");
            }
            if (nonProxyHosts != null) {
                for (String pattern : nonProxyHosts) {
                    if (pattern == null || pattern.isBlank()) {
                        throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                                "ateng.boot.webhook.proxy.non-proxy-hosts 不允许包含空白项");
                    }
                    String trimmed = pattern.trim();
                    if (containsControlChar(trimmed) || containsWhitespace(trimmed)) {
                        throw new BusinessException(WebhookResultCode.CONFIG_INVALID,
                                "ateng.boot.webhook.proxy.non-proxy-hosts 包含非法项: " + trimmed);
                    }
                }
            }
        }

        /**
         * 判断指定目标主机是否匹配不经代理直连规则
         *
         * @param targetHost 目标主机名
         * @return true 表示绕过代理直连
         */
        public boolean isNonProxyHost(String targetHost) {
            if (targetHost == null || targetHost.isBlank() || nonProxyHosts == null || nonProxyHosts.isEmpty()) {
                return false;
            }
            String cleanHost = targetHost.trim().toLowerCase(Locale.ROOT);
            for (String pattern : nonProxyHosts) {
                if (pattern == null || pattern.isBlank()) {
                    continue;
                }
                String cleanPattern = pattern.trim().toLowerCase(Locale.ROOT);
                if ("*".equals(cleanPattern) || cleanPattern.equals(cleanHost)) {
                    return true;
                }
                if (cleanPattern.startsWith("*.") && cleanHost.endsWith(cleanPattern.substring(1))) {
                    return true;
                }
                if (cleanPattern.endsWith(".*") && cleanHost.startsWith(cleanPattern.substring(0, cleanPattern.length() - 1))) {
                    return true;
                }
                if (cleanPattern.contains("*")) {
                    String regex = "^" + cleanPattern.replace(".", "\\.").replace("*", ".*") + "$";
                    if (cleanHost.matches(regex)) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    private static boolean containsWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }
}
