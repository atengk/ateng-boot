package io.github.atengk.boot.wechat.mp.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.util.unit.DataSize;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 微信小程序协议底座强类型配置属性
 * 所有时间、超时与 TTL 字段均采用 {@link Duration}，容量上限均采用 {@link DataSize}，
 * 并通过 {@code toString()} 掩码敏感凭据防止配置对象误打印泄露
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.wechat.mp")
public class WechatMpProperties {

    /**
     * 是否启用微信小程序协议底座自动装配
     */
    private boolean enabled = true;

    /**
     * 单参便捷重载使用的默认小程序逻辑应用键（AppKey）
     */
    private String defaultAppKey;

    /**
     * 双参方法传入空 AppKey 时是否允许兜底回退至 defaultAppKey（默认关闭以防多租户串号；
     * 显式非空 AppKey 永远精确匹配，不受此开关影响）
     */
    private boolean fallbackToDefault = false;

    /**
     * 微信开放平台 API 基础地址（仅允许 http/https，严禁 userinfo 与查询串，尾部斜杠自动归一化）
     */
    private String apiBaseUrl = "https://api.weixin.qq.com";

    /**
     * 是否显式允许在 prod Profile 下使用非 HTTPS 自定义 apiBaseUrl（默认严格阻断）
     */
    private boolean allowInsecureBaseUrlInProd = false;

    /**
     * 出站 HTTP 连接建立超时时间
     */
    private Duration connectTimeout = Duration.ofSeconds(5);

    /**
     * 出站 HTTP 响应读取超时时间
     */
    private Duration readTimeout = Duration.ofSeconds(10);

    /**
     * 企业 HTTP 正向代理配置
     */
    @NestedConfigurationProperty
    private ProxyProperties proxy = new ProxyProperties();

    /**
     * 多应用注册表与动态配置缓存配置
     */
    @NestedConfigurationProperty
    private RegistryProperties registry = new RegistryProperties();

    /**
     * stable_token 访问令牌缓存、冷却与并发锁配置
     */
    @NestedConfigurationProperty
    private TokenProperties token = new TokenProperties();

    /**
     * 无限制小程序码响应体保护配置
     */
    @NestedConfigurationProperty
    private QrCodeProperties qrcode = new QrCodeProperties();

    /**
     * 手机号换取校验配置
     */
    @NestedConfigurationProperty
    private PhoneProperties phone = new PhoneProperties();

    /**
     * 静态多应用配置映射，键为逻辑 AppKey
     */
    private Map<String, AppProperties> apps = new LinkedHashMap<>();

    /**
     * HTTP 正向代理配置（纯 JDK HttpClient 仅支持 HTTP 代理与 Basic 鉴权，不支持 SOCKS）
     */
    @Data
    public static class ProxyProperties {

        /**
         * 是否启用 HTTP 正向代理
         */
        private boolean enabled = false;

        /**
         * 代理服务器主机名或 IP
         */
        private String host;

        /**
         * 代理服务器端口
         */
        private int port = 8080;

        /**
         * 代理 Basic 鉴权用户名（可选）
         */
        private String username;

        /**
         * 代理 Basic 鉴权密码（可选）
         */
        private String password;

        @Override
        public String toString() {
            return "ProxyProperties{"
                    + "enabled=" + enabled
                    + ", host='" + host + '\''
                    + ", port=" + port
                    + ", username='" + username + '\''
                    + ", password='" + mask(password) + '\''
                    + '}';
        }
    }

    /**
     * 多应用命名注册表与动态配置缓存配置
     */
    @Data
    public static class RegistryProperties {

        /**
         * 动态配置正/负缓存最大条目上限
         */
        private int dynamicCacheMaxSize = 1024;

        /**
         * 动态配置正缓存存活时长
         */
        private Duration dynamicCacheTtl = Duration.ofMinutes(5);

        /**
         * 动态配置未命中负缓存存活时长（防不存在键穿透外部数据源）
         */
        private Duration negativeCacheTtl = Duration.ofSeconds(30);

        /**
         * 存在可选 Redis 时是否启用配置热驱逐集群广播
         */
        private boolean evictPubSubEnabled = true;

        /**
         * Redis Pub/Sub 配置热驱逐广播主题
         */
        private String evictTopic = "ateng:wechat:mp:config:evict";
    }

    /**
     * 访问令牌获取、缓存与防风暴重试配置
     */
    @Data
    public static class TokenProperties {

        /**
         * 是否优先使用微信官方推荐的 POST /cgi-bin/stable_token（false 时回退旧版 GET /cgi-bin/token）
         */
        private boolean useStableToken = true;

        /**
         * 提前刷新缓冲时长
         */
        private Duration refreshAhead = Duration.ofMinutes(5);

        /**
         * 同一 AppId 触发 force_refresh=true 的最小冷却窗口（防打爆每日 20 次配额）
         */
        private Duration forceRefreshCooldown = Duration.ofSeconds(30);

        /**
         * Redis 运行期故障后 Fail-Open 降级到本地缓存的冷却窗口
         */
        private Duration redisFailureCooldown = Duration.ofSeconds(5);

        /**
         * Redis 令牌缓存与冷却键统一前缀
         */
        private String keyPrefix = "ateng:wechat:mp:token:";

        /**
         * 分布式刷新互斥锁持有超时时间
         */
        private Duration lockTimeout = Duration.ofSeconds(15);

        /**
         * 分布式刷新互斥锁最大等待时间
         */
        private Duration lockWait = Duration.ofSeconds(3);

        /**
         * 本地内存令牌缓存最大容量上限
         */
        private int maxInMemorySize = 1000;

        /**
         * 业务接口命中 40001/40014/42001 时是否自动执行一次 CAS 刷新重试
         */
        private boolean retryOnInvalidToken = true;
    }

    /**
     * 无限制小程序码配置
     */
    @Data
    public static class QrCodeProperties {

        /**
         * 允许读取的小程序码响应体最大字节上限（超限立即中止读取防 OOM）
         */
        private DataSize maxResponseSize = DataSize.ofMegabytes(2);
    }

    /**
     * 手机号换取配置
     */
    @Data
    public static class PhoneProperties {

        /**
         * 是否强校验响应 watermark.appid 与当前请求应用 AppId 一致（缺失或不匹配均 Fail-Closed）
         */
        private boolean verifyWatermarkAppId = true;
    }

    /**
     * 静态单应用配置属性
     */
    @Data
    public static class AppProperties {

        /**
         * 微信公众平台分配的小程序唯一 AppId
         */
        private String appId;

        /**
         * 微信小程序 AppSecret 密钥
         */
        private String appSecret;

        /**
         * 是否启用该小程序应用配置
         */
        private boolean enabled = true;

        @Override
        public String toString() {
            return "AppProperties{"
                    + "appId='" + appId + '\''
                    + ", appSecret='" + mask(appSecret) + '\''
                    + ", enabled=" + enabled
                    + '}';
        }
    }

    private static String mask(String secret) {
        return (secret != null && !secret.isEmpty()) ? "***" : secret;
    }
}
