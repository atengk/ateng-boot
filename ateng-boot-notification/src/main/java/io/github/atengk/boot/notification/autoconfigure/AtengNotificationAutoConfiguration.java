package io.github.atengk.boot.notification.autoconfigure;

import io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration;
import io.github.atengk.boot.notification.alert.AlertStormSuppressor;
import io.github.atengk.boot.notification.alert.AlertStormWindowStore;
import io.github.atengk.boot.notification.aspect.NotifyAlertAspect;
import io.github.atengk.boot.notification.channel.NotificationChannel;
import io.github.atengk.boot.notification.channel.NotificationChannelEvictBroadcaster;
import io.github.atengk.boot.notification.channel.NotificationChannelEvictListener;
import io.github.atengk.boot.notification.channel.NotificationChannelProvider;
import io.github.atengk.boot.notification.channel.NotificationChannelRegistry;
import io.github.atengk.boot.notification.channel.NotificationChannelResolver;
import io.github.atengk.boot.notification.handler.LoggingNotificationSendFailureHandler;
import io.github.atengk.boot.notification.handler.NotificationSendFailureHandler;
import io.github.atengk.boot.notification.limiter.InMemoryNotificationRateLimiter;
import io.github.atengk.boot.notification.limiter.NotificationRateLimiter;
import io.github.atengk.boot.notification.limiter.RedisNotificationRateLimiter;
import io.github.atengk.boot.notification.properties.NotificationProperties;
import io.github.atengk.boot.notification.provider.DingTalkNotificationProvider;
import io.github.atengk.boot.notification.provider.FeishuNotificationProvider;
import io.github.atengk.boot.notification.provider.GenericWebhookNotificationProvider;
import io.github.atengk.boot.notification.provider.NotificationProvider;
import io.github.atengk.boot.notification.provider.WeComNotificationProvider;
import io.github.atengk.boot.notification.renderer.NotificationTemplateRenderer;
import io.github.atengk.boot.notification.renderer.SimpleNotificationTemplateRenderer;
import io.github.atengk.boot.notification.template.NotificationTemplate;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.NoneNestedConditions;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.util.ClassUtils;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * ateng-boot 协同通知自动装配入口
 * 统一装配通知核心配置、专有 RestClient 客户端、渠道注册中心与平台驱动引擎
 *
 * @author Ateng
 * @since 2026-10-23
 */
@Slf4j
@AutoConfiguration(
        after = AtengAsyncAutoConfiguration.class,
        afterName = "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration"
)
@ConditionalOnClass(RestClient.class)
@ConditionalOnProperty(prefix = "ateng.boot.notification", name = "enabled", havingValue = "true", matchIfMissing = true)
@Conditional(NotificationConfiguredCondition.class)
@EnableConfigurationProperties(NotificationProperties.class)
@Import({
        AtengNotificationAutoConfiguration.RedisNotificationRateLimiterConfiguration.class,
        AtengNotificationAutoConfiguration.InMemoryNotificationRateLimiterConfiguration.class,
        AtengNotificationAutoConfiguration.RedisChannelEvictConfiguration.class,
        AtengNotificationAutoConfiguration.RedisAlertStormConfiguration.class
})
public class AtengNotificationAutoConfiguration {

    /**
     * 自动装配专用于 Webhook 发送的 HTTP 请求物理工厂
     * 优先采用 JDK 17 原生 HttpClient 工厂，缺省回退 SimpleClientHttpRequestFactory
     *
     * @param properties 全局通知配置属性
     * @return ClientHttpRequestFactory 物理请求工厂
     */
    @Bean
    @ConditionalOnMissingBean(name = "notificationClientHttpRequestFactory")
    public ClientHttpRequestFactory notificationClientHttpRequestFactory(NotificationProperties properties) {
        Duration connectTimeout = properties.getConnectTimeout() != null ? properties.getConnectTimeout() : Duration.ofSeconds(3);
        Duration readTimeout = properties.getReadTimeout() != null ? properties.getReadTimeout() : Duration.ofSeconds(5);

        try {
            HttpClient httpClient = HttpClient.newBuilder()
                    .connectTimeout(connectTimeout)
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .build();

            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
            factory.setReadTimeout(readTimeout);
            log.debug("Initialized notification ClientHttpRequestFactory using JDK 17 HttpClient (connectTimeout={}, readTimeout={})",
                    connectTimeout, readTimeout);
            return factory;
        } catch (Throwable ex) {
            log.warn("Failed to initialize JdkClientHttpRequestFactory, falling back to SimpleClientHttpRequestFactory: {}", ex.getMessage());
            SimpleClientHttpRequestFactory fallback = new SimpleClientHttpRequestFactory();
            fallback.setConnectTimeout((int) connectTimeout.toMillis());
            fallback.setReadTimeout((int) readTimeout.toMillis());
            return fallback;
        }
    }

