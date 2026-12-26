package io.github.atengk.boot.satoken.properties;

import io.github.atengk.boot.satoken.enums.SameTokenClientInjectMode;
import io.github.atengk.boot.satoken.model.PathPermissionRule;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Sa-Token 鉴权增强配置属性
 * <p>
 * 实现纯 Spring 原生 {@link Validator} 契约在属性绑定期执行启动期 Fail-Fast 校验，
 * 零 Hibernate Validator 依赖即可阻断负超时、非法阈值、CRLF 请求头注入与非法枚举配置。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Data
@ConfigurationProperties(prefix = "ateng.boot.satoken")
public class SaTokenProperties implements Validator {

    private static final Set<String> VALID_SAME_SITE = Set.of("strict", "lax", "none");
    private static final Set<String> VALID_REPLACED_RANGE = Set.of("curr_device_type", "all_device_type");
    private static final Set<String> VALID_REPLACED_EXIT_MODE = Set.of("old_device", "new_device");
    private static final Set<String> VALID_OVERFLOW_LOGOUT_MODE = Set.of("logout", "kickout", "replaced");
    private static final Set<String> VALID_LOGOUT_RANGE = Set.of("token", "account");

    /**
     * 是否启用 Sa-Token 鉴权与自动化装配增强
     */
    private boolean enabled = true;

    /**
     * 主账号登录类型标识（多账号共存时，用于优先映射当前请求操作人至 UserContextHolder），默认 login
     */
    private String primaryLoginType = "login";

    /**
     * 超级管理员角色编码列表（忽略大小写匹配，命中任意角色即视为超级管理员，默认保留 ["admin", "super_admin"] 向后兼容）
     */
    private List<String> superAdminRoles = new ArrayList<>(Arrays.asList("admin", "super_admin"));

    /**
     * 超级管理员通配符权限码列表（命中任意权限码即视为超级管理员，默认 ["*", "*:*:*"]；显式配置为空列表 [] 时禁用通配符超管判定）
     */
    private List<String> superAdminPermissions = new ArrayList<>(Arrays.asList("*", "*:*:*"));

    /**
     * Token 与底层会话核心生命周期强类型配置
     */
    @NestedConfigurationProperty
    private TokenProperties token = new TokenProperties();

    /**
     * 路由拦截排除的全局白名单路径列表
     */
    private List<String> whiteList = new ArrayList<>(Arrays.asList(
            "/doc.html",
            "/webjars/**",
            "/swagger-resources/**",
            "/v3/api-docs/**",
            "/favicon.ico",
            "/actuator/**"
    ));

    /**
     * 路由拦截器与白名单放行配置
     */
    @NestedConfigurationProperty
    private InterceptorProperties interceptor = new InterceptorProperties();

    /**
     * 微服务集群内部 Same-Token 零信任鉴权配置
     */
    @NestedConfigurationProperty
    private SameTokenProperties sameToken = new SameTokenProperties();

    /**
     * 权限与角色多级缓存治理配置
     */
    @NestedConfigurationProperty
    private PermissionCacheProperties permissionCache = new PermissionCacheProperties();

    /**
     * 分布式集群即时同步与广播作废配置
     */
    @NestedConfigurationProperty
    private ClusterSyncProperties clusterSync = new ClusterSyncProperties();

    /**
     * 登录防暴力破解策略配置
     */
    @NestedConfigurationProperty
    private LoginDefenseProperties loginDefense = new LoginDefenseProperties();

    /**
     * 数据所有权 (@CheckDataOwner) 越权防御切面配置
     */
    @NestedConfigurationProperty
    private DataOwnerProperties dataOwner = new DataOwnerProperties();

    /**
     * 请求头租户解析与平台超管受控切换租户配置
     */
    @NestedConfigurationProperty
    private TenantProperties tenant = new TenantProperties();

    /**
     * 在线会话监控与条件检索安全防卫配置
     */
    @NestedConfigurationProperty
    private OnlineSessionProperties onlineSession = new OnlineSessionProperties();

    /**
     * Sa-Token 全局异常处理器豁免与扩展配置
     */
    @NestedConfigurationProperty
    private ExceptionHandlerProperties exceptionHandler = new ExceptionHandlerProperties();

    /**
     * Sa-Token 安全防火墙治理配置
     */
    @NestedConfigurationProperty
    private FirewallProperties firewall = new FirewallProperties();

    /**
     * 挑战令牌存储与边界配置
     */
    @NestedConfigurationProperty
    private ChallengeTokenProperties challengeToken = new ChallengeTokenProperties();

    /**
     * 低基数 Micrometer 指标可观测性配置
     */
    @NestedConfigurationProperty
    private MetricsProperties metrics = new MetricsProperties();

