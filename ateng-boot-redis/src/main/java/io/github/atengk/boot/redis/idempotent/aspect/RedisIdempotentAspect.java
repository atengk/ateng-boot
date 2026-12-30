package io.github.atengk.boot.redis.idempotent.aspect;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.exception.IdempotentException;
import io.github.atengk.boot.redis.idempotent.RedisIdempotentTemplate;
import io.github.atengk.boot.redis.idempotent.annotation.RedisIdempotent;
import io.github.atengk.boot.redis.idempotent.enums.DuplicateStrategy;
import io.github.atengk.boot.redis.properties.RedisProperties;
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
 * 生产级声明式分布式防重幂等 AOP 切面
 * <p>
 * 实现 {@link Ordered} 确保严格位于限流之后、信号量/分布式锁/事务之前（默认 {@code HIGHEST_PRECEDENCE + 300}）；
 * 接入 Core 只读安全 {@code SpelUtil}，完整继承全局 {@code defaultExpire}、{@code lockExpire}、
 * {@code deleteOnFailure} 与 {@code duplicateStrategy} 配置，支持租户隔离、条件开关与同类降级回调。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
@Aspect
public class RedisIdempotentAspect implements Ordered {

    private final RedisIdempotentTemplate idempotentTemplate;
    private final RedisProperties redisProperties;
    private final int order;

    public RedisIdempotentAspect(RedisIdempotentTemplate idempotentTemplate, RedisProperties redisProperties) {
        Assert.notNull(idempotentTemplate, "idempotentTemplate must not be null");
        this.idempotentTemplate = idempotentTemplate;
        this.redisProperties = redisProperties;
        this.order = (redisProperties != null && redisProperties.getIdempotent() != null)
                ? redisProperties.getIdempotent().getAspectOrder()
                : RedisProperties.IdempotentProperties.DEFAULT_ASPECT_ORDER;
    }

    public RedisIdempotentAspect(RedisIdempotentTemplate idempotentTemplate) {
        this(idempotentTemplate, null);
    }

    @Override
    public int getOrder() {
        return order;
    }

    @Around("@annotation(redisIdempotent)")
    public Object around(ProceedingJoinPoint joinPoint, RedisIdempotent redisIdempotent) throws Throwable {
        Method targetMethod = RedisAspectSupport.resolveTargetMethod(joinPoint);
        RedisIdempotent resolved = RedisAspectSupport.resolveAnnotation(
                targetMethod, RedisIdempotent.class, redisIdempotent);

        if (!RedisAspectSupport.evaluateCondition(joinPoint, targetMethod, resolved.condition(), "防重幂等")) {
            return joinPoint.proceed();
        }

        String businessKey = resolveKey(joinPoint, targetMethod, resolved);
        if (resolved.tenantIsolated()) {
            String tenantId = TenantContextHolder.getTenantId();
            if (StringUtils.hasText(tenantId)) {
                businessKey = "t:" + tenantId.trim() + ":" + businessKey;
            }
        }

        Duration expire = parseExpire(resolved.expire());
        Duration lockExpire = parseExpire(resolved.lockExpire());
        boolean deleteOnFailure = resolveDeleteOnFailure(resolved);
        DuplicateStrategy strategy = resolveStrategy(resolved);
        String fallbackMethod = resolved.fallbackMethod();

        try {
            return idempotentTemplate.execute(
                    resolved.prefix(),
                    businessKey,
                    expire,
                    lockExpire,
                    deleteOnFailure,
                    strategy,
                    resolved.message(),
                    joinPoint::proceed
            );
        } catch (IdempotentException ex) {
            if (StringUtils.hasText(fallbackMethod)) {
                return RedisAspectSupport.invokeFallback(joinPoint, targetMethod, fallbackMethod, ex);
            }
            throw ex;
        }
    }

    private String resolveKey(ProceedingJoinPoint joinPoint, Method targetMethod, RedisIdempotent annotation) {
        if (StringUtils.hasText(annotation.key())) {
            return RedisAspectSupport.evaluateKey(joinPoint, targetMethod, annotation.key(), "幂等键");
        }
        return RedisAspectSupport.defaultMethodKey(targetMethod);
    }

    private boolean resolveDeleteOnFailure(RedisIdempotent annotation) {
        if (StringUtils.hasText(annotation.onFailure())) {
            String policy = annotation.onFailure().trim();
            if ("DELETE".equalsIgnoreCase(policy)) {
                return true;
            }
            if ("KEEP_FAILED".equalsIgnoreCase(policy)) {
                return false;
            }
            throw new IllegalArgumentException("@RedisIdempotent onFailure 仅支持 DELETE / KEEP_FAILED: " + policy);
        }
        if (!annotation.deleteOnFailure()) {
            return false;
        }
        if (redisProperties != null && redisProperties.getIdempotent() != null) {
            return redisProperties.getIdempotent().isDeleteOnFailure();
        }
        return true;
    }

    private DuplicateStrategy resolveStrategy(RedisIdempotent annotation) {
        DuplicateStrategy[] strategies = annotation.strategy();
        if (strategies != null && strategies.length > 0 && strategies[0] != null) {
            return strategies[0];
        }
        if (redisProperties != null && redisProperties.getIdempotent() != null
                && redisProperties.getIdempotent().getDuplicateStrategy() != null) {
            return redisProperties.getIdempotent().getDuplicateStrategy();
        }
        return DuplicateStrategy.THROW_EXCEPTION;
    }

    /**
     * 解析 expire / lockExpire 字符串为标准 Duration 时长
     *
     * @param expireText 时长表达式（如 "10m", "30s", "1h", "100"）
     * @return 标准 Duration，为空时返回 null
     */
    public static Duration parseExpire(String expireText) {
        if (!StringUtils.hasText(expireText)) {
            return null;
        }
        String trimmed = expireText.trim();
        if (trimmed.matches("\\d+")) {
            return Duration.ofSeconds(Long.parseLong(trimmed));
        }
        try {
            return DurationStyle.detectAndParse(trimmed);
        } catch (Exception e) {
            throw new IllegalArgumentException("无法解析 @RedisIdempotent expire 时长表达式: " + expireText, e);
        }
    }
}
