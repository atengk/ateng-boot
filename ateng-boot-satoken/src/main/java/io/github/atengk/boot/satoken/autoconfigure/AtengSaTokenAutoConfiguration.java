package io.github.atengk.boot.satoken.autoconfigure;

import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.filter.SaTokenCorsFilterForJakartaServlet;
import cn.dev33.satoken.listener.SaTokenListener;
import cn.dev33.satoken.stp.StpInterface;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.strategy.SaFirewallStrategy;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.spi.CurrentTenantProvider;
import io.github.atengk.boot.core.spi.CurrentUserProvider;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.satoken.aspect.SaCheckDataOwnerAspect;
import io.github.atengk.boot.satoken.aspect.SaCheckSameTokenAspect;
import io.github.atengk.boot.satoken.cache.CachedStpInterface;
import io.github.atengk.boot.satoken.cache.DefaultUserRolePermissionLoader;
import io.github.atengk.boot.satoken.cache.PermissionCacheService;
import io.github.atengk.boot.satoken.cache.UserRolePermissionLoader;
import io.github.atengk.boot.satoken.config.SaTokenWebMvcConfigurer;
import io.github.atengk.boot.satoken.dao.SaTokenRedisDao;
import io.github.atengk.boot.satoken.defense.LoginFailureLockService;
import io.github.atengk.boot.satoken.event.SaTokenEventPublisher;
import io.github.atengk.boot.satoken.handler.SaTokenExcludedExceptionResolver;
import io.github.atengk.boot.satoken.handler.SaTokenExceptionHandler;
import io.github.atengk.boot.satoken.interceptor.AtengSaTokenInterceptor;
import io.github.atengk.boot.satoken.interceptor.SameTokenClientHttpRequestInterceptor;
import io.github.atengk.boot.satoken.openapi.SaTokenOpenApiCustomizer;
import io.github.atengk.boot.satoken.processor.AnonymousUrlProcessor;
import io.github.atengk.boot.satoken.properties.SaTokenProperties;
import io.github.atengk.boot.satoken.provider.SaTokenCurrentTenantProvider;
import io.github.atengk.boot.satoken.provider.SaTokenCurrentUserProvider;
import io.github.atengk.boot.satoken.spi.DataPermissionBridge;
import io.github.atengk.boot.satoken.spi.DynamicPathPermissionProvider;
import io.github.atengk.boot.satoken.spi.MyBatisPlusDataPermissionBridge;
import io.github.atengk.boot.satoken.spi.SaTokenExceptionExclusionMatcher;
import io.github.atengk.boot.satoken.spi.SaTokenWhitelistProvider;
import io.github.atengk.boot.satoken.spi.TenantHeaderSwitchValidator;
import io.github.atengk.boot.satoken.stp.DefaultStpInterface;
import io.github.atengk.boot.satoken.strategy.SaTokenAnnotationAutoRouteRegistrar;
import io.github.atengk.boot.satoken.util.ChallengeTokenHelper;
import io.github.atengk.boot.satoken.util.LoginHelper;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import io.github.atengk.boot.redis.cache.twolevel.TwoLevelCacheManager;
import io.github.atengk.boot.satoken.cluster.broadcaster.SaTokenClusterBroadcaster;
import io.github.atengk.boot.satoken.cluster.listener.SaTokenClusterSyncListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import io.github.atengk.boot.satoken.cluster.listener.SaTokenClusterRedisMessageSubscriber;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.boot.web.client.RestTemplateCustomizer;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Sa-Token 核心基础设施与防御性配置自动装配类
 *
 * @author Ateng
 * @since 2026-10-17
 */
