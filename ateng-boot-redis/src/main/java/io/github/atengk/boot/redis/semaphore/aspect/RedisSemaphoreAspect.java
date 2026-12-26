package io.github.atengk.boot.redis.semaphore.aspect;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.semaphore.RedisSemaphoreTemplate;
import io.github.atengk.boot.redis.semaphore.annotation.RedisSemaphore;
import io.github.atengk.boot.redis.semaphore.enums.SemaphoreMode;
import io.github.atengk.boot.redis.util.RedisAspectSupport;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.core.Ordered;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.lang.reflect.Method;
import java.time.Duration;

/**
 * 声明式分布式信号量 AOP 切面
 * <p>
 * 实现 {@link Ordered} 确保严格位于限流与幂等之后、分布式锁与事务之前（默认 {@code HIGHEST_PRECEDENCE + 350}），
 * 依托 Core 只读安全 {@code SpelUtil} 支持动态信号量名称、条件生效与同类降级回调。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Aspect
public class RedisSemaphoreAspect implements Ordered {

    private final RedisSemaphoreTemplate semaphoreTemplate;
    private final int order;

    public RedisSemaphoreAspect(RedisSemaphoreTemplate semaphoreTemplate) {
        this(semaphoreTemplate, null);
    }

    public RedisSemaphoreAspect(RedisSemaphoreTemplate semaphoreTemplate, RedisProperties redisProperties) {
        Assert.notNull(semaphoreTemplate, "semaphoreTemplate must not be null");
        this.semaphoreTemplate = semaphoreTemplate;
        this.order = (redisProperties != null && redisProperties.getSemaphore() != null)
                ? redisProperties.getSemaphore().getAspectOrder()
                : RedisProperties.SemaphoreProperties.DEFAULT_ASPECT_ORDER;
    }

    @Override
    public int getOrder() {
        return order;
    }

    @Around("@annotation(redisSemaphore)")
    public Object around(ProceedingJoinPoint joinPoint, RedisSemaphore redisSemaphore) throws Throwable {
        Method targetMethod = RedisAspectSupport.resolveTargetMethod(joinPoint);
        RedisSemaphore resolved = RedisAspectSupport.resolveAnnotation(
                targetMethod, RedisSemaphore.class, redisSemaphore);

        if (!RedisAspectSupport.evaluateCondition(joinPoint, targetMethod, resolved.condition(), "分布式信号量")) {
            return joinPoint.proceed();
        }

        String rawName = StringUtils.hasText(resolved.name()) ? resolved.name() : resolved.value();
        String semaphoreName = StringUtils.hasText(rawName)
                ? RedisAspectSupport.evaluateKey(joinPoint, targetMethod, rawName, "分布式信号量")
                : RedisAspectSupport.defaultMethodKey(targetMethod);

        Duration waitTimeout = parseDuration(resolved.waitTimeout(), "waitTimeout");
        Duration leaseTime = parseDuration(resolved.leaseTime(), "leaseTime");
        SemaphoreMode mode = (resolved.mode() != null && resolved.mode().length > 0) ? resolved.mode()[0] : null;
        String fallbackMethod = resolved.fallbackMethod();

        if (StringUtils.hasText(fallbackMethod)) {
            return semaphoreTemplate.execute(
                    semaphoreName,
                    resolved.totalPermits(),
                    resolved.acquirePermits(),
                    waitTimeout,
                    leaseTime,
                    mode,
                    resolved.message(),
                    joinPoint::proceed,
                    () -> RedisAspectSupport.invokeFallback(
                            joinPoint,
                            targetMethod,
                            fallbackMethod,
                            new BusinessException(CommonResultCode.TOO_MANY_REQUESTS,
                                    StringUtils.hasText(resolved.message())
                                            ? resolved.message()
                                            : "当前系统并发过高，获取信号量许可证超时: " + semaphoreName)
                    )
            );
        }

        return semaphoreTemplate.execute(
                semaphoreName,
                resolved.totalPermits(),
                resolved.acquirePermits(),
                waitTimeout,
                leaseTime,
                mode,
                resolved.message(),
                joinPoint::proceed,
                null
        );
    }

    /**
     * 解析时长表达式字符串为标准 {@link Duration}
     */
    public static Duration parseDuration(String text, String attrName) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String trimmed = text.trim();
        if (trimmed.matches("\\d+")) {
            return Duration.ofSeconds(Long.parseLong(trimmed));
        }
        try {
            return DurationStyle.detectAndParse(trimmed);
        } catch (Exception e) {
            throw new IllegalArgumentException("无法解析 @RedisSemaphore " + attrName + " 时长表达式: " + text, e);
        }
    }
}
