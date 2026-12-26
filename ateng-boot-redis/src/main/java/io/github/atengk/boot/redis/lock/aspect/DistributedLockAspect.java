package io.github.atengk.boot.redis.lock.aspect;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.lock.annotation.DistributedLock;
import io.github.atengk.boot.redis.lock.template.DistributedLockTemplate;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.util.RedisAspectSupport;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.redisson.api.RedissonClient;
import org.springframework.core.Ordered;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 生产级声明式分布式锁 AOP 切面
 * <p>
 * 实现 {@link Ordered} 确保严格位于 {@code @Transactional} 外部（默认 {@code HIGHEST_PRECEDENCE + 400}），
 * 杜绝事务提交前提前放锁导致的并发脏读；全面接入 Core 只读安全 {@code SpelUtil}，支持 {@code condition} 条件开关与
 * {@code fallbackMethod} 同类降级回调。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Aspect
public class DistributedLockAspect implements Ordered {

    private final DistributedLockTemplate distributedLockTemplate;
    private final int order;

    public DistributedLockAspect(DistributedLockTemplate distributedLockTemplate) {
        this(distributedLockTemplate, null);
    }

    public DistributedLockAspect(DistributedLockTemplate distributedLockTemplate, RedisProperties redisProperties) {
        this.distributedLockTemplate = Objects.requireNonNull(distributedLockTemplate, "DistributedLockTemplate must not be null");
        this.order = (redisProperties != null && redisProperties.getLock() != null)
                ? redisProperties.getLock().getAspectOrder()
                : RedisProperties.LockProperties.DEFAULT_ASPECT_ORDER;
    }

    /**
     * 兼容基于 RedissonClient 直接构造的构造器
     */
    public DistributedLockAspect(RedissonClient redissonClient, RedisProperties redisProperties) {
        this(new DistributedLockTemplate(redissonClient, redisProperties), redisProperties);
    }

    @Override
    public int getOrder() {
        return order;
    }

    @Around("@annotation(distributedLock)")
    public Object around(ProceedingJoinPoint joinPoint, DistributedLock distributedLock) throws Throwable {
        Method targetMethod = RedisAspectSupport.resolveTargetMethod(joinPoint);
        DistributedLock resolvedLock = RedisAspectSupport.resolveAnnotation(
                targetMethod, DistributedLock.class, distributedLock);

        if (!RedisAspectSupport.evaluateCondition(joinPoint, targetMethod, resolvedLock.condition(), "分布式锁")) {
            return joinPoint.proceed();
        }

        List<String> rawKeys = resolveLockKeys(joinPoint, targetMethod, resolvedLock);
        String fallbackMethod = resolvedLock.fallbackMethod();

        if (StringUtils.hasText(fallbackMethod)) {
            return distributedLockTemplate.execute(
                    rawKeys,
                    resolvedLock.prefix(),
                    resolvedLock.mode(),
                    resolvedLock.waitTime(),
                    resolvedLock.leaseTime(),
                    resolvedLock.timeUnit(),
                    resolvedLock.message(),
                    joinPoint::proceed,
                    () -> RedisAspectSupport.invokeFallback(
                            joinPoint,
                            targetMethod,
                            fallbackMethod,
                            new BusinessException(CommonResultCode.TOO_MANY_REQUESTS, resolvedLock.message())
                    )
            );
        }

        return distributedLockTemplate.execute(
                rawKeys,
                resolvedLock.prefix(),
                resolvedLock.mode(),
                resolvedLock.waitTime(),
                resolvedLock.leaseTime(),
                resolvedLock.timeUnit(),
                resolvedLock.message(),
                joinPoint::proceed,
                null
        );
    }

    /**
     * 解析生成业务锁键列表（支持单个与数组 SpEL，未指定时以方法全限定签名兜底）
     */
    private List<String> resolveLockKeys(ProceedingJoinPoint joinPoint, Method targetMethod, DistributedLock lock) {
        List<String> rawKeys = new ArrayList<>();

        if (StringUtils.hasText(lock.key())) {
            rawKeys.add(RedisAspectSupport.evaluateKey(joinPoint, targetMethod, lock.key(), "分布式锁"));
        }

        if (lock.keys() != null && lock.keys().length > 0) {
            for (String k : lock.keys()) {
                Assert.hasText(k, "@DistributedLock keys 中不能包含空白键表达式，禁止静默跳过少锁");
                rawKeys.add(RedisAspectSupport.evaluateKey(joinPoint, targetMethod, k, "分布式锁"));
            }
        }

        if (rawKeys.isEmpty()) {
            rawKeys.add(RedisAspectSupport.defaultMethodKey(targetMethod));
        }

        return rawKeys;
    }
}
