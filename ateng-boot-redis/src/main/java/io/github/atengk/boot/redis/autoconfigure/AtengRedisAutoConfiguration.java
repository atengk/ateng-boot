package io.github.atengk.boot.redis.autoconfigure;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.autoconfigure.AtengCoreAutoConfiguration;
import io.github.atengk.boot.core.context.ContextCopyingTaskDecorator;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.redis.atomic.RedisAtomicUtil;
import io.github.atengk.boot.redis.bloom.BloomFilterBootstrap;
import io.github.atengk.boot.redis.bloom.RedisBloomFilter;
import io.github.atengk.boot.redis.bloom.RedisBloomUtil;
import io.github.atengk.boot.redis.cache.JitterTtlFunction;
import io.github.atengk.boot.redis.cache.template.RedisCacheTemplate;
import io.github.atengk.boot.redis.cache.twolevel.TwoLevelCacheManager;
import io.github.atengk.boot.redis.delay.RedisDelayedQueue;
import io.github.atengk.boot.redis.delay.RedisDelayedQueueUtil;
import io.github.atengk.boot.redis.delay.bootstrap.DelayedQueueBootstrap;
import io.github.atengk.boot.redis.delay.spi.DelayedQueueFailureHandler;
import io.github.atengk.boot.redis.delay.spi.LoggingDelayedQueueFailureHandler;
import io.github.atengk.boot.redis.idempotent.RedisIdempotentTemplate;
import io.github.atengk.boot.redis.idempotent.RedisIdempotentUtil;
import io.github.atengk.boot.redis.idempotent.aspect.RedisIdempotentAspect;
import io.github.atengk.boot.redis.lock.aspect.DistributedLockAspect;
import io.github.atengk.boot.redis.lock.template.DistributedLockTemplate;
import io.github.atengk.boot.redis.lock.util.RedisLockUtil;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.pubsub.RedisMessagePublisher;
import io.github.atengk.boot.redis.pubsub.bootstrap.ChannelTopicBootstrap;
import io.github.atengk.boot.redis.pubsub.spi.LoggingPubSubFailureHandler;
import io.github.atengk.boot.redis.pubsub.spi.PubSubFailureHandler;
import io.github.atengk.boot.redis.ratelimit.RedisRateLimiterClient;
import io.github.atengk.boot.redis.ratelimit.RedisRateLimiterUtil;
import io.github.atengk.boot.redis.ratelimit.aspect.RedisRateLimitAspect;
import io.github.atengk.boot.redis.script.RedisScriptExecutor;
import io.github.atengk.boot.redis.semaphore.RedisSemaphoreTemplate;
import io.github.atengk.boot.redis.semaphore.RedisSemaphoreUtil;
import io.github.atengk.boot.redis.semaphore.aspect.RedisSemaphoreAspect;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import io.github.atengk.boot.redis.serializer.SafeCacheEnvelopeSerializer;
import io.github.atengk.boot.redis.serializer.SafeJsonJacksonCodec;
import io.github.atengk.boot.redis.stream.RedisStreamTemplate;
import io.github.atengk.boot.redis.stream.RedisStreamUtil;
import io.github.atengk.boot.redis.stream.bootstrap.StreamBootstrap;
import io.github.atengk.boot.redis.stream.spi.LoggingStreamFailureHandler;
import io.github.atengk.boot.redis.stream.spi.StreamFailureHandler;
import io.github.atengk.boot.redis.util.RedisConsumptionContext;
import io.github.atengk.boot.redis.util.RedisUtil;
import io.lettuce.core.ClientOptions;
import io.lettuce.core.SocketOptions;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.pool2.impl.GenericObjectPoolConfig;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.codec.JsonJacksonCodec;
import org.redisson.config.BaseConfig;
import org.redisson.config.BaseMasterSlaveServersConfig;
import org.redisson.config.ClusterServersConfig;
import org.redisson.config.Config;
import org.redisson.config.ReadMode;
import org.redisson.config.SentinelServersConfig;
import org.redisson.config.SingleServerConfig;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.cache.CacheAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.data.redis.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettucePoolingClientConfiguration;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Redis 增强基础设施与分布式协同自动装配类
 * <p>
 * 实现 Spring Data Redis (Lettuce) 与 Redisson 双核客户端融合装配，统一收敛：
 * <ul>
 *     <li>纯明文零 {@code @class} 安全序列化与递归白名单安全缓存信封；</li>
 *     <li>单机/URL/哨兵/集群/SSL 全拓扑 Redisson 零侵入映射与 Lettuce TCP KeepAlive/池化校验治理；</li>
 *     <li>受管线程池驱动的 {@link RedisMessageListenerContainer}（彻底取缔无界野线程）；</li>
 *     <li>全量静态门面单例初始化与容器销毁期 {@link DisposableBean} 对称解绑复位。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Slf4j
