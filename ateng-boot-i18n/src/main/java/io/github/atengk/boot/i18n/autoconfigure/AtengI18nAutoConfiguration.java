package io.github.atengk.boot.i18n.autoconfigure;

import io.github.atengk.boot.i18n.broadcaster.I18nInvalidationBroadcaster;
import io.github.atengk.boot.i18n.broadcaster.LocalI18nInvalidationBroadcaster;
import io.github.atengk.boot.i18n.cache.I18nL2CacheStore;
import io.github.atengk.boot.i18n.core.DynamicMessageSource;
import io.github.atengk.boot.i18n.properties.I18nProperties;
import io.github.atengk.boot.i18n.spi.I18nMessageLoader;
import io.github.atengk.boot.i18n.spi.I18nScopeResolver;
import io.github.atengk.boot.i18n.spi.NoOpI18nMessageLoader;
import io.github.atengk.boot.i18n.template.I18nTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.context.MessageSourceProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

import java.time.Duration;

/**
 * 动态国际化基础设施自动装配类
 * <p>
 * 显式声明在 {@link MessageSourceAutoConfiguration} 之前装配，接管 Spring 容器主 {@code messageSource} Bean，
 * 同时绑定原生 {@code spring.messages.*} 配置构建静态 {@link ResourceBundleMessageSource} 作为父级兜底，
 * 确保容器内动态与静态国际化能力无缝共存。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@AutoConfiguration(
        before = MessageSourceAutoConfiguration.class,
        beforeName = {
                "org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration",
                "io.github.atengk.boot.web.autoconfigure.AtengWebAutoConfiguration"
        },
        afterName = "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration"
)
@ConditionalOnClass(DynamicMessageSource.class)
@ConditionalOnProperty(prefix = "ateng.boot.i18n", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(I18nProperties.class)
@Import({
        AtengI18nAutoConfiguration.RedisL2CacheConfiguration.class,
        AtengI18nAutoConfiguration.RedisClusterBroadcasterConfiguration.class,
        AtengI18nAutoConfiguration.WebLocaleResolverConfiguration.class,
        AtengI18nAutoConfiguration.WebErrorMessageResolverConfiguration.class
})
public class AtengI18nAutoConfiguration {

    /**
     * 当宿主未提供自定义词条加载器时装配空载默认实现，保障平滑启动与静态资源兼容
     *
     * @return 默认空载 {@link I18nMessageLoader}
     */
    @Bean
    @ConditionalOnMissingBean(I18nMessageLoader.class)
    public I18nMessageLoader noOpI18nMessageLoader() {
        return new NoOpI18nMessageLoader();
    }

    /**
     * 当宿主未提供自定义作用域解析器时装配默认单一作用域解析器
     *
     * @param properties 国际化配置属性
     * @return 默认 {@link I18nScopeResolver}
     */
    @Bean
    @ConditionalOnMissingBean(I18nScopeResolver.class)
    public I18nScopeResolver defaultI18nScopeResolver(I18nProperties properties) {
        return I18nScopeResolver.single(properties.getDefaultScope());
    }

    /**
     * 注册主动态分级消息源 {@code messageSource}，并保留静态 {@link ResourceBundleMessageSource} 作为父级兜底
     *
     * @param messageLoader         动态词条加载器
     * @param scopeResolver         作用域解析器
     * @param properties            国际化配置属性
     * @param environment           Spring 环境对象（用于继承 {@code spring.messages.*} 原生配置）
     * @param customParentProviders 可选自定义父级静态消息源（若存在非主名静态消息源时可覆盖默认 ResourceBundle）
     * @return 主 {@link DynamicMessageSource} 实例
     */
    @Bean(name = AbstractApplicationContext.MESSAGE_SOURCE_BEAN_NAME)
    @Primary
    @ConditionalOnMissingBean(name = AbstractApplicationContext.MESSAGE_SOURCE_BEAN_NAME)
    public DynamicMessageSource dynamicMessageSource(I18nMessageLoader messageLoader,
                                                     I18nScopeResolver scopeResolver,
                                                     I18nProperties properties,
                                                     Environment environment,
                                                     ObjectProvider<I18nL2CacheStore> l2CacheStoreProvider,
                                                     ObjectProvider<MessageSource> customParentProviders) {
        DynamicMessageSource dynamicMessageSource = new DynamicMessageSource(
                messageLoader,
                scopeResolver,
                properties,
                l2CacheStoreProvider != null ? l2CacheStoreProvider.getIfAvailable() : null
        );
        MessageSource staticParent = buildStaticParentMessageSource(environment, customParentProviders);
        dynamicMessageSource.setParentMessageSource(staticParent);
        return dynamicMessageSource;
    }

    /**
     * 当未启用或未装配 Redis 集群广播器时，装配进程内本地事件广播器兜底
     *
     * @param eventPublisher Spring 事件发布器
     * @return {@link LocalI18nInvalidationBroadcaster} 实例
     */
    @Bean
    @ConditionalOnMissingBean(I18nInvalidationBroadcaster.class)
    public I18nInvalidationBroadcaster localI18nInvalidationBroadcaster(ApplicationEventPublisher eventPublisher) {
        return new LocalI18nInvalidationBroadcaster(eventPublisher);
    }

    /**
     * 注册对外编程式对称操作门面 {@link I18nTemplate}
     *
     * @param dynamicMessageSource    动态消息源内核
     * @param properties              国际化配置属性
     * @param invalidationBroadcaster 缓存失效广播器
     * @return {@link I18nTemplate} 实例
     */
    @Bean
    @ConditionalOnMissingBean(I18nTemplate.class)
    public I18nTemplate i18nTemplate(DynamicMessageSource dynamicMessageSource,
                                     I18nProperties properties,
                                     ObjectProvider<I18nInvalidationBroadcaster> invalidationBroadcaster) {
        return new I18nTemplate(
                dynamicMessageSource,
                properties,
                invalidationBroadcaster != null ? invalidationBroadcaster.getIfAvailable() : null
        );
    }

    /**
     * 基于 Spring Data Redis Hash 的可选二级共享缓存配置
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnProperty(prefix = "ateng.boot.i18n.cache", name = "redis-enabled", havingValue = "true", matchIfMissing = true)
    static class RedisL2CacheConfiguration {

        @Bean
        @ConditionalOnMissingBean(I18nL2CacheStore.class)
        public I18nL2CacheStore redisI18nL2CacheStore(
                org.springframework.data.redis.core.StringRedisTemplate redisTemplate,
                I18nProperties properties) {
            return new io.github.atengk.boot.i18n.cache.RedisI18nL2CacheStore(redisTemplate, properties);
        }
    }

    /**
     * 基于 Redis Pub/Sub 的跨节点集群缓存失效广播配置
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
    @ConditionalOnProperty(prefix = "ateng.boot.i18n.cluster", name = "enabled", havingValue = "true", matchIfMissing = true)
    @Import(RedisPubSubListenerConfiguration.class)
    static class RedisClusterBroadcasterConfiguration {

        @Bean
        @ConditionalOnMissingBean(I18nInvalidationBroadcaster.class)
        public io.github.atengk.boot.i18n.broadcaster.RedisI18nInvalidationBroadcaster redisI18nInvalidationBroadcaster(
                org.springframework.data.redis.core.StringRedisTemplate redisTemplate,
                DynamicMessageSource dynamicMessageSource,
                ApplicationEventPublisher eventPublisher,
                I18nProperties properties) {
            String topic = properties.getCluster() != null ? properties.getCluster().getTopic() : null;
            return new io.github.atengk.boot.i18n.broadcaster.RedisI18nInvalidationBroadcaster(
                    redisTemplate,
                    dynamicMessageSource,
                    eventPublisher,
                    topic
            );
        }
    }

    /**
     * Redis Pub/Sub 集群失效监听容器配置（隔离 RedisConnectionFactory 反射扫描边界）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = {
            "org.springframework.data.redis.connection.RedisConnectionFactory",
            "org.springframework.data.redis.listener.RedisMessageListenerContainer"
    })
    @ConditionalOnBean(type = {
            "org.springframework.data.redis.connection.RedisConnectionFactory",
            "io.github.atengk.boot.i18n.broadcaster.RedisI18nInvalidationBroadcaster"
    })
    @ConditionalOnProperty(prefix = "ateng.boot.i18n.cluster", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class RedisPubSubListenerConfiguration {

        @Bean(name = "i18nInvalidationRedisMessageListenerContainer")
        @ConditionalOnMissingBean(name = "i18nInvalidationRedisMessageListenerContainer")
        public org.springframework.data.redis.listener.RedisMessageListenerContainer i18nInvalidationRedisMessageListenerContainer(
                org.springframework.data.redis.connection.RedisConnectionFactory connectionFactory,
                io.github.atengk.boot.i18n.broadcaster.RedisI18nInvalidationBroadcaster broadcaster) {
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
     * Servlet WebMvc 请求语种协商器自动装配（注册主 localeResolver Bean 接管默认 AcceptHeaderLocaleResolver）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = {
            "org.springframework.web.servlet.LocaleResolver",
            "jakarta.servlet.http.HttpServletRequest"
    })
    @ConditionalOnProperty(prefix = "ateng.boot.i18n.locale-resolver", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class WebLocaleResolverConfiguration {

        @Bean(name = "localeResolver")
        @ConditionalOnMissingBean(name = "localeResolver")
        public io.github.atengk.boot.i18n.web.AtengLocaleResolver localeResolver(I18nProperties properties) {
            return new io.github.atengk.boot.i18n.web.AtengLocaleResolver(properties);
        }
    }

    /**
     * 面向 ateng-boot-web GlobalExceptionHandler 的 ErrorMessageResolver SPI 条件装配
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "io.github.atengk.boot.web.handler.ErrorMessageResolver")
    @ConditionalOnProperty(prefix = "ateng.boot.i18n.error-resolver", name = "enabled", havingValue = "true", matchIfMissing = true)
    static class WebErrorMessageResolverConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "dynamicErrorMessageResolver")
        public io.github.atengk.boot.web.handler.ErrorMessageResolver dynamicErrorMessageResolver(
                DynamicMessageSource dynamicMessageSource,
                I18nProperties properties) {
            return new io.github.atengk.boot.i18n.web.DynamicErrorMessageResolver(dynamicMessageSource, properties);
        }
    }

    private MessageSource buildStaticParentMessageSource(Environment environment,
                                                           ObjectProvider<MessageSource> customParentProviders) {
        MessageSource customParent = customParentProviders != null ? customParentProviders.getIfUnique() : null;
        if (customParent != null) {
            return customParent;
        }
        MessageSourceProperties msgProps = Binder.get(environment)
                .bind("spring.messages", MessageSourceProperties.class)
                .orElseGet(MessageSourceProperties::new);

        ResourceBundleMessageSource parent = new ResourceBundleMessageSource();
        if (StringUtils.hasText(msgProps.getBasename())) {
            parent.setBasenames(StringUtils.commaDelimitedListToStringArray(
                    StringUtils.trimAllWhitespace(msgProps.getBasename())));
        }
        if (msgProps.getEncoding() != null) {
            parent.setDefaultEncoding(msgProps.getEncoding().name());
        }
        parent.setFallbackToSystemLocale(msgProps.isFallbackToSystemLocale());
        Duration cacheDuration = msgProps.getCacheDuration();
        if (cacheDuration != null) {
            parent.setCacheMillis(cacheDuration.toMillis());
        }
        parent.setAlwaysUseMessageFormat(msgProps.isAlwaysUseMessageFormat());
        parent.setUseCodeAsDefaultMessage(msgProps.isUseCodeAsDefaultMessage());
        return parent;
    }
}
