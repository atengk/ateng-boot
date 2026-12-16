package io.github.atengk.boot.i18n.properties;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 动态国际化基础设施配置属性
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.i18n")
public class I18nProperties {

    /**
     * 是否启用动态国际化底座（默认开启）
     */
    private boolean enabled = true;

    /**
     * 默认基础作用域名称
     */
    private String defaultScope = "default";

    /**
     * 未协商到有效请求语种时的全局默认语种
     */
    private Locale defaultLocale = Locale.SIMPLIFIED_CHINESE;

    /**
     * 无参消息查找是否始终启用 MessageFormat 解析（默认 false，防止含字面花括号文案误触发格式化异常）
     */
    private boolean alwaysUseMessageFormat = false;

    /**
     * L1 / L2 多级缓存与容灾配置
     */
    @NestedConfigurationProperty
    private CacheProperties cache = new CacheProperties();

    /**
     * HTTP 请求语种协商器配置
     */
    @NestedConfigurationProperty
    private LocaleResolverProperties localeResolver = new LocaleResolverProperties();

    /**
     * 集群缓存失效广播配置
     */
    @NestedConfigurationProperty
    private ClusterProperties cluster = new ClusterProperties();

    /**
     * 全局异常与校验错误消息解析器配置
     */
    @NestedConfigurationProperty
    private ErrorResolverProperties errorResolver = new ErrorResolverProperties();

    /**
     * 多级缓存配置项
     */
    @Data
    public static class CacheProperties {

        /**
         * L1 本地内存缓存存活时间（默认 10 分钟）
         */
        private Duration l1Ttl = Duration.ofMinutes(10);

        /**
         * L1 本地内存最大缓存分桶数量（按 scope + locale 计数，默认 1024）
         */
        private int l1MaxEntries = 1024;

        /**
         * 是否启用可选 Redis L2 共享缓存（默认开启，仅当容器存在 Redis Bean 时生效）
         */
        private boolean redisEnabled = true;

        /**
         * Redis L2 Hash 键前缀
         */
        private String redisKeyPrefix = "ateng:i18n:";

        /**
         * Redis L2 非空词条缓存存活时间（默认 1 小时）
         */
        private Duration l2Ttl = Duration.ofHours(1);

        /**
         * Redis L2 空集合哨兵缓存存活时间（默认 5 分钟，防未知语种/未定制作用域击穿）
         */
        private Duration l2EmptyTtl = Duration.ofMinutes(5);

        /**
         * Redis L2 通信异常后触发 Fail-Open 降级的短路冷却窗口（默认 5 秒）
         */
        private Duration l2FailureCooldown = Duration.ofSeconds(5);
    }

    /**
     * HTTP 请求语种协商配置项
     */
    @Data
    public static class LocaleResolverProperties {

        /**
         * 是否启用 AtengLocaleResolver（默认开启）
         */
        private boolean enabled = true;

        /**
         * 是否允许通过 Query 参数覆盖语种（默认开启）
         */
        private boolean queryParamEnabled = true;

        /**
         * Query 参数名（默认 lang）
         */
        private String queryParamName = "lang";

        /**
         * 是否允许通过自定义请求头覆盖语种（默认开启）
         */
        private boolean headerEnabled = true;

        /**
         * 自定义语种请求头名称（默认 X-Locale）
         */
        private String headerName = "X-Locale";

        /**
         * 是否启用标准 Accept-Language 请求头协商（默认开启）
         */
        private boolean acceptLanguageEnabled = true;

        /**
         * 允许协商的语种白名单（为空时不限制白名单）
         */
        private List<String> supportedLocales = new ArrayList<>();

        /**
         * 白名单未精确命中时是否先按同语族语言降级匹配（默认开启）
         */
        private boolean fallbackToLanguage = true;
    }

    /**
     * 集群失效广播配置项
     */
    @Data
    public static class ClusterProperties {

        /**
         * 是否启用 Redis Pub/Sub 集群缓存失效广播（默认开启）
         */
        private boolean enabled = true;

        /**
         * Redis Pub/Sub 广播频道名称
         */
        private String topic = "ateng:i18n:cache:invalidate";
    }

    /**
     * 错误消息翻译 SPI 配置项
     */
    @Data
    public static class ErrorResolverProperties {

        /**
         * 是否向 ateng-boot-web 装配 DynamicErrorMessageResolver（默认开启）
         */
        private boolean enabled = true;
    }
}