    /**
     * OpenAPI / Knife4j 自动鉴权弹窗配置
     */
    @NestedConfigurationProperty
    private OpenApiProperties openapi = new OpenApiProperties();

    @Override
    public boolean supports(Class<?> clazz) {
        return SaTokenProperties.class.isAssignableFrom(clazz);
    }

    @Override
    public void validate(Object target, Errors errors) {
        SaTokenProperties props = (SaTokenProperties) target;
        if (props == null || !props.isEnabled()) {
            return;
        }
        // 1. 基础标识校验
        if (isBlank(props.getPrimaryLoginType())) {
            errors.rejectValue("primaryLoginType", "satoken.primaryLoginType.blank",
                    "ateng.boot.satoken.primary-login-type 不能为空");
        } else if (containsCrlf(props.getPrimaryLoginType())) {
            errors.rejectValue("primaryLoginType", "satoken.primaryLoginType.crlf",
                    "ateng.boot.satoken.primary-login-type 不能包含换行控制字符");
        }

        // 2. Token 与 Cookie 校验
        if (props.getToken() != null) {
            validateToken(props.getToken(), errors);
        }

        // 3. Same-Token 校验
        if (props.getSameToken() != null) {
            validateSameToken(props.getSameToken(), errors);
        }

        // 4. 权限缓存校验
        if (props.getPermissionCache() != null) {
            validatePermissionCache(props.getPermissionCache(), errors);
        }

        // 5. 集群同步校验
        if (props.getClusterSync() != null) {
            if (isBlank(props.getClusterSync().getChannel())) {
                errors.rejectValue("clusterSync.channel", "satoken.clusterSync.channel.blank",
                        "ateng.boot.satoken.cluster-sync.channel 不能为空");
            } else if (containsCrlf(props.getClusterSync().getChannel())) {
                errors.rejectValue("clusterSync.channel", "satoken.clusterSync.channel.crlf",
                        "ateng.boot.satoken.cluster-sync.channel 不能包含换行控制字符");
            }
        }

        // 6. 登录防爆破校验
        if (props.getLoginDefense() != null) {
            validateLoginDefense(props.getLoginDefense(), errors);
        }

        // 7. 租户请求头校验
        if (props.getTenant() != null) {
            if (isBlank(props.getTenant().getHeaderName())) {
                errors.rejectValue("tenant.headerName", "satoken.tenant.headerName.blank",
                        "ateng.boot.satoken.tenant.header-name 不能为空");
            } else if (containsCrlf(props.getTenant().getHeaderName())) {
                errors.rejectValue("tenant.headerName", "satoken.tenant.headerName.crlf",
                        "ateng.boot.satoken.tenant.header-name 不能包含换行控制字符");
            }
        }

        // 8. 在线会话校验
        if (props.getOnlineSession() != null && props.getOnlineSession().getMaxScanLimit() <= 0) {
            errors.rejectValue("onlineSession.maxScanLimit", "satoken.onlineSession.maxScanLimit.invalid",
                    "ateng.boot.satoken.online-session.max-scan-limit 必须大于 0");
        }

        // 9. 挑战令牌校验
        if (props.getChallengeToken() != null) {
            if (isBlank(props.getChallengeToken().getKeyPrefix())) {
                errors.rejectValue("challengeToken.keyPrefix", "satoken.challengeToken.keyPrefix.blank",
                        "ateng.boot.satoken.challenge-token.key-prefix 不能为空");
            } else if (containsCrlf(props.getChallengeToken().getKeyPrefix())) {
                errors.rejectValue("challengeToken.keyPrefix", "satoken.challengeToken.keyPrefix.crlf",
                        "ateng.boot.satoken.challenge-token.key-prefix 不能包含换行控制字符");
            }
            if (props.getChallengeToken().getMaxLocalEntries() <= 0) {
                errors.rejectValue("challengeToken.maxLocalEntries", "satoken.challengeToken.maxLocalEntries.invalid",
                        "ateng.boot.satoken.challenge-token.max-local-entries 必须大于 0");
            }
        }

        // 10. 防火墙配置校验
        if (props.getFirewall() != null) {
            validateListNoCrlf(props.getFirewall().getAllowedHosts(), "firewall.allowedHosts", errors);
            validateListNoCrlf(props.getFirewall().getWhitePaths(), "firewall.whitePaths", errors);
            validateListNoCrlf(props.getFirewall().getBlackPaths(), "firewall.blackPaths", errors);
        }
    }

