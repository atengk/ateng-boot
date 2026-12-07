package io.github.atengk.boot.job.local.config;

import io.github.atengk.boot.core.context.ContextCopyingTaskDecorator;
import io.github.atengk.boot.job.local.actuator.LocalJobEndpoint;
import io.github.atengk.boot.job.local.alert.AntiStormJobAlertAggregator;
import io.github.atengk.boot.job.local.enums.ClusterLockType;
import io.github.atengk.boot.job.local.enums.ClusterSyncType;
import io.github.atengk.boot.job.local.alert.JobAlertHandler;
import io.github.atengk.boot.job.local.alert.LocalJobAlertListener;
import io.github.atengk.boot.job.local.alert.LoggingJobAlertHandler;
import io.github.atengk.boot.job.local.alert.NotificationJobAlertHandler;
import io.github.atengk.boot.job.local.fallback.LocalJobTimeoutFallbackHandler;
import io.github.atengk.boot.job.local.interceptor.LocalJobInterceptor;
import io.github.atengk.boot.job.local.lifecycle.LocalJobLifecycleManager;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.LocalJobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.RedisJobClusterLockProvider;
import io.github.atengk.boot.job.local.metrics.LocalJobMetricsBinder;
import io.micrometer.core.instrument.MeterRegistry;
import io.github.atengk.boot.job.local.processor.LocalJobAnnotationBeanPostProcessor;
import io.github.atengk.boot.job.local.properties.JobLocalProperties;
import io.github.atengk.boot.job.local.registry.LocalJobRegistry;
import io.github.atengk.boot.job.local.storage.InMemoryJobLogStorageProvider;
import io.github.atengk.boot.job.local.storage.InMemoryJobMetadataRepository;
import io.github.atengk.boot.job.local.storage.JobLogStorageProvider;
import io.github.atengk.boot.job.local.storage.JobMetadataRepository;
import io.github.atengk.boot.job.local.sync.LocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.sync.LocalJobDynamicReloadHandler;
import io.github.atengk.boot.job.local.sync.NoopLocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.sync.RedisLocalJobClusterSyncProvider;
import io.github.atengk.boot.job.local.template.DefaultLocalJobTemplate;
import io.github.atengk.boot.job.local.template.LocalJobTemplate;
import io.github.atengk.boot.notification.template.NotificationTemplate;
import io.github.atengk.boot.job.local.tenant.DefaultTenantProvider;
import io.github.atengk.boot.job.local.tenant.TenantProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.endpoint.annotation.Endpoint;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.util.Collections;

/**
 * 单机定时任务核心防御性自动装配
 *
 * @author Ateng
 * @since 2026-10-25
 */
