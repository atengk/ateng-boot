package io.github.atengk.boot.redis.ratelimit.aspect;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.ratelimit.RedisRateLimiterClient;
import io.github.atengk.boot.redis.ratelimit.annotation.RedisRateLimit;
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
 * 业务级声明式分布式限流 AOP 切面
 * <p>
 * 实现 {@link Ordered} 置于四大分布式切面最外层（默认 {@code HIGHEST_PRECEDENCE + 200}），
 * 拦截洪峰请求避免穿透至下游幂等、信号量、分布式锁与数据库事务。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Aspect
public class RedisRateLimitAspect implements Ordered {

    private final RedisRateLimiterClient rateLimiterClient;
    private final int order;

    public RedisRateLimitAspect(RedisRateLimiterClient rateLimiterClient) {
        this(rateLimiterClient, null);
    }

    public RedisRateLimitAspect(RedisRateLimiterClient rateLimiterClient, RedisProperties redisProperties) {
        Assert.notNull(rateLimiterClient, "rateLimiterClient must not be null");
        this.rateLimiterClient = rateLimiterClient;
        this.order = (redisProperties != null && redisProperties.getRatelimit() != null)
                ? redisProperties.getRatelimit().getAspectOrder()
                : RedisProperties.RateLimitProperties.DEFAULT_ASPECT_ORDER;
    }

    @Override
    public int getOrder() {
        return order;
    }

    @Around("@annotation(redisRateLimit)")
    public Object around(ProceedingJoinPoint joinPoint, RedisRateLimit redisRateLimit) throws Throwable {
        Method targetMethod = RedisAspectSupport.resolveTargetMethod(joinPoint);
        RedisRateLimit resolved = RedisAspectSupport.resolveAnnotation(
                targetMethod, RedisRateLimit.class, redisRateLimit);

        if (!RedisAspectSupport.evaluateCondition(joinPoint, targetMethod, resolved.condition(), "分布式限流")) {
            return joinPoint.proceed();
        }

        String rawKey = StringUtils.hasText(resolved.key()) ? resolved.key() : resolved.value();
        String limitKey = StringUtils.hasText(rawKey)
                ? RedisAspectSupport.evaluateKey(joinPoint, targetMethod, rawKey, "分布式限流")
                : RedisAspectSupport.defaultMethodKey(targetMethod);

        Duration interval = parseDuration(resolved.interval(), "interval", Duration.ofSeconds(1));
        Duration timeout = parseDuration(resolved.timeout(), "timeout", Duration.ZERO);
        String fallbackMethod = resolved.fallbackMethod();

        if (StringUtils.hasText(fallbackMethod)) {
            return rateLimiterClient.execute(
                    limitKey,
                    resolved.rate(),
                    interval,
                    resolved.permits(),
                    timeout,
                    resolved.message(),
                    joinPoint::proceed,
                    () -> RedisAspectSupport.invokeFallback(
                            joinPoint,
                            targetMethod,
                            fallbackMethod,
                            new BusinessException(CommonResultCode.TOO_MANY_REQUESTS, resolved.message())
                    )
            );
        }

        return rateLimiterClient.execute(
                limitKey,
                resolved.rate(),
                interval,
                resolved.permits(),
                timeout,
                resolved.message(),
                joinPoint::proceed,
                null
        );
    }

    /**
     * 解析时长表达式字符串为标准 {@link Duration}
     */
    public static Duration parseDuration(String text, String attrName, Duration defaultValue) {
        if (!StringUtils.hasText(text)) {
            return defaultValue;
        }
        String trimmed = text.trim();
        if (trimmed.matches("\\d+")) {
            return Duration.ofSeconds(Long.parseLong(trimmed));
        }
        try {
            return DurationStyle.detectAndParse(trimmed);
        } catch (Exception e) {
            throw new IllegalArgumentException("无法解析 @RedisRateLimit " + attrName + " 时长表达式: " + text, e);
        }
    }
}
