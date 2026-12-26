package io.github.atengk.boot.satoken.autoconfigure;

import cn.dev33.satoken.annotation.SaCheckOr;
import cn.dev33.satoken.aop.SaAroundAnnotationPointcutAdvisor;
import cn.dev33.satoken.config.SaCookieConfig;
import cn.dev33.satoken.config.SaTokenConfig;
import cn.dev33.satoken.dao.SaTokenDao;
import cn.dev33.satoken.exception.StopMatchException;
import cn.dev33.satoken.filter.SaTokenCorsFilterForJakartaServlet;
import cn.dev33.satoken.fun.strategy.SaFirewallCheckFailHandleFunction;
import cn.dev33.satoken.router.SaHttpMethod;
import cn.dev33.satoken.stp.StpInterface;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.stp.parameter.enums.SaLogoutMode;
import cn.dev33.satoken.stp.parameter.enums.SaLogoutRange;
import cn.dev33.satoken.stp.parameter.enums.SaReplacedLoginExitMode;
import cn.dev33.satoken.stp.parameter.enums.SaReplacedRange;
import cn.dev33.satoken.strategy.SaAnnotationStrategy;
import cn.dev33.satoken.strategy.SaFirewallStrategy;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForBlackPath;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForHost;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForHttpMethod;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForPathBannedCharacter;
import cn.dev33.satoken.strategy.hooks.SaFirewallCheckHookForWhitePath;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.core.spi.CurrentTenantProvider;
import io.github.atengk.boot.core.spi.CurrentUserProvider;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.redis.cache.twolevel.TwoLevelCacheManager;
import io.github.atengk.boot.satoken.aspect.SaCheckDataOwnerAspect;
import io.github.atengk.boot.satoken.aspect.SaCheckSameTokenAspect;
import io.github.atengk.boot.satoken.cache.CachedStpInterface;
import io.github.atengk.boot.satoken.cache.DefaultUserRolePermissionLoader;
import io.github.atengk.boot.satoken.cache.PermissionCacheService;
import io.github.atengk.boot.satoken.cache.UserRolePermissionLoader;
import io.github.atengk.boot.satoken.cluster.broadcaster.SaTokenClusterBroadcaster;
import io.github.atengk.boot.satoken.cluster.listener.SaTokenClusterRedisMessageSubscriber;
import io.github.atengk.boot.satoken.cluster.listener.SaTokenClusterSyncListener;
import io.github.atengk.boot.satoken.config.SaTokenWebMvcConfigurer;
import io.github.atengk.boot.satoken.context.SaTokenAsyncContextSnapshotProvider;
import io.github.atengk.boot.satoken.dao.SaTokenRedisDao;
import io.github.atengk.boot.satoken.defense.LoginFailureLockService;
import io.github.atengk.boot.satoken.event.SaTokenEventPublisher;
import io.github.atengk.boot.satoken.handler.SaTokenExcludedExceptionResolver;
import io.github.atengk.boot.satoken.handler.SaTokenExceptionHandler;
import io.github.atengk.boot.satoken.interceptor.AtengSaTokenInterceptor;
import io.github.atengk.boot.satoken.interceptor.SameTokenClientHttpRequestInterceptor;
import io.github.atengk.boot.satoken.metrics.SaTokenMetricsRecorder;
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
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.aopalliance.intercept.MethodInterceptor;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springframework.aop.ClassFilter;
import org.springframework.aop.MethodMatcher;
import org.springframework.aop.Pointcut;
import org.springframework.aop.framework.AopInfrastructureBean;
import org.springframework.aop.framework.AopProxyUtils;
import org.springframework.aop.support.AopUtils;
import org.springframework.aop.support.StaticMethodMatcher;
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
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.boot.web.client.RestTemplateCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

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
        "io.github.atengk.boot.satoken.autoconfigure.SaTokenMetricsConfiguration",
        "cn.dev33.satoken.spring.SaBeanRegister",
        "cn.dev33.satoken.spring.SaBeanInject",
        "cn.dev33.satoken.spring.SaTokenContextRegister"
})
@ConditionalOnClass(StpUtil.class)
@EnableConfigurationProperties(SaTokenProperties.class)
@ConditionalOnProperty(prefix = "ateng.boot.satoken", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AtengSaTokenAutoConfiguration implements SmartInitializingSingleton {

    /**
     * Sa-Token AOP 注解鉴权 Advisor 固定优先级（严格介于 @CheckSameToken(+120) 与 @CheckDataOwner(+180) 之间）
     */
    public static final int SA_ANNOTATION_ADVISOR_ORDER = Ordered.HIGHEST_PRECEDENCE + 160;

    private final SaTokenProperties properties;
    private final Environment environment;
    private final ObjectProvider<SaTokenConfig> saTokenConfigProvider;
    private final ObjectProvider<SaTokenMetricsRecorder> metricsRecorderProvider;

    private final SaTokenStaticFacadesLifecycle staticFacadesLifecycle = new SaTokenStaticFacadesLifecycle();

    @Autowired
    public AtengSaTokenAutoConfiguration(
            SaTokenProperties properties,
            Environment environment,
            ObjectProvider<SaTokenConfig> saTokenConfigProvider,
            ObjectProvider<SaTokenMetricsRecorder> metricsRecorderProvider) {
        this.properties = properties;
        this.environment = environment;
        this.saTokenConfigProvider = saTokenConfigProvider;
        this.metricsRecorderProvider = metricsRecorderProvider;
    }

    public AtengSaTokenAutoConfiguration(
            SaTokenProperties properties,
            Environment environment,
            ObjectProvider<SaTokenConfig> saTokenConfigProvider) {
        this(properties, environment, saTokenConfigProvider, null);
    }

    public AtengSaTokenAutoConfiguration(SaTokenProperties properties, Environment environment) {
        this(properties, environment, null, null);
    }

    public AtengSaTokenAutoConfiguration(SaTokenProperties properties) {
        this(properties, null, null, null);
    }

    /**
     * 暴露受管静态门面生命周期守护器 Bean，确保容器销毁时对称清理所有 Sa-Token 进程级静态注册表
     */
    @Bean
    @ConditionalOnMissingBean
    public SaTokenStaticFacadesLifecycle saTokenStaticFacadesLifecycle() {
        return staticFacadesLifecycle;
    }

    /**
     * 在 SaBeanRegister 绑定 sa-token.* 之后、SaBeanInject 注入 SaManager 之前原地桥接全局主 SaTokenConfig Bean
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(AopInfrastructureBean.class)
    static class AopSafeSaTokenConfigBeanPostProcessorConfiguration {

        @Bean
        @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
        @ConditionalOnMissingBean(name = "saTokenConfigBeanPostProcessor")
        public static AopSafeSaTokenConfigBeanPostProcessor saTokenConfigBeanPostProcessor(
                Environment environment,
                ConfigurableListableBeanFactory beanFactory) {
            return new AopSafeSaTokenConfigBeanPostProcessor(environment, beanFactory);
        }
    }

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    @ConditionalOnMissingClass("org.springframework.aop.framework.AopInfrastructureBean")
    @ConditionalOnMissingBean(name = "saTokenConfigBeanPostProcessor")
    public static SaTokenConfigBeanPostProcessor saTokenConfigBeanPostProcessor(
            Environment environment,
            ConfigurableListableBeanFactory beanFactory) {
        return new SaTokenConfigBeanPostProcessor(environment, beanFactory);
    }

    /**
     * 加固 Sa-Token 原生 AOP 注解 Advisor：固定排序（+160）、支持 Spring 组合元注解切点匹配并适配 JDK 动态代理目标实现方法
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({SaAroundAnnotationPointcutAdvisor.class, AopInfrastructureBean.class})
    public static class SaAroundAnnotationAdvisorHardeningConfiguration {

        @Bean
        @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
        @ConditionalOnMissingBean(name = "saAroundAnnotationAdvisorHardeningPostProcessor")
        public static SaAroundAnnotationAdvisorHardeningPostProcessor saAroundAnnotationAdvisorHardeningPostProcessor() {
            return new SaAroundAnnotationAdvisorHardeningPostProcessor();
        }
    }

    /**
     * 优先于自动代理创建器注册的 Sa-Token 注解 Advisor 加固后置处理器
     * <p>
     * 显式暴露具体返回类型以使 Spring 在实例化前即识别 {@link PriorityOrdered} 与 {@link AopInfrastructureBean}，
     * 确保在 {@code AnnotationAwareAspectJAutoProxyCreator} 拉取 {@code SaAroundAnnotationPointcutAdvisor} 前已注册生效。
     * </p>
     */
    public static final class SaAroundAnnotationAdvisorHardeningPostProcessor
            implements BeanPostProcessor, PriorityOrdered, AopInfrastructureBean {

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            if (bean instanceof SaAroundAnnotationPointcutAdvisor advisor) {
                advisor.setOrder(SA_ANNOTATION_ADVISOR_ORDER);
                Pointcut originalPointcut = advisor.getPointcut();
                if (!(originalPointcut instanceof MetaAnnotationAwareSaPointcut)) {
                    advisor.setPointcut(new MetaAnnotationAwareSaPointcut(originalPointcut));
                }
                advisor.setAdvice((MethodInterceptor) invocation -> {
                    try {
                        Method method = invocation.getMethod();
                        Object target = invocation.getThis();
                        Class<?> targetClass = target != null ? AopProxyUtils.ultimateTargetClass(target) : null;
                        Method specificMethod = targetClass != null
                                ? AopUtils.getMostSpecificMethod(method, targetClass)
                                : method;
                        SaAnnotationStrategy.instance.checkMethodAnnotation.accept(specificMethod);
                    } catch (StopMatchException ignored) {
                    }
                    return invocation.proceed();
                });
                log.debug("已加固 SaAroundAnnotationPointcutAdvisor：order={}, 已开启组合元注解与 JDK 代理实现方法感知",
                        SA_ANNOTATION_ADVISOR_ORDER);
            }
            return bean;
        }
    }

    /**
     * 支持 Spring 组合元注解（如 {@code @AdminOnly} 元标注 {@code @SaCheckRole}）的 Sa-Token AOP 切点包装器
     */
    private static final class MetaAnnotationAwareSaPointcut implements Pointcut {

        private final Pointcut delegate;
        private final MethodMatcher methodMatcher;

        private MetaAnnotationAwareSaPointcut(Pointcut delegate) {
            this.delegate = delegate;
            this.methodMatcher = new StaticMethodMatcher() {
                @Override
                public boolean matches(Method method, Class<?> targetClass) {
                    if (Object.class.equals(method.getDeclaringClass())) {
                        return false;
                    }
                    if (delegate != null
                            && delegate.getClassFilter().matches(targetClass)
                            && delegate.getMethodMatcher().matches(method, targetClass)) {
                        return true;
                    }
                    Method specificMethod = targetClass != null
                            ? AopUtils.getMostSpecificMethod(method, targetClass)
                            : method;
                    if (hasAnySaCheckMetaAnnotation(specificMethod) || hasAnySaCheckMetaAnnotation(targetClass)) {
                        return true;
                    }
                    return specificMethod != method && hasAnySaCheckMetaAnnotation(method);
                }
            };
        }

        @Override
        public ClassFilter getClassFilter() {
            return ClassFilter.TRUE;
        }

        @Override
        public MethodMatcher getMethodMatcher() {
            return methodMatcher;
        }

        @SuppressWarnings("unchecked")
        private static boolean hasAnySaCheckMetaAnnotation(java.lang.reflect.AnnotatedElement element) {
            if (element == null) {
                return false;
            }
            if (AnnotatedElementUtils.findMergedAnnotation(element, SaCheckOr.class) != null) {
                return true;
            }
            for (Class<?> annClass : SaAnnotationStrategy.instance.annotationHandlerMap.keySet()) {
                if (annClass != null && Annotation.class.isAssignableFrom(annClass)
                        && AnnotatedElementUtils.findMergedAnnotation(element, (Class<? extends Annotation>) annClass) != null) {
                    return true;
                }
            }
            return false;
        }
    }

    public static class SaTokenConfigBeanPostProcessor implements BeanPostProcessor, Ordered {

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
            if (bean instanceof SaTokenConfig config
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

    public static final class AopSafeSaTokenConfigBeanPostProcessor
            extends SaTokenConfigBeanPostProcessor
            implements AopInfrastructureBean {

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
        String[] names = beanFactory.getBeanNamesForType(SaTokenConfig.class, false, false);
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
     * 初始化全局安全防火墙、静态门面配置与核心上下文 SPI 挂载
     */
    @PostConstruct
    public void initFirewallStrategy() {
        // 1. 自动桥接 TokenProperties（含 CookieProperties）强类型配置至 SaManager.getConfig()
        applyTokenProperties(properties.getToken());

        // 2. 同步静态指标记录器桥接
        staticFacadesLifecycle.registerMetricsRecorder(resolveMetricsRecorder());

        // 3. 同步配置的主账号体系类型、超级管理员集合与在线会话上限至 LoginHelper 门面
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

        // 4. 启用 Spring 组合元注解解析与 @Anonymous / @SaIgnore 双向协同策略，按需注册多账号自动路由处理器
        SaTokenAnnotationAutoRouteRegistrar.registerAnnotationStrategyEnhancements();
        if (properties.getInterceptor() != null && properties.getInterceptor().isAutoRouteAnnotationType()) {
            SaTokenAnnotationAutoRouteRegistrar.register();
        } else {
            SaTokenAnnotationAutoRouteRegistrar.restoreDefaultsIfManaged();
        }

        // 5. 自动挂载 Sa-Token 当前操作人、当前租户 SPI 与受管线程池异步上下文扩展提供者
        staticFacadesLifecycle.registerContextProviders(
                new SaTokenCurrentUserProvider(properties),
                new SaTokenCurrentTenantProvider(properties));
        staticFacadesLifecycle.registerAsyncSnapshotProvider(new SaTokenAsyncContextSnapshotProvider());

        // 6. 配置安全防火墙策略与脱敏响应输出
        configureFirewallStrategy();
    }

    private void configureFirewallStrategy() {
        SaTokenProperties.FirewallProperties fw = properties.getFirewall();
        if (fw != null && !fw.isEnabled()) {
            return;
        }
        SaTokenStaticFacadesLifecycle.FirewallStateSnapshot snapshot =
                SaTokenStaticFacadesLifecycle.FirewallStateSnapshot.capture();

        boolean allowTraceAndConnect = fw != null && fw.isAllowTraceAndConnect();
        if (!allowTraceAndConnect) {
            List<String> hardenedMethods = new ArrayList<>();
            for (String m : SaFirewallCheckHookForHttpMethod.instance.allowMethods) {
                if (!SaHttpMethod.TRACE.name().equalsIgnoreCase(m)
                        && !SaHttpMethod.CONNECT.name().equalsIgnoreCase(m)) {
                    hardenedMethods.add(m);
                }
            }
            // 原子引用替换，杜绝并发请求中 clear()+addAll() 瞬态空集合误杀合法流量
            SaFirewallCheckHookForHttpMethod.instance.allowMethods = hardenedMethods;
        }

        if (fw != null) {
            List<String> allowedHosts = cleanNonBlankList(fw.getAllowedHosts());
            if (!allowedHosts.isEmpty()) {
                SaFirewallCheckHookForHost.instance.allowHosts = allowedHosts;
                SaFirewallCheckHookForHost.instance.isCheckHost = true;
            }
            List<String> whitePaths = cleanNonBlankList(fw.getWhitePaths());
            if (!whitePaths.isEmpty()) {
                SaFirewallCheckHookForWhitePath.instance.whitePaths = whitePaths;
            }
            List<String> blackPaths = cleanNonBlankList(fw.getBlackPaths());
            if (!blackPaths.isEmpty()) {
                SaFirewallCheckHookForBlackPath.instance.blackPaths = blackPaths;
            }
            if (fw.isBannedPercentage()) {
                SaFirewallCheckHookForPathBannedCharacter.instance.bannedPercentage = true;
            }
        }

        final boolean includeDetail = fw != null && fw.isIncludeDetail();
        SaFirewallCheckFailHandleFunction managedHandle = (e, req, res, extArg) -> {
            SaTokenMetricsRecorder.Holder.get().recordRejection("firewall");
            log.warn("Sa-Token 安全防火墙拦截异常: message={}", e.getMessage());
            String responseMsg = includeDetail
                    ? "非法请求拦截: " + e.getMessage()
                    : "非法请求，已被安全防火墙拦截";
            res.setHeader("Content-Type", "application/json;charset=UTF-8");
            res.setStatus(200);
            Result<Void> failResult = Result.fail(CommonResultCode.BAD_REQUEST.getCode(), responseMsg);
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
        SaFirewallStrategy.instance.checkFailHandle = managedHandle;
        staticFacadesLifecycle.recordFirewallSnapshot(snapshot, managedHandle);
    }

    private static List<String> cleanNonBlankList(List<String> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        List<String> cleaned = new ArrayList<>(source.size());
        for (String item : source) {
            if (item != null && !item.isBlank()) {
                cleaned.add(item.trim());
            }
        }
        return cleaned;
    }

    private SaTokenMetricsRecorder resolveMetricsRecorder() {
        if (metricsRecorderProvider == null) {
            return SaTokenMetricsRecorder.NOOP;
        }
        SaTokenMetricsRecorder recorder = metricsRecorderProvider.getIfAvailable();
        return recorder != null ? recorder : SaTokenMetricsRecorder.NOOP;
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
        staticFacadesLifecycle.registerMetricsRecorder(resolveMetricsRecorder());
        staticFacadesLifecycle.deduplicateManagedEventListener();
    }

    /**
     * 将强类型 TokenProperties 配置桥接写入底层 SaManager.getConfig()
     */
    private void applyTokenProperties(SaTokenProperties.TokenProperties tokenProps) {
        if (tokenProps == null) {
            return;
        }
        SaTokenConfig config = cn.dev33.satoken.SaManager.getConfig();
        if (config == null) {
            config = new SaTokenConfig();
            cn.dev33.satoken.SaManager.setConfig(config);
        }
        SaTokenConfig beanConfig = resolveGlobalSaTokenConfigBean();
        boolean boundSaTokenBean = beanConfig != null && beanConfig == config;
        applyTokenProperties(config, tokenProps, environment, boundSaTokenBean);
    }

    private SaTokenConfig resolveGlobalSaTokenConfigBean() {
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
     * 将强类型 TokenProperties 与 CookieProperties 全量双向桥接写入目标 SaTokenConfig 实例
     * <p>
     * 字段级优先级：显式配置的 {@code ateng.boot.satoken.token.*} > 显式配置的 {@code sa-token.*}（保留并反向回写至
     * {@link SaTokenProperties.TokenProperties}） > {@code TokenProperties} 默认生产安全基线。
     * </p>
     */
    private static void applyTokenProperties(
            SaTokenConfig config,
            SaTokenProperties.TokenProperties tokenProps,
            Environment environment,
            boolean boundSaTokenBean) {
        if (config == null || tokenProps == null) {
            return;
        }
        // 1. tokenName（缺省沿用 Sa-Token 原生 satoken）
        bridgeField(environment, boundSaTokenBean, String.class, "sa-token.token-name",
                new String[]{"ateng.boot.satoken.token.token-name"},
                () -> nonBlankOrNull(tokenProps.getTokenName()),
                config::setTokenName,
                () -> nonBlankOrNull(config.getTokenName()),
                tokenProps::setTokenName);

        // 2. tokenPrefix
        bridgeField(environment, boundSaTokenBean, String.class, "sa-token.token-prefix",
                new String[]{"ateng.boot.satoken.token.token-prefix"},
                () -> nonBlankOrNull(tokenProps.getTokenPrefix()),
                config::setTokenPrefix,
                () -> nonBlankOrNull(config.getTokenPrefix()),
                tokenProps::setTokenPrefix);

        // 3. timeout
        bridgeField(environment, boundSaTokenBean, Long.class, "sa-token.timeout",
                new String[]{"ateng.boot.satoken.token.timeout"},
                () -> tokenProps.getTimeout() != null ? tokenProps.getTimeout().toSeconds() : null,
                config::setTimeout,
                config::getTimeout,
                seconds -> tokenProps.setTimeout(Duration.ofSeconds(seconds)));

        // 4. activeTimeout：<= 0 统一规范化为 Sa-Token 原生关闭值 -1L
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

        // 5. dynamicActiveTimeout & autoRenew
        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.dynamic-active-timeout",
                new String[]{"ateng.boot.satoken.token.dynamic-active-timeout"},
                tokenProps::isDynamicActiveTimeout,
                config::setDynamicActiveTimeout,
                config::getDynamicActiveTimeout,
                tokenProps::setDynamicActiveTimeout);

        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.auto-renew",
                new String[]{"ateng.boot.satoken.token.auto-renew"},
                tokenProps::isAutoRenew,
                config::setAutoRenew,
                config::getAutoRenew,
                tokenProps::setAutoRenew);

        // 6. isConcurrent & isShare（兼容宽松别名）
        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.is-concurrent",
                new String[]{"ateng.boot.satoken.token.is-concurrent", "ateng.boot.satoken.token.concurrent"},
                tokenProps::isConcurrent,
                config::setIsConcurrent,
                config::getIsConcurrent,
                tokenProps::setIsConcurrent);

        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.is-share",
                new String[]{"ateng.boot.satoken.token.is-share", "ateng.boot.satoken.token.share"},
                tokenProps::isShare,
                config::setIsShare,
                config::getIsShare,
                tokenProps::setIsShare);

        // 7. 并发与下线治理枚举（replacedRange / replacedLoginExitMode / overflowLogoutMode / logoutRange）
        bridgeEnumField(environment, boundSaTokenBean, SaReplacedRange.class, "sa-token.replaced-range",
                new String[]{"ateng.boot.satoken.token.replaced-range"},
                tokenProps::getReplacedRange,
                config::setReplacedRange,
                config::getReplacedRange,
                tokenProps::setReplacedRange);

        bridgeEnumField(environment, boundSaTokenBean, SaReplacedLoginExitMode.class, "sa-token.replaced-login-exit-mode",
                new String[]{"ateng.boot.satoken.token.replaced-login-exit-mode"},
                tokenProps::getReplacedLoginExitMode,
                config::setReplacedLoginExitMode,
                config::getReplacedLoginExitMode,
                tokenProps::setReplacedLoginExitMode);

        bridgeEnumField(environment, boundSaTokenBean, SaLogoutMode.class, "sa-token.overflow-logout-mode",
                new String[]{"ateng.boot.satoken.token.overflow-logout-mode"},
                tokenProps::getOverflowLogoutMode,
                config::setOverflowLogoutMode,
                config::getOverflowLogoutMode,
                tokenProps::setOverflowLogoutMode);

        bridgeEnumField(environment, boundSaTokenBean, SaLogoutRange.class, "sa-token.logout-range",
                new String[]{"ateng.boot.satoken.token.logout-range"},
                tokenProps::getLogoutRange,
                config::setLogoutRange,
                config::getLogoutRange,
                tokenProps::setLogoutRange);

        // 8. maxLoginCount & tokenStyle
        bridgeField(environment, boundSaTokenBean, Integer.class, "sa-token.max-login-count",
                new String[]{"ateng.boot.satoken.token.max-login-count"},
                tokenProps::getMaxLoginCount,
                config::setMaxLoginCount,
                config::getMaxLoginCount,
                tokenProps::setMaxLoginCount);

        bridgeField(environment, boundSaTokenBean, String.class, "sa-token.token-style",
                new String[]{"ateng.boot.satoken.token.token-style"},
                () -> nonBlankOrNull(tokenProps.getTokenStyle()),
                config::setTokenStyle,
                () -> nonBlankOrNull(config.getTokenStyle()),
                tokenProps::setTokenStyle);

        // 9. 读取来源与安全开关（生产默认 isReadBody=false 防 URL Query 泄露与覆写 Header）
        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.is-read-body",
                new String[]{"ateng.boot.satoken.token.is-read-body", "ateng.boot.satoken.token.read-body"},
                tokenProps::isReadBody,
                config::setIsReadBody,
                config::getIsReadBody,
                tokenProps::setIsReadBody);

        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.is-read-header",
                new String[]{"ateng.boot.satoken.token.is-read-header", "ateng.boot.satoken.token.read-header"},
                tokenProps::isReadHeader,
                config::setIsReadHeader,
                config::getIsReadHeader,
                tokenProps::setIsReadHeader);

        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.is-read-cookie",
                new String[]{"ateng.boot.satoken.token.is-read-cookie", "ateng.boot.satoken.token.read-cookie"},
                tokenProps::isReadCookie,
                config::setIsReadCookie,
                config::getIsReadCookie,
                tokenProps::setIsReadCookie);

        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.is-write-header",
                new String[]{"ateng.boot.satoken.token.is-write-header", "ateng.boot.satoken.token.write-header"},
                tokenProps::isWriteHeader,
                config::setIsWriteHeader,
                config::getIsWriteHeader,
                tokenProps::setIsWriteHeader);

        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.is-lasting-cookie",
                new String[]{"ateng.boot.satoken.token.is-lasting-cookie", "ateng.boot.satoken.token.lasting-cookie"},
                tokenProps::isLastingCookie,
                config::setIsLastingCookie,
                config::getIsLastingCookie,
                tokenProps::setIsLastingCookie);

        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.allow-login-id-colon",
                new String[]{"ateng.boot.satoken.token.allow-login-id-colon"},
                tokenProps::isAllowLoginIdColon,
                config::setAllowLoginIdColon,
                config::getAllowLoginIdColon,
                tokenProps::setAllowLoginIdColon);

        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.is-print",
                new String[]{"ateng.boot.satoken.token.is-print", "ateng.boot.satoken.token.print"},
                tokenProps::getIsPrint,
                config::setIsPrint,
                config::getIsPrint,
                tokenProps::setIsPrint);

        bridgeField(environment, boundSaTokenBean, Long.class, "sa-token.same-token-timeout",
                new String[]{"ateng.boot.satoken.token.same-token-timeout"},
                () -> tokenProps.getSameTokenTimeout() != null ? tokenProps.getSameTokenTimeout().toSeconds() : null,
                config::setSameTokenTimeout,
                config::getSameTokenTimeout,
                seconds -> tokenProps.setSameTokenTimeout(Duration.ofSeconds(seconds)));

        // 10. Cookie 安全基线（默认 HttpOnly=true, SameSite=Lax，显式 sa-token.cookie.* 优先于默认值）
        applyCookieProperties(config, tokenProps.getCookie(), environment, boundSaTokenBean);

        log.debug("Sa-Token 强类型配置已双向桥接至 SaTokenConfig: tokenName={}, timeout={}s, activeTimeout={}s, isReadBody={}, cookieHttpOnly={}, cookieSameSite={}",
                config.getTokenName(), config.getTimeout(), config.getActiveTimeout(),
                config.getIsReadBody(),
                config.getCookie() != null ? config.getCookie().getHttpOnly() : null,
                config.getCookie() != null ? config.getCookie().getSameSite() : null);
    }

    private static void applyCookieProperties(
            SaTokenConfig config,
            SaTokenProperties.CookieProperties cookieProps,
            Environment environment,
            boolean boundSaTokenBean) {
        if (cookieProps == null) {
            return;
        }
        SaCookieConfig cookieConfig = config.getCookie();
        if (cookieConfig == null) {
            cookieConfig = new SaCookieConfig();
            config.setCookie(cookieConfig);
        }
        final SaCookieConfig target = cookieConfig;

        bridgeField(environment, boundSaTokenBean, String.class, "sa-token.cookie.domain",
                new String[]{"ateng.boot.satoken.token.cookie.domain"},
                () -> nonBlankOrNull(cookieProps.getDomain()),
                target::setDomain,
                () -> nonBlankOrNull(target.getDomain()),
                cookieProps::setDomain);

        bridgeField(environment, boundSaTokenBean, String.class, "sa-token.cookie.path",
                new String[]{"ateng.boot.satoken.token.cookie.path"},
                () -> nonBlankOrNull(cookieProps.getPath()),
                target::setPath,
                () -> nonBlankOrNull(target.getPath()),
                cookieProps::setPath);

        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.cookie.secure",
                new String[]{"ateng.boot.satoken.token.cookie.secure"},
                cookieProps::isSecure,
                target::setSecure,
                target::getSecure,
                cookieProps::setSecure);

        bridgeField(environment, boundSaTokenBean, Boolean.class, "sa-token.cookie.http-only",
                new String[]{"ateng.boot.satoken.token.cookie.http-only"},
                cookieProps::isHttpOnly,
                target::setHttpOnly,
                target::getHttpOnly,
                cookieProps::setHttpOnly);

        bridgeField(environment, boundSaTokenBean, String.class, "sa-token.cookie.same-site",
                new String[]{"ateng.boot.satoken.token.cookie.same-site"},
                () -> normalizeSameSite(cookieProps.getSameSite()),
                target::setSameSite,
                () -> nonBlankOrNull(target.getSameSite()),
                cookieProps::setSameSite);

        if (cookieProps.getExtraAttrs() != null && !cookieProps.getExtraAttrs().isEmpty()) {
            Map<String, String> merged = target.getExtraAttrs() != null
                    ? new LinkedHashMap<>(target.getExtraAttrs())
                    : new LinkedHashMap<>();
            merged.putAll(cookieProps.getExtraAttrs());
            target.setExtraAttrs(merged);
        }
    }

    private static String normalizeSameSite(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if ("strict".equalsIgnoreCase(trimmed)) {
            return "Strict";
        }
        if ("lax".equalsIgnoreCase(trimmed)) {
            return "Lax";
        }
        if ("none".equalsIgnoreCase(trimmed)) {
            return "None";
        }
        return trimmed;
    }

    private static String nonBlankOrNull(String value) {
        return (value != null && !value.isBlank()) ? value.trim() : null;
    }

    private static <E extends Enum<E>> void bridgeEnumField(
            Environment environment,
            boolean boundSaTokenBean,
            Class<E> enumType,
            String saTokenKey,
            String[] atengKeys,
            Supplier<String> atengGetter,
            Consumer<E> saSetter,
            Supplier<E> saBeanGetter,
            Consumer<String> atengSetter) {
        if (resolveConfigSource(environment, saTokenKey, atengKeys) == ConfigSource.EXPLICIT_SA_TOKEN) {
            E val = boundSaTokenBean ? saBeanGetter.get() : bindExplicitValue(environment, saTokenKey, enumType);
            if (val != null) {
                saSetter.accept(val);
                atengSetter.accept(val.name());
            }
            return;
        }
        String atengVal = nonBlankOrNull(atengGetter.get());
        if (atengVal != null) {
            E parsed = parseEnum(enumType, atengVal);
            if (parsed != null) {
                saSetter.accept(parsed);
            }
        } else {
            E fallback = saBeanGetter.get();
            if (fallback != null) {
                atengSetter.accept(fallback.name());
            }
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> enumType, String raw) {
        String normalized = raw.trim().replace('-', '_').toUpperCase(Locale.ROOT);
        for (E constant : enumType.getEnumConstants()) {
            if (constant.name().equalsIgnoreCase(normalized)) {
                return constant;
            }
        }
        return null;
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
     */
    @Bean
    @ConditionalOnClass(name = "org.springframework.web.bind.annotation.RestControllerAdvice")
    @ConditionalOnMissingBean
    public SaTokenExceptionHandler saTokenExceptionHandler(
            ObjectProvider<SaTokenExceptionExclusionMatcher> exclusionMatchersProvider,
            ObjectProvider<SaTokenMetricsRecorder> metricsRecorderProvider) {
        List<SaTokenExceptionExclusionMatcher> matchers = exclusionMatchersProvider != null
                ? exclusionMatchersProvider.orderedStream().toList()
                : List.of();
        SaTokenMetricsRecorder recorder = metricsRecorderProvider != null
                ? metricsRecorderProvider.getIfAvailable(() -> SaTokenMetricsRecorder.NOOP)
                : SaTokenMetricsRecorder.NOOP;
        return new SaTokenExceptionHandler(properties, matchers, environment, recorder);
    }

    /**
     * 禁用 Sa-Token 官方默认的 CORS Filter，防止与 ateng-boot-web (ADR-0015) 动态跨域过滤器产生多重冲突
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
     * 注册 Sa-Token 分布式集群广播器门面（支持 apply-key-prefix 频道隔离与低基数指标上报）
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.cluster-sync", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SaTokenClusterBroadcaster saTokenClusterBroadcaster(
            Environment environment,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectProvider<SaTokenMetricsRecorder> metricsRecorderProvider) {
        SaTokenMetricsRecorder recorder = metricsRecorderProvider != null
                ? metricsRecorderProvider.getIfAvailable(() -> SaTokenMetricsRecorder.NOOP)
                : SaTokenMetricsRecorder.NOOP;
        if (!isRedisEnabled(environment)) {
            return new SaTokenClusterBroadcaster(IdUtil.fastSimpleUUID(), null, properties, environment, recorder);
        }
        return new SaTokenClusterBroadcaster(IdUtil.fastSimpleUUID(), redisTemplateProvider, properties, environment, recorder);
    }

    /**
     * 注册 Sa-Token 分布式集群同步监听器（监听 Spring 原生安全事件与前置钩子）
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.cluster-sync", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SaTokenClusterSyncListener saTokenClusterSyncListener(
            SaTokenClusterBroadcaster broadcaster,
            PermissionCacheService cacheService,
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<SaTokenMetricsRecorder> metricsRecorderProvider) {
        SaTokenMetricsRecorder recorder = metricsRecorderProvider != null
                ? metricsRecorderProvider.getIfAvailable(() -> SaTokenMetricsRecorder.NOOP)
                : SaTokenMetricsRecorder.NOOP;
        return new SaTokenClusterSyncListener(broadcaster, cacheService, eventPublisher, recorder);
    }

    /**
     * 注册登录防暴力破解策略门面服务
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.login-defense", name = "enabled", havingValue = "true", matchIfMissing = false)
    public LoginFailureLockService loginFailureLockService(
            Environment environment,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectProvider<SaTokenMetricsRecorder> metricsRecorderProvider) {
        SaTokenMetricsRecorder recorder = metricsRecorderProvider != null
                ? metricsRecorderProvider.getIfAvailable(() -> SaTokenMetricsRecorder.NOOP)
                : SaTokenMetricsRecorder.NOOP;
        if (!isRedisEnabled(environment)) {
            return new LoginFailureLockService(null, properties, recorder);
        }
        return new LoginFailureLockService(redisTemplateProvider, properties, recorder);
    }

    /**
     * 注册通用带试错上限的挑战令牌原语门面（读取 challenge-token 配置与指标记录器）
     */
    @Bean
    @ConditionalOnMissingBean
    public ChallengeTokenHelper challengeTokenHelper(
            Environment environment,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectProvider<SaTokenMetricsRecorder> metricsRecorderProvider) {
        SaTokenMetricsRecorder recorder = metricsRecorderProvider != null
                ? metricsRecorderProvider.getIfAvailable(() -> SaTokenMetricsRecorder.NOOP)
                : SaTokenMetricsRecorder.NOOP;
        if (!isRedisEnabled(environment)) {
            return new ChallengeTokenHelper(null, properties, recorder);
        }
        return new ChallengeTokenHelper(redisTemplateProvider, properties, recorder);
    }

    /**
     * 注册默认业务角色与权限加载器（从当前会话载荷读取）
     */
    @Bean
    @ConditionalOnMissingBean
    public UserRolePermissionLoader defaultUserRolePermissionLoader() {
        return new DefaultUserRolePermissionLoader();
    }

    /**
     * 注册带两级高并发缓存防穿透/防击穿/防雪崩的 StpInterface 数据源
     */
    @Bean
    @ConditionalOnMissingBean(StpInterface.class)
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.permission-cache", name = "enabled", havingValue = "true", matchIfMissing = true)
    public StpInterface cachedStpInterface(UserRolePermissionLoader loader,
                                           PermissionCacheService permissionCacheService,
                                           ObjectProvider<SaTokenMetricsRecorder> metricsRecorderProvider) {
        SaTokenMetricsRecorder recorder = metricsRecorderProvider != null
                ? metricsRecorderProvider.getIfAvailable(() -> SaTokenMetricsRecorder.NOOP)
                : SaTokenMetricsRecorder.NOOP;
        CachedStpInterface stpInterface = new CachedStpInterface(loader, permissionCacheService, properties, recorder);
        cn.dev33.satoken.SaManager.setStpInterface(stpInterface);
        return stpInterface;
    }

    /**
     * 注册默认权限与角色数据源实现（当显式关闭缓存时回退使用）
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

        @Bean
        @ConditionalOnBean(StringRedisTemplate.class)
        @ConditionalOnMissingBean(SaTokenDao.class)
        public SaTokenDao saTokenRedisDao(StringRedisTemplate stringRedisTemplate) {
            log.info("Sa-Token 检测到 Redis 基础设施，已激活分布式会话存储 (SaTokenRedisDao)");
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
     * 注册默认的请求头租户切换校验 SPI
     */
    @Bean
    @ConditionalOnMissingBean(TenantHeaderSwitchValidator.class)
    public TenantHeaderSwitchValidator tenantHeaderSwitchValidator() {
        return (targetTenantId, currentTenantId, loginType, anonymous) -> true;
    }

    /**
     * 注册 Sa-Token 增强路由拦截器实例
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
     */
    @Bean
    @ConditionalOnMissingBean(CurrentUserProvider.class)
    public CurrentUserProvider saTokenCurrentUserProvider() {
        return new SaTokenCurrentUserProvider(properties);
    }

    /**
     * 注册当前租户身份 SPI 适配提供者（对接 ateng-boot-core SPI）
     */
    @Bean
    @ConditionalOnMissingBean(CurrentTenantProvider.class)
    public CurrentTenantProvider saTokenCurrentTenantProvider() {
        return new SaTokenCurrentTenantProvider(properties);
    }

    /**
     * 注册 Sa-Token 原生事件广播发布器（桥接为 Spring ApplicationEvent）
     * <p>
     * 精确守卫 {@link SaTokenEventPublisher} 类型而非宽泛的 {@code SaTokenListener}，
     * 确保业务模块注册自定义 {@code SaTokenListener}（如 {@code RealtimeSaTokenListener}）时不会误杀本事件桥接与集群同步主链路；
     * 容器关闭时由 {@link SaTokenStaticFacadesLifecycle} 精确摘除防内存与重复广播泄漏。
     * </p>
     */
    @Bean
    @ConditionalOnMissingBean(SaTokenEventPublisher.class)
    public SaTokenEventPublisher saTokenEventPublisher(
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<SaTokenMetricsRecorder> metricsRecorderProvider) {
        SaTokenMetricsRecorder recorder = metricsRecorderProvider != null
                ? metricsRecorderProvider.getIfAvailable(() -> SaTokenMetricsRecorder.NOOP)
                : SaTokenMetricsRecorder.NOOP;
        SaTokenEventPublisher publisher = new SaTokenEventPublisher(eventPublisher, recorder);
        staticFacadesLifecycle.registerEventListener(publisher);
        return publisher;
    }

    /**
     * 注册微服务内部调用 Same-Token 零信任安全校验切面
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

        @Bean
        @ConditionalOnMissingBean
        public SameTokenClientHttpRequestInterceptor sameTokenClientHttpRequestInterceptor(SaTokenProperties properties) {
            return new SameTokenClientHttpRequestInterceptor(properties);
        }

        @Bean
        @ConditionalOnMissingBean(name = "sameTokenRestClientCustomizer")
        @ConditionalOnClass(RestClientCustomizer.class)
        @ConditionalOnProperty(prefix = "ateng.boot.satoken.same-token", name = "auto-inject-client", havingValue = "true", matchIfMissing = true)
        public RestClientCustomizer sameTokenRestClientCustomizer(SameTokenClientHttpRequestInterceptor interceptor) {
            return restClientBuilder -> restClientBuilder.requestInterceptor(interceptor);
        }

        @Bean
        @ConditionalOnMissingBean(name = "sameTokenRestTemplateCustomizer")
        @ConditionalOnClass(RestTemplateCustomizer.class)
        @ConditionalOnProperty(prefix = "ateng.boot.satoken.same-token", name = "auto-inject-client", havingValue = "true", matchIfMissing = true)
        public RestTemplateCustomizer sameTokenRestTemplateCustomizer(SameTokenClientHttpRequestInterceptor interceptor) {
            return restTemplate -> {
                List<ClientHttpRequestInterceptor> interceptors = restTemplate.getInterceptors();
                if (!interceptors.contains(interceptor)) {
                    List<ClientHttpRequestInterceptor> copy = new ArrayList<>(interceptors);
                    copy.add(interceptor);
                    restTemplate.setInterceptors(copy);
                }
            };
        }
    }

    /**
     * 注册水平越权防御 (IDOR) 数据所有权校验切面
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

        @Bean
        @ConditionalOnMissingBean(SaTokenOpenApiCustomizer.class)
        @ConditionalOnProperty(prefix = "ateng.boot.satoken.openapi", name = "enabled", havingValue = "true", matchIfMissing = true)
        public SaTokenOpenApiCustomizer saTokenOpenApiCustomizer(SaTokenProperties properties) {
            return new SaTokenOpenApiCustomizer(properties);
        }
    }

    /**
     * Redis Pub/Sub 集群同步消息订阅嵌套配置（独享受管有界守护线程池，零多 TaskExecutor 歧义与线程泄漏）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({StringRedisTemplate.class, RedisMessageListenerContainer.class})
    @ConditionalOnProperty(prefix = "ateng.boot.satoken.cluster-sync", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class ClusterSyncRedisConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @ConditionalOnProperty(prefix = "ateng.boot.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
        public SaTokenClusterRedisMessageSubscriber saTokenClusterRedisMessageSubscriber(SaTokenClusterSyncListener listener) {
            return new SaTokenClusterRedisMessageSubscriber(listener);
        }

        @Bean
        @ConditionalOnBean(RedisConnectionFactory.class)
        @ConditionalOnMissingBean(name = "saTokenClusterRedisMessageListenerContainer")
        @ConditionalOnProperty(prefix = "ateng.boot.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
        public RedisMessageListenerContainer saTokenClusterRedisMessageListenerContainer(
                RedisConnectionFactory connectionFactory,
                SaTokenClusterRedisMessageSubscriber subscriber,
                SaTokenProperties properties,
                Environment environment) {
            ThreadPoolTaskExecutor managedExecutor = new ThreadPoolTaskExecutor();
            managedExecutor.setCorePoolSize(1);
            managedExecutor.setMaxPoolSize(2);
            managedExecutor.setQueueCapacity(128);
            managedExecutor.setThreadNamePrefix("ateng-satoken-pubsub-");
            managedExecutor.setDaemon(true);
            managedExecutor.initialize();

            RedisMessageListenerContainer container = new ManagedSaTokenRedisMessageListenerContainer(managedExecutor);
            container.setConnectionFactory(connectionFactory);
            container.setTaskExecutor(managedExecutor);
            String channel = SaTokenClusterBroadcaster.resolveEffectiveChannel(properties, environment);
            container.addMessageListener(subscriber, new ChannelTopic(channel));
            log.info("Sa-Token 检测到 Redis 连接工厂，已激活分布式集群即时同步 Pub/Sub 订阅: channel={}", channel);
            return container;
        }
    }

    /**
     * 受管 Sa-Token Redis Pub/Sub 监听容器：启动异常安全降级，销毁时同步关闭专职守护线程池防止线程泄漏
     */
    static final class ManagedSaTokenRedisMessageListenerContainer extends RedisMessageListenerContainer {

        private final ThreadPoolTaskExecutor managedExecutor;

        private ManagedSaTokenRedisMessageListenerContainer(ThreadPoolTaskExecutor managedExecutor) {
            this.managedExecutor = managedExecutor;
        }

        @Override
        public void start() {
            try {
                super.start();
            } catch (Throwable ex) {
                log.warn("Sa-Token 集群消息订阅监听容器启动失败，Redis 不可用或连接被拒绝，已静默安全降级: {}", ex.getMessage());
            }
        }

        @Override
        public void destroy() throws Exception {
            try {
                super.destroy();
            } finally {
                managedExecutor.shutdown();
            }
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