    /**
     * 自动装配专用于协同通知的 RestClient 实例
     * 独立绑定连接与读取超时，避免受业务全局 RestClient 干扰
     *
     * @param requestFactory 专用的物理请求工厂
     * @return RestClient 实例
     */
    @Bean
    @ConditionalOnMissingBean(name = "notificationRestClient")
    public RestClient notificationRestClient(
            @Qualifier("notificationClientHttpRequestFactory") ClientHttpRequestFactory requestFactory) {
        log.debug("Initializing dedicated notificationRestClient");
        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    /**
     * 自动装配多命名通知渠道注册中心
     * 从配置属性预热加载 channels，并挂载可选的 NotificationChannelProvider 与 NotificationChannelResolver SPI
     *
     * @param properties        全局通知配置属性
     * @param providersProvider 可选的外部渠道供给器 SPI
     * @param resolversProvider 可选的动态渠道解析器 SPI
     * @return NotificationChannelRegistry 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public NotificationChannelRegistry notificationChannelRegistry(
            NotificationProperties properties,
            ObjectProvider<NotificationChannelProvider> providersProvider,
            ObjectProvider<NotificationChannelResolver> resolversProvider,
            ObjectProvider<ApplicationEventPublisher> eventPublisherProvider) {
        NotificationChannelRegistry registry = new NotificationChannelRegistry(
                properties.getDefaultChannel(),
                properties.getRegistry()
        );
        eventPublisherProvider.ifAvailable(registry::setEventPublisher);

        if (properties.getChannels() != null) {
            properties.getChannels().forEach((name, channelProps) -> {
                if (channelProps != null && channelProps.getPlatform() != null && channelProps.getWebhook() != null) {
                    registry.register(NotificationChannel.fromProperties(name, channelProps));
                }
            });
        }

        providersProvider.orderedStream().forEach(registry::addProvider);
        resolversProvider.orderedStream().forEach(registry::addResolver);

        log.debug("Initialized NotificationChannelRegistry with {} static channels (defaultChannel={}, dynamicMaxSize={}, dynamicTtl={})",
                registry.size(),
                properties.getDefaultChannel(),
                properties.getRegistry().getDynamicCacheMaxSize(),
                properties.getRegistry().getDynamicCacheTtl());
        return registry;
    }

    /**
     * 自动装配动态通知渠道驱逐领域事件监听器（联动清理本地动态缓存并同步至集群广播器）
     *
     * @param channelRegistry          多命名通知渠道注册中心
     * @param clusterBroadcasterProvider 可选的集群驱逐广播器 SPI
     * @return NotificationChannelEvictListener 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public NotificationChannelEvictListener notificationChannelEvictListener(
            NotificationChannelRegistry channelRegistry,
            ObjectProvider<NotificationChannelEvictBroadcaster> clusterBroadcasterProvider) {
        return new NotificationChannelEvictListener(channelRegistry, clusterBroadcasterProvider.getIfAvailable());
    }

    /**
     * 基于 Redis Pub/Sub 的跨节点动态渠道热驱逐集群广播配置（检测到 StringRedisTemplate Bean 时激活）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnProperty(prefix = "ateng.boot.notification.registry", name = "evict-pub-sub-enabled", havingValue = "true", matchIfMissing = true)
    @Import(RedisPubSubNotificationConfiguration.class)
    static class RedisChannelEvictConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public io.github.atengk.boot.notification.channel.RedisNotificationChannelEvictBroadcaster redisNotificationChannelEvictBroadcaster(
                StringRedisTemplate redisTemplate,
                ApplicationEventPublisher eventPublisher,
                NotificationProperties properties) {
            String topic = properties.getRegistry() != null ? properties.getRegistry().getEvictTopic() : null;
            return new io.github.atengk.boot.notification.channel.RedisNotificationChannelEvictBroadcaster(
                    redisTemplate,
                    eventPublisher,
                    topic
            );
        }
    }

    /**
     * Redis Pub/Sub 集群动态渠道驱逐监听容器配置（隔离 RedisConnectionFactory 反射扫描边界）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "org.springframework.data.redis.connection.RedisConnectionFactory",
            "org.springframework.data.redis.listener.RedisMessageListenerContainer"
    })
    @ConditionalOnBean(type = {
            "org.springframework.data.redis.connection.RedisConnectionFactory",
            "io.github.atengk.boot.notification.channel.RedisNotificationChannelEvictBroadcaster"
    })
    @ConditionalOnProperty(prefix = "ateng.boot.notification.registry", name = "evict-pub-sub-enabled", havingValue = "true", matchIfMissing = true)
    static class RedisPubSubNotificationConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "notificationChannelEvictRedisMessageListenerContainer")
        public org.springframework.data.redis.listener.RedisMessageListenerContainer notificationChannelEvictRedisMessageListenerContainer(
                org.springframework.data.redis.connection.RedisConnectionFactory connectionFactory,
                io.github.atengk.boot.notification.channel.RedisNotificationChannelEvictBroadcaster broadcaster) {
            org.springframework.data.redis.listener.RedisMessageListenerContainer container =
                    new org.springframework.data.redis.listener.RedisMessageListenerContainer();
            container.setConnectionFactory(connectionFactory);
            container.addMessageListener(
                    broadcaster,
                    new org.springframework.data.redis.listener.ChannelTopic(broadcaster.getTopic())
            );
            return container;
        }
    }

    /**
     * 基于 Redis 原子 Lua 的分布式防告警风暴窗口协同器条件装配配置
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnProperty(prefix = "ateng.boot.notification.alert", name = "distributed", havingValue = "true")
    @ConditionalOnMissingBean(AlertStormWindowStore.class)
    static class RedisAlertStormConfiguration {

        @Bean
        public AlertStormWindowStore redisAlertStormWindowStore(
                StringRedisTemplate redisTemplate,
                NotificationProperties properties) {
            log.debug("Initializing RedisAlertStormWindowStore (prefix={})", properties.getAlert().getRedisKeyPrefix());
            return new io.github.atengk.boot.notification.alert.RedisAlertStormWindowStore(redisTemplate, properties.getAlert());
        }
    }

    /**
     * 分布式客户端通道频控器条件装配配置
     * 仅在同时满足类路径存在 StringRedisTemplate、容器存在 StringRedisTemplate Bean 且显式开启 distributed=true 时生效
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnProperty(prefix = "ateng.boot.notification.rate-limit", name = "distributed", havingValue = "true")
    @ConditionalOnMissingBean(NotificationRateLimiter.class)
    static class RedisNotificationRateLimiterConfiguration {

        @Bean(name = "notificationRateLimiter")
        public NotificationRateLimiter redisNotificationRateLimiter(
                StringRedisTemplate stringRedisTemplate,
                NotificationProperties properties) {
            log.debug("Initializing RedisNotificationRateLimiter (prefix={}, failOpenOnRedisError={})",
                    properties.getRateLimit().getRedisKeyPrefix(),
                    properties.getRateLimit().isFailOpenOnRedisError());
            return new RedisNotificationRateLimiter(stringRedisTemplate, properties.getRateLimit());
        }
    }

    /**
     * 分布式频控未就绪判定条件（与 RedisNotificationRateLimiterConfiguration 严格互斥，保证顺序无关确定性装配）
     */
    static class FallbackToInMemoryRateLimiterCondition extends NoneNestedConditions {

        FallbackToInMemoryRateLimiterCondition() {
            super(ConfigurationPhase.REGISTER_BEAN);
        }

        @ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
        @ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
        @ConditionalOnProperty(prefix = "ateng.boot.notification.rate-limit", name = "distributed", havingValue = "true")
        static class DistributedRedisReady {
        }
    }

    /**
     * 单机内存客户端通道频控器条件装配与平滑回退配置
     * 当未启用分布式模式、缺少 StringRedisTemplate 或未注入自定义 Bean 时自动兜底装配
     */
    @Configuration(proxyBeanMethods = false)
    @Conditional(FallbackToInMemoryRateLimiterCondition.class)
    @ConditionalOnMissingBean(NotificationRateLimiter.class)
    static class InMemoryNotificationRateLimiterConfiguration {

        @Bean(name = "notificationRateLimiter")
        public NotificationRateLimiter inMemoryNotificationRateLimiter(NotificationProperties properties) {
            if (properties.getRateLimit().isDistributed()) {
                log.warn("协同通知频控配置启用了 distributed=true，但未检测到可用的 StringRedisTemplate Bean 或类路径依赖，平滑回退为 InMemoryNotificationRateLimiter 单机内存频控");
            }
            return new InMemoryNotificationRateLimiter(properties.getRateLimit());
        }
    }

    /**
     * 自动装配钉钉平台通知驱动
     *
     * @param properties 全局通知配置属性
     * @return DingTalkNotificationProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public DingTalkNotificationProvider dingTalkNotificationProvider(NotificationProperties properties) {
        return new DingTalkNotificationProvider(properties);
    }

    /**
     * 自动装配企业微信平台通知驱动
     *
     * @param properties 全局通知配置属性
     * @return WeComNotificationProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public WeComNotificationProvider weComNotificationProvider(NotificationProperties properties) {
        return new WeComNotificationProvider(properties);
    }

    /**
     * 自动装配飞书平台通知驱动
     *
     * @param properties 全局通知配置属性
     * @return FeishuNotificationProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public FeishuNotificationProvider feishuNotificationProvider(NotificationProperties properties) {
        return new FeishuNotificationProvider(properties);
    }

    /**
     * 自动装配通用 Webhook 平台通知驱动
     *
     * @return GenericWebhookNotificationProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public GenericWebhookNotificationProvider genericWebhookNotificationProvider() {
        return new GenericWebhookNotificationProvider();
    }

    /**
     * 自动装配通知模板动态渲染引擎
     * 默认提供纯原生轻量占位符插值渲染器 SimpleNotificationTemplateRenderer
     *
     * @return NotificationTemplateRenderer 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public NotificationTemplateRenderer notificationTemplateRenderer() {
        return new SimpleNotificationTemplateRenderer();
    }

    /**
     * 自动装配发信失败补偿处理器 SPI
     * 默认提供基于 SLF4J 记录错误日志的 LoggingNotificationSendFailureHandler
     *
     * @return NotificationSendFailureHandler 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public NotificationSendFailureHandler notificationSendFailureHandler() {
        return new LoggingNotificationSendFailureHandler();
    }

    /**
     * 自动装配协同通知操作核心门面 NotificationTemplate
     * 统一集成配置中心、渠道注册表、全驱动引擎、滑动窗口频控器、受管线程池与生命周期事件发布
     *
     * @param properties             全局通知配置属性
     * @param channelRegistry        多命名渠道注册中心
     * @param providers              平台驱动引擎列表
     * @param rateLimiter            客户端通道频控器
     * @param restClient             专有 RestClient 客户端
     * @param templateRenderer       模板动态渲染引擎
     * @param failureHandler         发信失败补偿处理器
     * @param eventPublisherProvider 可选的 Spring 事件发布器
     * @param asyncExecutorProvider  可选的受管异步任务执行器
     * @return NotificationTemplate 统一门面实例
     */
    @Bean
    @ConditionalOnMissingBean
    public NotificationTemplate notificationTemplate(
            NotificationProperties properties,
            NotificationChannelRegistry channelRegistry,
            List<NotificationProvider> providers,
            NotificationRateLimiter rateLimiter,
            @Qualifier("notificationRestClient") RestClient restClient,
            NotificationTemplateRenderer templateRenderer,
            NotificationSendFailureHandler failureHandler,
            ObjectProvider<ApplicationEventPublisher> eventPublisherProvider,
            @Qualifier("taskExecutor") ObjectProvider<Executor> asyncExecutorProvider) {
        log.debug("Initializing NotificationTemplate facade (defaultChannel={})", properties.getDefaultChannel());
        return new NotificationTemplate(
                properties,
                channelRegistry,
                providers,
                rateLimiter,
                restClient,
                templateRenderer,
                failureHandler,
                eventPublisherProvider.getIfAvailable(),
                asyncExecutorProvider.getIfAvailable()
        );
    }

    /**
     * 自动装配专用于防告警风暴聚合的 Spring 受管定时调度器
     * 启用容器优雅停机等待排空策略并开放 @ConditionalOnMissingBean 允许外部接管定制；
     * 显式关闭按类型自动注入候选（autowireCandidate = false），避免与其他模块的 ThreadPoolTaskScheduler / TaskScheduler 产生多 Bean 冲突
     *
     * @return ThreadPoolTaskScheduler 受管调度器实例
     */
    @Bean(name = "notificationAlertTaskScheduler", autowireCandidate = false)
    @ConditionalOnMissingBean(name = "notificationAlertTaskScheduler")
    public ThreadPoolTaskScheduler notificationAlertTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(2);
        scheduler.setThreadNamePrefix("ateng-notif-alert-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(10);
        scheduler.setRemoveOnCancelPolicy(true);
        log.debug("Initializing managed notificationAlertTaskScheduler (prefix=ateng-notif-alert-, poolSize=2)");
        return scheduler;
    }

    /**
     * 自动装配防告警风暴聚合抑制引擎
     * 实施“首发即时通报 + 窗口期原子计数拦截 + 周期末聚合通报”三阶抗洪算法（支持可选分布式 Redis 窗口协同与单机降级）
     *
     * @param notificationTemplate         协同通知操作核心门面
     * @param properties                   全局通知配置属性
     * @param beanFactory                  Spring Bean 工厂（按精确 Bean 名获取专有调度器）
     * @param distributedWindowStoreProvider 可选的分布式窗口协同器 SPI
     * @return AlertStormSuppressor 实例
     */
    @Bean
    @ConditionalOnMissingBean
    public AlertStormSuppressor alertStormSuppressor(
            NotificationTemplate notificationTemplate,
            NotificationProperties properties,
            BeanFactory beanFactory,
            ObjectProvider<AlertStormWindowStore> distributedWindowStoreProvider) {
        TaskScheduler alertTaskScheduler = beanFactory.getBean("notificationAlertTaskScheduler", TaskScheduler.class);
        AlertStormWindowStore distributedWindowStore = distributedWindowStoreProvider.getIfAvailable();
        if (properties.getAlert().isDistributed() && distributedWindowStore == null) {
            log.warn("防告警风暴配置启用了 alert.distributed=true，但未检测到可用的 StringRedisTemplate Bean 或类路径依赖，平滑回退为单机内存窗口抑制");
        }
        logDistributedClusterHintsIfNeeded(beanFactory, properties);
        log.debug("Initializing AlertStormSuppressor (suppressWindow={}, distributed={})",
                properties.getAlert().getSuppressWindow(),
                properties.getAlert().isDistributed() && distributedWindowStore != null);
        return new AlertStormSuppressor(notificationTemplate, properties.getAlert(), alertTaskScheduler, distributedWindowStore);
    }

    private void logDistributedClusterHintsIfNeeded(BeanFactory beanFactory, NotificationProperties properties) {
        if (!(beanFactory instanceof ListableBeanFactory listableBeanFactory)) {
            return;
        }
        ClassLoader classLoader = AtengNotificationAutoConfiguration.class.getClassLoader();
        if (!ClassUtils.isPresent("org.springframework.data.redis.core.StringRedisTemplate", classLoader)) {
            return;
        }
        try {
            Class<?> redisTemplateClass = ClassUtils.forName(
                    "org.springframework.data.redis.core.StringRedisTemplate", classLoader);
            if (listableBeanFactory.getBeanNamesForType(redisTemplateClass, false, false).length == 0) {
                return;
            }
            if (properties.getRateLimit().isEnabled() && !properties.getRateLimit().isDistributed()) {
                log.warn("检测到容器中存在 StringRedisTemplate，但 ateng.boot.notification.rate-limit.distributed=false（当前为单机内存限流）；"
                        + "多 Pod 集群共享群机器人 Webhook 时强烈建议显式开启 rate-limit.distributed=true 以防并发击穿企微/钉钉限额");
            }
            if (properties.getAlert().isEnabled() && !properties.getAlert().isDistributed()) {
                log.warn("检测到容器中存在 StringRedisTemplate，但 ateng.boot.notification.alert.distributed=false（当前为单机防告警风暴）；"
                        + "多 Pod 集群部署下强烈建议显式开启 alert.distributed=true 以实现跨实例聚合抑制");
            }
        } catch (Throwable ignored) {
            // 忽略可选类加载探测异常
        }
    }

    /**
     * 自动装配声明式 @NotifyAlert 异常告警切面
     * 当类路径存在 AspectJ 且 alert.enabled=true 时生效，安全提取 MDC TraceId、用户上下文与脱敏入参
     *
     * @param alertStormSuppressor 防风暴聚合抑制器
     * @param properties           全局通知配置属性
     * @return NotifyAlertAspect 实例
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnClass(Aspect.class)
    @ConditionalOnProperty(prefix = "ateng.boot.notification.alert", name = "enabled", havingValue = "true", matchIfMissing = true)
    public NotifyAlertAspect notifyAlertAspect(
            AlertStormSuppressor alertStormSuppressor,
            NotificationProperties properties) {
        log.debug("Initializing NotifyAlertAspect for declarative @NotifyAlert interception");
        return new NotifyAlertAspect(alertStormSuppressor, properties.getAlert());
    }
}

