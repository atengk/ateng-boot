package io.github.atengk.boot.observability.autoconfigure;

import io.github.atengk.boot.ai.properties.AtengAiProperties;
import io.github.atengk.boot.ai.registry.AiModelRegistry;
import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import io.github.atengk.boot.mail.registry.MailAccountRegistry;
import io.github.atengk.boot.mybatisplus.guard.DynamicDatasourceGuard;
import io.github.atengk.boot.notification.channel.NotificationChannelRegistry;
import io.github.atengk.boot.observability.health.AiSafeHealthIndicator;
import io.github.atengk.boot.observability.health.DynamicDatasourceHealthIndicator;
import io.github.atengk.boot.observability.health.KafkaSafeHealthIndicator;
import io.github.atengk.boot.observability.health.MailSafeHealthIndicator;
import io.github.atengk.boot.observability.health.NotificationSafeHealthIndicator;
import io.github.atengk.boot.observability.health.RabbitmqSafeHealthIndicator;
import io.github.atengk.boot.observability.health.RealtimeHealthIndicator;
import io.github.atengk.boot.observability.health.RedisSafeHealthIndicator;
import io.github.atengk.boot.observability.health.RocketmqHealthIndicator;
import io.github.atengk.boot.observability.health.SearchSafeHealthIndicator;
import io.github.atengk.boot.observability.health.SmsSafeHealthIndicator;
import io.github.atengk.boot.observability.health.StorageHealthIndicator;
import io.github.atengk.boot.observability.properties.ObservabilityProperties;
import io.github.atengk.boot.realtime.cluster.RealtimeClusterBroadcaster;
import io.github.atengk.boot.realtime.session.RealtimeSessionManager;
import io.github.atengk.boot.realtime.shutdown.RealtimeGracefulShutdownHandler;
import io.github.atengk.boot.rocketmq.listener.RocketmqConsumerContainer;
import io.github.atengk.boot.rocketmq.template.RocketmqTemplate;
import io.github.atengk.boot.search.spi.SearchEngineClient;
import io.github.atengk.boot.sms.guard.SmsChannelCircuitBreaker;
import io.github.atengk.boot.sms.registry.SmsChannelRegistry;
import io.github.atengk.boot.sms.template.SmsTemplate;
import io.github.atengk.boot.storage.driver.StorageDriver;
import io.github.atengk.boot.storage.factory.StorageDriverFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;

import javax.sql.DataSource;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 生产级高可用与防假死健康探针自动装配配置
 * <p>
 * 统一纳管 Storage、RocketMQ、Realtime 与动态多数据源专属探针体系，
 * 并提供探针受管异步守护线程池与超时切断防护机制。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-22
 */
