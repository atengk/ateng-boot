package io.github.atengk.boot.core.autoconfigure;

import io.github.atengk.boot.core.aspect.SlowAlertAspect;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.diagnostic.SlowBeanDiagnosticPostProcessor;
import io.github.atengk.boot.core.id.Snowflake;
import io.github.atengk.boot.core.lifecycle.AppShutdownListener;
import io.github.atengk.boot.core.lifecycle.AppTempDirCleanupListener;
import io.github.atengk.boot.core.properties.ContextProperties;
import io.github.atengk.boot.core.properties.CoreProperties;
import io.github.atengk.boot.core.properties.SnowflakeProperties;
import io.github.atengk.boot.core.properties.SystemProperties;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.LambdaUtil;
import io.github.atengk.boot.core.util.SpelUtil;
import io.github.atengk.boot.core.util.SpringUtil;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.time.Duration;

/**
 * Core 核心通用底座自动配置类
 * 负责在 Spring 容器就绪后自动装配 SpringUtil 全局静态容器门面、分布式 Snowflake 雪花发号器、慢 Bean 诊断与 @SlowAlert 慢调用切面
 *
 * @author Ateng
 * @since 2026-10-17
 */
@AutoConfiguration
@ConditionalOnClass({SpringUtil.class, Snowflake.class})
@EnableConfigurationProperties(CoreProperties.class)
public class AtengCoreAutoConfiguration {

    public AtengCoreAutoConfiguration() {
    }

    /**
     * 自动绑定 CoreProperties 缓存配置至 SpelUtil 与 LambdaUtil 门面
     *
     * @param properties Core 核心配置属性
     * @return 缓存配置初始化句柄
     */
    @Bean
    @ConditionalOnMissingBean(name = "coreCacheInitializer")
    public CoreCacheInitializer coreCacheInitializer(CoreProperties properties) {
        return new CoreCacheInitializer(properties);
    }

    /**
     * 核心内存缓存初始化组件
     */
    public static class CoreCacheInitializer {
        public CoreCacheInitializer(CoreProperties properties) {
            if (properties != null) {
                int maxCapacity = properties.getCache() != null ? properties.getCache().getDefaultMaxCapacity() : 1024;
                Duration ttl = (properties.getCache() != null && properties.getCache().getDefaultTtl() != null)
                        ? properties.getCache().getDefaultTtl()
                        : Duration.ofMinutes(30);
                SpelUtil.configureCache(maxCapacity, ttl);
                LambdaUtil.configureCache(maxCapacity, ttl);
            }
        }
    }

    /**
     * 自动绑定跨消息通道上下文安全策略配置至 {@link MessageContextPropagator}，并在容器销毁时复位为 Fail-Closed
     *
     * @param properties Core 核心配置属性
     * @return 上下文策略初始化组件
     */
    @Bean
    @ConditionalOnMissingBean(CoreContextPolicyInitializer.class)
    public CoreContextPolicyInitializer coreContextPolicyInitializer(CoreProperties properties) {
        return new CoreContextPolicyInitializer(properties != null ? properties.getContext() : null);
    }

    /**
     * 跨消息通道上下文安全策略生命周期同步组件
     */
    public static class CoreContextPolicyInitializer implements InitializingBean, DisposableBean {

        private final boolean allowInboundIgnoreTenant;

        public CoreContextPolicyInitializer(ContextProperties contextProperties) {
            this.allowInboundIgnoreTenant = contextProperties != null && contextProperties.isAllowInboundIgnoreTenant();
        }

        @Override
        public void afterPropertiesSet() {
            MessageContextPropagator.setAllowInboundIgnoreTenant(allowInboundIgnoreTenant);
        }

        @Override
        public void destroy() {
            MessageContextPropagator.setAllowInboundIgnoreTenant(false);
        }
    }

    /**
     * 自动装配 SpringUtil 静态门面 Bean（声明为 static，规避配置类提前实例化）
     *
     * @return SpringUtil 实例
     */
    @Bean
    @ConditionalOnMissingBean(SpringUtil.class)
    public static SpringUtil springUtil() {
        return new SpringUtil();
    }

    /**
     * 自动装配分布式全局唯一 Snowflake 雪花发号器
     * 优先选用 CoreProperties 中显式配置的 workerId/datacenterId/epoch/tolerance，
     * 未显式配置时优雅平滑回退至自适应网卡 MAC、本机 IP 或安全随机数推导；
     * 与 {@link IdUtil} 的静态绑定由 {@link CoreSnowflakeInitializer} 统一对称托管
     *
     * @param properties Core 核心配置属性
     * @return Snowflake 实例
     */
    @Bean
    @ConditionalOnMissingBean(Snowflake.class)
    @ConditionalOnProperty(prefix = "ateng.boot.core.snowflake", name = "enabled", havingValue = "true", matchIfMissing = true)
    public Snowflake snowflake(CoreProperties properties) {
        SnowflakeProperties snowflakeProps = properties.getSnowflake();
        Long workerId = snowflakeProps != null ? snowflakeProps.getWorkerId() : null;
        Long datacenterId = snowflakeProps != null ? snowflakeProps.getDatacenterId() : null;
        long epoch = snowflakeProps != null ? snowflakeProps.getEpoch() : Snowflake.DEFAULT_EPOCH;
        Duration tolerance = snowflakeProps != null ? snowflakeProps.getClockBackoffTolerance() : null;
        if (tolerance != null && tolerance.isNegative()) {
            throw new IllegalArgumentException("Snowflake 时钟回拨容忍时长 clockBackoffTolerance 不能为负数: " + tolerance);
        }
        long maxBackwardMs = tolerance != null ? tolerance.toMillis() : Snowflake.DEFAULT_MAX_BACKWARD_MS;

        return new Snowflake(workerId, datacenterId, epoch, maxBackwardMs);
    }

