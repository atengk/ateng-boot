package io.github.atengk.boot.mfa.autoconfigure;

import io.github.atengk.boot.mfa.properties.MfaProperties;
import io.github.atengk.boot.mfa.replay.MfaReplayGuard;
import io.github.atengk.boot.mfa.replay.RedisMfaReplayGuard;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 基于 Redis Lua 的分布式 MFA 防重放守卫隔离配置类
 * <p>
 * 通过独立隔离配置与全限定类名条件检查，确保未引入 {@code spring-data-redis} 的纯净单体应用
 * 绝不触发 {@link NoClassDefFoundError}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
public class RedisMfaReplayGuardConfiguration {

    /**
     * 当容器存在 {@link StringRedisTemplate} 且未自定义 {@link MfaReplayGuard} 时，
     * 自动装配基于 Redis 单键 Lua 原子脚本的分布式防重放守卫
     *
     * @param stringRedisTemplate Redis 字符串操作模板
     * @param properties          MFA 配置属性
     * @return {@link RedisMfaReplayGuard} 实例
     */
    @Bean
    @ConditionalOnMissingBean(MfaReplayGuard.class)
    public MfaReplayGuard redisMfaReplayGuard(StringRedisTemplate stringRedisTemplate, MfaProperties properties) {
        MfaProperties.ReplayProperties replay = properties.getReplay();
        return new RedisMfaReplayGuard(stringRedisTemplate, replay.getKeyPrefix(), replay.getFailurePolicy());
    }
}