@AutoConfiguration
@AutoConfigureAfter(AtengCoreAutoConfiguration.class)
@AutoConfigureBefore({RedisAutoConfiguration.class, CacheAutoConfiguration.class})
@ConditionalOnClass({RedisOperations.class, RedissonClient.class})
@ConditionalOnProperty(prefix = "ateng.boot.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(RedisProperties.class)
public class AtengRedisAutoConfiguration {

    private static final String SCHEMA_PREFIX = "redis://";
    private static final String SCHEMA_SSL_PREFIX = "rediss://";

    /**
     * 同容器内共享的 Pub/Sub 实例唯一标识，用于 {@code publishWithEnvelope} 与 {@code @ChannelTopicListener(ignoreSelf = true)} 自回环过滤对齐
     */
    private final String pubSubInstanceId = IdUtil.fastSimpleUUID();

    /**
     * 装配默认空实现指标记录器（当类路径缺少 Micrometer 或关闭指标开关时兜底，保证零强依赖与注入安全）
     *
     * @return 空开销指标记录器
     */
    @Bean
    @ConditionalOnMissingBean(RedisMetricsRecorder.class)
    public RedisMetricsRecorder noopRedisMetricsRecorder() {
        return RedisMetricsRecorder.NOOP;
    }

    /**
     * 装配纯净明文无 {@code @class} 污染的安全 JSON 序列化器
     *
     * @return Redis 序列化器
     */
    @Bean
    @ConditionalOnMissingBean(name = "redisValueSerializer")
    public RedisSerializer<Object> redisValueSerializer() {
        return RedisSerializerFactory.createJsonSerializer(RedisSerializerFactory.sharedSafeObjectMapper());
    }

    /**
     * 装配面向 Spring Cache 的白名单递归安全类型信封序列化器
     * 自动探测 {@link SpringBootApplication} 根包并合入配置项 {@code ateng.boot.redis.cache.allowed-type-packages}
     *
     * @param redisProperties    Redis 配置属性
     * @param applicationContext Spring 应用上下文（可选，用于自动探测主应用根包）
     * @return 安全缓存信封序列化器
     */
    @Bean
    @ConditionalOnMissingBean(SafeCacheEnvelopeSerializer.class)
    public SafeCacheEnvelopeSerializer safeCacheEnvelopeSerializer(RedisProperties redisProperties,
                                                                   ObjectProvider<ApplicationContext> applicationContext) {
        RedisProperties.CacheProperties cacheProps = redisProperties.getCache();
        Set<String> allowedPackages = new LinkedHashSet<>();
        if (cacheProps != null && cacheProps.getAllowedTypePackages() != null) {
            allowedPackages.addAll(cacheProps.getAllowedTypePackages());
        }
        ApplicationContext ctx = applicationContext.getIfAvailable();
        if (ctx != null) {
            detectApplicationPackages(ctx, allowedPackages);
        }
        boolean envelopeEnabled = cacheProps == null || cacheProps.isTypeEnvelopeEnabled();
        return RedisSerializerFactory.createCacheEnvelopeSerializer(
                RedisSerializerFactory.sharedSafeObjectMapper(),
                envelopeEnabled,
                allowedPackages
        );
    }

    /**
     * 装配强类型 RedisTemplate，统一 Key/Value 序列化标准
     *
     * @param connectionFactory    Redis 连接工厂
     * @param redisValueSerializer 值序列化器
     * @return 配置完毕的 RedisTemplate
     */
    @Bean
    @ConditionalOnMissingBean(name = "redisTemplate")
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory,
                                                       @Qualifier("redisValueSerializer") RedisSerializer<Object> redisValueSerializer) {
        RedisTemplate<String, Object> template = new RedisTemplate<>();
        template.setConnectionFactory(connectionFactory);

        StringRedisSerializer stringSerializer = new StringRedisSerializer();
        template.setKeySerializer(stringSerializer);
        template.setHashKeySerializer(stringSerializer);

        template.setValueSerializer(redisValueSerializer);
        template.setHashValueSerializer(redisValueSerializer);

        template.afterPropertiesSet();
        return template;
    }

    /**
     * 装配全能 Redis 操作门面工具 RedisUtil
     *
     * @param redisTemplate   RedisTemplate 实例
     * @param redisProperties Redis 核心配置属性
     * @return RedisUtil 门面实例
     */
    @Bean
    @ConditionalOnMissingBean(RedisUtil.class)
    public RedisUtil redisUtil(RedisTemplate<String, Object> redisTemplate, RedisProperties redisProperties) {
        return new RedisUtil(redisTemplate, redisProperties);
    }

    /**
     * 装配受管原子 Lua 脚本执行器 RedisScriptExecutor（有界 LRU 缓存防 OOM + 智能参数编码）
     *
     * @param redisTemplate   RedisTemplate 实例
     * @param redisProperties Redis 核心配置属性
     * @return RedisScriptExecutor 执行器门面
     */
    @Bean
    @ConditionalOnMissingBean(RedisScriptExecutor.class)
    public RedisScriptExecutor redisScriptExecutor(RedisTemplate<String, Object> redisTemplate,
                                                   RedisProperties redisProperties) {
        int maxCacheSize = (redisProperties != null && redisProperties.getScript() != null)
                ? redisProperties.getScript().getMaxCacheSize()
                : RedisScriptExecutor.DEFAULT_MAX_CACHE_SIZE;
        return new RedisScriptExecutor(redisTemplate, RedisSerializerFactory.sharedSafeObjectMapper(), maxCacheSize);
    }

    /**
     * 装配受管分布式信号量执行模板 RedisSemaphoreTemplate 并初始化 RedisSemaphoreUtil 静态门面
     */
    @Bean
    @ConditionalOnMissingBean(RedisSemaphoreTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.semaphore", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisSemaphoreTemplate redisSemaphoreTemplate(RedissonClient redissonClient,
                                                         RedisProperties redisProperties,
                                                         ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        RedisSemaphoreTemplate template = new RedisSemaphoreTemplate(
                redissonClient, redisProperties, metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP));
        RedisSemaphoreUtil.init(template);
        return template;
    }

    /**
     * 装配声明式分布式信号量 AOP 切面 RedisSemaphoreAspect（顺序 HIGHEST_PRECEDENCE + 350）
     */
    @Bean
    @ConditionalOnMissingBean(RedisSemaphoreAspect.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.semaphore", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisSemaphoreAspect redisSemaphoreAspect(RedisSemaphoreTemplate redisSemaphoreTemplate,
                                                     RedisProperties redisProperties) {
        return new RedisSemaphoreAspect(redisSemaphoreTemplate, redisProperties);
    }

    /**
     * 装配分布式业务级防重幂等模板 RedisIdempotentTemplate 并初始化 RedisIdempotentUtil 门面
     */
    @Bean
    @ConditionalOnMissingBean(RedisIdempotentTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.idempotent", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisIdempotentTemplate redisIdempotentTemplate(RedissonClient redissonClient,
                                                           RedisProperties redisProperties,
                                                           SafeCacheEnvelopeSerializer safeCacheEnvelopeSerializer,
                                                           ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        RedisIdempotentTemplate template = new RedisIdempotentTemplate(
                redissonClient,
                redisProperties,
                safeCacheEnvelopeSerializer,
                metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP)
        );
        RedisIdempotentUtil.init(template);
        return template;
    }

    /**
     * 装配声明式分布式防重幂等切面 RedisIdempotentAspect（顺序 HIGHEST_PRECEDENCE + 300）
     */
    @Bean
    @ConditionalOnMissingBean(RedisIdempotentAspect.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.idempotent", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisIdempotentAspect redisIdempotentAspect(RedisIdempotentTemplate redisIdempotentTemplate,
                                                       RedisProperties redisProperties) {
        return new RedisIdempotentAspect(redisIdempotentTemplate, redisProperties);
    }

    /**
     * 装配编程式分布式锁执行模板 DistributedLockTemplate 并初始化 RedisLockUtil 门面
     */
    @Bean
    @ConditionalOnMissingBean(DistributedLockTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.lock", name = "enabled", havingValue = "true", matchIfMissing = true)
    public DistributedLockTemplate distributedLockTemplate(RedissonClient redissonClient,
                                                           RedisProperties redisProperties,
                                                           ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        DistributedLockTemplate template = new DistributedLockTemplate(
                redissonClient, redisProperties, metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP));
        RedisLockUtil.init(template);
        return template;
    }

    /**
     * 装配声明式分布式锁切面 DistributedLockAspect（顺序 HIGHEST_PRECEDENCE + 400）
     */
    @Bean
    @ConditionalOnMissingBean(DistributedLockAspect.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.lock", name = "enabled", havingValue = "true", matchIfMissing = true)
    public DistributedLockAspect distributedLockAspect(DistributedLockTemplate distributedLockTemplate,
                                                       RedisProperties redisProperties) {
        return new DistributedLockAspect(distributedLockTemplate, redisProperties);
    }

    /**
     * 容器单例初始化完成后，统一将容器中最终生效的受管模板绑定至各全局静态操作门面，
     * 并在容器销毁时对称清理释放静态引用，杜绝僵尸客户端引用泄漏与跨测试上下文污染
     */
    @Bean
    @ConditionalOnMissingBean(name = "redisStaticFacadesInitializer")
    public RedisStaticFacadesLifecycle redisStaticFacadesInitializer(
            ObjectProvider<RedisUtil> redisUtilProvider,
            ObjectProvider<RedisAtomicUtil> atomicUtilProvider,
            ObjectProvider<RedisBloomFilter> bloomFilterProvider,
            ObjectProvider<RedisSemaphoreTemplate> semaphoreTemplateProvider,
            ObjectProvider<DistributedLockTemplate> lockTemplateProvider,
            ObjectProvider<RedisIdempotentTemplate> idempotentTemplateProvider,
            ObjectProvider<RedisRateLimiterClient> rateLimiterClientProvider,
            ObjectProvider<RedisStreamTemplate> streamTemplateProvider,
            ObjectProvider<RedisDelayedQueue> delayedQueueProvider) {
        return new RedisStaticFacadesLifecycle(
                redisUtilProvider,
                atomicUtilProvider,
                bloomFilterProvider,
                semaphoreTemplateProvider,
                lockTemplateProvider,
                idempotentTemplateProvider,
                rateLimiterClientProvider,
                streamTemplateProvider,
                delayedQueueProvider
        );
    }

    /**
     * 装配编程式延时队列门面 RedisDelayedQueue
     */
    @Bean
    @ConditionalOnMissingBean(RedisDelayedQueue.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.delay-queue", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisDelayedQueue redisDelayedQueue(RedissonClient redissonClient,
                                               RedisProperties redisProperties,
                                               ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        return new RedisDelayedQueue(redissonClient, RedisSerializerFactory.sharedSafeObjectMapper(),
                redisProperties, metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP));
    }

    /**
     * 装配延时队列默认消费失败处理器 LoggingDelayedQueueFailureHandler
     */
    @Bean
    @ConditionalOnMissingBean(DelayedQueueFailureHandler.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.delay-queue", name = "enabled", havingValue = "true", matchIfMissing = true)
    public DelayedQueueFailureHandler delayedQueueFailureHandler() {
        return new LoggingDelayedQueueFailureHandler();
    }

    /**
     * 装配声明式延时队列容器生命周期调度器 DelayedQueueBootstrap
     */
    @Bean
    @ConditionalOnMissingBean(DelayedQueueBootstrap.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.delay-queue", name = "enabled", havingValue = "true", matchIfMissing = true)
    public DelayedQueueBootstrap delayedQueueBootstrap(RedisDelayedQueue redisDelayedQueue,
                                                       RedisProperties redisProperties,
                                                       ObjectProvider<DelayedQueueFailureHandler> failureHandlerProvider,
                                                       ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        return new DelayedQueueBootstrap(redisDelayedQueue, RedisSerializerFactory.sharedSafeObjectMapper(),
                redisProperties, failureHandlerProvider.getIfAvailable(),
                metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP));
    }

    /**
     * 装配受管线程池驱动的 Redis 主题消息监听容器 RedisMessageListenerContainer（按需懒加载）
     * 显式绑定有界受管线程池与统一异常处理器，彻底杜绝默认 {@code SimpleAsyncTaskExecutor} 每消息创建无界野线程隐患
     */
    @Bean
    @Primary
    @Lazy
    @ConditionalOnMissingBean(RedisMessageListenerContainer.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.pub-sub", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisMessageListenerContainer redisMessageListenerContainer(RedisConnectionFactory connectionFactory,
                                                                       RedisProperties redisProperties) {
        RedisProperties.PubSubProperties pubSubProps = redisProperties.getPubSub();
        int concurrency = pubSubProps != null ? Math.max(1, pubSubProps.getConcurrency()) : 4;
        int queueCapacity = pubSubProps != null ? Math.max(0, pubSubProps.getQueueCapacity()) : 1024;
        int shutdownSec = (pubSubProps != null && pubSubProps.getShutdownTimeout() != null)
                ? (int) Math.min(Integer.MAX_VALUE, Math.max(0L, pubSubProps.getShutdownTimeout().toSeconds()))
                : 15;

        ThreadPoolTaskExecutor managedExecutor = new ThreadPoolTaskExecutor();
        managedExecutor.setCorePoolSize(concurrency);
        managedExecutor.setMaxPoolSize(Math.max(concurrency, concurrency * 2));
        managedExecutor.setQueueCapacity(queueCapacity);
        managedExecutor.setThreadNamePrefix("ateng-redis-pubsub-");
        managedExecutor.setDaemon(true);
        managedExecutor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        managedExecutor.setWaitForTasksToCompleteOnShutdown(true);
        managedExecutor.setAwaitTerminationSeconds(shutdownSec);
        managedExecutor.setTaskDecorator(new ContextCopyingTaskDecorator());
        managedExecutor.initialize();

        RedisMessageListenerContainer container = new ManagedRedisMessageListenerContainer(managedExecutor);
        container.setConnectionFactory(connectionFactory);
        container.setTaskExecutor(managedExecutor);
        container.setSubscriptionExecutor(managedExecutor);
        container.setErrorHandler(ex -> {
            try {
                log.error("ateng-boot-redis: Pub/Sub 监听容器分发消息发生未捕获异常: {}", ex.getMessage(), ex);
            } finally {
                RedisConsumptionContext.clearAll();
            }
        });
        return container;
    }

    /**
     * 装配 Pub/Sub 默认消费失败处理器 LoggingPubSubFailureHandler
     */
    @Bean
    @ConditionalOnMissingBean(PubSubFailureHandler.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.pub-sub", name = "enabled", havingValue = "true", matchIfMissing = true)
    public PubSubFailureHandler pubSubFailureHandler() {
        return new LoggingPubSubFailureHandler();
    }

    /**
     * 装配轻量 Pub/Sub 广播消息发布与动态监听门面 RedisMessagePublisher
     */
    @Bean
    @ConditionalOnMissingBean(RedisMessagePublisher.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.pub-sub", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisMessagePublisher redisMessagePublisher(RedisTemplate<String, Object> redisTemplate,
                                                       ObjectProvider<RedisMessageListenerContainer> containerProvider,
                                                       RedisProperties redisProperties,
                                                       ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        // 传入延迟 ObjectProvider，确保仅使用 publish 能力时绝不提前触发 @Lazy 监听容器实例化
        return new RedisMessagePublisher(redisTemplate, containerProvider,
                redisProperties, RedisSerializerFactory.sharedSafeObjectMapper(),
                metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP), pubSubInstanceId);
    }

    /**
     * 装配声明式 Redis Pub/Sub 广播主题生命周期调度器 ChannelTopicBootstrap
     */
    @Bean
    @ConditionalOnMissingBean(ChannelTopicBootstrap.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.pub-sub", name = "enabled", havingValue = "true", matchIfMissing = true)
    public ChannelTopicBootstrap channelTopicBootstrap(ObjectProvider<RedisMessageListenerContainer> containerProvider,
                                                       RedisProperties redisProperties,
                                                       ObjectProvider<PubSubFailureHandler> failureHandlerProvider,
                                                       ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        return new ChannelTopicBootstrap(containerProvider, RedisSerializerFactory.sharedSafeObjectMapper(),
                redisProperties, failureHandlerProvider.getIfAvailable(),
                metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP), pubSubInstanceId);
    }

    /**
     * 装配生产级 Redis 5.0+ Stream 流式消息操作门面 RedisStreamTemplate
     */
    @Bean
    @ConditionalOnMissingBean(RedisStreamTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.stream", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisStreamTemplate redisStreamTemplate(RedisTemplate<String, Object> redisTemplate,
                                                   RedisProperties redisProperties,
                                                   ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        RedisStreamTemplate template = new RedisStreamTemplate(redisTemplate,
                RedisSerializerFactory.sharedSafeObjectMapper(), redisProperties,
                metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP));
        RedisStreamUtil.init(template);
        return template;
    }

    /**
     * 装配 Redis Stream 默认消费失败终态处理器 LoggingStreamFailureHandler
     */
    @Bean
    @ConditionalOnMissingBean(StreamFailureHandler.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.stream", name = "enabled", havingValue = "true", matchIfMissing = true)
    public StreamFailureHandler streamFailureHandler() {
        return new LoggingStreamFailureHandler();
    }

    /**
     * 装配声明式 Redis Stream 消费组容器调度器 StreamBootstrap
     */
    @Bean
    @ConditionalOnMissingBean(StreamBootstrap.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.stream", name = "enabled", havingValue = "true", matchIfMissing = true)
    public StreamBootstrap streamBootstrap(RedisStreamTemplate redisStreamTemplate,
                                           RedisProperties redisProperties,
                                           ObjectProvider<StreamFailureHandler> failureHandlerProvider,
                                           ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        return new StreamBootstrap(redisStreamTemplate, RedisSerializerFactory.sharedSafeObjectMapper(),
                redisProperties, failureHandlerProvider.getIfAvailable(),
                metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP));
    }

    /**
     * 装配分布式业务级并发限流客户端 RedisRateLimiterClient 并初始化 RedisRateLimiterUtil 静态门面
     */
    @Bean
    @ConditionalOnMissingBean(RedisRateLimiterClient.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.ratelimit", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisRateLimiterClient redisRateLimiterClient(RedissonClient redissonClient,
                                                         RedisProperties redisProperties,
                                                         ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        RedisRateLimiterClient client = new RedisRateLimiterClient(
                redissonClient, redisProperties, metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP));
        RedisRateLimiterUtil.init(client);
        return client;
    }

    /**
     * 装配声明式分布式限流 AOP 切面 RedisRateLimitAspect（顺序 HIGHEST_PRECEDENCE + 200，最外层拦洪峰）
     */
    @Bean
    @ConditionalOnMissingBean(RedisRateLimitAspect.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.ratelimit", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisRateLimitAspect redisRateLimitAspect(RedisRateLimiterClient redisRateLimiterClient,
                                                     RedisProperties redisProperties) {
        return new RedisRateLimitAspect(redisRateLimiterClient, redisProperties);
    }

    /**
     * 装配分布式原子自增、发号与滑动窗口工具 RedisAtomicUtil
     */
    @Bean
    @ConditionalOnMissingBean(RedisAtomicUtil.class)
    public RedisAtomicUtil redisAtomicUtil(RedisTemplate<String, Object> redisTemplate, RedisProperties redisProperties) {
        return new RedisAtomicUtil(redisTemplate, redisProperties);
    }

    /**
     * 装配分布式布隆过滤器操作门面 RedisBloomFilter
     */
    @Bean
    @ConditionalOnMissingBean(RedisBloomFilter.class)
    public RedisBloomFilter redisBloomFilter(RedissonClient redissonClient,
                                             RedisProperties redisProperties,
                                             ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        return new RedisBloomFilter(redissonClient, redisProperties,
                metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP));
    }

    /**
     * 装配分布式布隆过滤器声明式预热调度器 BloomFilterBootstrap
     */
    @Bean
    @ConditionalOnMissingBean(BloomFilterBootstrap.class)
    public BloomFilterBootstrap bloomFilterBootstrap(RedisBloomFilter redisBloomFilter, RedisProperties redisProperties) {
        return new BloomFilterBootstrap(redisBloomFilter, redisProperties);
    }

    /**
     * 装配工业级增强 RedisCacheManager，支持独立 TTL、安全 NullValue 哨兵、递归白名单类型信封与随机抖动防雪崩
     */
    @Bean
    @ConditionalOnMissingBean(RedisCacheManager.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.cache", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisCacheManager redisCacheManager(RedisConnectionFactory connectionFactory,
                                               RedisProperties redisProperties,
                                               SafeCacheEnvelopeSerializer safeCacheEnvelopeSerializer) {
        RedisProperties.CacheProperties cacheProps = redisProperties.getCache();

        // 1. 构建基准默认配置（安全缓存类型信封 + 显式 NullValue 哨兵，彻底消除 POJO ClassCastException 与 NullValue 序列化崩溃）
        RedisCacheConfiguration defaultConfig = RedisCacheConfiguration.defaultCacheConfig()
                .serializeKeysWith(RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()))
                .serializeValuesWith(RedisSerializationContext.SerializationPair.fromSerializer(safeCacheEnvelopeSerializer));

        // 注入全局 key-prefix 前缀（非空时挂载，空时严格保持原生 cacheName:: 行为）
        if (StringUtils.hasText(redisProperties.getKeyPrefix())) {
            defaultConfig = defaultConfig.computePrefixWith(cacheName -> redisProperties.buildKey(cacheName + "::"));
        }

        // 2. 注入带随机抖动的 TtlFunction
        Duration defaultTtl = cacheProps.getDefaultTtl();
        Duration nullTtl = cacheProps.getNullTtl();
        Duration maxJitter = cacheProps.getMaxJitter();
        boolean jitterEnabled = cacheProps.isJitterEnabled();

        defaultConfig = defaultConfig.entryTtl(new JitterTtlFunction(defaultTtl, nullTtl, maxJitter, jitterEnabled));

        // 3. 空值缓存防穿透配置
        if (!cacheProps.isCacheNullValues()) {
            defaultConfig = defaultConfig.disableCachingNullValues();
        }

        // 4. 针对不同 cacheName 注入独立个性化 TTL 配置
        Map<String, RedisCacheConfiguration> initialCacheConfigs = new HashMap<>();
        if (!CollectionUtils.isEmpty(cacheProps.getExpires())) {
            for (Map.Entry<String, Duration> entry : cacheProps.getExpires().entrySet()) {
                String cacheName = entry.getKey();
                Duration specificTtl = entry.getValue();
                if (!StringUtils.hasText(cacheName) || specificTtl == null) {
                    continue;
                }
                RedisCacheConfiguration specificConfig = defaultConfig.entryTtl(
                        new JitterTtlFunction(specificTtl, nullTtl, maxJitter, jitterEnabled)
                );
                initialCacheConfigs.put(cacheName, specificConfig);
            }
        }

        return RedisCacheManager.builder(connectionFactory)
                .cacheDefaults(defaultConfig)
                .withInitialCacheConfigurations(initialCacheConfigs)
                .build();
    }

    /**
     * 装配全景缓存防击穿、防穿透、防雪崩安全执行模板 RedisCacheTemplate
     */
    @Bean
    @ConditionalOnMissingBean(RedisCacheTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.cache", name = "enabled", havingValue = "true", matchIfMissing = true)
    public RedisCacheTemplate redisCacheTemplate(RedisTemplate<String, Object> redisTemplate,
                                                 RedissonClient redissonClient,
                                                 RedisProperties redisProperties,
                                                 ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        return new RedisCacheTemplate(redisTemplate, redissonClient,
                RedisSerializerFactory.sharedSafeObjectMapper(), redisProperties,
                metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP));
    }

    /**
     * 装配内存+Redis 生产级两级缓存管理器 TwoLevelCacheManager
     */
    @Bean
    @Primary
    @ConditionalOnMissingBean(TwoLevelCacheManager.class)
    @ConditionalOnProperty(prefix = "ateng.boot.redis.two-level", name = "enabled", havingValue = "true")
    public TwoLevelCacheManager twoLevelCacheManager(RedisTemplate<String, Object> redisTemplate,
                                                     RedisProperties redisProperties,
                                                     ObjectProvider<RedisMessageListenerContainer> containerProvider,
                                                     SafeCacheEnvelopeSerializer safeCacheEnvelopeSerializer,
                                                     ObjectProvider<RedisMetricsRecorder> metricsProvider) {
        return new TwoLevelCacheManager(redisTemplate, redisProperties,
                resolveListenerContainer(containerProvider),
                safeCacheEnvelopeSerializer,
                metricsProvider.getIfAvailable(() -> RedisMetricsRecorder.NOOP));
    }

    /**
     * 自动装配原生 RedissonClient，零侵入无缝继承 Spring Boot 官方 spring.data.redis.* 配置（含 URL/Sentinel/Cluster/SSL Bundles）
     */
    @Bean(destroyMethod = "shutdown")
    @ConditionalOnMissingBean(RedissonClient.class)
    public RedissonClient redissonClient(org.springframework.boot.autoconfigure.data.redis.RedisProperties springRedisProperties,
                                         RedisProperties atengProperties,
                                         ResourceLoader resourceLoader,
                                         ObjectProvider<SslBundles> sslBundlesProvider) throws IOException {
        Config config;
        boolean loadedFromExternalFile = false;

        // 1. 若显式指定了 Redisson 外部配置文件，优先从文件加载（保留外部显式配置的 Codec，不强行覆写）
        String configFile = atengProperties.getRedisson().getConfig();
        if (StringUtils.hasText(configFile)) {
            Resource resource = resourceLoader.getResource(configFile);
            try (InputStream inputStream = resource.getInputStream()) {
                config = Config.fromYAML(inputStream);
            }
            loadedFromExternalFile = true;
            applyLockWatchdogTimeout(config, atengProperties);
        } else {
            // 2. 否则自动解析 Spring 官方数据源配置与 SSL Bundles 进行全量映射
            config = createRedissonConfigFromSpringProperties(
                    springRedisProperties, atengProperties, sslBundlesProvider.getIfAvailable());
        }

        // 3. 配置线程模型
        if (atengProperties.getRedisson().getThreads() > 0) {
            config.setThreads(atengProperties.getRedisson().getThreads());
        }
        if (atengProperties.getRedisson().getNettyThreads() > 0) {
            config.setNettyThreads(atengProperties.getRedisson().getNettyThreads());
        }

        // 4. 统一 Redisson Codec 为零 @class 的 SafeJsonJacksonCodec（仅在未由外部文件显式指定 Codec 时装配）
        if (!loadedFromExternalFile || config.getCodec() == null) {
            ObjectMapper safeMapper = RedisSerializerFactory.sharedSafeObjectMapper();
            if (atengProperties.getRedisson().isAllowPolymorphicCodec()) {
                log.warn("[AtengRedis] 已显式开启 ateng.boot.redis.redisson.allow-polymorphic-codec=true，回退至启用 @class 多态的 Redisson 原生 JsonJacksonCodec（存在反序列化安全风险，仅限历史数据过渡使用，迁移完成后请及时关闭）");
                config.setCodec(new JsonJacksonCodec(safeMapper));
            } else {
                config.setCodec(new SafeJsonJacksonCodec(safeMapper));
            }
        }

        return Redisson.create(config);
    }

    /**
     * 根据 Spring 官方 RedisProperties 映射构建 Redisson Config（兼容旧签名）
     */
    Config createRedissonConfigFromSpringProperties(org.springframework.boot.autoconfigure.data.redis.RedisProperties properties) {
        return createRedissonConfigFromSpringProperties(properties, new RedisProperties(), null);
    }

    /**
     * 根据 Spring 官方 RedisProperties 与 ateng 扩展配置映射构建 Redisson Config（兼容旧签名）
     */
    Config createRedissonConfigFromSpringProperties(org.springframework.boot.autoconfigure.data.redis.RedisProperties properties,
                                                    RedisProperties atengProperties) {
        return createRedissonConfigFromSpringProperties(properties, atengProperties, null);
    }

    /**
     * 根据 Spring 官方 RedisProperties、ateng 扩展配置与可选 Spring Boot SslBundles 全量映射构建 Redisson Config
     */
    Config createRedissonConfigFromSpringProperties(org.springframework.boot.autoconfigure.data.redis.RedisProperties properties,
                                                    RedisProperties atengProperties,
                                                    SslBundles sslBundles) {
        Config config = new Config();
        applyLockWatchdogTimeout(config, atengProperties);
        boolean isSsl = properties.getSsl() != null && properties.getSsl().isEnabled();
        String prefix = isSsl ? SCHEMA_SSL_PREFIX : SCHEMA_PREFIX;
        RedisProperties.RedissonProperties rp = (atengProperties != null && atengProperties.getRedisson() != null)
                ? atengProperties.getRedisson()
                : new RedisProperties.RedissonProperties();

        // 1. 集群模式 (Cluster)
        if (properties.getCluster() != null && !CollectionUtils.isEmpty(properties.getCluster().getNodes())) {
            ClusterServersConfig clusterServersConfig = config.useClusterServers();
            List<String> nodeAddresses = new ArrayList<>();
            for (String node : properties.getCluster().getNodes()) {
                if (StringUtils.hasText(node)) {
                    nodeAddresses.add(formatAddress(prefix, node.trim()));
                }
            }
            Assert.notEmpty(nodeAddresses, "spring.data.redis.cluster.nodes 不能为空");
            clusterServersConfig.setNodeAddresses(nodeAddresses);
            applyBaseServerConfig(clusterServersConfig, properties, rp, sslBundles, null, null);
            applyMasterSlaveConfig(clusterServersConfig, rp);
            if (rp.getScanInterval() != null) {
                clusterServersConfig.setScanInterval(safeDurationMillis(rp.getScanInterval(), "redisson.scanInterval"));
            }
            return config;
        }

        // 2. 哨兵模式 (Sentinel)
        if (properties.getSentinel() != null && StringUtils.hasText(properties.getSentinel().getMaster())) {
            SentinelServersConfig sentinelServersConfig = config.useSentinelServers();
            sentinelServersConfig.setMasterName(properties.getSentinel().getMaster());
            sentinelServersConfig.setDatabase(properties.getDatabase());
            List<String> sentinelNodes = properties.getSentinel().getNodes();
            Assert.notEmpty(sentinelNodes, "spring.data.redis.sentinel.nodes 不能为空");
            for (String node : sentinelNodes) {
                if (StringUtils.hasText(node)) {
                    sentinelServersConfig.addSentinelAddress(formatAddress(prefix, node.trim()));
                }
            }
            if (StringUtils.hasText(properties.getSentinel().getUsername())) {
                sentinelServersConfig.setSentinelUsername(properties.getSentinel().getUsername());
            }
            if (StringUtils.hasText(properties.getSentinel().getPassword())) {
                sentinelServersConfig.setSentinelPassword(properties.getSentinel().getPassword());
            }
            applyBaseServerConfig(sentinelServersConfig, properties, rp, sslBundles, null, null);
            applyMasterSlaveConfig(sentinelServersConfig, rp);
            if (rp.getScanInterval() != null) {
                sentinelServersConfig.setScanInterval(safeDurationMillis(rp.getScanInterval(), "redisson.scanInterval"));
            }
            return config;
        }

        // 3. 单机模式 (Single Server, 默认兜底；完整解析 spring.data.redis.url 中的 user:pass@host:port/db)
        SingleServerConfig singleServerConfig = config.useSingleServer();
        String urlUsername = null;
        String urlPassword = null;
        Integer urlDatabase = null;

        if (StringUtils.hasText(properties.getUrl())) {
            ParsedRedisUrl parsed = parseRedisUrl(properties.getUrl().trim(), prefix);
            singleServerConfig.setAddress(parsed.address());
            urlUsername = parsed.username();
            urlPassword = parsed.password();
            urlDatabase = parsed.database();
        } else {
            String host = StringUtils.hasText(properties.getHost()) ? properties.getHost().trim() : "localhost";
            int port = properties.getPort() != 0 ? properties.getPort() : 6379;
            singleServerConfig.setAddress(formatAddress(prefix, host + ":" + port));
        }
        singleServerConfig.setDatabase(urlDatabase != null ? urlDatabase : properties.getDatabase());
        applyBaseServerConfig(singleServerConfig, properties, rp, sslBundles, urlUsername, urlPassword);
        if (rp.getConnectionPoolSize() > 0) {
            singleServerConfig.setConnectionPoolSize(rp.getConnectionPoolSize());
        }
        if (rp.getConnectionMinimumIdleSize() > 0) {
            singleServerConfig.setConnectionMinimumIdleSize(rp.getConnectionMinimumIdleSize());
        }
        if (rp.getSubscriptionConnectionPoolSize() > 0) {
            singleServerConfig.setSubscriptionConnectionPoolSize(rp.getSubscriptionConnectionPoolSize());
        }

        return config;
    }

    private void applyLockWatchdogTimeout(Config config, RedisProperties atengProperties) {
        if (config == null || atengProperties == null) {
            return;
        }
        Duration lockOverride = atengProperties.getLock() != null
                ? atengProperties.getLock().getWatchdogTimeout()
                : null;
        Duration redissonDefault = atengProperties.getRedisson() != null
                ? atengProperties.getRedisson().getLockWatchdogTimeout()
                : null;
        Duration effectiveTimeout = lockOverride != null ? lockOverride : redissonDefault;
        if (effectiveTimeout != null) {
            long timeoutMillis = effectiveTimeout.toMillis();
            Assert.isTrue(timeoutMillis > 0, "lockWatchdogTimeout 必须大于 0ms");
            config.setLockWatchdogTimeout(timeoutMillis);
        }
    }

    private void applyBaseServerConfig(BaseConfig<?> serverConfig,
                                       org.springframework.boot.autoconfigure.data.redis.RedisProperties properties,
                                       RedisProperties.RedissonProperties rp,
                                       SslBundles sslBundles,
                                       String urlUsername,
                                       String urlPassword) {
        String effectivePassword = StringUtils.hasText(urlPassword) ? urlPassword : properties.getPassword();
        String effectiveUsername = StringUtils.hasText(urlUsername) ? urlUsername : properties.getUsername();
        if (StringUtils.hasText(effectivePassword)) {
            serverConfig.setPassword(effectivePassword);
        }
        if (StringUtils.hasText(effectiveUsername)) {
            serverConfig.setUsername(effectiveUsername);
        }
        if (StringUtils.hasText(properties.getClientName())) {
            serverConfig.setClientName(properties.getClientName());
        }
        if (properties.getTimeout() != null && !properties.getTimeout().isNegative()) {
            serverConfig.setTimeout(safeDurationMillis(properties.getTimeout(), "spring.data.redis.timeout"));
        }
        if (properties.getConnectTimeout() != null && !properties.getConnectTimeout().isNegative()) {
            serverConfig.setConnectTimeout(safeDurationMillis(properties.getConnectTimeout(), "spring.data.redis.connect-timeout"));
        }
        if (rp.getPingConnectionInterval() != null && !rp.getPingConnectionInterval().isNegative()) {
            serverConfig.setPingConnectionInterval(safeDurationMillis(rp.getPingConnectionInterval(), "redisson.pingConnectionInterval"));
        }
        if (rp.getRetryAttempts() > 0) {
            serverConfig.setRetryAttempts(rp.getRetryAttempts());
        }
        if (rp.getRetryInterval() != null && !rp.getRetryInterval().isNegative()) {
            serverConfig.setRetryInterval(safeDurationMillis(rp.getRetryInterval(), "redisson.retryInterval"));
        }
        if (rp.getSslEnableEndpointIdentification() != null) {
            serverConfig.setSslEnableEndpointIdentification(rp.getSslEnableEndpointIdentification());
        }
        // Spring Boot 3.3 SslBundles 透明桥接
        if (properties.getSsl() != null && StringUtils.hasText(properties.getSsl().getBundle()) && sslBundles != null) {
            SslBundle bundle = sslBundles.getBundle(properties.getSsl().getBundle());
            if (bundle != null && bundle.getManagers() != null) {
                if (bundle.getManagers().getTrustManagerFactory() != null) {
                    serverConfig.setSslTrustManagerFactory(bundle.getManagers().getTrustManagerFactory());
                }
                if (bundle.getManagers().getKeyManagerFactory() != null) {
                    serverConfig.setSslKeyManagerFactory(bundle.getManagers().getKeyManagerFactory());
                }
            }
        }
    }

    private void applyMasterSlaveConfig(BaseMasterSlaveServersConfig<?> serverConfig,
                                        RedisProperties.RedissonProperties rp) {
        if (rp.getConnectionPoolSize() > 0) {
            serverConfig.setMasterConnectionPoolSize(rp.getConnectionPoolSize());
        }
        if (rp.getConnectionMinimumIdleSize() > 0) {
            serverConfig.setMasterConnectionMinimumIdleSize(rp.getConnectionMinimumIdleSize());
        }
        if (rp.getSlaveConnectionPoolSize() > 0) {
            serverConfig.setSlaveConnectionPoolSize(rp.getSlaveConnectionPoolSize());
        }
        if (rp.getSlaveConnectionMinimumIdleSize() > 0) {
            serverConfig.setSlaveConnectionMinimumIdleSize(rp.getSlaveConnectionMinimumIdleSize());
        }
        if (rp.getSubscriptionConnectionPoolSize() > 0) {
            serverConfig.setSubscriptionConnectionPoolSize(rp.getSubscriptionConnectionPoolSize());
        }
        if (StringUtils.hasText(rp.getReadMode())) {
            serverConfig.setReadMode(ReadMode.valueOf(rp.getReadMode().trim().toUpperCase(Locale.ROOT)));
        }
    }

    private static int safeDurationMillis(Duration duration, String name) {
        long millis = duration.toMillis();
        Assert.isTrue(millis >= 0 && millis <= Integer.MAX_VALUE,
                name + " 毫秒值超出 int 合法范围 [0, " + Integer.MAX_VALUE + "]: " + millis);
        return (int) millis;
    }

    private String formatAddress(String defaultPrefix, String address) {
        if (address.startsWith(SCHEMA_PREFIX) || address.startsWith(SCHEMA_SSL_PREFIX)) {
            return address;
        }
        return defaultPrefix + address;
    }

    /**
     * 解析标准 {@code redis://} / {@code rediss://} URL，精准提取不含凭据的纯地址、用户名、密码与数据库编号
     */
    static ParsedRedisUrl parseRedisUrl(String rawUrl, String defaultPrefix) {
        String normalizedUrl = (rawUrl.startsWith(SCHEMA_PREFIX) || rawUrl.startsWith(SCHEMA_SSL_PREFIX))
                ? rawUrl
                : defaultPrefix + rawUrl;
        URI uri = URI.create(normalizedUrl);
        String scheme = StringUtils.hasText(uri.getScheme()) ? uri.getScheme().toLowerCase(Locale.ROOT) : "redis";
        String host = StringUtils.hasText(uri.getHost()) ? uri.getHost() : "localhost";
        int port = uri.getPort() > 0 ? uri.getPort() : 6379;
        String cleanAddress = scheme + "://" + host + ":" + port;

        String username = null;
        String password = null;
        String rawUserInfo = uri.getRawUserInfo();
        if (StringUtils.hasText(rawUserInfo)) {
            int colonIdx = rawUserInfo.indexOf(':');
            if (colonIdx >= 0) {
                String rawUser = rawUserInfo.substring(0, colonIdx);
                String rawPass = rawUserInfo.substring(colonIdx + 1);
                if (StringUtils.hasText(rawUser)) {
                    username = URLDecoder.decode(rawUser, StandardCharsets.UTF_8);
                }
                if (StringUtils.hasText(rawPass)) {
                    password = URLDecoder.decode(rawPass, StandardCharsets.UTF_8);
                }
            } else {
                // 仅提供密码片段（无冒号）遵循 Spring Data Redis URL 约定
                password = URLDecoder.decode(rawUserInfo, StandardCharsets.UTF_8);
            }
        }

        Integer database = null;
        String path = uri.getPath();
        if (StringUtils.hasText(path) && path.length() > 1) {
            String dbPart = path.substring(1).trim();
            int slashIdx = dbPart.indexOf('/');
            if (slashIdx > 0) {
                dbPart = dbPart.substring(0, slashIdx);
            }
            if (!dbPart.isEmpty()) {
                database = Integer.parseInt(dbPart);
                Assert.isTrue(database >= 0, "Redis URL database 编号不能为负数: " + database);
            }
        }

        return new ParsedRedisUrl(cleanAddress, username, password, database);
    }

    record ParsedRedisUrl(String address, String username, String password, Integer database) {
    }

    private static RedisMessageListenerContainer resolveListenerContainer(
            ObjectProvider<RedisMessageListenerContainer> containerProvider) {
        if (containerProvider == null) {
            return null;
        }
        try {
            return containerProvider.getIfUnique(() -> containerProvider.orderedStream().findFirst().orElse(null));
        } catch (Exception ex) {
            return containerProvider.orderedStream().findFirst().orElse(null);
        }
    }

    private static void detectApplicationPackages(ApplicationContext ctx, Set<String> target) {
        try {
            Map<String, Object> bootApps = ctx.getBeansWithAnnotation(SpringBootApplication.class);
            for (Object bean : bootApps.values()) {
                if (bean == null) {
                    continue;
                }
                Class<?> beanClass = org.springframework.aop.support.AopUtils.getTargetClass(bean);
                Package pkg = beanClass.getPackage();
                if (pkg != null && StringUtils.hasText(pkg.getName())) {
                    target.add(pkg.getName());
                }
            }
        } catch (Exception ignored) {
            // 非 SpringBootApplication 测试上下文静默跳过
        }
    }

    /**
     * 受管 RedisMessageListenerContainer：容器销毁时同步关闭其专职受管线程池，彻底杜绝线程泄漏
     */
    static final class ManagedRedisMessageListenerContainer extends RedisMessageListenerContainer {

        private final ThreadPoolTaskExecutor managedExecutor;

        private ManagedRedisMessageListenerContainer(ThreadPoolTaskExecutor managedExecutor) {
            this.managedExecutor = managedExecutor;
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
     * 全量静态门面生命周期桥接器：单例就绪时统一绑定，容器销毁时对称复位释放引用
     */
    public static class RedisStaticFacadesLifecycle implements SmartInitializingSingleton, DisposableBean {

        private final ObjectProvider<RedisUtil> redisUtilProvider;
        private final ObjectProvider<RedisAtomicUtil> atomicUtilProvider;
        private final ObjectProvider<RedisBloomFilter> bloomFilterProvider;
        private final ObjectProvider<RedisSemaphoreTemplate> semaphoreTemplateProvider;
        private final ObjectProvider<DistributedLockTemplate> lockTemplateProvider;
        private final ObjectProvider<RedisIdempotentTemplate> idempotentTemplateProvider;
        private final ObjectProvider<RedisRateLimiterClient> rateLimiterClientProvider;
        private final ObjectProvider<RedisStreamTemplate> streamTemplateProvider;
        private final ObjectProvider<RedisDelayedQueue> delayedQueueProvider;

        public RedisStaticFacadesLifecycle(
                ObjectProvider<RedisUtil> redisUtilProvider,
                ObjectProvider<RedisAtomicUtil> atomicUtilProvider,
                ObjectProvider<RedisBloomFilter> bloomFilterProvider,
                ObjectProvider<RedisSemaphoreTemplate> semaphoreTemplateProvider,
                ObjectProvider<DistributedLockTemplate> lockTemplateProvider,
                ObjectProvider<RedisIdempotentTemplate> idempotentTemplateProvider,
                ObjectProvider<RedisRateLimiterClient> rateLimiterClientProvider,
                ObjectProvider<RedisStreamTemplate> streamTemplateProvider,
                ObjectProvider<RedisDelayedQueue> delayedQueueProvider) {
            this.redisUtilProvider = redisUtilProvider;
            this.atomicUtilProvider = atomicUtilProvider;
            this.bloomFilterProvider = bloomFilterProvider;
            this.semaphoreTemplateProvider = semaphoreTemplateProvider;
            this.lockTemplateProvider = lockTemplateProvider;
            this.idempotentTemplateProvider = idempotentTemplateProvider;
            this.rateLimiterClientProvider = rateLimiterClientProvider;
            this.streamTemplateProvider = streamTemplateProvider;
            this.delayedQueueProvider = delayedQueueProvider;
        }

        @Override
        public void afterSingletonsInstantiated() {
            redisUtilProvider.ifAvailable(RedisUtil::init);
            atomicUtilProvider.ifAvailable(RedisAtomicUtil::init);
            bloomFilterProvider.ifAvailable(RedisBloomUtil::init);
            semaphoreTemplateProvider.ifAvailable(RedisSemaphoreUtil::init);
            lockTemplateProvider.ifAvailable(RedisLockUtil::init);
            idempotentTemplateProvider.ifAvailable(RedisIdempotentUtil::init);
            rateLimiterClientProvider.ifAvailable(RedisRateLimiterUtil::init);
            streamTemplateProvider.ifAvailable(RedisStreamUtil::init);
            delayedQueueProvider.ifAvailable(RedisDelayedQueueUtil::init);
        }

        @Override
        public void destroy() {
            RedisUtil.reset();
            RedisAtomicUtil.reset();
            RedisBloomUtil.reset();
            RedisSemaphoreUtil.reset();
            RedisLockUtil.reset();
            RedisIdempotentUtil.reset();
            RedisRateLimiterUtil.reset();
            RedisStreamUtil.reset();
            RedisDelayedQueueUtil.reset();
        }
    }

    /**
     * Lettuce 客户端 Socket 保活与激活探测增量定制配置
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({LettuceClientConfiguration.class, LettuceClientConfigurationBuilderCustomizer.class, ClientOptions.class})
    static class LettuceClientOptionsCustomization {

        @Bean
        @ConditionalOnMissingBean(name = "atengLettuceClientConfigurationBuilderCustomizer")
        public LettuceClientConfigurationBuilderCustomizer atengLettuceClientConfigurationBuilderCustomizer(
                RedisProperties atengProperties) {
            return builder -> customizeLettuceClientOptions(builder, atengProperties);
        }

        private static void customizeLettuceClientOptions(
                LettuceClientConfiguration.LettuceClientConfigurationBuilder builder,
                RedisProperties atengProperties) {
            if (builder == null || atengProperties == null || atengProperties.getLettuce() == null) {
                return;
            }
            RedisProperties.LettuceProperties lp = atengProperties.getLettuce();
            boolean enableKeepAlive = lp.isKeepAliveEnabled();
            Boolean pingBeforeActivate = lp.getPingBeforeActivateConnection();
            if (!enableKeepAlive && pingBeforeActivate == null) {
                return;
            }

            ClientOptions existingOptions = builder.build().getClientOptions().orElseGet(ClientOptions::create);
            ClientOptions.Builder optionsBuilder = existingOptions.mutate();
            if (pingBeforeActivate != null) {
                optionsBuilder.pingBeforeActivateConnection(pingBeforeActivate);
            }
            if (enableKeepAlive) {
                Duration idle = lp.getKeepAliveIdle() != null ? lp.getKeepAliveIdle() : Duration.ofSeconds(30);
                Duration interval = lp.getKeepAliveInterval() != null ? lp.getKeepAliveInterval() : Duration.ofSeconds(10);
                int count = lp.getKeepAliveCount();
                Assert.isTrue(!idle.isZero() && !idle.isNegative(), "ateng.boot.redis.lettuce.keep-alive-idle 必须大于 0ms");
                Assert.isTrue(!interval.isZero() && !interval.isNegative(), "ateng.boot.redis.lettuce.keep-alive-interval 必须大于 0ms");
                Assert.isTrue(count > 0, "ateng.boot.redis.lettuce.keep-alive-count 必须大于 0");

                SocketOptions existingSocket = existingOptions.getSocketOptions() != null
                        ? existingOptions.getSocketOptions()
                        : SocketOptions.create();
                SocketOptions.KeepAliveOptions keepAliveOptions = SocketOptions.KeepAliveOptions.builder()
                        .enable(true)
                        .idle(idle)
                        .interval(interval)
                        .count(count)
                        .build();
                SocketOptions updatedSocket = existingSocket.mutate()
                        .keepAlive(keepAliveOptions)
                        .build();
                optionsBuilder.socketOptions(updatedSocket);
            }
            builder.clientOptions(optionsBuilder.build());
        }
    }

    /**
     * Lettuce 连接池空闲校验与驱逐增强配置（严格隔离于可选依赖 commons-pool2）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({
            LettucePoolingClientConfiguration.class,
            LettuceClientConfigurationBuilderCustomizer.class,
            GenericObjectPoolConfig.class
    })
    static class LettucePoolingConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "atengLettucePoolingClientConfigurationBuilderCustomizer")
        public LettuceClientConfigurationBuilderCustomizer atengLettucePoolingClientConfigurationBuilderCustomizer(
                RedisProperties atengProperties,
                ObjectProvider<org.springframework.boot.autoconfigure.data.redis.RedisProperties> springRedisPropertiesProvider) {
            return builder -> customizeLettucePoolConfig(
                    builder, atengProperties, springRedisPropertiesProvider.getIfAvailable());
        }

        private static void customizeLettucePoolConfig(
                LettuceClientConfiguration.LettuceClientConfigurationBuilder builder,
                RedisProperties atengProperties,
                org.springframework.boot.autoconfigure.data.redis.RedisProperties springRedisProperties) {
            if (!(builder instanceof LettucePoolingClientConfiguration.LettucePoolingClientConfigurationBuilder poolingBuilder)) {
                return;
            }
            if (atengProperties == null || atengProperties.getLettuce() == null || atengProperties.getLettuce().getPool() == null) {
                return;
            }
            RedisProperties.LettuceProperties.PoolProperties poolProps = atengProperties.getLettuce().getPool();
            LettucePoolingClientConfiguration snapshot = poolingBuilder.build();
            GenericObjectPoolConfig<?> poolConfig = snapshot.getPoolConfig();
            if (poolConfig == null) {
                poolConfig = new GenericObjectPoolConfig<>();
            }
            poolConfig.setTestWhileIdle(poolProps.isTestWhileIdle());
            poolConfig.setTestOnBorrow(poolProps.isTestOnBorrow());
            if (poolProps.getMinEvictableIdleTime() != null && !poolProps.getMinEvictableIdleTime().isNegative()) {
                poolConfig.setMinEvictableIdleTime(poolProps.getMinEvictableIdleTime());
            }
            Duration springEviction = (springRedisProperties != null
                    && springRedisProperties.getLettuce() != null
                    && springRedisProperties.getLettuce().getPool() != null)
                    ? springRedisProperties.getLettuce().getPool().getTimeBetweenEvictionRuns()
                    : null;
            boolean springEvictionConfigured = springEviction != null && !springEviction.isZero() && !springEviction.isNegative();
            if (!springEvictionConfigured
                    && poolProps.getTimeBetweenEvictionRuns() != null
                    && !poolProps.getTimeBetweenEvictionRuns().isZero()
                    && !poolProps.getTimeBetweenEvictionRuns().isNegative()) {
                poolConfig.setTimeBetweenEvictionRuns(poolProps.getTimeBetweenEvictionRuns());
            }
            poolingBuilder.poolConfig(poolConfig);
        }
    }

    /**
     * LettuceConnectionFactory 可选连接校验与共享连接控制（静态 BeanPostProcessor 避免早期装配告警）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(LettuceConnectionFactory.class)
    static class LettuceConnectionFactoryCustomization {

        @Bean
        @ConditionalOnMissingBean(name = "atengLettuceConnectionFactoryPostProcessor")
        public static BeanPostProcessor atengLettuceConnectionFactoryPostProcessor(
                ObjectProvider<RedisProperties> atengPropertiesProvider) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessBeforeInitialization(Object bean, String beanName) throws BeansException {
                    if (bean instanceof LettuceConnectionFactory factory) {
                        RedisProperties props = atengPropertiesProvider.getIfAvailable();
                        RedisProperties.LettuceProperties lp = props != null ? props.getLettuce() : null;
                        if (lp != null) {
                            if (lp.getValidateConnection() != null) {
                                factory.setValidateConnection(lp.getValidateConnection());
                            }
                            if (lp.getShareNativeConnection() != null) {
                                factory.setShareNativeConnection(lp.getShareNativeConnection());
                            }
                        }
                    }
                    return bean;
                }
            };
        }
    }
}