    private void validateToken(TokenProperties tokenProps, Errors errors) {
        Duration timeout = tokenProps.getTimeout();
        if (timeout == null || (timeout.toSeconds() != -1L && timeout.toSeconds() <= 0L)) {
            errors.rejectValue("token.timeout", "satoken.token.timeout.invalid",
                    "ateng.boot.satoken.token.timeout 必须大于 0 秒或为 -1s（永久有效）");
        }
        if (tokenProps.getMaxLoginCount() == 0 || tokenProps.getMaxLoginCount() < -1) {
            errors.rejectValue("token.maxLoginCount", "satoken.token.maxLoginCount.invalid",
                    "ateng.boot.satoken.token.max-login-count 必须 >= 1 或为 -1（不限）");
        }
        Duration sameTimeout = tokenProps.getSameTokenTimeout();
        if (sameTimeout != null && sameTimeout.toSeconds() != -1L && sameTimeout.toSeconds() <= 0L) {
            errors.rejectValue("token.sameTokenTimeout", "satoken.token.sameTokenTimeout.invalid",
                    "ateng.boot.satoken.token.same-token-timeout 必须大于 0 秒或为 -1s");
        }
        if (containsCrlf(tokenProps.getTokenName())) {
            errors.rejectValue("token.tokenName", "satoken.token.tokenName.crlf",
                    "ateng.boot.satoken.token.token-name 不能包含换行控制字符");
        }
        if (containsCrlf(tokenProps.getTokenPrefix())) {
            errors.rejectValue("token.tokenPrefix", "satoken.token.tokenPrefix.crlf",
                    "ateng.boot.satoken.token.token-prefix 不能包含换行控制字符");
        }
        if (containsCrlf(tokenProps.getTokenStyle())) {
            errors.rejectValue("token.tokenStyle", "satoken.token.tokenStyle.crlf",
                    "ateng.boot.satoken.token.token-style 不能包含换行控制字符");
        }
        validateOptionalEnum(tokenProps.getReplacedRange(), VALID_REPLACED_RANGE, "token.replacedRange", errors);
        validateOptionalEnum(tokenProps.getReplacedLoginExitMode(), VALID_REPLACED_EXIT_MODE, "token.replacedLoginExitMode", errors);
        validateOptionalEnum(tokenProps.getOverflowLogoutMode(), VALID_OVERFLOW_LOGOUT_MODE, "token.overflowLogoutMode", errors);
        validateOptionalEnum(tokenProps.getLogoutRange(), VALID_LOGOUT_RANGE, "token.logoutRange", errors);
        if (tokenProps.getCookie() != null) {
            CookieProperties cookie = tokenProps.getCookie();
            if (containsCrlf(cookie.getDomain())) {
                errors.rejectValue("token.cookie.domain", "satoken.token.cookie.domain.crlf",
                        "ateng.boot.satoken.token.cookie.domain 不能包含换行控制字符");
            }
            if (containsCrlf(cookie.getPath())) {
                errors.rejectValue("token.cookie.path", "satoken.token.cookie.path.crlf",
                        "ateng.boot.satoken.token.cookie.path 不能包含换行控制字符");
            }
            validateOptionalEnum(cookie.getSameSite(), VALID_SAME_SITE, "token.cookie.sameSite", errors);
            if (cookie.getExtraAttrs() != null && !cookie.getExtraAttrs().isEmpty()) {
                for (Map.Entry<String, String> entry : cookie.getExtraAttrs().entrySet()) {
                    if (containsCrlf(entry.getKey()) || containsCrlf(entry.getValue())) {
                        errors.rejectValue("token.cookie.extraAttrs", "satoken.token.cookie.extraAttrs.crlf",
                                "ateng.boot.satoken.token.cookie.extra-attrs 键值不能包含换行控制字符");
                        break;
                    }
                }
            }
        }
    }

    private void validateSameToken(SameTokenProperties sameTokenProps, Errors errors) {
        if (isBlank(sameTokenProps.getHeaderName())) {
            errors.rejectValue("sameToken.headerName", "satoken.sameToken.headerName.blank",
                    "ateng.boot.satoken.same-token.header-name 不能为空");
        } else if (containsCrlf(sameTokenProps.getHeaderName())) {
            errors.rejectValue("sameToken.headerName", "satoken.sameToken.headerName.crlf",
                    "ateng.boot.satoken.same-token.header-name 不能包含换行控制字符");
        }
        if (containsCrlf(sameTokenProps.getTokenValue())) {
            errors.rejectValue("sameToken.tokenValue", "satoken.sameToken.tokenValue.crlf",
                    "ateng.boot.satoken.same-token.token-value 不能包含换行控制字符");
        }
        if (containsCrlf(sameTokenProps.getPreviousTokenValue())) {
            errors.rejectValue("sameToken.previousTokenValue", "satoken.sameToken.previousTokenValue.crlf",
                    "ateng.boot.satoken.same-token.previous-token-value 不能包含换行控制字符");
        }
        if (sameTokenProps.getClientInjectMode() == null) {
            errors.rejectValue("sameToken.clientInjectMode", "satoken.sameToken.clientInjectMode.null",
                    "ateng.boot.satoken.same-token.client-inject-mode 不能为空");
        }
    }

