package io.github.atengk.boot.job.local.config;

import io.github.atengk.boot.core.autoconfigure.AsyncExecutorFactory;
import io.github.atengk.boot.core.enums.AsyncExecutionMode;
import io.github.atengk.boot.core.properties.AsyncPoolProperties;
import io.github.atengk.boot.job.local.actuator.LocalJobEndpoint;
import io.github.atengk.boot.job.local.actuator.LocalJobHealthIndicator;
import io.github.atengk.boot.job.local.alert.AntiStormJobAlertAggregator;
import io.github.atengk.boot.job.local.alert.InMemoryJobAlertStateStore;
import io.github.atengk.boot.job.local.alert.JobAlertHandler;
import io.github.atengk.boot.job.local.alert.JobAlertStateStore;
import io.github.atengk.boot.job.local.alert.LocalJobAlertListener;
import io.github.atengk.boot.job.local.alert.LoggingJobAlertHandler;
import io.github.atengk.boot.job.local.alert.NotificationJobAlertHandler;
import io.github.atengk.boot.job.local.alert.RedisJobAlertStateStore;
import io.github.atengk.boot.job.local.enums.AlertStateStoreType;
import io.github.atengk.boot.job.local.enums.ClusterLockType;
import io.github.atengk.boot.job.local.enums.ClusterSyncType;
import io.github.atengk.boot.job.local.fallback.LocalJobTimeoutFallbackHandler;
import io.github.atengk.boot.job.local.interceptor.LocalJobInterceptor;
import io.github.atengk.boot.job.local.lifecycle.LocalJobLifecycleManager;
import io.github.atengk.boot.job.local.lock.JdbcJobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.JobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.LocalJobClusterLockProvider;
import io.github.atengk.boot.job.local.lock.RedisJobClusterLockProvider;
import io.github.atengk.boot.job.local.metrics.LocalJobMetricsBinder;
import io.github.atengk.boot.job.local.util.JobIdentitySupport;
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
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.ThreadPoolExecutor;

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
        "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration",
        "org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "io.github.atengk.boot.redis.autoconfigure.AtengRedisAutoConfiguration",
        "io.github.atengk.boot.notification.autoconfigure.AtengNotificationAutoConfiguration"
})
@EnableConfigurationProperties(JobLocalProperties.class)
@ConditionalOnProperty(prefix = "ateng.boot.job.local", name = "enabled", havingValue = "true", matchIfMissing = true)
public class AtengJobLocalAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(AtengJobLocalAutoConfiguration.class);

    /**
     * 统一应用命名空间与实例节点标识载体 Bean（全模块共享同一 nodeId 与 namespace 真源）
     */
    @Bean
    @ConditionalOnMissingBean
    public LocalJobIdentity localJobIdentity(JobLocalProperties properties, Environment environment) {
        return new LocalJobIdentity(
                JobIdentitySupport.resolveNamespace(properties, environment),
                JobIdentitySupport.resolveNodeId(properties)
        );
    }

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
        scheduler.setPoolSize(Math.max(1, properties.getPoolSize()));
        scheduler.setThreadNamePrefix(properties.getThreadNamePrefix());
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setErrorHandler(t -> log.error("Uncaught exception in localJobTaskScheduler: {}", t.getMessage(), t));
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        Duration awaitPeriod = properties.getShutdownAwaitTerminationPeriod() != null
                ? properties.getShutdownAwaitTerminationPeriod()
                : Duration.ofSeconds(30);
        int awaitSec = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, awaitPeriod.toSeconds()));
        scheduler.setAwaitTerminationSeconds(awaitSec);
        scheduler.initialize();
        log.info("Initialized dedicated ThreadPoolTaskScheduler [localJobTaskScheduler] with pool size [{}] and prefix [{}]",
                properties.getPoolSize(), properties.getThreadNamePrefix());
        return scheduler;
    }

    /**
     * 单机定时任务执行 Worker 虚拟线程执行器装配分支（仅当 worker.mode 激活 JDK 21+ 虚拟线程时装配）
     */
    @Configuration(proxyBeanMethods = false)
    @Conditional(VirtualWorkerCondition.class)
    static class VirtualWorkerExecutorConfiguration {

        @Bean(name = "localJobWorkerExecutor")
        @ConditionalOnMissingBean(name = "localJobWorkerExecutor")
        public SimpleAsyncTaskExecutor localJobWorkerExecutor(JobLocalProperties properties) {
            AsyncPoolProperties pool = properties.getWorker()
                    .toAsyncPoolProperties(properties.getPoolSize(), properties.getShutdownAwaitTerminationPeriod());
            SimpleAsyncTaskExecutor executor = AsyncExecutorFactory.createVirtualExecutor("job-worker", pool);
            log.info("Initialized dedicated virtual-thread SimpleAsyncTaskExecutor [localJobWorkerExecutor] with prefix [{}]",
                    pool.getVirtualThreadNamePrefix());
            return executor;
        }
    }

    /**
     * 单机定时任务执行 Worker 平台线程池装配分支（默认/JDK 17 或显式 PLATFORM 模式装配）
     */
    @Configuration(proxyBeanMethods = false)
    @Conditional(PlatformWorkerCondition.class)
    static class PlatformWorkerExecutorConfiguration {

        @Bean(name = "localJobWorkerExecutor")
        @ConditionalOnMissingBean(name = "localJobWorkerExecutor")
        public ThreadPoolTaskExecutor localJobWorkerExecutor(JobLocalProperties properties) {
            AsyncPoolProperties pool = properties.getWorker()
                    .toAsyncPoolProperties(properties.getPoolSize(), properties.getShutdownAwaitTerminationPeriod());
            ThreadPoolTaskExecutor executor = AsyncExecutorFactory.createPlatformExecutor("job-worker", pool);
            log.info("Initialized dedicated ThreadPoolTaskExecutor [localJobWorkerExecutor] with core pool size [{}], max pool size [{}], queue capacity [{}] and prefix [{}]",
                    pool.getCorePoolSize(), pool.getMaxPoolSize(), pool.getQueueCapacity(), pool.getThreadNamePrefix());
            return executor;
        }
    }

    static class VirtualWorkerCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            boolean virtual = isVirtualWorkerActive(context.getEnvironment());
            return virtual
                    ? ConditionOutcome.match("localJobWorkerExecutor mode resolved to VIRTUAL")
                    : ConditionOutcome.noMatch("localJobWorkerExecutor mode resolved to PLATFORM");
        }
    }

    static class PlatformWorkerCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            boolean virtual = isVirtualWorkerActive(context.getEnvironment());
            return !virtual
                    ? ConditionOutcome.match("localJobWorkerExecutor mode resolved to PLATFORM")
                    : ConditionOutcome.noMatch("localJobWorkerExecutor mode resolved to VIRTUAL");
        }
    }

    private static boolean isVirtualWorkerActive(Environment environment) {
        AsyncExecutionMode mode = AsyncExecutionMode.AUTO;
        if (environment != null) {
            String rawMode = environment.getProperty("ateng.boot.job.local.worker.mode");
            if (rawMode != null && !rawMode.isBlank()) {
                try {
                    mode = AsyncExecutionMode.valueOf(rawMode.trim().toUpperCase());
                } catch (IllegalArgumentException ignored) {
                    mode = AsyncExecutionMode.AUTO;
                }
            }
        }
        AsyncPoolProperties probe = new AsyncPoolProperties();
        probe.setMode(mode);
        return AsyncExecutorFactory.isVirtualMode(probe, environment);
    }

    public record LocalJobIdentity(String namespace, String nodeId) {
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
     * Redis 轻量集群互斥锁自动装配（当类路径存在 StringRedisTemplate 且 cluster-lock.enabled=true 且非 JDBC 时装配；type=REDIS 缺失 Bean 启动期 Fail-Fast）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.job.local.cluster-lock", name = "enabled", havingValue = "true", matchIfMissing = true)
    @Conditional(NotJdbcClusterLockCondition.class)
    static class RedisJobClusterLockAutoConfiguration {

        @Bean
        @ConditionalOnMissingBean(JobClusterLockProvider.class)
        public JobClusterLockProvider redisJobClusterLockProvider(ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                                                   JobLocalProperties properties,
                                                                   ObjectProvider<LocalJobIdentity> identityProvider,
                                                                   Environment environment) {
            JobLocalProperties.ClusterLockProperties clusterLock = properties.getClusterLock() != null
                    ? properties.getClusterLock()
                    : new JobLocalProperties.ClusterLockProperties();
            LocalJobIdentity identity = identityProvider.getIfAvailable(() -> new LocalJobIdentity(
                    JobIdentitySupport.resolveNamespace(properties, environment),
                    JobIdentitySupport.resolveNodeId(properties)));
            if (ClusterLockType.LOCAL == clusterLock.getType()) {
                return new LocalJobClusterLockProvider(identity.nodeId());
            }
            StringRedisTemplate redisTemplate = redisTemplateProvider.getIfAvailable();
            if (redisTemplate == null) {
                if (ClusterLockType.REDIS == clusterLock.getType()) {
                    throw new IllegalStateException(
                            "ateng.boot.job.local.cluster-lock.type=REDIS requires a StringRedisTemplate bean, but none was found");
                }
                return new LocalJobClusterLockProvider(identity.nodeId());
            }
            String effectivePrefix = JobIdentitySupport.resolveNamespacedKeyPrefix(
                    clusterLock.getKeyPrefix(), JobIdentitySupport.DEFAULT_LOCK_KEY_PREFIX, identity.namespace());
            return new RedisJobClusterLockProvider(
                    redisTemplate,
                    effectivePrefix,
                    identity.nodeId(),
                    clusterLock.getDefaultLeaseTime()
            );
        }
    }

    /**
     * 纯 ANSI JDBC 轻量集群互斥锁自动装配（仅当显式配置 cluster-lock.type=JDBC 时装配，AUTO 绝不隐式选用 JDBC）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(JdbcTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.job.local.cluster-lock", name = "enabled", havingValue = "true", matchIfMissing = true)
    @Conditional(ExplicitJdbcClusterLockCondition.class)
    static class JdbcJobClusterLockAutoConfiguration {

        @Bean
        @ConditionalOnMissingBean(JobClusterLockProvider.class)
        public JobClusterLockProvider jdbcJobClusterLockProvider(ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
                                                                  ObjectProvider<PlatformTransactionManager> txManagerProvider,
                                                                  JobLocalProperties properties,
                                                                  ObjectProvider<LocalJobIdentity> identityProvider,
                                                                  Environment environment) {
            JdbcTemplate jdbcTemplate = jdbcTemplateProvider.getIfAvailable();
            if (jdbcTemplate == null) {
                throw new IllegalStateException(
                        "ateng.boot.job.local.cluster-lock.type=JDBC requires a JdbcTemplate bean, but none was found");
            }
            JobLocalProperties.ClusterLockProperties clusterLock = properties.getClusterLock() != null
                    ? properties.getClusterLock()
                    : new JobLocalProperties.ClusterLockProperties();
            JobLocalProperties.JdbcProperties jdbc = clusterLock.getJdbc() != null
                    ? clusterLock.getJdbc()
                    : new JobLocalProperties.JdbcProperties();
            LocalJobIdentity identity = identityProvider.getIfAvailable(() -> new LocalJobIdentity(
                    JobIdentitySupport.resolveNamespace(properties, environment),
                    JobIdentitySupport.resolveNodeId(properties)));
            return new JdbcJobClusterLockProvider(
                    jdbcTemplate,
                    jdbc.getTableName(),
                    identity.namespace(),
                    identity.nodeId(),
                    clusterLock.getDefaultLeaseTime(),
                    jdbc.isAutoCreateTable(),
                    txManagerProvider != null ? txManagerProvider.getIfAvailable() : null
            );
        }
    }

    static class ExplicitJdbcClusterLockCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String rawType = context.getEnvironment().getProperty("ateng.boot.job.local.cluster-lock.type");
            if (rawType != null && ClusterLockType.JDBC.name().equalsIgnoreCase(rawType.trim())) {
                return ConditionOutcome.match("cluster-lock.type is JDBC");
            }
            return ConditionOutcome.noMatch("cluster-lock.type is not JDBC");
        }
    }

    static class NotJdbcClusterLockCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String rawType = context.getEnvironment().getProperty("ateng.boot.job.local.cluster-lock.type");
            if (rawType != null && ClusterLockType.JDBC.name().equalsIgnoreCase(rawType.trim())) {
                return ConditionOutcome.noMatch("cluster-lock.type is JDBC");
            }
            return ConditionOutcome.match("cluster-lock.type is not JDBC");
        }
    }

    /**
     * 单机定时任务集群互斥锁 SPI 默认本地兜底或显式类型 Fail-Fast 校验 Bean
     *
     * @param properties 配置属性
     * @return JobClusterLockProvider
     */
    @Bean
    @ConditionalOnMissingBean(JobClusterLockProvider.class)
    public JobClusterLockProvider jobClusterLockProvider(JobLocalProperties properties,
                                                         ObjectProvider<LocalJobIdentity> identityProvider,
                                                         Environment environment) {
        JobLocalProperties.ClusterLockProperties clusterLock = properties != null && properties.getClusterLock() != null
                ? properties.getClusterLock()
                : new JobLocalProperties.ClusterLockProperties();
        if (clusterLock.isEnabled() && ClusterLockType.REDIS == clusterLock.getType()) {
            throw new IllegalStateException(
                    "ateng.boot.job.local.cluster-lock.type=REDIS requires spring-boot-starter-data-redis and StringRedisTemplate bean");
        }
        if (clusterLock.isEnabled() && ClusterLockType.JDBC == clusterLock.getType()) {
            throw new IllegalStateException(
                    "ateng.boot.job.local.cluster-lock.type=JDBC requires spring-jdbc and JdbcTemplate bean");
        }
        LocalJobIdentity identity = identityProvider.getIfAvailable(() -> new LocalJobIdentity(
                JobIdentitySupport.resolveNamespace(properties, environment),
                JobIdentitySupport.resolveNodeId(properties)));
        return new LocalJobClusterLockProvider(identity.nodeId());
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
                ApplicationEventPublisher eventPublisher,
                ObjectProvider<LocalJobIdentity> identityProvider,
                Environment environment) {
            LocalJobIdentity identity = identityProvider.getIfAvailable(() -> new LocalJobIdentity(
                    JobIdentitySupport.resolveNamespace(properties, environment),
                    JobIdentitySupport.resolveNodeId(properties)));
            String rawTopic = properties.getClusterSync() != null ? properties.getClusterSync().getTopic() : null;
            String effectiveTopic = JobIdentitySupport.resolveNamespacedTopic(
                    rawTopic, JobIdentitySupport.DEFAULT_SYNC_TOPIC, identity.namespace());
            return new RedisLocalJobClusterSyncProvider(
                    redisTemplate, properties.getClusterSync(), eventPublisher, effectiveTopic, identity.nodeId());
        }

        @Bean(name = "localJobClusterSyncRedisMessageListenerContainer", autowireCandidate = false)
        @ConditionalOnMissingBean(name = "localJobClusterSyncRedisMessageListenerContainer")
        @ConditionalOnBean(type = {
                "org.springframework.data.redis.connection.RedisConnectionFactory",
                "io.github.atengk.boot.job.local.sync.RedisLocalJobClusterSyncProvider"
        })
        public RedisMessageListenerContainer localJobClusterSyncRedisMessageListenerContainer(
                RedisConnectionFactory connectionFactory,
                RedisLocalJobClusterSyncProvider syncProvider,
                JobLocalProperties properties) {
            JobLocalProperties.ClusterSyncProperties syncProps = properties != null && properties.getClusterSync() != null
                    ? properties.getClusterSync()
                    : new JobLocalProperties.ClusterSyncProperties();
            int corePool = Math.max(1, syncProps.getListenerCorePoolSize());
            int maxPool = Math.max(corePool, syncProps.getListenerMaxPoolSize());
            int queueCap = Math.max(1, syncProps.getListenerQueueCapacity());

            ThreadPoolTaskExecutor listenerExecutor = new ThreadPoolTaskExecutor();
            listenerExecutor.setCorePoolSize(corePool);
            listenerExecutor.setMaxPoolSize(maxPool);
            listenerExecutor.setQueueCapacity(queueCap);
            listenerExecutor.setThreadNamePrefix("ateng-job-sync-");
            listenerExecutor.setDaemon(true);
            listenerExecutor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
            listenerExecutor.setWaitForTasksToCompleteOnShutdown(true);
            listenerExecutor.setAwaitTerminationSeconds(5);
            listenerExecutor.initialize();

            RedisMessageListenerContainer container = new RedisMessageListenerContainer() {
                @Override
                public void start() {
                    try {
                        super.start();
                    } catch (Throwable ex) {
                        if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                            throw (Error) ex;
                        }
                        log.warn("LocalJob cluster sync RedisMessageListenerContainer failed to start (Fail-Open degraded): {}",
                                ex.getMessage());
                    }
                }

                @Override
                public void destroy() throws Exception {
                    try {
                        super.destroy();
                    } finally {
                        listenerExecutor.shutdown();
                    }
                }
            };
            container.setConnectionFactory(connectionFactory);
            container.setTaskExecutor(listenerExecutor);
            container.setSubscriptionExecutor(listenerExecutor);
            container.setErrorHandler(t -> log.warn("LocalJob cluster sync listener container error: {}", t.getMessage()));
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
    public LocalJobClusterSyncProvider localJobClusterSyncProvider(JobLocalProperties properties,
                                                                   ObjectProvider<LocalJobIdentity> identityProvider,
                                                                   Environment environment) {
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
        LocalJobIdentity identity = identityProvider.getIfAvailable(() -> new LocalJobIdentity(
                JobIdentitySupport.resolveNamespace(properties, environment),
                JobIdentitySupport.resolveNodeId(properties)));
        String effectiveTopic = JobIdentitySupport.resolveNamespacedTopic(
                syncProps.getTopic(), JobIdentitySupport.DEFAULT_SYNC_TOPIC, identity.namespace());
        return new NoopLocalJobClusterSyncProvider(identity.nodeId(), effectiveTopic);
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
            @Qualifier("localJobWorkerExecutor") ObjectProvider<AsyncTaskExecutor> workerExecutorProvider,
            JobMetadataRepository metadataRepository,
            JobLogStorageProvider logStorageProvider,
            JobClusterLockProvider clusterLockProvider,
            JobLocalProperties properties,
            ObjectProvider<TenantProvider> tenantProviderProvider,
            ObjectProvider<LocalJobInterceptor> interceptorsProvider,
            ObjectProvider<LocalJobTimeoutFallbackHandler> timeoutFallbackHandlerProvider,
            ObjectProvider<LocalJobClusterSyncProvider> clusterSyncProviderHolder,
            ObjectProvider<LocalJobDynamicReloadHandler> dynamicReloadHandlerProvider,
            ObjectProvider<LocalJobIdentity> identityProvider,
            Environment environment) {
        TenantProvider tenantProvider = tenantProviderProvider.orderedStream()
                .filter(tp -> !(tp instanceof DefaultTenantProvider))
                .findFirst()
                .orElseGet(() -> tenantProviderProvider.getIfAvailable(DefaultTenantProvider::new));
        LocalJobIdentity identity = identityProvider.getIfAvailable(() -> new LocalJobIdentity(
                JobIdentitySupport.resolveNamespace(properties, environment),
                JobIdentitySupport.resolveNodeId(properties)));
        AsyncTaskExecutor workerExecutor = workerExecutorProvider.getIfAvailable();
        String workerMode = (workerExecutor instanceof SimpleAsyncTaskExecutor && isVirtualWorkerActive(environment))
                ? "VIRTUAL"
                : "PLATFORM";
        return new LocalJobRegistry(localJobTaskScheduler, workerExecutor,
                metadataRepository, logStorageProvider, clusterLockProvider, properties,
                tenantProvider,
                () -> interceptorsProvider != null ? interceptorsProvider.orderedStream().toList() : Collections.emptyList(),
                () -> timeoutFallbackHandlerProvider != null
                        ? timeoutFallbackHandlerProvider.orderedStream().findFirst().orElse(null)
                        : null,
                clusterSyncProviderHolder != null ? clusterSyncProviderHolder.getIfAvailable() : null,
                () -> dynamicReloadHandlerProvider != null
                        ? dynamicReloadHandlerProvider.orderedStream().findFirst().orElse(null)
                        : null,
                identity.namespace(),
                identity.nodeId(),
                workerMode);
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
            ObjectProvider<LocalJobRegistry> registryProvider,
            ObjectProvider<JobLocalProperties> propertiesProvider) {
        return new LocalJobAnnotationBeanPostProcessor(registryProvider, propertiesProvider);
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
     * Actuator 云原生健康探针自动装配（当类路径存在 HealthIndicator 且 health.enabled=true 时装配）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(HealthIndicator.class)
    @ConditionalOnProperty(prefix = "ateng.boot.job.local.health", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class LocalJobHealthAutoConfiguration {

        @Bean
        @ConditionalOnMissingBean(LocalJobHealthIndicator.class)
        public LocalJobHealthIndicator localJobHealthIndicator(
                JobLocalProperties properties,
                LocalJobRegistry localJobRegistry,
                ObjectProvider<LocalJobLifecycleManager> lifecycleManagerProvider,
                ObjectProvider<JobClusterLockProvider> clusterLockProviderHolder,
                ObjectProvider<LocalJobClusterSyncProvider> clusterSyncProviderHolder,
                @Qualifier("localJobWorkerExecutor") ObjectProvider<AsyncTaskExecutor> workerExecutorProvider) {
            return new LocalJobHealthIndicator(
                    properties,
                    localJobRegistry,
                    lifecycleManagerProvider != null ? lifecycleManagerProvider.getIfAvailable() : null,
                    clusterLockProviderHolder != null ? clusterLockProviderHolder.getIfAvailable() : null,
                    clusterSyncProviderHolder != null ? clusterSyncProviderHolder.getIfAvailable() : null,
                    workerExecutorProvider != null ? workerExecutorProvider.getIfAvailable() : null
            );
        }
    }

    /**
     * 任务异常失败与超时告警桥接自动装配（当 ateng.boot.job.local.alert.enabled=true 时装配）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(prefix = "ateng.boot.job.local.alert", name = "enabled", havingValue = "true")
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

        @Configuration(proxyBeanMethods = false)
        @ConditionalOnClass(StringRedisTemplate.class)
        static class RedisJobAlertStateStoreConfiguration {

            @Bean
            @ConditionalOnMissingBean(JobAlertStateStore.class)
            public JobAlertStateStore redisJobAlertStateStore(ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                                            JobLocalProperties properties,
                                                            ObjectProvider<LocalJobIdentity> identityProvider,
                                                            Environment environment) {
                JobLocalProperties.AntiStormProperties antiStorm = properties.getAlert() != null
                        && properties.getAlert().getAntiStorm() != null
                        ? properties.getAlert().getAntiStorm()
                        : new JobLocalProperties.AntiStormProperties();
                AlertStateStoreType storeType = antiStorm.getStoreType() != null
                        ? antiStorm.getStoreType()
                        : AlertStateStoreType.AUTO;
                if (storeType == AlertStateStoreType.LOCAL) {
                    return new InMemoryJobAlertStateStore();
                }
                JobLocalProperties.ClusterLockProperties clusterLock = properties.getClusterLock() != null
                        ? properties.getClusterLock()
                        : new JobLocalProperties.ClusterLockProperties();
                if (storeType == AlertStateStoreType.AUTO
                        && (!clusterLock.isEnabled() || clusterLock.getType() == ClusterLockType.LOCAL)) {
                    return new InMemoryJobAlertStateStore();
                }
                StringRedisTemplate redisTemplate = redisTemplateProvider.getIfAvailable();
                if (redisTemplate == null) {
                    if (storeType == AlertStateStoreType.REDIS) {
                        throw new IllegalStateException(
                                "ateng.boot.job.local.alert.anti-storm.store-type=REDIS requires a StringRedisTemplate bean, but none was found");
                    }
                    return new InMemoryJobAlertStateStore();
                }
                LocalJobIdentity identity = identityProvider.getIfAvailable(() -> new LocalJobIdentity(
                        JobIdentitySupport.resolveNamespace(properties, environment),
                        JobIdentitySupport.resolveNodeId(properties)));
                String effectivePrefix = JobIdentitySupport.resolveNamespacedKeyPrefix(
                        antiStorm.getKeyPrefix(), JobIdentitySupport.DEFAULT_ALERT_KEY_PREFIX, identity.namespace());
                return new RedisJobAlertStateStore(redisTemplate, effectivePrefix);
            }
        }

        @Bean
        @ConditionalOnMissingBean(JobAlertStateStore.class)
        public JobAlertStateStore jobAlertStateStore(JobLocalProperties properties) {
            JobLocalProperties.AntiStormProperties antiStorm = properties.getAlert() != null
                    && properties.getAlert().getAntiStorm() != null
                    ? properties.getAlert().getAntiStorm()
                    : new JobLocalProperties.AntiStormProperties();
            if (antiStorm.getStoreType() == AlertStateStoreType.REDIS) {
                throw new IllegalStateException(
                        "ateng.boot.job.local.alert.anti-storm.store-type=REDIS requires spring-boot-starter-data-redis and StringRedisTemplate bean");
            }
            return new InMemoryJobAlertStateStore();
        }

        @Bean
        @ConditionalOnMissingBean
        public AntiStormJobAlertAggregator antiStormJobAlertAggregator(JobAlertHandler jobAlertHandler,
                                                                       JobLocalProperties properties,
                                                                       ObjectProvider<JobAlertStateStore> stateStoreProvider) {
            JobLocalProperties.AntiStormProperties antiStorm = properties.getAlert() != null ? properties.getAlert().getAntiStorm() : null;
            if (antiStorm == null) {
                antiStorm = new JobLocalProperties.AntiStormProperties();
            }
            return new AntiStormJobAlertAggregator(
                    jobAlertHandler,
                    antiStorm.isEnabled(),
                    antiStorm.getSilenceWindow(),
                    antiStorm.isRecoveryNotice(),
                    stateStoreProvider.getIfAvailable(InMemoryJobAlertStateStore::new)
            );
        }

        @Bean
        @ConditionalOnMissingBean
        public LocalJobAlertListener localJobAlertListener(JobAlertHandler jobAlertHandler,
                                                           ObjectProvider<AntiStormJobAlertAggregator> antiStormAggregatorProvider,
                                                           JobLocalProperties properties,
                                                           ObjectProvider<LocalJobIdentity> identityProvider,
                                                           Environment environment) {
            LocalJobIdentity identity = identityProvider != null
                    ? identityProvider.getIfAvailable(() -> new LocalJobIdentity(
                    JobIdentitySupport.resolveNamespace(properties, environment),
                    JobIdentitySupport.resolveNodeId(properties)))
                    : new LocalJobIdentity(
                    JobIdentitySupport.resolveNamespace(properties, environment),
                    JobIdentitySupport.resolveNodeId(properties));
            boolean slowAlertEnabled = properties == null
                    || properties.getAlert() == null
                    || properties.getAlert().isSlowAlertEnabled();
            return new LocalJobAlertListener(
                    jobAlertHandler,
                    antiStormAggregatorProvider != null ? antiStormAggregatorProvider.getIfAvailable() : null,
                    identity.namespace(),
                    identity.nodeId(),
                    slowAlertEnabled
            );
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