@AutoConfiguration
@ConditionalOnClass(ThreadPoolTaskScheduler.class)
@AutoConfigureAfter(name = {
        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration"
})
@EnableConfigurationProperties(JobLocalProperties.class)
@ConditionalOnProperty(prefix = "ateng.boot.job.local", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AtengJobLocalAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AtengJobLocalAutoConfiguration.class);

    /**
     * 单机定时任务专职线程调度器 Bean
     *
     * @param properties 配置属性
     * @return ThreadPoolTaskScheduler
     */
    @Bean(name = "localJobTaskScheduler")
    @ConditionalOnMissingBean(name = "localJobTaskScheduler")
    public ThreadPoolTaskScheduler localJobTaskScheduler(JobLocalProperties properties) {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(properties.getPoolSize());
        scheduler.setThreadNamePrefix(properties.getThreadNamePrefix());
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds((int) properties.getShutdownAwaitTerminationPeriod().toSeconds());
        scheduler.initialize();
        log.info("Initialized dedicated ThreadPoolTaskScheduler [localJobTaskScheduler] with pool size [{}] and prefix [{}]",
                properties.getPoolSize(), properties.getThreadNamePrefix());
        return scheduler;
    }

    /**
     * 单机定时任务执行 Worker 专职线程池 Bean（专用于任务超时控制与 Worker 执行隔离，统一挂载上下文装饰器）
     *
     * @param properties 配置属性
     * @return ThreadPoolTaskExecutor
     */
    @Bean(name = "localJobWorkerExecutor")
    @ConditionalOnMissingBean(name = "localJobWorkerExecutor")
    public ThreadPoolTaskExecutor localJobWorkerExecutor(JobLocalProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.getPoolSize());
        executor.setMaxPoolSize(properties.getPoolSize() * 2);
        executor.setQueueCapacity(1000);
        executor.setThreadNamePrefix("ateng-job-worker-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds((int) properties.getShutdownAwaitTerminationPeriod().toSeconds());
        executor.setTaskDecorator(new ContextCopyingTaskDecorator());
        executor.initialize();
        log.info("Initialized dedicated ThreadPoolTaskExecutor [localJobWorkerExecutor] with core pool size [{}] and prefix [{}]",
                properties.getPoolSize(), "ateng-job-worker-");
        return executor;
    }

    /**
     * 任务元数据存储与配置仲裁 SPI 默认内存实现 Bean
     *
     * @return JobMetadataRepository
     */
    @Bean
    @ConditionalOnMissingBean
    public JobMetadataRepository jobMetadataRepository() {
        return new InMemoryJobMetadataRepository();
    }

    /**
     * 任务执行历史日志存储 SPI 默认有界内存环形队列 Bean（防 OOM 自动 FIFO 淘汰）
     *
     * @param properties 配置属性
     * @return JobLogStorageProvider
     */
    @Bean
    @ConditionalOnMissingBean
    public JobLogStorageProvider jobLogStorageProvider(JobLocalProperties properties) {
        return new InMemoryJobLogStorageProvider(properties.getInMemoryLogCapacity());
    }

    /**
     * Redis 轻量集群互斥锁自动装配（当类路径存在 StringRedisTemplate 且 cluster-lock.enabled=true 时装配；type=REDIS 缺失 Bean 启动期 Fail-Fast）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.job.local.cluster-lock", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class RedisJobClusterLockAutoConfiguration {

        @Bean
        @ConditionalOnMissingBean(JobClusterLockProvider.class)
        public JobClusterLockProvider redisJobClusterLockProvider(ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                                                   JobLocalProperties properties) {
            JobLocalProperties.ClusterLockProperties clusterLock = properties.getClusterLock() != null
                    ? properties.getClusterLock()
                    : new JobLocalProperties.ClusterLockProperties();
            if (ClusterLockType.LOCAL == clusterLock.getType()) {
                return new LocalJobClusterLockProvider();
            }
            StringRedisTemplate redisTemplate = redisTemplateProvider.getIfAvailable();
            if (redisTemplate == null) {
                if (ClusterLockType.REDIS == clusterLock.getType()) {
                    throw new IllegalStateException(
                            "ateng.boot.job.local.cluster-lock.type=REDIS requires a StringRedisTemplate bean, but none was found");
                }
                return new LocalJobClusterLockProvider();
            }
            return new RedisJobClusterLockProvider(
                    redisTemplate,
                    clusterLock.getKeyPrefix(),
                    null,
                    clusterLock.getDefaultLeaseTime()
            );
        }
    }

    /**
     * 单机定时任务集群互斥锁 SPI 默认本地兜底实现 Bean
     *
     * @param properties 配置属性
     * @return JobClusterLockProvider
     */
    @Bean
    @ConditionalOnMissingBean(JobClusterLockProvider.class)
    public JobClusterLockProvider jobClusterLockProvider(JobLocalProperties properties) {
        JobLocalProperties.ClusterLockProperties clusterLock = properties != null && properties.getClusterLock() != null
                ? properties.getClusterLock()
                : new JobLocalProperties.ClusterLockProperties();
        if (clusterLock.isEnabled() && ClusterLockType.REDIS == clusterLock.getType()) {
            throw new IllegalStateException(
                    "ateng.boot.job.local.cluster-lock.type=REDIS requires spring-boot-starter-data-redis and StringRedisTemplate bean");
        }
        return new LocalJobClusterLockProvider();
    }

    /**
     * 轻量 Redis Pub/Sub 集群动态同步自动装配（默认关闭，仅当 cluster-sync.enabled=true 时激活；隔离 Redis 依赖反射边界）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "org.springframework.data.redis.core.StringRedisTemplate",
            "org.springframework.data.redis.connection.RedisConnectionFactory",
            "org.springframework.data.redis.listener.RedisMessageListenerContainer"
    })
    @ConditionalOnProperty(prefix = "ateng.boot.job.local.cluster-sync", name = "enabled", havingValue = "true")
    @ConditionalOnBean(type = {
            "org.springframework.data.redis.core.StringRedisTemplate",
            "org.springframework.data.redis.connection.RedisConnectionFactory"
    })
    @Conditional(NotNoneClusterSyncCondition.class)
    static class RedisLocalJobClusterSyncAutoConfiguration {

        @Bean
        @ConditionalOnMissingBean(LocalJobClusterSyncProvider.class)
        public RedisLocalJobClusterSyncProvider redisLocalJobClusterSyncProvider(
                StringRedisTemplate redisTemplate,
                JobLocalProperties properties,
                ApplicationEventPublisher eventPublisher) {
            return new RedisLocalJobClusterSyncProvider(redisTemplate, properties.getClusterSync(), eventPublisher);
        }

        @Bean(name = "localJobClusterSyncRedisMessageListenerContainer")
        @ConditionalOnMissingBean(name = "localJobClusterSyncRedisMessageListenerContainer")
        @ConditionalOnBean(type = {
                "org.springframework.data.redis.connection.RedisConnectionFactory",
                "io.github.atengk.boot.job.local.sync.RedisLocalJobClusterSyncProvider"
        })
        public RedisMessageListenerContainer localJobClusterSyncRedisMessageListenerContainer(
                RedisConnectionFactory connectionFactory,
                RedisLocalJobClusterSyncProvider syncProvider) {
            RedisMessageListenerContainer container = new RedisMessageListenerContainer() {
                @Override
                public void start() {
                    try {
                        super.start();
                    } catch (Throwable ex) {
                        log.warn("LocalJob cluster sync RedisMessageListenerContainer failed to start (Fail-Open degraded): {}",
                                ex.getMessage());
                    }
                }
            };
            container.setConnectionFactory(connectionFactory);
            container.addMessageListener(syncProvider, new ChannelTopic(syncProvider.getTopic()));
            return container;
        }
    }

    static class NotNoneClusterSyncCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String rawType = context.getEnvironment().getProperty("ateng.boot.job.local.cluster-sync.type");
            if (rawType != null && ClusterSyncType.NONE.name().equalsIgnoreCase(rawType.trim())) {
                return ConditionOutcome.noMatch("cluster-sync.type is NONE");
            }
            return ConditionOutcome.match("cluster-sync.type is active");
        }
    }

    /**
     * 轻量集群动态同步 SPI 默认保底或 Fail-Fast 装配 Bean
     *
     * @param properties 配置属性
     * @return LocalJobClusterSyncProvider
     */
    @Bean
    @ConditionalOnMissingBean(LocalJobClusterSyncProvider.class)
    public LocalJobClusterSyncProvider localJobClusterSyncProvider(JobLocalProperties properties) {
        JobLocalProperties.ClusterSyncProperties syncProps = properties != null && properties.getClusterSync() != null
                ? properties.getClusterSync()
                : new JobLocalProperties.ClusterSyncProperties();
        if (syncProps.isEnabled() && ClusterSyncType.REDIS == syncProps.getType()) {
            throw new IllegalStateException(
                    "ateng.boot.job.local.cluster-sync.enabled=true and type=REDIS requires StringRedisTemplate and RedisConnectionFactory beans");
        }
        if (syncProps.isEnabled() && ClusterSyncType.AUTO == syncProps.getType()) {
            log.warn("ateng.boot.job.local.cluster-sync.enabled=true (type=AUTO) but StringRedisTemplate or RedisConnectionFactory is unavailable; falling back to NoopLocalJobClusterSyncProvider");
        }
        return new NoopLocalJobClusterSyncProvider(syncProps.getNodeId(), syncProps.getTopic());
    }

    /**
     * SaaS 多租户发现服务保底 Bean（当外部未声明自定义 TenantProvider 时生效）
     *
     * @return 默认保底租户提供者
     */
    @Bean
    @ConditionalOnMissingBean(TenantProvider.class)
    public TenantProvider tenantProvider() {
        return new DefaultTenantProvider();
    }

    /**
     * 单机定时任务注册中心与运行时管理器 Bean
     *
     * @param localJobTaskScheduler  专职调度器
     * @param workerExecutorProvider Worker 线程池提供者
     * @param metadataRepository     元数据存储仓储
     * @param logStorageProvider     历史日志存储提供者
     * @param clusterLockProvider    集群互斥锁提供者
     * @param properties                     配置属性
     * @param tenantProviderProvider         多租户发现服务提供者
     * @param interceptorsProvider           任务切面责任链拦截器提供者
     * @param timeoutFallbackHandlerProvider 全局硬超时降级补偿处理器提供者
     * @return LocalJobRegistry
     */
    @Bean
    @ConditionalOnMissingBean
    public LocalJobRegistry localJobRegistry(
            ThreadPoolTaskScheduler localJobTaskScheduler,
            @Qualifier("localJobWorkerExecutor") ObjectProvider<ThreadPoolTaskExecutor> workerExecutorProvider,
            JobMetadataRepository metadataRepository,
            JobLogStorageProvider logStorageProvider,
            JobClusterLockProvider clusterLockProvider,
            JobLocalProperties properties,
            ObjectProvider<TenantProvider> tenantProviderProvider,
            ObjectProvider<LocalJobInterceptor> interceptorsProvider,
            ObjectProvider<LocalJobTimeoutFallbackHandler> timeoutFallbackHandlerProvider,
            ObjectProvider<LocalJobClusterSyncProvider> clusterSyncProviderHolder,
            ObjectProvider<LocalJobDynamicReloadHandler> dynamicReloadHandlerProvider) {
        TenantProvider tenantProvider = tenantProviderProvider.orderedStream()
                .filter(tp -> !(tp instanceof DefaultTenantProvider))
                .findFirst()
                .orElseGet(() -> tenantProviderProvider.getIfAvailable(DefaultTenantProvider::new));
        return new LocalJobRegistry(localJobTaskScheduler, workerExecutorProvider.getIfAvailable(),
                metadataRepository, logStorageProvider, clusterLockProvider, properties,
                tenantProvider,
                () -> interceptorsProvider != null ? interceptorsProvider.orderedStream().toList() : Collections.emptyList(),
                () -> timeoutFallbackHandlerProvider != null
                        ? timeoutFallbackHandlerProvider.orderedStream().findFirst().orElse(null)
                        : null,
                clusterSyncProviderHolder != null ? clusterSyncProviderHolder.getIfAvailable() : null,
                () -> dynamicReloadHandlerProvider != null
                        ? dynamicReloadHandlerProvider.orderedStream().findFirst().orElse(null)
                        : null);
    }

    /**
     * 单机定时任务生命周期与优雅停机编排管理器 Bean（赋予 SmartLifecycle 最高阶段延迟激活调度）
     *
     * @param localJobRegistry 任务注册中心
     * @param properties       配置属性
     * @return LocalJobLifecycleManager
     */
    @Bean
    @ConditionalOnMissingBean
    public LocalJobLifecycleManager localJobLifecycleManager(LocalJobRegistry localJobRegistry, JobLocalProperties properties) {
        return new LocalJobLifecycleManager(localJobRegistry, properties);
    }

    /**
     * 单机定时任务统一操作门面 Bean
     *
     * @param localJobRegistry 任务注册中心
     * @return LocalJobTemplate
     */
    @Bean
    @ConditionalOnMissingBean
    public LocalJobTemplate localJobTemplate(LocalJobRegistry localJobRegistry) {
        return new DefaultLocalJobTemplate(localJobRegistry);
    }

    /**
     * {@link io.github.atengk.boot.job.local.annotation.LocalJob} 注解声明式扫描解析器 Bean
     * <p>
     * 声明为 static 并结合 {@link ObjectProvider} 延迟获取依赖，防止过早触发配置类与业务 Bean 的初始化。
     * </p>
     *
     * @param registryProvider 任务注册中心延迟提供者
     * @return LocalJobAnnotationBeanPostProcessor
     */
    @Bean
    @ConditionalOnMissingBean
    public static LocalJobAnnotationBeanPostProcessor localJobAnnotationBeanPostProcessor(
            ObjectProvider<LocalJobRegistry> registryProvider) {
        return new LocalJobAnnotationBeanPostProcessor(registryProvider);
    }

    /**
     * Actuator 运维管控端点自动装配（当类路径存在 Actuator Endpoint 且未显式禁用时装配）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(Endpoint.class)
    @ConditionalOnProperty(prefix = "ateng.boot.job.local.actuator", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class LocalJobActuatorAutoConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public LocalJobEndpoint localJobEndpoint(LocalJobTemplate localJobTemplate,
                                                 ObjectProvider<LocalJobClusterSyncProvider> clusterSyncProviderHolder) {
            return new LocalJobEndpoint(localJobTemplate,
                    clusterSyncProviderHolder != null ? clusterSyncProviderHolder.getIfAvailable() : null);
        }
    }

    /**
     * 任务异常失败与超时告警桥接自动装配（当 ateng.boot.job.local.alert.enabled=true 时装配）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "ateng.boot.job.local.alert", name = "enabled", havingValue = "true")
    @AutoConfigureAfter(name = "io.github.atengk.boot.notification.config.AtengNotificationAutoConfiguration")
    static class LocalJobAlertAutoConfiguration {

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(NotificationTemplate.class)
        static class NotificationAlertHandlerConfiguration {

            @Bean
            @ConditionalOnBean(NotificationTemplate.class)
            @ConditionalOnMissingBean(JobAlertHandler.class)
            public JobAlertHandler notificationJobAlertHandler(NotificationTemplate notificationTemplate,
                                                               JobLocalProperties properties) {
                return new NotificationJobAlertHandler(notificationTemplate, properties.getAlert().getChannel());
            }
        }

        @Bean
        @ConditionalOnMissingBean(JobAlertHandler.class)
        public JobAlertHandler loggingJobAlertHandler() {
            return new LoggingJobAlertHandler();
        }

        @Bean
        @ConditionalOnMissingBean
        public AntiStormJobAlertAggregator antiStormJobAlertAggregator(JobAlertHandler jobAlertHandler, JobLocalProperties properties) {
            JobLocalProperties.AntiStormProperties antiStorm = properties.getAlert() != null ? properties.getAlert().getAntiStorm() : null;
            if (antiStorm == null) {
                antiStorm = new JobLocalProperties.AntiStormProperties();
            }
            return new AntiStormJobAlertAggregator(
                    jobAlertHandler,
                    antiStorm.isEnabled(),
                    antiStorm.getSilenceWindow(),
                    antiStorm.isRecoveryNotice()
            );
        }

        @Bean
        @ConditionalOnMissingBean
        public LocalJobAlertListener localJobAlertListener(JobAlertHandler jobAlertHandler,
                                                           ObjectProvider<AntiStormJobAlertAggregator> antiStormAggregatorProvider) {
            return new LocalJobAlertListener(jobAlertHandler, antiStormAggregatorProvider.getIfAvailable());
        }
    }

    /**
     * Micrometer 云原生监控指标度量导出自动装配（当类路径存在 MeterRegistry 且 metrics.enabled=true 时装配）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    @ConditionalOnProperty(prefix = "ateng.boot.job.local.metrics", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class LocalJobMetricsAutoConfiguration {

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        @ConditionalOnMissingBean
        public LocalJobMetricsBinder localJobMetricsBinder(LocalJobRegistry localJobRegistry, MeterRegistry meterRegistry) {
            return new LocalJobMetricsBinder(localJobRegistry, meterRegistry);
        }
    }
}