    private void validatePermissionCache(PermissionCacheProperties cacheProps, Errors errors) {
        if (cacheProps.getTimeout() == null || cacheProps.getTimeout().isZero() || cacheProps.getTimeout().isNegative()) {
            errors.rejectValue("permissionCache.timeout", "satoken.permissionCache.timeout.invalid",
                    "ateng.boot.satoken.permission-cache.timeout 必须大于 0");
        }
        if (cacheProps.getEmptyTtl() == null || cacheProps.getEmptyTtl().isNegative()) {
            errors.rejectValue("permissionCache.emptyTtl", "satoken.permissionCache.emptyTtl.invalid",
                    "ateng.boot.satoken.permission-cache.empty-ttl 不能为负数（设为 0s 可关闭空哨兵缓存）");
        }
    }

    private void validateLoginDefense(LoginDefenseProperties defense, Errors errors) {
        if (defense.getMaxRetryCount() <= 0) {
            errors.rejectValue("loginDefense.maxRetryCount", "satoken.loginDefense.maxRetryCount.invalid",
                    "ateng.boot.satoken.login-defense.max-retry-count 必须大于 0");
        }
        validatePositiveDuration(defense.getLockTime(), "loginDefense.lockTime", errors);
        validatePositiveDuration(defense.getWindowTime(), "loginDefense.windowTime", errors);
        if (defense.getIpMaxRetryCount() <= 0) {
            errors.rejectValue("loginDefense.ipMaxRetryCount", "satoken.loginDefense.ipMaxRetryCount.invalid",
                    "ateng.boot.satoken.login-defense.ip-max-retry-count 必须大于 0");
        }
        validatePositiveDuration(defense.getIpLockTime(), "loginDefense.ipLockTime", errors);
        validatePositiveDuration(defense.getIpWindowTime(), "loginDefense.ipWindowTime", errors);
    }

    private static void validatePositiveDuration(Duration value, String field, Errors errors) {
        if (value == null || value.isZero() || value.isNegative()) {
            errors.rejectValue(field, "satoken." + field + ".invalid",
                    "ateng.boot.satoken." + field + " 必须大于 0");
        }
    }