@AutoConfiguration
@AutoConfigureBefore(name = {
        "org.springframework.boot.actuate.autoconfigure.redis.RedisHealthContributorAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.amqp.RabbitHealthContributorAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.mail.MailHealthContributorAutoConfiguration",
        "io.github.atengk.boot.search.autoconfigure.AtengSearchAutoConfiguration",
        "io.github.atengk.boot.storage.autoconfigure.AtengStorageAutoConfiguration",
        "io.github.atengk.boot.realtime.autoconfigure.AtengRealtimeAutoConfiguration"
})
@ConditionalOnClass(HealthIndicator.class)
@ConditionalOnProperty(prefix = "ateng.boot.observability", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(ObservabilityProperties.class)
public class AtengHealthAutoConfiguration {

    public static final String HEALTH_PROBE_EXECUTOR_BEAN_NAME = "atengHealthProbeExecutor";

    /**
     * 专属健康探针受管异步守护线程池
     * 限制核心与最大线程数，采用 CallerRunsPolicy 弹性防御，专职执行健康探测，杜绝探针假死阻塞 Actuator 主线程
     */
    @Bean(name = HEALTH_PROBE_EXECUTOR_BEAN_NAME, destroyMethod = "shutdown")
    @ConditionalOnMissingBean(name = HEALTH_PROBE_EXECUTOR_BEAN_NAME)
    public ExecutorService atengHealthProbeExecutor() {
        return new ThreadPoolExecutor(
                2,
                10,
                60L,
                TimeUnit.SECONDS,
                new SynchronousQueue<>(),
                new NamedThreadFactory("ateng-health-probe", true),
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
    }

    /**
     * ateng-boot-storage 专属安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StorageDriverFactory.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.storage", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class StorageHealthIndicatorConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "storageHealthIndicator")
        public StorageHealthIndicator storageHealthIndicator(
                ObjectProvider<StorageDriverFactory> driverFactoryProvider,
                ObjectProvider<StorageDriver> defaultDriverProvider,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new StorageHealthIndicator(driverFactoryProvider, defaultDriverProvider, properties, executorProvider.getIfAvailable());
        }
    }

    /**
     * ateng-boot-rocketmq 5.x 消息底座专属安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RocketmqTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.rocketmq", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class RocketmqHealthIndicatorConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "rocketmqHealthIndicator")
        public RocketmqHealthIndicator rocketmqHealthIndicator(
                ObjectProvider<RocketmqTemplate> templateProvider,
                ObjectProvider<RocketmqConsumerContainer> containerProvider,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new RocketmqHealthIndicator(templateProvider, containerProvider, properties, executorProvider.getIfAvailable());
        }
    }

    /**
     * ateng-boot-realtime 实时双向通信专属安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RealtimeSessionManager.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.realtime", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class RealtimeHealthIndicatorConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "realtimeHealthIndicator")
        public RealtimeHealthIndicator realtimeHealthIndicator(
                ObjectProvider<RealtimeSessionManager> sessionManagerProvider,
                ObjectProvider<RealtimeClusterBroadcaster> broadcasterProvider,
                ObjectProvider<RealtimeGracefulShutdownHandler> shutdownHandlerProvider,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new RealtimeHealthIndicator(
                    sessionManagerProvider,
                    broadcasterProvider,
                    shutdownHandlerProvider,
                    properties,
                    executorProvider.getIfAvailable()
            );
        }
    }

    /**
     * 动态多数据源与连接池专属安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({DataSource.class, DynamicDatasourceGuard.class})
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.dynamic-datasource", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class DynamicDatasourceHealthIndicatorConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "dynamicDatasourceHealthIndicator")
        public DynamicDatasourceHealthIndicator dynamicDatasourceHealthIndicator(
                ApplicationContext applicationContext,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new DynamicDatasourceHealthIndicator(applicationContext, properties, executorProvider.getIfAvailable());
        }
    }

    /**
     * ateng-boot-redis 专属安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RedisConnectionFactory.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.redis", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class RedisHealthIndicatorConfiguration {

        @Bean(name = {"redisHealthIndicator", "redisHealthContributor"})
        @ConditionalOnMissingBean(name = "redisHealthIndicator")
        public RedisSafeHealthIndicator redisHealthIndicator(
                ObjectProvider<RedisConnectionFactory> connectionFactoryProvider,
                ApplicationContext applicationContext,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new RedisSafeHealthIndicator(connectionFactoryProvider, applicationContext, properties, executorProvider.getIfAvailable());
        }
    }

    /**
     * ateng-boot-kafka 专属安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(KafkaTemplate.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.kafka", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class KafkaHealthIndicatorConfiguration {

        @Bean(name = "kafkaHealthIndicator")
        @ConditionalOnMissingBean(name = "kafkaHealthIndicator")
        @SuppressWarnings("rawtypes")
        public KafkaSafeHealthIndicator kafkaHealthIndicator(
                ObjectProvider<KafkaTemplate> kafkaTemplateProvider,
                ObjectProvider<KafkaAdmin> kafkaAdminProvider,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new KafkaSafeHealthIndicator(kafkaTemplateProvider, kafkaAdminProvider, properties, executorProvider.getIfAvailable());
        }
    }

    /**
     * ateng-boot-rabbitmq 专属安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(ConnectionFactory.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.rabbitmq", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class RabbitmqHealthIndicatorConfiguration {

        @Bean(name = {"rabbitHealthIndicator", "rabbitHealthContributor"})
        @ConditionalOnMissingBean(name = "rabbitHealthIndicator")
        public RabbitmqSafeHealthIndicator rabbitHealthIndicator(
                ObjectProvider<RabbitTemplate> rabbitTemplateProvider,
                ObjectProvider<ConnectionFactory> connectionFactoryProvider,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new RabbitmqSafeHealthIndicator(rabbitTemplateProvider, connectionFactoryProvider, properties, executorProvider.getIfAvailable());
        }
    }

    /**
     * ateng-boot-search 专属安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(SearchEngineClient.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.search", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class SearchHealthIndicatorConfiguration {

        @Bean(name = {"searchSafeHealthIndicator", "searchHealthIndicator"})
        @ConditionalOnMissingBean(name = "searchSafeHealthIndicator")
        public SearchSafeHealthIndicator searchSafeHealthIndicator(
                ObjectProvider<SearchEngineClient> searchEngineClientProvider,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new SearchSafeHealthIndicator(searchEngineClientProvider, properties, executorProvider.getIfAvailable());
        }
    }

    /**
     * ateng-boot-mail 专属静态账号安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MailAccountRegistry.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.mail", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class MailHealthIndicatorConfiguration {

        @Bean(name = {"mailHealthIndicator", "mailHealthContributor"})
        @ConditionalOnMissingBean(name = "mailHealthIndicator")
        public MailSafeHealthIndicator mailHealthIndicator(
                ObjectProvider<MailAccountRegistry> registryProvider,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new MailSafeHealthIndicator(registryProvider, properties, executorProvider.getIfAvailable());
        }
    }

    /**
     * ateng-boot-sms 专属静态渠道安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(SmsChannelRegistry.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.sms", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class SmsHealthIndicatorConfiguration {

        @Bean(name = {"smsHealthIndicator", "smsHealthContributor"})
        @ConditionalOnMissingBean(name = "smsHealthIndicator")
        public SmsSafeHealthIndicator smsHealthIndicator(
                ObjectProvider<SmsChannelRegistry> registryProvider,
                ObjectProvider<SmsChannelCircuitBreaker> circuitBreakerProvider,
                ObjectProvider<SmsTemplate> smsTemplateProvider,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new SmsSafeHealthIndicator(
                    registryProvider,
                    circuitBreakerProvider,
                    smsTemplateProvider,
                    properties,
                    executorProvider.getIfAvailable()
            );
        }
    }

    /**
     * ateng-boot-notification 专属通知渠道安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(NotificationChannelRegistry.class)
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.notification", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class NotificationHealthIndicatorConfiguration {

        @Bean(name = {"notificationHealthIndicator", "notificationHealthContributor"})
        @ConditionalOnMissingBean(name = "notificationHealthIndicator")
        public NotificationSafeHealthIndicator notificationHealthIndicator(
                ObjectProvider<NotificationChannelRegistry> registryProvider,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new NotificationSafeHealthIndicator(registryProvider, properties, executorProvider.getIfAvailable());
        }
    }

    /**
     * ateng-boot-ai 专属安全健康探针装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({AiModelRegistry.class, AtengAiProperties.class})
    @ConditionalOnProperty(prefix = "ateng.boot.observability.health.ai", name = "enabled", havingValue = "true", matchIfMissing = true)
    public static class AiHealthIndicatorConfiguration {

        @Bean(name = {"aiSafeHealthIndicator", "aiHealthIndicator"})
        @ConditionalOnMissingBean(name = "aiSafeHealthIndicator")
        public AiSafeHealthIndicator aiSafeHealthIndicator(
                ObjectProvider<AiModelRegistry> registryProvider,
                ObjectProvider<AtengAiProperties> aiPropertiesProvider,
                ObservabilityProperties properties,
                @Qualifier(HEALTH_PROBE_EXECUTOR_BEAN_NAME) ObjectProvider<Executor> executorProvider) {
            return new AiSafeHealthIndicator(
                    registryProvider,
                    aiPropertiesProvider,
                    properties,
                    executorProvider.getIfAvailable()
            );
        }
    }
}
