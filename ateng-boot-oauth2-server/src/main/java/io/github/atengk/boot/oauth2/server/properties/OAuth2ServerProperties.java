package io.github.atengk.boot.oauth2.server.properties;

import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientAuthMethod;
import io.github.atengk.boot.oauth2.server.enums.OAuth2ClientType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2GrantType;
import io.github.atengk.boot.oauth2.server.enums.OAuth2KeyStatus;
import io.github.atengk.boot.oauth2.server.enums.OAuth2LogoutRevocationScope;
import io.github.atengk.boot.oauth2.server.support.OAuth2IdTokenVerifier;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OAuth 2.0 / OIDC 1.0 Core 授权服务器强类型配置属性类
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.oauth2.server")
public class OAuth2ServerProperties {

    /**
     * 是否启用 OAuth 2.0 / OIDC 授权服务器底座，默认 true
     */
    private boolean enabled = true;

    /**
     * 权威发行方标识 iss（如 https://auth.example.com）；为空时将在请求期依据请求源自动推导
     */
    private String issuer;

    /**
     * 是否显式放行本地回环 HTTP 回调地址（http://localhost / 127.0.0.1 / [::1]），生产默认 false
     */
    private boolean allowInsecureHttpRedirect = false;

    /**
     * 是否放行原生应用自定义 Scheme 回调地址（如 myapp://callback），默认 false
     */
    private boolean allowCustomSchemeRedirect = false;

    /**
     * 是否对机密客户端全局强制要求 PKCE S256（公开客户端始终无条件强制），默认 false
     */
    private boolean requirePkceForConfidentialClients = false;

    /**
     * 是否将经过 Scope 裁剪后的用户声明内嵌至 id_token，默认 false（仅写入核心声明与 at_hash）
     */
    private boolean includeUserClaimsInIdToken = false;

    /**
     * 未登录访问授权端点时跳转的登录页面 URL（如 /login 或 https://portal.example.com/login）
     */
    private String loginPageUrl;

    /**
     * 需要用户确认授权范围时跳转的 SPA 同意页 URL（如 /consent 或 https://portal.example.com/consent）
     */
    private String consentPageUrl;

    /**
     * 自定义 Scope 到 Claim 名称列表映射字典（与 OIDC Core 标准映射合并生效）
     */
    private Map<String, List<String>> customScopeClaims = new LinkedHashMap<>();

    /**
     * 协议端点路径与装配开关配置
     */
    @NestedConfigurationProperty
    private EndpointsProperties endpoints = new EndpointsProperties();

    /**
     * 令牌、授权请求与元数据缓存生命周期配置
     */
    @NestedConfigurationProperty
    private TokenProperties token = new TokenProperties();

    /**
     * 令牌与同意记录存储配置
     */
    @NestedConfigurationProperty
    private StoreProperties store = new StoreProperties();

    /**
     * JWS 签名与 JWKS 公钥集配置
     */
    @NestedConfigurationProperty
    private JwkProperties jwk = new JwkProperties();

    /**
     * RP-Initiated Logout 登出行为与令牌吊销范围配置
     */
    @NestedConfigurationProperty
    private LogoutProperties logout = new LogoutProperties();

    /**
     * ateng-boot-satoken 自动桥接配置（类路径存在 ateng-boot-satoken 时生效）
     */
    @NestedConfigurationProperty
    private SaTokenBridgeProperties satoken = new SaTokenBridgeProperties();

    /**
     * 静态预置客户端配置字典（键为 clientId）
     */
    private Map<String, ClientItemProperties> clients = new LinkedHashMap<>();

