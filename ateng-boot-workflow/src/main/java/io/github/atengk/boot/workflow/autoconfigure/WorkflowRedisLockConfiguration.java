package io.github.atengk.boot.workflow.autoconfigure;

import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.spi.RedisWorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.WorkflowLockProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis 分布式短锁条件装配配置类（优先于本地分段锁）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.data.redis.core.StringRedisTemplate")
@ConditionalOnBean(type = "org.springframework.data.redis.core.StringRedisTemplate")
class WorkflowRedisLockConfiguration {

    /**
     * 当容器存在 {@link StringRedisTemplate} 且未自定义 {@link WorkflowLockProvider} 时装配分布式短锁
     *
     * @param redisTemplate Redis 字符串模板
     * @param properties    工作流配置属性
     * @return Redis 分布式短锁提供者
     */
    @Bean
    @ConditionalOnMissingBean(WorkflowLockProvider.class)
    public WorkflowLockProvider redisWorkflowLockProvider(StringRedisTemplate redisTemplate,
                                                          WorkflowProperties properties) {
        return new RedisWorkflowLockProvider(redisTemplate, properties.getLock().getKeyPrefix());
    }
}
