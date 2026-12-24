package io.github.atengk.boot.wechat.mp.autoconfigure;

import io.github.atengk.boot.wechat.mp.http.WechatMpHttpClient;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigRegistry;
import io.github.atengk.boot.wechat.mp.support.WechatMpBaseUrlValidator;
import io.github.atengk.boot.wechat.mp.template.WechatMpTemplate;
import io.github.atengk.boot.wechat.mp.token.DefaultWechatMpAccessTokenProvider;
import io.github.atengk.boot.wechat.mp.token.InMemoryWechatMpAccessTokenStore;
import io.github.atengk.boot.wechat.mp.token.WechatMpAccessTokenProvider;
import io.github.atengk.boot.wechat.mp.token.WechatMpAccessTokenStore;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.web.client.RestClient;

/**
 * 微信小程序协议底座防御性自动装配类
 * 遵循总开关守卫、{@link ConditionalOnMissingBean} 可覆写、可选 Redis 字符串类名隔离与 {@code prod} 非 HTTPS 启动阻断
 *
 * @author Ateng
 * @since 2026-12-24
 */
@AutoConfiguration(afterName = "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration")
@ConditionalOnClass({RestClient.class, WechatMpTemplate.class})
@ConditionalOnProperty(prefix = "ateng.boot.wechat.mp", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(WechatMpProperties.class)
@Import(AtengWechatMpAutoConfiguration.RedisTokenStoreConfiguration.class)
public class AtengWechatMpAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(WechatMpConfigRegistry.class)
    public WechatMpConfigRegistry wechatMpConfigRegistry(WechatMpProperties properties) {
        return new WechatMpConfigRegistry(properties);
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
    @ConditionalOnMissingBean(WechatMpTemplate.class)
    public WechatMpTemplate wechatMpTemplate(WechatMpConfigRegistry configRegistry,
                                             WechatMpHttpClient httpClient,
                                             WechatMpAccessTokenProvider accessTokenProvider,
                                             WechatMpProperties properties) {
        return new WechatMpTemplate(configRegistry, httpClient, accessTokenProvider, properties);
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
}