    /**
     * 容器级 Snowflake 与静态门面 IdUtil 双向桥接器
     * 确保无论使用自动装配实例或用户自定义覆盖的 Snowflake Bean，均可实时同步至 IdUtil 并在上下文关闭时对称解绑
     *
     * @param snowflakeProvider 容器中受管 Snowflake 延迟提供者
     * @return CoreSnowflakeInitializer 桥接器句柄
     */
    @Bean
    @ConditionalOnBean(Snowflake.class)
    @ConditionalOnMissingBean(CoreSnowflakeInitializer.class)
    public CoreSnowflakeInitializer coreSnowflakeInitializer(ObjectProvider<Snowflake> snowflakeProvider) {
        return new CoreSnowflakeInitializer(snowflakeProvider);
    }

    /**
     * 容器受管 Snowflake 与静态门面 {@link IdUtil} 生命周期同步桥接组件
     */
    public static class CoreSnowflakeInitializer implements SmartInitializingSingleton, DisposableBean {

        private final ObjectProvider<Snowflake> snowflakeProvider;
        private volatile Snowflake boundSnowflake;

        public CoreSnowflakeInitializer(ObjectProvider<Snowflake> snowflakeProvider) {
            this.snowflakeProvider = snowflakeProvider;
        }

        @Override
        public void afterSingletonsInstantiated() {
            Snowflake uniqueSnowflake = snowflakeProvider.getIfUnique();
            if (uniqueSnowflake != null) {
                if (IdUtil.getSnowflake() != uniqueSnowflake) {
                    IdUtil.setSnowflake(uniqueSnowflake);
                }
                this.boundSnowflake = uniqueSnowflake;
            }
        }

        @Override
        public void destroy() {
            // 原子 CAS 仅清理自身绑定的发号器引用，防止多上下文并行场景误重置其他上下文实例
            if (this.boundSnowflake != null) {
                IdUtil.resetSnowflakeIfSame(this.boundSnowflake);
                this.boundSnowflake = null;
            }
        }
    }

    /**
     * 自动装配慢 Bean 初始化耗时诊断后处理器（声明为 static 且经由 Binder 读取，支持宽松绑定与 Duration 语法）
     *
     * @param environment Spring 运行时环境
     * @return SlowBeanDiagnosticPostProcessor 实例
     */
    @Bean
    @ConditionalOnMissingBean(SlowBeanDiagnosticPostProcessor.class)
    @ConditionalOnProperty(prefix = "ateng.boot.core.system", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static SlowBeanDiagnosticPostProcessor slowBeanDiagnosticPostProcessor(Environment environment) {
        Duration threshold = Binder.get(environment)
                .bind("ateng.boot.core.system.slow-bean-threshold", Duration.class)
                .orElse(Duration.ofMillis(500));
        return new SlowBeanDiagnosticPostProcessor(threshold);
    }

    /**
     * 自动装配应用优雅停机与 Uptime 摘要监听器
     *
     * @param properties Core 核心配置属性
     * @return AppShutdownListener 实例
     */
    @Bean
    @ConditionalOnMissingBean(AppShutdownListener.class)
    @ConditionalOnProperty(prefix = "ateng.boot.core.system", name = "enabled", havingValue = "true", matchIfMissing = true)
    public AppShutdownListener appShutdownListener(CoreProperties properties) {
        boolean enabled = properties.getSystem() != null && properties.getSystem().isShutdownUptimeEnabled();
        return new AppShutdownListener(enabled);
    }

    /**
     * 自动装配应用受管临时目录关机清理监听器
     *
     * @param environment Spring 运行时环境
     * @param properties  Core 核心配置属性
     * @return AppTempDirCleanupListener 实例
     */
    @Bean
    @ConditionalOnMissingBean(AppTempDirCleanupListener.class)
    @ConditionalOnProperty(prefix = "ateng.boot.core.system", name = "enabled", havingValue = "true", matchIfMissing = true)
    public AppTempDirCleanupListener appTempDirCleanupListener(Environment environment, CoreProperties properties) {
        String appName = environment.getProperty("spring.application.name", "application");
        SystemProperties systemProps = properties.getSystem();
        boolean cleanupEnabled = systemProps == null || systemProps.isTempDirCleanupEnabled();
        boolean isolateByPid = systemProps != null && systemProps.isTempDirIsolateByPid();
        return new AppTempDirCleanupListener(appName, cleanupEnabled, isolateByPid);
    }

    /**
     * 方法级慢调用告警切面配置类（仅在引入 AspectJ 且开启配置时自动挂载）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.aspectj.lang.annotation.Aspect")
    @ConditionalOnProperty(prefix = "ateng.boot.core.slow-alert", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class SlowAlertConfiguration {

        @Bean
        @ConditionalOnMissingBean(SlowAlertAspect.class)
        public SlowAlertAspect slowAlertAspect(CoreProperties properties,
                                               ObjectProvider<ApplicationEventPublisher> eventPublisherProvider) {
            return new SlowAlertAspect(properties.getSlowAlert(), eventPublisherProvider.getIfAvailable());
        }
    }
}
