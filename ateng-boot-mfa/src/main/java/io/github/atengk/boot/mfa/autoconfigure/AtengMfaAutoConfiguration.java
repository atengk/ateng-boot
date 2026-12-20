package io.github.atengk.boot.mfa.autoconfigure;

import io.github.atengk.boot.mfa.properties.MfaProperties;
import io.github.atengk.boot.mfa.replay.InMemoryMfaReplayGuard;
import io.github.atengk.boot.mfa.replay.MfaReplayGuard;
import io.github.atengk.boot.mfa.template.MfaTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.time.Clock;

/**
 * MFA 多因素认证自动装配配置类
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
@AutoConfiguration
@AutoConfigureAfter(name = "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration")
@ConditionalOnProperty(prefix = "ateng.boot.mfa", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(MfaProperties.class)
@Import(RedisMfaReplayGuardConfiguration.class)
@RequiredArgsConstructor
public class AtengMfaAutoConfiguration implements InitializingBean {

    private final MfaProperties properties;

    /**
     * 启动期立即执行全量配置合法性预检（Fail-Fast）
     */
    @Override
    public void afterPropertiesSet() {
        properties.validate();
    }

    /**
     * 单机内存兜底防重放守卫（当未启用 Redis 且用户未提供自定义 {@link MfaReplayGuard} 时装配）
     *
     * @param clockProvider 可选时钟 Bean（缺省回退 {@link Clock#systemUTC()}）
     * @return {@link InMemoryMfaReplayGuard} 实例
     */
    @Bean
    @ConditionalOnMissingBean(MfaReplayGuard.class)
    public MfaReplayGuard inMemoryMfaReplayGuard(ObjectProvider<Clock> clockProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        log.warn("未检测到可用的 StringRedisTemplate，ateng-boot-mfa 已启用单机内存 InMemoryMfaReplayGuard。"
                + "该模式仅适用于单实例部署；多节点集群环境请配置 Redis 或提供分布式 MfaReplayGuard Bean。");
        return new InMemoryMfaReplayGuard(properties.getReplay().getMaxLocalEntries(), clock);
    }

    /**
     * 注册无状态 MFA 主操作门面 {@link MfaTemplate}
     *
     * @param replayGuard            同时间步防重放守卫
     * @param clockProvider          可选时间源（缺省回退 {@link Clock#systemUTC()}）
     * @param eventPublisherProvider Spring 事件发布器提供者
     * @return {@link MfaTemplate} 实例
     */
    @Bean
    @ConditionalOnMissingBean(MfaTemplate.class)
    public MfaTemplate mfaTemplate(MfaReplayGuard replayGuard,
                                   ObjectProvider<Clock> clockProvider,
                                   ObjectProvider<ApplicationEventPublisher> eventPublisherProvider) {
        Clock clock = clockProvider.getIfAvailable(Clock::systemUTC);
        ApplicationEventPublisher eventPublisher = eventPublisherProvider.getIfAvailable();
        return new MfaTemplate(properties, replayGuard, clock, eventPublisher);
    }
}
