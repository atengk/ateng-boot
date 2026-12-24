package io.github.atengk.boot.wechat.mp.autoconfigure;

import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.metrics.WechatMpMetricsRecorder;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.registry.LocalWechatMpConfigEvictBroadcaster;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigEvictBroadcaster;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigRegistry;
import io.github.atengk.boot.wechat.mp.spi.WechatMpConfigProvider;
import io.github.atengk.boot.wechat.mp.support.WechatMpBaseUrlValidator;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import io.github.atengk.boot.wechat.mp.token.DefaultWechatMpAccessTokenProvider;
import io.github.atengk.boot.wechat.mp.token.InMemoryWechatMpAccessTokenStore;
import io.github.atengk.boot.wechat.mp.token.WechatMpAccessTokenProvider;
import io.github.atengk.boot.wechat.mp.token.WechatMpAccessTokenStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.web.client.RestClient;

/**
 * 微信小程序协议底座防御性自动装配类
 * 遵循总开关守卫、{@link ConditionalOnMissingBean} 可覆写、可选 Redis/Micrometer 字符串类名隔离与 {@code prod} 非 HTTPS 启动阻断
 *
 * @author Ateng
 * @since 2026-12-24
 */
@AutoConfiguration(afterName = "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration")
@ConditionalOnClass({RestClient.class, WechatMpTemplate.class})
@ConditionalOnProperty(prefix = "ateng.boot.wechat.mp", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(WechatMpProperties.class)
@Import({
        AtengWechatMpAutoConfiguration.RedisTokenStoreConfiguration.class,
        AtengWechatMpAutoConfiguration.RedisEvictBroadcasterConfiguration.class,
        AtengWechatMpAutoConfiguration.RedisEvictListenerConfiguration.class,
        AtengWechatMpAutoConfiguration.MicrometerMetricsConfiguration.class
})
public class AtengWechatMpAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(WechatMpConfigRegistry.class)
    public WechatMpConfigRegistry wechatMpConfigRegistry(WechatMpProperties properties,
                                                         ObjectProvider<WechatMpConfigProvider> configProvider) {
        return new WechatMpConfigRegistry(properties, configProvider != null ? configProvider.getIfAvailable() : null);
    }

    @Bean
    @ConditionalOnMissingBean(WechatMpHttpClient.class)
    public WechatMpHttpClient wechatMpHttpClient(WechatMpProperties properties, Environment environment) {
        boolean prodProfile = WechatMpBaseUrlValidator.isProdProfile(environment);
        return new WechatMpHttpClient(properties, prodProfile);
    }

    @Bean
    @ConditionalOnMissingBean(WechatMpAccessTokenStore.class)
    public WechatMpAccessTokenStore inMemoryWechatMpAccessTokenStore(WechatMpProperties properties) {
        int maxSize = (properties.getToken() != null) ? properties.getToken().getMaxInMemorySize() : 1000;
        return new InMemoryWechatMpAccessTokenStore(maxSize);
    }

    @Bean
    @ConditionalOnMissingBean(WechatMpAccessTokenProvider.class)
    public WechatMpAccessTokenProvider wechatMpAccessTokenProvider(WechatMpHttpClient httpClient,
                                                                   WechatMpAccessTokenStore tokenStore,
                                                                   WechatMpProperties properties) {
        return new DefaultWechatMpAccessTokenProvider(httpClient, tokenStore, properties);
    }

    @Bean
    @ConditionalOnMissingBean(WechatMpConfigEvictBroadcaster.class)
    public WechatMpConfigEvictBroadcaster localWechatMpConfigEvictBroadcaster(ApplicationEventPublisher eventPublisher) {
        return new LocalWechatMpConfigEvictBroadcaster(eventPublisher);
    }

    @Bean
    @ConditionalOnMissingBean(WechatMpMetricsRecorder.class)
    public WechatMpMetricsRecorder noopWechatMpMetricsRecorder() {
        return WechatMpMetricsRecorder.noop();
    }

    @Bean
    @ConditionalOnMissingBean(WechatMpTemplate.class)
    public WechatMpTemplate wechatMpTemplate(WechatMpConfigRegistry configRegistry,
                                             WechatMpHttpClient httpClient,
                                             WechatMpAccessTokenProvider accessTokenProvider,
                                             WechatMpProperties properties,
                                             WechatMpConfigEvictBroadcaster evictBroadcaster,
                                             WechatMpMetricsRecorder metricsRecorder) {
        configRegistry.setAccessTokenInvalidator(accessTokenProvider::invalidate);
        configRegistry.setEvictBroadcaster(evictBroadcaster);
        configRegistry.setMetricsRecorder(metricsRecorder);
        return new WechatMpTemplate(configRegistry, httpClient, accessTokenProvider, properties, metricsRecorder);
    }

    /**
     * 基于 Spring Data Redis 的可选分布式访问令牌存储装配（字符串类名隔离，缺依赖零类加载异常）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
    static class RedisTokenStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean(WechatMpAccessTokenStore.class)
        public WechatMpAccessTokenStore redisWechatMpAccessTokenStore(
                org.springframework.data.redis.core.StringRedisTemplate redisTemplate,
                WechatMpProperties properties) {
            return new io.github.atengk.boot.wechat.mp.token.RedisWechatMpAccessTokenStore(redisTemplate, properties);
        }
    }

    /**
     * 基于 Redis Pub/Sub 的可选配置热驱逐集群广播器装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnProperty(prefix = "ateng.boot.wechat.mp.registry", name = "evict-pub-sub-enabled",
            havingValue = "true", matchIfMissing = true)
    static class RedisEvictBroadcasterConfiguration {

        @Bean
        @ConditionalOnMissingBean(WechatMpConfigEvictBroadcaster.class)
        public io.github.atengk.boot.wechat.mp.registry.RedisWechatMpConfigEvictBroadcaster redisWechatMpConfigEvictBroadcaster(
                org.springframework.data.redis.core.StringRedisTemplate redisTemplate,
                WechatMpConfigRegistry configRegistry,
                ApplicationEventPublisher eventPublisher,
                WechatMpProperties properties) {
            String topic = properties.getRegistry() != null ? properties.getRegistry().getEvictTopic() : null;
            return new io.github.atengk.boot.wechat.mp.registry.RedisWechatMpConfigEvictBroadcaster(
                    redisTemplate, configRegistry, eventPublisher, topic);
        }
    }

    /**
     * Redis Pub/Sub 配置热驱逐监听容器装配（隔离 RedisConnectionFactory 反射扫描边界）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "org.springframework.data.redis.core.StringRedisTemplate",
            "org.springframework.data.redis.connection.RedisConnectionFactory",
            "org.springframework.data.redis.listener.RedisMessageListenerContainer"
    })
    @ConditionalOnBean(type = {
            "org.springframework.data.redis.core.StringRedisTemplate",
            "org.springframework.data.redis.connection.RedisConnectionFactory"
    })
    @ConditionalOnProperty(prefix = "ateng.boot.wechat.mp.registry", name = "evict-pub-sub-enabled",
            havingValue = "true", matchIfMissing = true)
    static class RedisEvictListenerConfiguration {

        @Bean(name = "wechatMpEvictRedisMessageListenerContainer")
        @ConditionalOnMissingBean(name = "wechatMpEvictRedisMessageListenerContainer")
        public org.springframework.data.redis.listener.RedisMessageListenerContainer wechatMpEvictRedisMessageListenerContainer(
                org.springframework.data.redis.connection.RedisConnectionFactory connectionFactory,
                ObjectProvider<io.github.atengk.boot.wechat.mp.registry.RedisWechatMpConfigEvictBroadcaster> broadcasterProvider) {
            org.springframework.data.redis.listener.RedisMessageListenerContainer container =
                    new org.springframework.data.redis.listener.RedisMessageListenerContainer();
            container.setConnectionFactory(connectionFactory);
            io.github.atengk.boot.wechat.mp.registry.RedisWechatMpConfigEvictBroadcaster broadcaster =
                    broadcasterProvider != null ? broadcasterProvider.getIfAvailable() : null;
            if (broadcaster != null) {
                container.addMessageListener(
                        broadcaster,
                        new org.springframework.data.redis.listener.ChannelTopic(broadcaster.getTopic())
                );
            }
            return container;
        }
    }

    /**
     * 基于 Micrometer 的可选低基数指标装配（字符串类名隔离，缺依赖零类加载异常）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.micrometer.core.instrument.MeterRegistry")
    @ConditionalOnBean(type = "io.micrometer.core.instrument.MeterRegistry")
    static class MicrometerMetricsConfiguration {

        @Bean
        @ConditionalOnMissingBean(WechatMpMetricsRecorder.class)
        public WechatMpMetricsRecorder wechatMpMetrics(io.micrometer.core.instrument.MeterRegistry meterRegistry) {
            return new io.github.atengk.boot.wechat.mp.metrics.WechatMpMetrics(meterRegistry);
        }
    }
}