    private static void validateOptionalEnum(String value, Set<String> allowed, String field, Errors errors) {
        if (isBlank(value)) {
            return;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if (!allowed.contains(normalized)) {
            errors.rejectValue(field, "satoken." + field + ".invalid",
                    "ateng.boot.satoken." + field + " 取值非法: " + value + "，合法范围: " + allowed);
        }
    }

    private static void validateListNoCrlf(List<String> items, String field, Errors errors) {
        if (items == null || items.isEmpty()) {
            return;
        }
        for (String item : items) {
            if (containsCrlf(item)) {
                errors.rejectValue(field, "satoken." + field + ".crlf",
                        "ateng.boot.satoken." + field + " 不能包含换行控制字符");
                return;
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean containsCrlf(String value) {
        return value != null && (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0);
    }

    /**
     * 路由拦截器详细配置属性
     */
    @Data
    public static class InterceptorProperties {

        /**
         * 是否启用 Sa-Token 路由拦截器
         */
        private boolean enabled = true;

        /**
         * 是否开启全局路由强制登录校验（严格模式，开启后除白名单外的所有路由均强制校验登录）
         */
        private boolean checkLogin = false;

        /**
         * 是否开启 Sa-Token 鉴权注解多账号自动路由（默认 true）。
         * 开启后，未显式声明 {@code type} 的 {@code @SaCheckPermission}/{@code @SaCheckRole}/{@code @SaCheckLogin}/{@code @SaCheckSafe}/{@code @SaCheckDisable}
         * 及 {@code @SaCheckOr} 注解将按 [当前请求路由 loginType > primary-login-type > "login"] 自动路由至对应 {@code StpLogic}。
         */
        private boolean autoRouteAnnotationType = true;

        /**
         * 拦截匹配的路径列表，默认为全部路径
         */
        private List<String> includes = new ArrayList<>(List.of("/**"));

        /**
         * 排除放行的白名单路径列表，内置工业级默认放行配置
         */
        private List<String> excludes = new ArrayList<>(Arrays.asList(
                "/doc.html",
                "/webjars/**",
                "/swagger-resources/**",
                "/v3/api-docs/**",
                "/favicon.ico",
                "/actuator/**",
                "/error",
                "/*.html",
                "/*.css",
                "/*.js"
        ));

        /**
         * 多账号体系路由映射表（Key 为账号体系标识 loginType，如 admin、member；Value 为匹配的 AntPath 路径模式列表）
         */
        private Map<String, List<String>> loginTypeRoutes = new LinkedHashMap<>();

        /**
         * YAML 静态路径权限规则列表（复用 {@link PathPermissionRule} 模型，按声明顺序匹配）
         */
        private List<PathPermissionRule> pathPermissions = new ArrayList<>();

        /**
         * 多账号共享路径模式列表（支持 AntPath，如 {@code /api/system/enums/**}、{@code /api/common/**}）
         */
        private List<String> sharedLoginTypePaths = new ArrayList<>();
    }

    /**
     * Same-Token 零信任校验与出站边界配置属性
     */
    @Data
    public static class SameTokenProperties {

        /**
         * 是否开启内部微服务调用 Same-Token 校验
         */
        private boolean enabled = true;

        /**
         * Same-Token 传输请求头名称，默认为标准 SA-SAME-TOKEN
         */
        private String headerName = "SA-SAME-TOKEN";

        /**
         * 约定的 Same-Token 鉴权凭据主密钥（可选，未配置时使用 Sa-Token 动态轮转凭据）
         */
        private String tokenValue;

        /**
         * 可选静态轮换上一代副密钥（平滑切换期间与 {@code tokenValue} 同时被入站恒定时间校验放行，出站始终使用主密钥）
         */
        private String previousTokenValue;

        /**
         * 是否自动为 Spring 受管客户端（RestClient / RestTemplate）注入 Same-Token 拦截器
         */
        private boolean autoInjectClient = true;

        /**
         * 出站客户端自动注入边界模式（默认 {@link SameTokenClientInjectMode#ALLOWLIST_OR_LOCAL} 阻断向公网第三方接口泄露内网密钥）
         */
        private SameTokenClientInjectMode clientInjectMode = SameTokenClientInjectMode.ALLOWLIST_OR_LOCAL;

        /**
         * 允许自动注入 Same-Token 的目标主机白名单（支持精确域名/IP、后缀通配如 {@code *.internal.local} 与 CIDR 网段）
         */
        private List<String> clientAllowedHosts = new ArrayList<>();

        /**
         * 是否开启全局 HTTP 请求级 Same-Token 零信任入站校验（默认 false 保持向后兼容）
         */
        private boolean globalCheck = false;

        /**
         * 开启全局 HTTP Same-Token 校验时默认跳过拦截的 AntPath 白名单路径列表
         */
        private List<String> excludes = new ArrayList<>(Arrays.asList(
                "/actuator/**",
                "/error",
                "/favicon.ico"
        ));

        public boolean isAutoInjectClient() {
            return autoInjectClient;
        }

        public void setAutoInjectClient(boolean autoInjectClient) {
            this.autoInjectClient = autoInjectClient;
        }

        public boolean getAutoInjectClient() {
            return autoInjectClient;
        }
    }

    /**
     * 权限缓存属性
     */
    @Data
    public static class PermissionCacheProperties {

        /**
         * 是否开启权限码与角色缓存
         */
        private boolean enabled = true;

        /**
         * 权限与角色缓存有效期，生产标准默认 5 分钟 (300s)
         */
        private Duration timeout = Duration.ofSeconds(300);

        /**
         * 空权限/空角色防穿透哨兵缓存有效期，生产标准默认 60 秒；设为 0s 表示禁用空哨兵缓存（严禁写永久键）
         */
        private Duration emptyTtl = Duration.ofSeconds(60);

        /**
         * 是否开启租户维度的角色权限缓存键隔离（默认 false）
         */
        private boolean tenantScoped = false;
    }

    /**
     * OpenAPI 鉴权属性
     */
    @Data
    public static class OpenApiProperties {

        /**
         * 是否自动为 OpenAPI / Knife4j 挂载 Sa-Token 鉴权弹窗
         */
        private boolean enabled = true;

        /**
         * 鉴权 Header 名称（默认回退使用 TokenProperties / Sa-Token 全局配置中的 tokenName，兜底 satoken）
         */
        private String tokenName;
    }

    /**
     * 集群同步配置属性
     */
    @Data
    public static class ClusterSyncProperties {

        /**
         * 是否开启分布式集群即时同步与广播作废
         */
        private boolean enabled = true;

        /**
         * Redis Pub/Sub 广播频道名称
         */
        private String channel = "ateng:satoken:cluster-sync";

        /**
         * 是否对集群广播频道名叠加 {@code ateng.boot.redis.key-prefix} 全局前缀（默认 false 保持既有频道名兼容；多环境共享 Redis 时建议设为 true）
         */
        private boolean applyKeyPrefix = false;
    }

    /**
     * 登录防暴力破解与防撞库策略配置属性
     */
    @Data
    public static class LoginDefenseProperties {

        /**
         * 是否启用登录防暴力破解策略（默认 false，生产按需开启）
         */
        private boolean enabled = false;

        /**
         * 最大允许连续输错密码上限次数，达到后自动触发封禁（默认: 5）
         */
        private int maxRetryCount = 5;

        /**
         * 触发连续失败阈值后的账号锁定时间（默认: 15m）
         */
        private Duration lockTime = Duration.ofMinutes(15);

        /**
         * 失败计数统计时间窗口，在该窗口内未输错将自然过期重置计数（默认: 15m）
         */
        private Duration windowTime = Duration.ofMinutes(15);

        /**
         * 客户端 IP 维度最大允许连续输错密码上限次数，达到后触发 IP 临时熔断锁定（默认: 30）
         */
        private int ipMaxRetryCount = 30;

        /**
         * 触发客户端 IP 连续失败阈值后的 IP 熔断锁定时间（默认: 30m）
         */
        private Duration ipLockTime = Duration.ofMinutes(30);

        /**
         * 客户端 IP 失败计数统计时间窗口，在该窗口内未输错将自然过期重置计数（默认: 15m）
         */
        private Duration ipWindowTime = Duration.ofMinutes(15);

        /**
         * 客户端 IP 防爆破白名单（白名单内的 IP 豁免 IP 维度熔断限制，默认包含本地回环地址）
         */
        private List<String> ipWhiteList = new ArrayList<>(Arrays.asList(
                "127.0.0.1",
                "0:0:0:0:0:0:0:1",
                "::1"
        ));

        /**
         * 未引入 {@code ateng-boot-web} 时用于防伪造代理头校验的授信反向代理 IP/CIDR 列表（默认仅信任本机环回，与 WebProperties 基线一致；
         * 引入 {@code ateng-boot-web} 时自动优先与 {@code IpUtil} 全局授信代理基线协同）
         */
        private List<String> trustedProxies = new ArrayList<>(Arrays.asList(
                "127.0.0.1",
                "::1"
        ));
    }

    /**
     * 数据所有权越权防御属性
     */
    @Data
    public static class DataOwnerProperties {

        /**
         * 是否启用数据所有权 (@CheckDataOwner) 切面防御
         */
        private boolean enabled = true;
    }

    /**
     * 请求头租户解析与平台超管受控动态切换租户属性
     */
    @Data
    public static class TenantProperties {

        /**
         * 租户标识请求头名称，默认 X-Tenant-Id
         */
        private String headerName = "X-Tenant-Id";

        /**
         * 是否允许未登录（白名单 / @Anonymous）请求通过请求头解析租户上下文，默认 false
         */
        private boolean allowAnonymousHeader = false;

        /**
         * 允许未登录匿名请求通过请求头解析租户上下文的 AntPath 路径白名单（默认空列表，Fail-Closed）
         */
        private List<String> allowAnonymousHeaderPaths = new ArrayList<>();

        /**
         * 是否允许平台超级管理员通过请求头受控临时切换租户上下文，默认 false
         */
        private boolean allowSuperAdminSwitch = false;

        /**
         * 允许超管执行跨租户切换的平台租户标识白名单（为空时不额外限制超管所属租户；非空时须同时命中超管身份与该集合）
         */
        private List<String> platformTenantIds = new ArrayList<>();
    }

    /**
     * Token 与底层会话核心生命周期强类型配置属性（全量桥接 Sa-Token 1.46.0 核心配置与 Cookie 安全基线）
     */
    @Data
    public static class TokenProperties {

        /**
         * Token 名称（同时作为 Cookie 名、请求头名与存储 Key 前缀；未显式配置时沿用 Sa-Token 默认值 satoken）
         */
        private String tokenName;

        /**
         * Token 固定提交前缀（如 {@code Bearer}，为空时不强制前缀）
         */
        private String tokenPrefix;

        /**
         * Token 绝对有效期（默认: 24h，-1s 代表永久有效）
         */
        private Duration timeout = Duration.ofDays(1);

        /**
         * 活跃超时时间（空闲活跃超时，在此时间内无操作将导致 Token 冻结过期，默认: 30m，小于等于 0 表示关闭）
         */
        private Duration activeTimeout = Duration.ofMinutes(30);

        /**
         * 是否启用动态 activeTimeout（允许单次登录通过 SaLoginParameter 覆写独立活跃超时，默认: false）
         */
        private boolean dynamicActiveTimeout = false;

        /**
         * 是否自动续签 activeTimeout（每次鉴权自动刷新最后活跃时间，默认: true）
         */
        private boolean autoRenew = true;

        /**
         * 同一账号是否允许并发登录（默认: true）
         */
        private boolean isConcurrent = true;

        /**
         * 在多人登录同一账号时，是否共用同一个 Token（默认: true 向后兼容；生产推荐显式设为 false 实现每端独立 Token）
         */
        private boolean isShare = true;

        /**
         * 单端互斥（isConcurrent=false）顶下线范围：CURR_DEVICE_TYPE（当前设备类型）或 ALL_DEVICE_TYPE（全设备类型）
         */
        private String replacedRange;

        /**
         * 单端互斥退出策略：OLD_DEVICE（顶掉旧设备）或 NEW_DEVICE（拒绝新设备登录）
         */
        private String replacedLoginExitMode;

        /**
         * 同一账号最大登录并发数（默认: 12，-1 表示不限）
         */
        private int maxLoginCount = 12;

        /**
         * 超出 maxLoginCount 时的下线方式：LOGOUT / KICKOUT / REPLACED
         */
        private String overflowLogoutMode;

        /**
         * 无参 logout() 注销范围：TOKEN（仅当前令牌）或 ACCOUNT（该账号全部端）
         */
        private String logoutRange;

        /**
         * Token 风格（支持: uuid, simple-uuid, random-32, random-64, random-128, tik 等，默认: uuid）
         */
        private String tokenStyle = "uuid";

        /**
         * 是否尝试从请求体与 URL Query 参数读取 Token（生产安全默认加固为 false，杜绝 URL Query 泄露进 Access Log 及覆写 Header）
         */
        private boolean isReadBody = false;

        /**
         * 是否尝试从 HTTP Header 读取 Token（默认: true）
         */
        private boolean isReadHeader = true;

        /**
         * 是否尝试从 Cookie 读取并在登录时自动写入 Cookie（默认: true）
         */
        private boolean isReadCookie = true;

        /**
         * 是否在登录成功后自动将 Token 写入 HTTP 响应头（默认: false）
         */
        private boolean isWriteHeader = false;

        /**
         * Cookie 是否为持久 Cookie（false 为浏览器关闭即失效的会话 Cookie，默认: true）
         */
        private boolean isLastingCookie = true;

        /**
         * 是否允许 loginId 包含冒号（Sa-Token 1.46.0 默认 false）
         */
        private boolean allowLoginIdColon = false;

        /**
         * 是否打印 Sa-Token 启动 ASCII Banner（为空时沿用 Sa-Token 原生配置）
         */
        private Boolean isPrint;

        /**
         * Same-Token 动态轮转有效期（为空时沿用 Sa-Token 默认 24h）
         */
        private Duration sameTokenTimeout;

        /**
         * Cookie 安全基线配置（默认开启 HttpOnly=true 与 SameSite=Lax 防御 XSS 窃取与基础 CSRF）
         */
        @NestedConfigurationProperty
        private CookieProperties cookie = new CookieProperties();

        public boolean isConcurrent() {
            return isConcurrent;
        }

        public void setIsConcurrent(boolean isConcurrent) {
            this.isConcurrent = isConcurrent;
        }

        public void setConcurrent(boolean concurrent) {
            this.isConcurrent = concurrent;
        }

        public boolean isShare() {
            return isShare;
        }

        public void setIsShare(boolean isShare) {
            this.isShare = isShare;
        }

        public void setShare(boolean share) {
            this.isShare = share;
        }

        public boolean isReadBody() {
            return isReadBody;
        }

        public void setIsReadBody(boolean isReadBody) {
            this.isReadBody = isReadBody;
        }

        public void setReadBody(boolean readBody) {
            this.isReadBody = readBody;
        }

        public boolean isReadHeader() {
            return isReadHeader;
        }

        public void setIsReadHeader(boolean isReadHeader) {
            this.isReadHeader = isReadHeader;
        }

        public void setReadHeader(boolean readHeader) {
            this.isReadHeader = readHeader;
        }

        public boolean isReadCookie() {
            return isReadCookie;
        }

        public void setIsReadCookie(boolean isReadCookie) {
            this.isReadCookie = isReadCookie;
        }

        public void setReadCookie(boolean readCookie) {
            this.isReadCookie = readCookie;
        }

        public boolean isWriteHeader() {
            return isWriteHeader;
        }

        public void setIsWriteHeader(boolean isWriteHeader) {
            this.isWriteHeader = isWriteHeader;
        }

        public void setWriteHeader(boolean writeHeader) {
            this.isWriteHeader = writeHeader;
        }

        public boolean isLastingCookie() {
            return isLastingCookie;
        }

        public void setIsLastingCookie(boolean isLastingCookie) {
            this.isLastingCookie = isLastingCookie;
        }

        public void setLastingCookie(boolean lastingCookie) {
            this.isLastingCookie = lastingCookie;
        }

        public Boolean getPrint() {
            return isPrint;
        }

        public void setPrint(Boolean print) {
            this.isPrint = print;
        }
    }

    /**
     * Cookie 安全基线强类型配置属性（映射 Sa-Token {@code SaCookieConfig}）
     */
    @Data
    public static class CookieProperties {

        /**
         * Cookie 作用域（多子域 SSO 共享 Cookie 时按需配置）
         */
        private String domain;

        /**
         * Cookie 路径（为空时由 Sa-Token 默认兜底 "/"）
         */
        private String path;

        /**
         * 是否仅在 HTTPS 协议下传输 Cookie（默认 false 兼容本地 HTTP 调试，生产 HTTPS 强烈建议设为 true）
         */
        private boolean secure = false;

        /**
         * 是否禁止前端 JS 通过 {@code document.cookie} 读取（生产安全默认 true 防御 XSS 窃取凭据）
         */
        private boolean httpOnly = true;

        /**
         * 跨站请求 Cookie 限制级别：Strict / Lax / None（生产安全默认 Lax 防御基础 CSRF）
         */
        private String sameSite = "Lax";

        /**
         * 额外扩展 Cookie 属性（如 Partitioned、Priority 等）
         */
        private Map<String, String> extraAttrs = new LinkedHashMap<>();
    }

    /**
     * 在线会话监控与条件检索安全防卫配置属性
     */
    @Data
    public static class OnlineSessionProperties {

        /**
         * 条件检索在线会话的单次最大安全扫描采样上限（默认: 2000，防御海量 Token 场景慢查询与 DoS）
         */
        private int maxScanLimit = 2000;

        /**
         * 在线会话分页查询是否默认按登录时间（loginTime）倒序排列（默认: true）
         */
        private boolean defaultSortByLoginTimeDesc = true;
    }

    /**
     * Sa-Token 全局鉴权异常处理器配置属性
     */
    @Data
    public static class ExceptionHandlerProperties {

        /**
         * 异常拦截豁免的 AntPath 路径模式列表（默认空集合，100% 向后兼容）
         */
        private List<String> excludePaths = new ArrayList<>();

        /**
         * 是否对角色/权限拒绝响应中的内部编码进行脱敏隐藏（默认 false 保持存量兼容与排障可见；生产高敏场景建议设为 true）
         */
        private boolean maskAuthDetail = false;

        /**
         * 是否同步输出物理 HTTP 状态码（为 null 时自动继承 {@code ateng.boot.web.exception.use-http-status}，
         * 最终默认 false 保持 HTTP 200 + Result 业务码向后兼容）
         */
        private Boolean useHttpStatus;
    }

    /**
     * Sa-Token 安全防火墙治理配置属性
     */
    @Data
    public static class FirewallProperties {

        /**
         * 是否启用安全防火墙策略接管与配置桥接（默认: true）
         */
        private boolean enabled = true;

        /**
         * 是否允许高危 HTTP 方法 TRACE 与 CONNECT（默认 false 禁用以防御 XST 跨站追踪攻击）
         */
        private boolean allowTraceAndConnect = false;

        /**
         * 防火墙拦截响应中是否附带底层异常明细（默认 false 脱敏防止攻击载荷原样回显；详细原因始终记入 WARN 日志）
         */
        private boolean includeDetail = false;

        /**
         * 允许的请求 Host 白名单（非空时自动开启 Host 校验以防御 Host Header 注入，支持通配符）
         */
        private List<String> allowedHosts = new ArrayList<>();

        /**
         * 防火墙精确放行白名单路径列表
         */
        private List<String> whitePaths = new ArrayList<>();

        /**
         * 防火墙精确拦截黑名单路径列表
         */
        private List<String> blackPaths = new ArrayList<>();

        /**
         * 是否禁止请求路径中出现百分号编码字符 {@code %}（默认: false）
         */
        private boolean bannedPercentage = false;
    }

    /**
     * 通用挑战令牌存储与边界配置属性
     */
    @Data
    public static class ChallengeTokenProperties {

        /**
         * Redis 存储键前缀（默认 {@code ateng:satoken:challenge:}）
         */
        private String keyPrefix = "ateng:satoken:challenge:";

        /**
         * 单机无 Redis 降级模式本地内存最大容量上限（默认: 10000，防内存溢出 DoS）
         */
        private int maxLocalEntries = 10_000;
    }

    /**
     * Sa-Token 低基数 Micrometer 指标配置属性
     */
    @Data
    public static class MetricsProperties {

        /**
         * 当类路径与容器存在 MeterRegistry 时是否自动开启低基数指标采集（默认: true）
         */
        private boolean enabled = true;
    }
}
