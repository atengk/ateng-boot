package io.github.atengk.boot.social.properties;

import io.github.atengk.boot.social.http.SocialProxyConfig;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 社交登录与 OAuth2 / OIDC 自动装配配置属性
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.social")
public class AtengSocialProperties {

    /**
     * 是否启用社交登录模块，默认 true
     */
    private boolean enabled = true;

    /**
     * 全局 HTTP 连接超时时间，默认 10 秒
     */
    private Duration connectTimeout = Duration.ofSeconds(10);

    /**
     * 全局 HTTP 读取超时时间，默认 15 秒
     */
    private Duration readTimeout = Duration.ofSeconds(15);

    /**
     * OAuth2 / OIDC 防伪 State 缓存默认过期时长，默认 5 分钟
     */
    private Duration stateTimeout = Duration.ofMinutes(5);

    /**
     * 两阶段绑定票据 BindTicket 默认过期时长，默认 5 分钟
     */
    private Duration bindTicketTimeout = Duration.ofMinutes(5);

    /**
     * Redis 防伪 State 缓存键前缀，默认 social:state:
     */
    private String stateKeyPrefix = "social:state:";

    /**
     * Redis 绑定票据缓存键前缀，默认 social:bind_ticket:
     */
    private String bindTicketKeyPrefix = "social:bind_ticket:";

    /**
     * Redis 企业微信 access_token 缓存键前缀，默认 social:wecom:access_token:
     */
    private String wecomTokenKeyPrefix = "social:wecom:access_token:";

    /**
     * 单机本地有界缓存最大条目数上限，默认 10000
     */
    private long maxInMemoryCacheSize = 10_000L;

    /**
     * 允许的授权回调重定向域名白名单列表（为空表示不限制，支持精确域名与 *.example.com 泛域名）
     */
    private List<String> allowedRedirectDomains = new ArrayList<>();

    /**
     * 全局默认首次社交登录未匹配本地用户时是否自动注册开户，默认 false
     */
    private boolean autoSignUp = false;

    /**
     * 全局默认是否拒绝第三方平台快照虚拟账号，默认 false
     */
    private boolean rejectSnapshotUser = false;

    /**
     * 全局默认出站代理配置（可选）
     */
    @NestedConfigurationProperty
    private SocialProxyConfig proxy;

    /**
     * 会话签发与多账号体系治理配置
     */
    @NestedConfigurationProperty
    private SessionConfig session = new SessionConfig();

    /**
     * 标准通用 OIDC 全局默认安全与缓存配置
     */
    @NestedConfigurationProperty
    private OidcGlobalConfig oidc = new OidcGlobalConfig();

    /**
     * 命名社交应用配置字典，Key 为自定义 appKey
     */
    private Map<String, SocialAppItemProperties> apps = new LinkedHashMap<>();

    /**
     * 内置社交登录 REST 控制器端点配置
     */
    @NestedConfigurationProperty
    private ControllerConfig controller = new ControllerConfig();

    /**
     * 会话签发治理配置参数
     */
    @Data
    public static class SessionConfig {

        /**
         * 是否在换码或绑定后自动签发 Sa-Token 会话，默认 false（非直签纯换码模式）
         */
        private boolean autoIssue = false;

        /**
         * 全局默认 Sa-Token 账号体系标识（为空时回退 LoginHelper.getPrimaryLoginType()）
         */
        private String defaultLoginType;
    }

    /**
     * 标准通用 OIDC 全局安全与缓存配置参数
     */
    @Data
    public static class OidcGlobalConfig {

        /**
         * Discovery 文档缓存有效时长，默认 1 小时
         */
        private Duration discoveryCacheTtl = Duration.ofHours(1);

        /**
         * JWKS 公钥集缓存有效时长，默认 10 分钟
         */
        private Duration jwksCacheTtl = Duration.ofMinutes(10);

        /**
         * 遇到未知 kid 触发 JWKS 强制刷新的单 issuer 冷却时间，默认 30 秒
         */
        private Duration jwksRefreshCooldown = Duration.ofSeconds(30);

        /**
         * id_token exp/nbf 时间校验允许的时钟偏移量，默认 60 秒
         */
        private Duration clockSkew = Duration.ofSeconds(60);

        /**
         * 是否允许 OIDC 端点使用明文 http:// 协议，默认 false（生产强制 https://）
         */
        private boolean allowInsecureHttp = false;
    }

    /**
     * 内置社交登录 REST 控制器端点配置参数
     */
    @Data
    public static class ControllerConfig {

        /**
         * 是否启用内置社交登录 REST 控制器，默认 false
         */
        private boolean enabled = false;

        /**
         * 内置控制器端点统一前缀，默认 /auth/social
         */
        private String prefix = "/auth/social";
    }
}
