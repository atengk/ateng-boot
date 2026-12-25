package io.github.atengk.boot.core.autoconfigure;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;
import io.github.atengk.boot.core.properties.AsyncProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;

/**
 * 上下文感知自适应双模受管异步任务执行器自动装配
 * 依据 {@code ateng.boot.async.mode} 与运行环境线程模型自适应装配虚拟线程执行器（{@link SimpleAsyncTaskExecutor}）
 * 或平台线程池（{@link ThreadPoolTaskExecutor}），统一挂载 {@link io.github.atengk.boot.core.context.ContextCopyingTaskDecorator}，
 * 延迟收集并向 {@link AsyncContext} 注册受管的 {@link AsyncContextSnapshotProvider} 扩展快照提供者，
 * 并通过独立可覆写的 {@link AsyncConfigurer} Bean 为 Spring {@code @Async} 体系提供上下文透传与脱敏异常处理
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Slf4j
@AutoConfiguration(before = org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration.class)
@ConditionalOnClass(ThreadPoolTaskExecutor.class)
@EnableConfigurationProperties(AsyncProperties.class)
@ConditionalOnProperty(prefix = "ateng.boot.async", name = "enabled", havingValue = "true", matchIfMissing = true)
@Import({
        AtengAsyncAutoConfiguration.VirtualThreadsConfiguration.class,
        AtengAsyncAutoConfiguration.PlatformThreadsConfiguration.class,
        DynamicAsyncPoolRegistrar.class
})
public class AtengAsyncAutoConfiguration {

    /**
     * 虚拟线程主执行器装配配置类（遵循 ateng.boot.async.mode 与 spring.threads.virtual.enabled）
     */
    @Configuration(proxyBeanMethods = false)
    @Conditional(PrimaryVirtualModeCondition.class)
    static class VirtualThreadsConfiguration {

        @Bean(name = {"taskExecutor", "applicationTaskExecutor"})
        @Primary
        @ConditionalOnMissingBean(name = {"taskExecutor", "applicationTaskExecutor"})
        public SimpleAsyncTaskExecutor virtualTaskExecutor(AsyncProperties asyncProperties) {
            return AsyncExecutorFactory.createVirtualExecutor(null, asyncProperties);
        }
    }

    /**
     * 平台线程主执行器装配配置类（遵循 ateng.boot.async.mode 与运行环境回退策略）
     */
    @Configuration(proxyBeanMethods = false)
    @Conditional(PrimaryPlatformModeCondition.class)
    static class PlatformThreadsConfiguration {

        @Bean(name = {"taskExecutor", "applicationTaskExecutor"})
        @Primary
        @ConditionalOnMissingBean(name = {"taskExecutor", "applicationTaskExecutor"})
        public ThreadPoolTaskExecutor platformTaskExecutor(AsyncProperties asyncProperties) {
            return AsyncExecutorFactory.createPlatformExecutor(null, asyncProperties);
        }
    }

    /**
     * 独立可覆写的 Spring {@link AsyncConfigurer} Bean（支持下游自定义覆盖，并兼容仅定义 applicationTaskExecutor 的场景）
     */
    @Bean
    @ConditionalOnMissingBean(AsyncConfigurer.class)
    public AsyncConfigurer atengAsyncConfigurer(
            @Qualifier("taskExecutor") ObjectProvider<Executor> taskExecutorProvider,
            @Qualifier("applicationTaskExecutor") ObjectProvider<Executor> applicationTaskExecutorProvider) {
        return new AsyncConfigurer() {
            @Override
            public Executor getAsyncExecutor() {
                Executor executor = taskExecutorProvider.getIfAvailable();
                if (executor != null) {
                    return executor;
                }
                return applicationTaskExecutorProvider.getIfAvailable();
            }

            @Override
            public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
                return (throwable, method, params) -> {
                    int paramCount = params != null ? params.length : 0;
                    log.error("异步任务执行发生未捕获异常: 方法 [{}#{}], 参数个数 [{}]",
                            method.getDeclaringClass().getSimpleName(), method.getName(), paramCount, throwable);
                };
            }
        };
    }

    /**
     * 容器就绪后延迟注册受管 {@link AsyncContextSnapshotProvider} 扩展提供者，规避过早实例化与循环依赖，并在销毁时对称注销
     */
    @Bean
    @ConditionalOnMissingBean(AsyncSnapshotProviderRegistrar.class)
    public AsyncSnapshotProviderRegistrar asyncSnapshotProviderRegistrar(
            ObjectProvider<AsyncContextSnapshotProvider> snapshotProvidersProvider) {
        return new AsyncSnapshotProviderRegistrar(snapshotProvidersProvider);
    }

    /**
     * 受管异步上下文快照提供者生命周期注册器
     */
    public static class AsyncSnapshotProviderRegistrar implements SmartInitializingSingleton, DisposableBean {

        private final ObjectProvider<AsyncContextSnapshotProvider> snapshotProvidersProvider;
        private final List<AsyncContextSnapshotProvider> registeredProviders = new CopyOnWriteArrayList<>();

        public AsyncSnapshotProviderRegistrar(ObjectProvider<AsyncContextSnapshotProvider> snapshotProvidersProvider) {
            this.snapshotProvidersProvider = snapshotProvidersProvider;
        }

        @Override
        public void afterSingletonsInstantiated() {
            if (snapshotProvidersProvider == null) {
                return;
            }
            snapshotProvidersProvider.orderedStream().forEach(provider -> {
                if (provider != null && AsyncContext.registerSnapshotProviderIfAbsent(provider)) {
                    registeredProviders.add(provider);
                    log.info("ateng-boot: 自动注册 Spring 受管异步上下文快照提供者 [{}]", provider.getClass().getName());
                }
            });
        }

        @Override
        public void destroy() {
            for (AsyncContextSnapshotProvider provider : registeredProviders) {
                AsyncContext.unregisterSnapshotProvider(provider);
                log.info("ateng-boot: 成功注销 Spring 受管异步上下文快照提供者 [{}]", provider.getClass().getName());
            }
            registeredProviders.clear();
        }
    }

    static class PrimaryVirtualModeCondition implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            AsyncProperties bound = Binder.get(context.getEnvironment())
                    .bind("ateng.boot.async", AsyncProperties.class)
                    .orElseGet(AsyncProperties::new);
            return AsyncExecutorFactory.isVirtualMode(bound, context.getEnvironment());
        }
    }

    static class PrimaryPlatformModeCondition implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            AsyncProperties bound = Binder.get(context.getEnvironment())
                    .bind("ateng.boot.async", AsyncProperties.class)
                    .orElseGet(AsyncProperties::new);
            return !AsyncExecutorFactory.isVirtualMode(bound, context.getEnvironment());
        }
    }
}