    /**
     * 启动期执行强配置合法性预检（Fail-Fast）
     */
    public void validate() {
        if (!enabled) {
            return;
        }
        if (endpoints == null) {
            throw new IllegalArgumentException("ateng.boot.oauth2.server.endpoints 不能为 null");
        }
        endpoints.validate();
        if (token == null) {
            throw new IllegalArgumentException("ateng.boot.oauth2.server.token 不能为 null");
        }
        token.validate();
        if (store == null) {
            throw new IllegalArgumentException("ateng.boot.oauth2.server.store 不能为 null");
        }
        store.validate();
        if (jwk == null) {
            throw new IllegalArgumentException("ateng.boot.oauth2.server.jwk 不能为 null");
        }
        jwk.validate();
        if (logout == null) {
            throw new IllegalArgumentException("ateng.boot.oauth2.server.logout 不能为 null");
        }
        logout.validate();
        if (satoken == null) {
            throw new IllegalArgumentException("ateng.boot.oauth2.server.satoken 不能为 null");
        }
        if (clients != null) {
            for (Map.Entry<String, ClientItemProperties> entry : clients.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    throw new IllegalArgumentException("ateng.boot.oauth2.server.clients 中存在空白 clientId");
                }
                if (entry.getValue() != null) {
                    entry.getValue().validate(entry.getKey().trim());
                }
            }
        }
    }

    /**
     * 7 个标准 RFC/OIDC 协议端点配置
     */
    @Data
    public static class EndpointsProperties {

        /**
         * 是否启用内置协议端点控制器，默认 true
         */
        private boolean enabled = true;

        /**
         * OIDC Discovery 元数据发布路径，默认 /.well-known/openid-configuration
         */
        private String discoveryPath = "/.well-known/openid-configuration";

        /**
         * JWKS 公钥集发布路径，默认 /.well-known/jwks.json
         */
        private String jwksPath = "/.well-known/jwks.json";

        /**
         * 授权入口路径，默认 /oauth2/authorize
         */
        private String authorizePath = "/oauth2/authorize";

        /**
         * 令牌签发与刷新路径，默认 /oauth2/token
         */
        private String tokenPath = "/oauth2/token";

        /**
         * UserInfo 端点路径，默认 /oauth2/userinfo
         */
        private String userInfoPath = "/oauth2/userinfo";

        /**
         * RFC 7009 令牌吊销路径，默认 /oauth2/revoke
         */
        private String revokePath = "/oauth2/revoke";

        /**
         * RP-Initiated Logout 端点路径，默认 /oauth2/logout
         */
        private String logoutPath = "/oauth2/logout";

        public void validate() {
            requireValidPath(discoveryPath, "endpoints.discovery-path");
            requireValidPath(jwksPath, "endpoints.jwks-path");
            requireValidPath(authorizePath, "endpoints.authorize-path");
            requireValidPath(tokenPath, "endpoints.token-path");
            requireValidPath(userInfoPath, "endpoints.user-info-path");
            requireValidPath(revokePath, "endpoints.revoke-path");
            requireValidPath(logoutPath, "endpoints.logout-path");
        }

        private static void requireValidPath(String path, String name) {
            if (path == null || path.isBlank() || !path.trim().startsWith("/")) {
                throw new IllegalArgumentException("ateng.boot.oauth2.server." + name + " 必须是以 / 开头的非空路径");
            }
        }
    }

    /**
     * 全量强类型 Duration 生命周期配置
     */
    @Data
    public static class TokenProperties {

        /**
         * 待决授权请求 auth_req_id 存活时间，默认 5 分钟
         */
        private Duration authorizationRequestTtl = Duration.ofMinutes(5);

        /**
         * 授权码有效时间与已消费重放标记留存时间，默认 5 分钟
         */
        private Duration authorizationCodeTtl = Duration.ofMinutes(5);

        /**
         * 不透明访问令牌默认有效时间，默认 30 分钟
         */
        private Duration accessTokenTtl = Duration.ofMinutes(30);

        /**
         * 刷新令牌单次轮换有效时间，默认 7 天
         */
        private Duration refreshTokenTtl = Duration.ofDays(7);

        /**
         * 令牌家族绝对最长生命周期上限（0 表示不限制），默认 30 天
         */
        private Duration refreshTokenMaxLifetime = Duration.ofDays(30);

        /**
         * id_token 默认有效时间，默认 1 小时
         */
        private Duration idTokenTtl = Duration.ofHours(1);

        /**
         * Discovery 与 JWKS HTTP 响应 Cache-Control max-age 时长，默认 600 秒
         */
        private Duration jwksCacheMaxAge = Duration.ofSeconds(600);

        public void validate() {
            requirePositive(authorizationRequestTtl, "token.authorization-request-ttl");
            requirePositive(authorizationCodeTtl, "token.authorization-code-ttl");
            requirePositive(accessTokenTtl, "token.access-token-ttl");
            requirePositive(refreshTokenTtl, "token.refresh-token-ttl");
            requireNonNegative(refreshTokenMaxLifetime, "token.refresh-token-max-lifetime");
            requirePositive(idTokenTtl, "token.id-token-ttl");
            requireNonNegative(jwksCacheMaxAge, "token.jwks-cache-max-age");
        }
    }

    /**
     * 令牌与同意记录双模存储配置
     */
    @Data
    public static class StoreProperties {

        /**
         * 当存在 StringRedisTemplate 时是否优先启用 Redis Lua 双模分布式存储，默认 true
         */
        private boolean redisEnabled = true;

        /**
         * Redis 键前缀，默认 ateng:oauth2:
         */
        private String redisKeyPrefix = "ateng:oauth2:";

        /**
         * 单机有界内存存储最大容量上限，默认 100,000 条
         */
        private long maxLocalEntries = 100_000L;

        public void validate() {
            if (redisKeyPrefix == null || redisKeyPrefix.isBlank()) {
                throw new IllegalArgumentException("ateng.boot.oauth2.server.store.redis-key-prefix 不能为空");
            }
            if (maxLocalEntries <= 0) {
                throw new IllegalArgumentException("ateng.boot.oauth2.server.store.max-local-entries 必须大于 0");
            }
        }
    }

    /**
     * OIDC JWS 签名密钥与冷启动防呆配置
     */
    @Data
    public static class JwkProperties {

        /**
         * 未提供自定义签名器且未配置静态密钥时，是否自动生成开发用内存临时 RSA 2048 密钥对；
         * 生产默认 false（缺密钥默认待命，首次签发时 Fail-Fast，杜绝多副本 JWKS 漂移）
         */
        private boolean autoGenerateDevKey = false;

        /**
         * 静态配置的非对称签名密钥列表（支持 ACTIVE 与 RETIRED_VERIFY_ONLY 共存轮换）
         */
        private List<StaticKeyProperties> keys = new ArrayList<>();

        public void validate() {
            if (keys == null || keys.isEmpty()) {
                return;
            }
            int activeCount = 0;
            Set<String> seenKids = new HashSet<>();
            for (int i = 0; i < keys.size(); i++) {
                StaticKeyProperties item = keys.get(i);
                if (item == null) {
                    throw new IllegalArgumentException("ateng.boot.oauth2.server.jwk.keys[" + i + "] 不能为空");
                }
                if (item.getAlg() == null || !"RS256".equalsIgnoreCase(item.getAlg().trim())) {
                    throw new IllegalArgumentException("首期 JWS 签名算法仅支持 RS256，实际配置: " + item.getAlg());
                }
                OAuth2KeyStatus keyStatus = item.getStatus() != null ? item.getStatus() : OAuth2KeyStatus.ACTIVE;
                if (keyStatus == OAuth2KeyStatus.ACTIVE) {
                    activeCount++;
                    if (item.getPrivateKeyPem() == null || item.getPrivateKeyPem().isBlank()) {
                        throw new IllegalArgumentException("ACTIVE 签名密钥必须提供 privateKeyPem（索引 " + i + "）");
                    }
                } else if ((item.getPublicKeyPem() == null || item.getPublicKeyPem().isBlank())
                        && (item.getPrivateKeyPem() == null || item.getPrivateKeyPem().isBlank())) {
                    throw new IllegalArgumentException("RETIRED_VERIFY_ONLY 密钥至少需提供 publicKeyPem 或 privateKeyPem（索引 " + i + "）");
                }
                if (item.getKid() != null && !item.getKid().isBlank()) {
                    String trimmedKid = item.getKid().trim();
                    if (!seenKids.add(trimmedKid)) {
                        throw new IllegalArgumentException("存在重复的 JWK kid 配置: " + trimmedKid);
                    }
                }
            }
            if (activeCount > 1) {
                throw new IllegalArgumentException("静态 JWK 配置最多只能存在 1 把 ACTIVE 状态密钥，实际数量: " + activeCount);
            }
        }
    }

    /**
     * 单把静态 RSA 密钥配置项
     */
    @Data
    public static class StaticKeyProperties {

        /**
         * 可选密钥 ID（为空时自动按 RFC 7638 计算 SHA-256 Thumbprint）
         */
        private String kid;

        /**
         * JWS 签名算法，首期锁定 RS256
         */
        private String alg = "RS256";

        /**
         * 密钥生命周期状态，默认 ACTIVE
         */
        private OAuth2KeyStatus status = OAuth2KeyStatus.ACTIVE;

        /**
         * PKCS#8 PEM 或 Base64 格式 RSA 私钥（RETIRED_VERIFY_ONLY 状态可省略）
         */
        private String privateKeyPem;

        /**
         * X.509 PEM 或 Base64 格式 RSA 公钥（提供私钥时可省略并自动推导）
         */
        private String publicKeyPem;
    }

    /**
     * 静态 YAML 预置客户端配置项（仅用于内存注册表初始化，秘钥不暴露至公开 OAuth2Client 模型）
     */
    @Data
    public static class ClientItemProperties {

        /**
         * 客户端展示名称
         */
        private String clientName;

        /**
         * 客户端类型（CONFIDENTIAL / PUBLIC），默认 CONFIDENTIAL
         */
        private OAuth2ClientType clientType = OAuth2ClientType.CONFIDENTIAL;

        /**
         * 已编码的客户端秘钥（推荐 $pbkdf2-sha256$... / {pbkdf2}... / {bcrypt}...；本地测试可用 {noop}...）
         */
        private String clientSecret;

        /**
         * 允许的认证方式列表
         */
        private Set<OAuth2ClientAuthMethod> tokenEndpointAuthMethods = new LinkedHashSet<>();

        /**
         * 允许的授权类型列表
         */
        private Set<OAuth2GrantType> authorizedGrantTypes = new LinkedHashSet<>();

        /**
         * 精确注册的授权回调地址列表
         */
        private Set<String> redirectUris = new LinkedHashSet<>();

        /**
         * 精确注册的登出回调地址列表
         */
        private Set<String> postLogoutRedirectUris = new LinkedHashSet<>();

        /**
         * 允许请求的 Scope 集合
         */
        private Set<String> allowedScopes = new LinkedHashSet<>();

        /**
         * 机密客户端是否强制要求 PKCE（为空时继承全局 requirePkceForConfidentialClients）
         */
        private Boolean requirePkce;

        /**
         * 是否跳过同意确认直接自动批准，默认 false
         */
        private boolean autoApprove = false;

        /**
         * 可选客户端级访问令牌有效期覆写
         */
        private Duration accessTokenTtl;

        /**
         * 可选客户端级刷新令牌有效期覆写
         */
        private Duration refreshTokenTtl;

        /**
         * 可选客户端级令牌家族绝对最长寿命覆写
         */
        private Duration refreshTokenMaxLifetime;

        /**
         * 可选客户端级 id_token 有效期覆写
         */
        private Duration idTokenTtl;

        /**
         * 可选多租户归属标识
         */
        private String tenantId;

        /**
         * 可选扩展元数据字典
         */
        private Map<String, Object> metadata = new LinkedHashMap<>();

        public void validate(String clientId) {
            if (accessTokenTtl != null) {
                requirePositive(accessTokenTtl, "clients." + clientId + ".access-token-ttl");
            }
            if (refreshTokenTtl != null) {
                requirePositive(refreshTokenTtl, "clients." + clientId + ".refresh-token-ttl");
            }
            if (refreshTokenMaxLifetime != null) {
                requireNonNegative(refreshTokenMaxLifetime, "clients." + clientId + ".refresh-token-max-lifetime");
            }
            if (idTokenTtl != null) {
                requirePositive(idTokenTtl, "clients." + clientId + ".id-token-ttl");
            }
        }
    }

    /**
     * RP-Initiated Logout 登出与级联吊销配置
     */
    @Data
    public static class LogoutProperties {

        /**
         * 登出时级联吊销令牌家族范围，默认仅吊销目标客户端关联家族
         */
        private OAuth2LogoutRevocationScope revocationScope = OAuth2LogoutRevocationScope.TARGET_CLIENT;

        /**
         * 登出时是否联动注销当前主系统登录会话（调用 OAuth2SubjectResolver.logoutCurrentSession），默认 true
         */
        private boolean logoutPrimarySession = true;

        /**
         * 可选默认登出完成页回调地址（未传 post_logout_redirect_uri 时可按需跳转）
         */
        private String defaultPostLogoutRedirectUri;

        /**
         * RP-Initiated Logout 从已验签 id_token_hint 提取可选租户标识的声明键名，默认 tenant_id；
         * 置空或留白表示显式禁用租户声明透传，禁止配置为 OIDC 核心保留声明
         */
        private String tenantClaimName = OAuth2IdTokenVerifier.DEFAULT_TENANT_CLAIM_NAME;

        public void validate() {
            if (revocationScope == null) {
                throw new IllegalArgumentException("ateng.boot.oauth2.server.logout.revocation-scope 不能为 null");
            }
            if (tenantClaimName != null && !tenantClaimName.isBlank()) {
                String trimmed = tenantClaimName.trim();
                if (OAuth2IdTokenVerifier.isReservedProtocolClaim(trimmed)) {
                    throw new IllegalArgumentException(
                            "ateng.boot.oauth2.server.logout.tenant-claim-name 不能使用 OIDC 核心保留声明: " + trimmed);
                }
            }
        }
    }

    /**
     * Sa-Token 安全鉴权底座自动桥接与共存配置
     */
    @Data
    public static class SaTokenBridgeProperties {

        /**
         * 当类路径存在 ateng-boot-satoken 时是否启用自动桥接配置，默认 true
         */
        private boolean enabled = true;

        /**
         * 是否自动注册 7 个标准 OAuth2/OIDC 协议端点至 Sa-Token 路由白名单，默认 true
         */
        private boolean whitelistEnabled = true;

        /**
         * 是否自动注册 Sa-Token 协议路径异常豁免匹配器，确保协议端点异常不被改写为 Result 包装，默认 true
         */
        private boolean exceptionExclusionEnabled = true;

        /**
         * 是否自动装配基于 LoginHelper 的 OAuth2SubjectResolver 实现，默认 true
         */
        private boolean subjectResolverEnabled = true;

        /**
         * 指定绑定读取与联动注销的 Sa-Token loginType（为空时自动回退 LoginHelper.getPrimaryLoginType()）
         */
        private String loginType;
    }

    private static void requirePositive(Duration value, String field) {
        if (value == null || value.isNegative() || value.isZero()) {
            throw new IllegalArgumentException("ateng.boot.oauth2.server." + field + " 必须为正数 Duration");
        }
    }

    private static void requireNonNegative(Duration value, String field) {
        if (value == null || value.isNegative()) {
            throw new IllegalArgumentException("ateng.boot.oauth2.server." + field + " 不能为 null 或负数");
        }
    }
}
