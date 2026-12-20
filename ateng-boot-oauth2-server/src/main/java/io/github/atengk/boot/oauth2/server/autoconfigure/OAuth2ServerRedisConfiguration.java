package io.github.atengk.boot.oauth2.server.autoconfigure;

import io.github.atengk.boot.oauth2.server.properties.OAuth2ServerProperties;
import io.github.atengk.boot.oauth2.server.spi.OAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.spi.OAuth2TokenStore;
import io.github.atengk.boot.oauth2.server.store.RedisOAuth2ConsentStore;
import io.github.atengk.boot.oauth2.server.store.RedisOAuth2TokenStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;

/**
 * OAuth 2.0 分布式 Redis Lua 双模存储自动装配配置类
 * 当容器存在 {@link StringRedisTemplate} 且未禁用 Redis 存储时优先启用
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(StringRedisTemplate.class)
@ConditionalOnBean(StringRedisTemplate.class)
@ConditionalOnProperty(
        prefix = "ateng.boot.oauth2.server.store",
        name = "redis-enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class OAuth2ServerRedisConfiguration {

    @Bean
    @ConditionalOnMissingBean(OAuth2TokenStore.class)
    public OAuth2TokenStore redisOAuth2TokenStore(StringRedisTemplate redisTemplate,
                                                  OAuth2ServerProperties properties,
                                                  ObjectProvider<Clock> clockProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        return new RedisOAuth2TokenStore(redisTemplate, properties.getStore().getRedisKeyPrefix(), clock);
    }

    @Bean
    @ConditionalOnMissingBean(OAuth2ConsentStore.class)
    public OAuth2ConsentStore redisOAuth2ConsentStore(StringRedisTemplate redisTemplate,
                                                      OAuth2ServerProperties properties,
                                                      ObjectProvider<Clock> clockProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        return new RedisOAuth2ConsentStore(redisTemplate, properties.getStore().getRedisKeyPrefix(), clock);
    }
}
