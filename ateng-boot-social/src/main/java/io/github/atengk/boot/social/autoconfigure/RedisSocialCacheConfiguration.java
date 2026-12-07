package io.github.atengk.boot.social.autoconfigure;

import io.github.atengk.boot.social.properties.AtengSocialProperties;
import io.github.atengk.boot.social.provider.RedisWecomAccessTokenStore;
import io.github.atengk.boot.social.provider.WecomAccessTokenStore;
import io.github.atengk.boot.social.state.RedisSocialStateStore;
import io.github.atengk.boot.social.state.SocialStateStore;
import io.github.atengk.boot.social.ticket.BindTicketStore;
import io.github.atengk.boot.social.ticket.RedisBindTicketStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 社交登录基于 Redis 的分布式状态与票据缓存自动装配
 *
 * @author Ateng
 * @since 2026-11-03
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
public class RedisSocialCacheConfiguration {

    @Bean
    @ConditionalOnMissingBean(SocialStateStore.class)
    public SocialStateStore redisSocialStateStore(StringRedisTemplate stringRedisTemplate, AtengSocialProperties properties) {
        return new RedisSocialStateStore(
                stringRedisTemplate,
                properties.getStateKeyPrefix(),
                properties.getStateTimeout()
        );
    }

    @Bean
    @ConditionalOnMissingBean(BindTicketStore.class)
    public BindTicketStore redisBindTicketStore(StringRedisTemplate stringRedisTemplate, AtengSocialProperties properties) {
        return new RedisBindTicketStore(
                stringRedisTemplate,
                properties.getBindTicketKeyPrefix(),
                properties.getBindTicketTimeout()
        );
    }

    @Bean
    @ConditionalOnMissingBean(WecomAccessTokenStore.class)
    public WecomAccessTokenStore redisWecomAccessTokenStore(StringRedisTemplate stringRedisTemplate,
                                                            AtengSocialProperties properties) {
        return new RedisWecomAccessTokenStore(
                stringRedisTemplate,
                properties.getWecomTokenKeyPrefix()
        );
    }
}