@Slf4j
@AutoConfiguration
@AutoConfigureAfter(name = {
        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
        "io.github.atengk.boot.redis.autoconfigure.AtengRedisAutoConfiguration",
        "io.github.atengk.boot.web.autoconfigure.AtengWebAutoConfiguration",
        "cn.dev33.satoken.spring.SaBeanRegister",
        "cn.dev33.satoken.spring.SaBeanInject",
        "cn.dev33.satoken.spring.SaTokenContextRegister"
})
@ConditionalOnClass(StpUtil.class)
@EnableConfigurationProperties(SaTokenProperties.class)
@ConditionalOnProperty(prefix = "ateng.boot.satoken", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AtengSaTokenAutoConfiguration implements SmartInitializingSingleton {

    private final SaTokenProperties properties;
    private final Environment environment;
    private final ObjectProvider<cn.dev33.satoken.config.SaTokenConfig> saTokenConfigProvider;

    @Autowired
    public AtengSaTokenAutoConfiguration(
            SaTokenProperties properties,
            Environment environment,
            ObjectProvider<cn.dev33.satoken.config.SaTokenConfig> saTokenConfigProvider) {
        this.properties = properties;
        this.environment = environment;
        this.saTokenConfigProvider = saTokenConfigProvider;
    }

    public AtengSaTokenAutoConfiguration(SaTokenProperties properties, Environment environment) {
        this(properties, environment, null);
    }

    public AtengSaTokenAutoConfiguration(SaTokenProperties properties) {
        this(properties, null, null);
    }

    /**
     * 在 SaBeanRegister 绑定 sa-token.* 之后、SaBeanInject 注入 SaManager 之前原地桥接全局主 SaTokenConfig Bean
     *
     * @param environment Spring 环境配置
     * @param beanFactory Spring Bean 工厂（延迟获取 SaTokenProperties 并识别主 SaTokenConfig Bean）
     * @return SaTokenConfig 后置处理器
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(org.springframework.aop.framework.AopInfrastructureBean.class)
    static class AopSafeSaTokenConfigBeanPostProcessorConfiguration {

        @Bean
        @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
        @ConditionalOnMissingBean(name = "saTokenConfigBeanPostProcessor")
        public static BeanPostProcessor saTokenConfigBeanPostProcessor(
                Environment environment,
                ConfigurableListableBeanFactory beanFactory) {
            return new AopSafeSaTokenConfigBeanPostProcessor(environment, beanFactory);
        }
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnMissingClass("org.springframework.aop.framework.AopInfrastructureBean")
    @ConditionalOnMissingBean(name = "saTokenConfigBeanPostProcessor")
    public static BeanPostProcessor saTokenConfigBeanPostProcessor(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory) {
        return new SaTokenConfigBeanPostProcessor(environment, beanFactory);
    }

    private static class SaTokenConfigBeanPostProcessor implements BeanPostProcessor, Ordered {

        private final Environment environment;
        private final ConfigurableListableBeanFactory beanFactory;

        private SaTokenConfigBeanPostProcessor(
                Environment environment,
                ConfigurableListableBeanFactory beanFactory) {
            this.environment = environment;
            this.beanFactory = beanFactory;
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (bean instanceof cn.dev33.satoken.config.SaTokenConfig config
                    && isGlobalSaTokenConfigBean(beanFactory, beanName)) {
                SaTokenProperties props = beanFactory != null
                        ? beanFactory.getBeanProvider(SaTokenProperties.class).getIfAvailable()
                        : null;
                if (props != null) {
                    applyTokenProperties(config, props.getToken(), environment, true);
                }
            }
            return bean;
        }
    }

    private static final class AopSafeSaTokenConfigBeanPostProcessor
            extends SaTokenConfigBeanPostProcessor
            implements org.springframework.aop.framework.AopInfrastructureBean {

        private AopSafeSaTokenConfigBeanPostProcessor(
                Environment environment,
                ConfigurableListableBeanFactory beanFactory) {
            super(environment, beanFactory);
        }
    }

    private static boolean isGlobalSaTokenConfigBean(ConfigurableListableBeanFactory beanFactory, String beanName) {
        if (beanFactory == null) {
            return "getSaTokenConfig".equals(beanName);
        }
        String[] names = beanFactory.getBeanNamesForType(cn.dev33.satoken.config.SaTokenConfig.class, false, false);
        if (names.length <= 1) {
            return true;
        }
        boolean hasPrimary = false;
        for (String name : names) {
            if (beanFactory.containsBeanDefinition(name)) {
                BeanDefinition def = beanFactory.getBeanDefinition(name);
                if (def.isPrimary()) {
                    hasPrimary = true;
                    if (name.equals(beanName)) {
                        return true;
                    }
                }
            }
        }
        return !hasPrimary && "getSaTokenConfig".equals(beanName);
    }

    /**
     * 初始化全局安全防火墙策略，统一错误输出为 Result 契约
     */
    @PostConstruct
    public void initFirewallStrategy() {
        // 自动桥接 TokenProperties 强类型配置至 SaManager.getConfig()
        applyTokenProperties(properties.getToken());

        // 同步配置的主账号体系类型及超级管理员判定集合至 LoginHelper 门面
        LoginHelper.setPrimaryLoginType(properties.getPrimaryLoginType());
        LoginHelper.setSuperAdminRoles(properties.getSuperAdminRoles());
        LoginHelper.setSuperAdminPermissions(properties.getSuperAdminPermissions());
        warnIfRedundantAnonymousTenantHeaderConfig();
        if (properties.getOnlineSession() != null) {
            LoginHelper.setOnlineSessionMaxScanLimit(properties.getOnlineSession().getMaxScanLimit());
            LoginHelper.setOnlineSessionDefaultSortByLoginTimeDesc(
                    properties.getOnlineSession().isDefaultSortByLoginTimeDesc());
        } else {
            LoginHelper.resetOnlineSessionConfig();
        }

        // 根据配置注册或恢复 Sa-Token 鉴权注解多账号自动路由策略
        if (properties.getInterceptor() != null && properties.getInterceptor().isAutoRouteAnnotationType()) {
            SaTokenAnnotationAutoRouteRegistrar.register();
        } else {
            SaTokenAnnotationAutoRouteRegistrar.restoreDefaultsIfManaged();
        }

        // 自动挂载 Sa-Token 当前操作人与当前租户提取 SPI 至 Core 核心底座
        UserContextHolder.setUserProvider(new SaTokenCurrentUserProvider(properties));
        TenantContextHolder.setTenantProvider(new SaTokenCurrentTenantProvider(properties));

        SaFirewallStrategy.instance.checkFailHandle = (e, req, res, extArg) -> {
            log.warn("Sa-Token 安全防火墙拦截异常: message={}", e.getMessage());
            res.setHeader("Content-Type", "application/json;charset=UTF-8");
            res.setStatus(200);
            Result<Void> failResult = Result.fail(CommonResultCode.BAD_REQUEST.getCode(), "非法请求拦截: " + e.getMessage());
            if (res.getSource() instanceof jakarta.servlet.http.HttpServletResponse servletResponse) {
                try {
                    if (!servletResponse.isCommitted()) {
                        servletResponse.setContentType("application/json;charset=UTF-8");
                        servletResponse.getWriter().write(JsonUtil.toJsonString(failResult));
                        servletResponse.getWriter().flush();
                    }
                } catch (Exception ex) {
                    log.error("Sa-Token 防火墙输出异常: ", ex);
                }
            }
        };
    }

    /**
     * 检测到全局匿名租户头开关与路径白名单并存时输出启动期告警，防范将全局开关误用为前置总开关导致全路径放行
     */
    private void warnIfRedundantAnonymousTenantHeaderConfig() {
        SaTokenProperties.TenantProperties tenantProps = properties != null ? properties.getTenant() : null;
        if (tenantProps == null || !tenantProps.isAllowAnonymousHeader()) {
            return;
        }
        List<String> paths = tenantProps.getAllowAnonymousHeaderPaths();
        if (paths == null || paths.isEmpty()) {
            return;
        }
        boolean hasEffectivePattern = paths.stream().anyMatch(p -> p != null && !p.isBlank());
        if (hasEffectivePattern) {
            log.warn("检测到 ateng.boot.satoken.tenant.allow-anonymous-header=true 与非空 allow-anonymous-header-paths ({}) 同时配置："
                    + "二者为增量放行（OR）关系，全局开关已使全部匿名路径放行租户头解析；如需仅放行指定路径，请将 allow-anonymous-header 设为 false", paths);
        }
    }

    @Override
    public void afterSingletonsInstantiated() {
        applyTokenProperties(properties.getToken());
    }

    /**
     * 将强类型 TokenProperties 配置桥接写入底层 SaManager.getConfig()
     *
     * @param tokenProps 强类型配置
     */
    private void applyTokenProperties(SaTokenProperties.TokenProperties tokenProps) {
        if (tokenProps == null) {
            return;
        }
        cn.dev33.satoken.config.SaTokenConfig config = cn.dev33.satoken.SaManager.getConfig();
        if (config == null) {
            config = new cn.dev33.satoken.config.SaTokenConfig();
            cn.dev33.satoken.SaManager.setConfig(config);
        }
        cn.dev33.satoken.config.SaTokenConfig beanConfig = resolveGlobalSaTokenConfigBean();
        boolean boundSaTokenBean = beanConfig != null && beanConfig == config;
        applyTokenProperties(config, tokenProps, environment, boundSaTokenBean);
    }

    private cn.dev33.satoken.config.SaTokenConfig resolveGlobalSaTokenConfigBean() {
        if (saTokenConfigProvider == null) {
            return null;
        }
        try {
            return saTokenConfigProvider.getIfAvailable();
        } catch (org.springframework.beans.BeansException ex) {
            return null;
        }
    }

    /**
     * 将强类型 TokenProperties 配置桥接写入目标 SaTokenConfig 实例
     * <p>
     * 字段级优先级：显式配置的 {@code ateng.boot.satoken.token.*} > 显式配置的 {@code sa-token.*}（保留并反向回写至
     * {@link SaTokenProperties.TokenProperties}） > {@code TokenProperties} 默认生产基线。
     * 当容器未装配 {@code SaBeanRegister} 导致 {@code SaManager.getConfig()} 尚未绑定 {@code sa-token.*} 时，
     * 对显式 {@code sa-token.*} 直接通过 {@link Binder} 解析绑定值写入，避免默认 {@code new SaTokenConfig()} 反向污染。
     * </p>
     *
     * @param config           Sa-Token 配置对象
     * @param tokenProps       强类型配置
     * @param environment      Spring 环境配置
     * @param boundSaTokenBean 目标 config 是否已由 Spring 完成 {@code sa-token.*} 绑定
     */
    private static void applyTokenProperties(
            cn.dev33.satoken.config.SaTokenConfig config,
            SaTokenProperties.TokenProperties tokenProps,
            Environment environment,
            boolean boundSaTokenBean) {
        if (config == null || tokenProps == null) {
            return;
        }
        // 1. timeout
        bridgeField(environment, boundSaTokenBean, Long.class, "sa-token.timeout",
                new String[]{"ateng.boot.satoken.token.timeout"},
                () -> tokenProps.getTimeout() != null ? tokenProps.getTimeout().toSeconds() : null,
                config::setTimeout,
                config::getTimeout,
                seconds -> tokenProps.setTimeout(Duration.ofSeconds(seconds)));

        // 2. activeTimeout：<= 0 统一规范化为 Sa-Token 原生关闭值 -1L（匹配 StpLogic != -1L 判定）
        bridgeField(environment, boundSaTokenBean, Long.class, "sa-token.active-timeout",
                new String[]{"ateng.boot.satoken.token.active-timeout"},
                () -> tokenProps.getActiveTimeout() != null
                        ? normalizeActiveTimeoutSeconds(tokenProps.getActiveTimeout().toSeconds())
                        : null,
                seconds -> config.setActiveTimeout(normalizeActiveTimeoutSeconds(seconds)),
                () -> normalizeActiveTimeoutSeconds(config.getActiveTimeout()),
                seconds -> {
                    long normalized = normalizeActiveTimeoutSeconds(seconds);
                    config.setActiveTimeout(normalized);
                    tokenProps.setActiveTimeout(Duration.ofSeconds(normalized));
                });

        // 3. isConcurrent：兼容 is-concurrent 与 concurrent 宽松别名
        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.is-concurrent",
                new String[]{"ateng.boot.satoken.token.is-concurrent", "ateng.boot.satoken.token.concurrent"},
                tokenProps::isConcurrent,
                config::setIsConcurrent,
                config::getIsConcurrent,
                tokenProps::setIsConcurrent);

        // 4. isShare：兼容 is-share 与 share 宽松别名
        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.is-share",
                new String[]{"ateng.boot.satoken.token.is-share", "ateng.boot.satoken.token.share"},
                tokenProps::isShare,
                config::setIsShare,
                config::getIsShare,
                tokenProps::setIsShare);

        // 5. maxLoginCount
        bridgeField(environment, boundSaTokenBean, Integer.class, "sa-token.max-login-count",
                new String[]{"ateng.boot.satoken.token.max-login-count"},
                tokenProps::getMaxLoginCount,
                config::setMaxLoginCount,
                config::getMaxLoginCount,
                tokenProps::setMaxLoginCount);

        // 6. tokenStyle
        bridgeField(environment, boundSaTokenBean, String.class, "sa-token.token-style",
                new String[]{"ateng.boot.satoken.token.token-style"},
                () -> (tokenProps.getTokenStyle() != null && !tokenProps.getTokenStyle().isBlank())
                        ? tokenProps.getTokenStyle().trim() : null,
                config::setTokenStyle,
                () -> (config.getTokenStyle() != null && !config.getTokenStyle().isBlank())
                        ? config.getTokenStyle() : null,
                tokenProps::setTokenStyle);

        log.debug("Sa-Token 强类型配置已成功双向桥接至 SaTokenConfig: timeout={}s, activeTimeout={}s, isConcurrent={}, isShare={}, maxLoginCount={}, tokenStyle={}",
                config.getTimeout(), config.getActiveTimeout(), config.getIsConcurrent(),
                config.getIsShare(), config.getMaxLoginCount(), config.getTokenStyle());
    }

    private static <T> void bridgeField(
            Environment environment,
            boolean boundSaTokenBean,
            Class<T> valueType,
            String saTokenKey,
            String[] atengKeys,
            Supplier<T> atengGetter,
            Consumer<T> saSetter,
            Supplier<T> saBeanGetter,
            Consumer<T> atengSetter) {
        if (resolveConfigSource(environment, saTokenKey, atengKeys) == ConfigSource.EXPLICIT_SA_TOKEN) {
            T value = boundSaTokenBean ? saBeanGetter.get() : bindExplicitValue(environment, saTokenKey, valueType);
            if (value != null) {
                saSetter.accept(value);
                atengSetter.accept(value);
            }
            return;
        }
        T atengValue = atengGetter.get();
        if (atengValue != null) {
            saSetter.accept(atengValue);
        } else {
            T fallback = saBeanGetter.get();
            if (fallback != null) {
                atengSetter.accept(fallback);
            }
        }
    }

    private static <T> T bindExplicitValue(Environment environment, String canonicalKey, Class<T> valueType) {
        if (environment == null || canonicalKey == null || canonicalKey.isBlank()) {
            return null;
        }
        return Binder.get(environment).bind(canonicalKey, valueType).orElse(null);
    }

    private static long normalizeActiveTimeoutSeconds(long seconds) {
        return seconds <= 0L ? -1L : seconds;
    }

    private static ConfigSource resolveConfigSource(
            Environment environment,
            String saTokenKey,
            String... atengKeys) {
        if (hasConfiguredProperty(environment, atengKeys)) {
            return ConfigSource.EXPLICIT_ATENG;
        }
        if (hasConfiguredProperty(environment, saTokenKey)) {
            return ConfigSource.EXPLICIT_SA_TOKEN;
        }
        return ConfigSource.DEFAULT;
    }

    private static boolean hasConfiguredProperty(Environment environment, String... canonicalKeys) {
        if (environment == null || canonicalKeys == null || canonicalKeys.length == 0) {
            return false;
        }
        Binder binder = Binder.get(environment);
        for (String key : canonicalKeys) {
            if (key == null || key.isBlank()) {
                continue;
            }
            String value = binder.bind(key, String.class).orElse(null);
            if (value != null && !value.isBlank()) {
                return true;
            }
        }
        return false;
    }

    private enum ConfigSource {
        EXPLICIT_ATENG,
        EXPLICIT_SA_TOKEN,
        DEFAULT
    }

    /**
     * 注册 Sa-Token 全局统一异常处理器
     *
     * @param exclusionMatchersProvider 协议路径异常豁免匹配器 SPI 提供者
     * @return 异常处理器实例
     */
    @Bean
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestControllerAdvice")
    @ConditionalOnMissingBean
    public SaTokenExceptionHandler saTokenExceptionHandler(
            ObjectProvider<SaTokenExceptionExclusionMatcher> exclusionMatchersProvider) {
        List<SaTokenExceptionExclusionMatcher> matchers = exclusionMatchersProvider != null
                ? exclusionMatchersProvider.orderedStream().toList()
                : List.of();
        return new SaTokenExceptionHandler(properties, matchers);
    }

    /**
     * 禁用 Sa-Token 官方默认的 CORS Filter，防止与 ateng-boot-web (ADR-0015) 动态跨域过滤器产生多重冲突
     *
     * @param filter 官方 CORS Filter 实例
     * @return 禁用的 FilterRegistrationBean
     */
    @Bean
    @ConditionalOnClass(FilterRegistrationBean.class)
    @ConditionalOnBean(SaTokenCorsFilterForJakartaServlet.class)
    public FilterRegistrationBean<SaTokenCorsFilterForJakartaServlet> disableSaTokenCorsFilter(SaTokenCorsFilterForJakartaServlet filter) {
        FilterRegistrationBean<SaTokenCorsFilterForJakartaServlet> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    private static boolean isRedisEnabled(Environment environment) {
        return environment == null || Boolean.parseBoolean(environment.getProperty("ateng.boot.redis.enabled", "true"));
    }

    /**
     * 具备 ateng-boot-redis 类路径时的自适应两级权限缓存自动装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.github.atengk.boot.redis.cache.twolevel.TwoLevelCacheManager")
    static class TwoLevelCachePermissionConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public PermissionCacheService permissionCacheService(
                Environment environment,
                ObjectProvider<TwoLevelCacheManager> twoLevelCacheManagerProvider,
                ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                ObjectProvider<SaTokenClusterBroadcaster> broadcasterProvider) {
            if (!isRedisEnabled(environment)) {
                return new PermissionCacheService();
            }
            return new PermissionCacheService(twoLevelCacheManagerProvider, redisTemplateProvider, broadcasterProvider);
        }
    }

    /**
     * 未引入 ateng-boot-redis 时的兜底常规单层 / 内存权限缓存自动装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingClass("io.github.atengk.boot.redis.cache.twolevel.TwoLevelCacheManager")
    static class FallbackPermissionConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public PermissionCacheService permissionCacheService(
                Environment environment,
                ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                ObjectProvider<SaTokenClusterBroadcaster> broadcasterProvider) {
            if (!isRedisEnabled(environment)) {
                return new PermissionCacheService();
            }
            return new PermissionCacheService(redisTemplateProvider, broadcasterProvider);
        }
    }

    /**
     * 注册 Sa-Token 分布式集群广播器门面
     *
     * @param redisTemplateProvider RedisTemplate 可选提供者
     * @return SaTokenClusterBroadcaster 实例
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.cluster-sync", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SaTokenClusterBroadcaster saTokenClusterBroadcaster(
            Environment environment,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        if (!isRedisEnabled(environment)) {
            return new SaTokenClusterBroadcaster(null, properties);
        }
        return new SaTokenClusterBroadcaster(redisTemplateProvider, properties);
    }

    /**
     * 注册 Sa-Token 分布式集群同步监听器（监听 Spring 原生安全事件）
     *
     * @param broadcaster    集群广播器
     * @param cacheService   缓存管理服务
     * @param eventPublisher Spring 事件发布器（用于在接收异地安全下线广播后向可选实时组件传递本地同步事件）
     * @return SaTokenClusterSyncListener 实例
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.cluster-sync", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SaTokenClusterSyncListener saTokenClusterSyncListener(
            SaTokenClusterBroadcaster broadcaster,
            PermissionCacheService cacheService,
            ApplicationEventPublisher eventPublisher) {
        return new SaTokenClusterSyncListener(broadcaster, cacheService, eventPublisher);
    }

    /**
     * 注册登录防暴力破解策略门面服务
     *
     * @param redisTemplateProvider RedisTemplate 可选提供者
     * @return LoginFailureLockService 实例
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.login-defense", name = "enabled", havingValue = "true", matchIfMissing = false)
    public LoginFailureLockService loginFailureLockService(
            Environment environment,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        if (!isRedisEnabled(environment)) {
            return new LoginFailureLockService(null, properties);
        }
        return new LoginFailureLockService(redisTemplateProvider, properties);
    }

    /**
     * 注册通用带试错上限的挑战令牌原语门面
     *
     * @param environment           Spring 环境配置
     * @param redisTemplateProvider RedisTemplate 可选提供者
     * @return ChallengeTokenHelper 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public ChallengeTokenHelper challengeTokenHelper(
            Environment environment,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        if (!isRedisEnabled(environment)) {
            return new ChallengeTokenHelper();
        }
        return new ChallengeTokenHelper(redisTemplateProvider);
    }

    /**
     * 注册默认业务角色与权限加载器（从当前会话载荷读取）
     *
     * @return 默认加载器实例
     */
    @Bean
    @ConditionalOnMissingBean
    public UserRolePermissionLoader defaultUserRolePermissionLoader() {
        return new DefaultUserRolePermissionLoader();
    }

    /**
     * 注册带两级高并发缓存防穿透/防雪崩的 StpInterface 数据源
     *
     * @param loader                角色与权限加载器
     * @param permissionCacheService 缓存治理门面服务
     * @return StpInterface 实例
     */
    @Bean
    @ConditionalOnMissingBean(StpInterface.class)
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.permission-cache", name = "enabled", havingValue = "true", matchIfMissing = true)
    public StpInterface cachedStpInterface(UserRolePermissionLoader loader,
                                          PermissionCacheService permissionCacheService) {
        CachedStpInterface stpInterface = new CachedStpInterface(loader, permissionCacheService, properties);
        cn.dev33.satoken.SaManager.setStpInterface(stpInterface);
        return stpInterface;
    }

    /**
     * 注册默认权限与角色数据源实现（当显式关闭缓存时回退使用）
     *
     * @return StpInterface 实例
     */
    @Bean
    @ConditionalOnMissingBean(StpInterface.class)
    public StpInterface defaultStpInterface() {
        DefaultStpInterface stpInterface = new DefaultStpInterface();
        cn.dev33.satoken.SaManager.setStpInterface(stpInterface);
        return stpInterface;
    }

    /**
     * Redis 分布式存储嵌套配置（防 Missing Class 类加载异常）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class RedisDaoConfiguration {

        /**
         * 注册 Sa-Token Redis 分布式会话与持久层实现
         *
         * @param stringRedisTemplate 字符串 Redis 操作模板
         * @return SaTokenDao 实例
         */
        @Bean
        @ConditionalOnBean(StringRedisTemplate.class)
        @ConditionalOnMissingBean(SaTokenDao.class)
        public SaTokenDao saTokenRedisDao(StringRedisTemplate stringRedisTemplate) {
            log.info("Sa-Token 检测到 Redis 基础设施，已激活纯净 JSON 分布式会话存储 (SaTokenRedisDao)");
            return new SaTokenRedisDao(stringRedisTemplate);
        }
    }

    /**
     * 存在 ateng-boot-mybatis-plus 类路径时自动注册数据权限超管上下文桥接 SPI
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.github.atengk.boot.mybatisplus.context.DataPermissionContextHolder")
    static class DataPermissionBridgeConfiguration {

        @Bean
        @ConditionalOnMissingBean(DataPermissionBridge.class)
        public DataPermissionBridge dataPermissionBridge() {
            return MyBatisPlusDataPermissionBridge.getInstance();
        }
    }

    /**
     * 注册默认的请求头租户切换校验 SPI（默认通过前置格式校验即放行，业务侧可自定义 Bean 校验租户存在性与启用状态）
     *
     * @return TenantHeaderSwitchValidator 实例
     */
    @Bean
    @ConditionalOnMissingBean(TenantHeaderSwitchValidator.class)
    public TenantHeaderSwitchValidator tenantHeaderSwitchValidator() {
        return (targetTenantId, currentTenantId, loginType, anonymous) -> true;
    }

    /**
     * 注册 Sa-Token 增强路由拦截器实例
     *
     * @param dynamicPathPermissionProvider      动态路径权限提供者 ObjectProvider
     * @param dataPermissionBridgeProvider       数据权限超管上下文桥接器 ObjectProvider
     * @param tenantHeaderSwitchValidatorProvider 请求头租户切换校验器 ObjectProvider
     * @return AtengSaTokenInterceptor 拦截器实例
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.interceptor", name = "enabled", havingValue = "true", matchIfMissing = true)
    public AtengSaTokenInterceptor atengSaTokenInterceptor(
            ObjectProvider<DynamicPathPermissionProvider> dynamicPathPermissionProvider,
            ObjectProvider<DataPermissionBridge> dataPermissionBridgeProvider,
            ObjectProvider<TenantHeaderSwitchValidator> tenantHeaderSwitchValidatorProvider) {
        AtengSaTokenInterceptor saInterceptor = new AtengSaTokenInterceptor(properties, dynamicPathPermissionProvider);
        saInterceptor.isAnnotation(false);
        dataPermissionBridgeProvider.ifAvailable(saInterceptor::setDataPermissionBridge);
        tenantHeaderSwitchValidatorProvider.ifAvailable(saInterceptor::setTenantHeaderSwitchValidator);
        return saInterceptor;
    }

    /**
     * 注册 Sa-Token WebMVC 路由拦截器配置
     *
     * @param saTokenInterceptor 增强路由拦截器
     * @return WebMvcConfigurer 拦截器配置实例
     */
    @Bean
    @ConditionalOnClass(WebMvcConfigurer.class)
    @ConditionalOnMissingBean(SaTokenWebMvcConfigurer.class)
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.interceptor", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SaTokenWebMvcConfigurer saTokenWebMvcConfigurer(AtengSaTokenInterceptor saTokenInterceptor) {
        return new SaTokenWebMvcConfigurer(properties, saTokenInterceptor);
    }

    /**
     * 注册 Sa-Token 匿名公开访问与动态白名单自动汇聚处理器
     *
     * @param applicationContext  Spring 上下文容器
     * @param saTokenInterceptor 增强路由拦截器
     * @param whitelistProviders 白名单提供者 SPI 可选提供者
     * @return AnonymousUrlProcessor 实例
     */
    @Bean
    @ConditionalOnClass(WebMvcConfigurer.class)
    @ConditionalOnMissingBean(AnonymousUrlProcessor.class)
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.interceptor", name = "enabled", havingValue = "true", matchIfMissing = true)
    public AnonymousUrlProcessor anonymousUrlProcessor(
            ApplicationContext applicationContext,
            AtengSaTokenInterceptor saTokenInterceptor,
            ObjectProvider<SaTokenWhitelistProvider> whitelistProviders) {
        return new AnonymousUrlProcessor(applicationContext, properties, saTokenInterceptor, whitelistProviders);
    }

    /**
     * 注册当前操作人身份 SPI 适配提供者（对接 ateng-boot-core SPI）
     * 自动驱动 MyBatis-Plus 审计自动填充与数据权限引擎
     *
     * @return CurrentUserProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(CurrentUserProvider.class)
    public CurrentUserProvider saTokenCurrentUserProvider() {
        return new SaTokenCurrentUserProvider(properties);
    }

    /**
     * 注册当前租户身份 SPI 适配提供者（对接 ateng-boot-core SPI）
     * 自动驱动多租户行级与列级数据隔离
     *
     * @return CurrentTenantProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(CurrentTenantProvider.class)
    public CurrentTenantProvider saTokenCurrentTenantProvider() {
        return new SaTokenCurrentTenantProvider(properties);
    }

    /**
     * 注册 Sa-Token 原生事件广播发布器（桥接为 Spring ApplicationEvent）
     *
     * @param eventPublisher Spring 事件发布器
     * @return SaTokenListener 实例
     */
    @Bean
    @ConditionalOnMissingBean(SaTokenListener.class)
    public SaTokenListener saTokenEventPublisher(ApplicationEventPublisher eventPublisher) {
        return new SaTokenEventPublisher(eventPublisher);
    }

    /**
     * 注册微服务内部调用 Same-Token 零信任安全校验切面
     *
     * @return SaCheckSameTokenAspect 切面实例
     */
    @Bean
    @ConditionalOnClass(org.aspectj.lang.annotation.Aspect.class)
    @ConditionalOnMissingBean(SaCheckSameTokenAspect.class)
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.same-token", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SaCheckSameTokenAspect saCheckSameTokenAspect(SaTokenProperties properties) {
        return new SaCheckSameTokenAspect(properties);
    }

    /**
     * 微服务内部全局 HTTP Same-Token 零信任入站过滤器自动装配（默认关闭，通过 global-check=true 显式开启）
     */
    @Configuration(proxyBeanMethods = false)
    @org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication(type = org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass({org.springframework.web.filter.OncePerRequestFilter.class, FilterRegistrationBean.class, jakarta.servlet.DispatcherType.class})
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.same-token", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class SameTokenGlobalFilterConfiguration {

        @Bean
        @ConditionalOnMissingBean(io.github.atengk.boot.satoken.filter.SameTokenGlobalFilter.class)
        @ConditionalOnProperty(prefix = "ateng.boot.satoken.same-token", name = "global-check", havingValue = "true", matchIfMissing = false)
        public io.github.atengk.boot.satoken.filter.SameTokenGlobalFilter sameTokenGlobalFilter(SaTokenProperties properties) {
            return new io.github.atengk.boot.satoken.filter.SameTokenGlobalFilter(properties);
        }

        @Bean(name = "sameTokenGlobalFilterRegistration")
        @ConditionalOnMissingBean(name = "sameTokenGlobalFilterRegistration")
        @ConditionalOnProperty(prefix = "ateng.boot.satoken.same-token", name = "global-check", havingValue = "true", matchIfMissing = false)
        public FilterRegistrationBean<io.github.atengk.boot.satoken.filter.SameTokenGlobalFilter> sameTokenGlobalFilterRegistration(
                io.github.atengk.boot.satoken.filter.SameTokenGlobalFilter filter) {
            FilterRegistrationBean<io.github.atengk.boot.satoken.filter.SameTokenGlobalFilter> registration =
                    new FilterRegistrationBean<>(filter);
            registration.setOrder(io.github.atengk.boot.satoken.filter.SameTokenGlobalFilter.ORDER);
            registration.addUrlPatterns("/*");
            registration.setDispatcherTypes(java.util.EnumSet.of(jakarta.servlet.DispatcherType.REQUEST));
            return registration;
        }
    }

    /**
     * 微服务内部 Same-Token 客户端出站拦截与自动注入配置
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(ClientHttpRequestInterceptor.class)
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.same-token", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class SameTokenClientConfiguration {

        /**
         * 注册微服务内部 Same-Token 客户端出站请求拦截器
         *
         * @param properties Sa-Token 配置属性
         * @return SameTokenClientHttpRequestInterceptor 实例
         */
        @Bean
        @ConditionalOnMissingBean
        public SameTokenClientHttpRequestInterceptor sameTokenClientHttpRequestInterceptor(SaTokenProperties properties) {
            return new SameTokenClientHttpRequestInterceptor(properties);
        }

        /**
         * 为 Spring 受管的 RestClient.Builder 自动挂载 Same-Token 拦截器
         */
        @Bean
        @ConditionalOnMissingBean(name = "sameTokenRestClientCustomizer")
        @ConditionalOnClass(RestClientCustomizer.class)
        @ConditionalOnProperty(prefix = "ateng.boot.satoken.same-token", name = "auto-inject-client", havingValue = "true", matchIfMissing = true)
        public RestClientCustomizer sameTokenRestClientCustomizer(SameTokenClientHttpRequestInterceptor interceptor) {
            return restClientBuilder -> restClientBuilder.requestInterceptor(interceptor);
        }

        /**
         * 为 Spring 受管的 RestTemplate 自动挂载 Same-Token 拦截器
         */
        @Bean
        @ConditionalOnMissingBean(name = "sameTokenRestTemplateCustomizer")
        @ConditionalOnClass(RestTemplateCustomizer.class)
        @ConditionalOnProperty(prefix = "ateng.boot.satoken.same-token", name = "auto-inject-client", havingValue = "true", matchIfMissing = true)
        public RestTemplateCustomizer sameTokenRestTemplateCustomizer(SameTokenClientHttpRequestInterceptor interceptor) {
            return restTemplate -> {
                List<ClientHttpRequestInterceptor> interceptors = restTemplate.getInterceptors();
                if (!interceptors.contains(interceptor)) {
                    List<ClientHttpRequestInterceptor> copy = new java.util.ArrayList<>(interceptors);
                    copy.add(interceptor);
                    restTemplate.setInterceptors(copy);
                }
            };
        }
    }

    /**
     * 注册水平越权防御 (IDOR) 数据所有权校验切面
     *
     * @param applicationContext Spring 上下文容器
     * @return SaCheckDataOwnerAspect 切面实例
     */
    @Bean
    @ConditionalOnClass(org.aspectj.lang.annotation.Aspect.class)
    @ConditionalOnMissingBean(SaCheckDataOwnerAspect.class)
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.data-owner", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SaCheckDataOwnerAspect saCheckDataOwnerAspect(ApplicationContext applicationContext) {
        return new SaCheckDataOwnerAspect(applicationContext);
    }

    /**
     * OpenAPI / Knife4j 鉴权组件嵌套配置（防 Missing Class 类加载异常；与 ateng-boot-openapi 共存时自动退让）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(GlobalOpenApiCustomizer.class)
    @ConditionalOnMissingClass("io.github.atengk.boot.openapi.autoconfigure.OpenApiAutoConfiguration")
    public static class OpenApiConfiguration {

        /**
         * 注册 Sa-Token OpenAPI / Knife4j 鉴权组件定制器
         *
         * @param properties 配置属性
         * @return SaTokenOpenApiCustomizer 实例
         */
        @Bean
        @ConditionalOnMissingBean(SaTokenOpenApiCustomizer.class)
        @ConditionalOnProperty(prefix = "ateng.boot.satoken.openapi", name = "enabled", havingValue = "true", matchIfMissing = true)
        public SaTokenOpenApiCustomizer saTokenOpenApiCustomizer(SaTokenProperties properties) {
            return new SaTokenOpenApiCustomizer(properties);
        }
    }

    /**
     * Redis Pub/Sub 集群同步消息订阅嵌套配置
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({StringRedisTemplate.class, RedisMessageListenerContainer.class})
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.cluster-sync", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class ClusterSyncRedisConfiguration {

        /**
         * 注册 Sa-Token 集群广播 Redis Pub/Sub 订阅适配器
         *
         * @param listener 集群同步监听器
         * @return SaTokenClusterRedisMessageSubscriber 实例
         */
        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnProperty(prefix = "ateng.boot.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
        public SaTokenClusterRedisMessageSubscriber saTokenClusterRedisMessageSubscriber(SaTokenClusterSyncListener listener) {
            return new SaTokenClusterRedisMessageSubscriber(listener);
        }

        /**
         * 注册 Sa-Token 集群消息订阅监听容器
         *
         * @param connectionFactory    Redis 连接工厂
         * @param subscriber           集群广播订阅适配器
         * @param properties           配置属性
         * @param taskExecutorProvider Core 受管异步任务线程池可选提供者
         * @return RedisMessageListenerContainer 实例
         */
        @Bean
        @ConditionalOnBean(RedisConnectionFactory.class)
        @ConditionalOnMissingBean(name = "saTokenClusterRedisMessageListenerContainer")
        @ConditionalOnProperty(prefix = "ateng.boot.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
        public RedisMessageListenerContainer saTokenClusterRedisMessageListenerContainer(
                RedisConnectionFactory connectionFactory,
                SaTokenClusterRedisMessageSubscriber subscriber,
                SaTokenProperties properties,
                ObjectProvider<org.springframework.core.task.TaskExecutor> taskExecutorProvider) {
            RedisMessageListenerContainer container = new RedisMessageListenerContainer() {
                @Override
                public void start() {
                    try {
                        super.start();
                    } catch (Throwable ex) {
                        log.warn("Sa-Token 集群消息订阅监听容器启动失败，Redis 不可用或连接被拒绝，已静默安全降级: {}", ex.getMessage());
                    }
                }
            };
            container.setConnectionFactory(connectionFactory);
            org.springframework.core.task.TaskExecutor taskExecutor = taskExecutorProvider.getIfAvailable();
            if (taskExecutor != null) {
                container.setTaskExecutor(taskExecutor);
            }
            String channel = properties.getClusterSync().getChannel();
            container.addMessageListener(subscriber, new ChannelTopic(channel));
            log.info("Sa-Token 检测到 Redis 连接工厂，已激活分布式集群即时同步 Pub/Sub 订阅: channel={}", channel);
            return container;
        }
    }

    /**
     * Sa-Token 协议路径异常豁免 WebMVC 解析器协同配置（独立于拦截器开关，确保协议专属 {@code @RestControllerAdvice} 顺位接管）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            WebMvcConfigurer.class,
            org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver.class
    })
    static class SaTokenExceptionHandlerWebMvcConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "saTokenExceptionHandlerWebMvcConfigurer")
        public WebMvcConfigurer saTokenExceptionHandlerWebMvcConfigurer(
                ObjectProvider<SaTokenExceptionHandler> exceptionHandlerProvider) {
            return new WebMvcConfigurer() {
                @Override
                public void extendHandlerExceptionResolvers(
                        List<org.springframework.web.servlet.HandlerExceptionResolver> resolvers) {
                    SaTokenExceptionHandler handler = exceptionHandlerProvider != null
                            ? exceptionHandlerProvider.getIfAvailable()
                            : null;
                    SaTokenExcludedExceptionResolver.registerAfterPrimaryResolver(resolvers, handler);
                }
            };
        }
    }
}
