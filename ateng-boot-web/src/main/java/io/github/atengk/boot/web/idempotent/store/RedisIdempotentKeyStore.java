package io.github.atengk.boot.web.idempotent.store;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.util.Assert;

import java.util.Collections;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 基于 StringRedisTemplate 的分布式接口幂等键存储实现
 * 使用 Redis {@code SET key ownerToken NX PX} 原语保证全局原子排他抢占，并结合 Lua 脚本执行持有者令牌原子校验解锁
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RedisIdempotentKeyStore implements IdempotentKeyStore {

    /**
     * 幂等加锁默认占位标识值
     */
    private static final String LOCK_VALUE = "1";

    /**
     * 原子比对持有者令牌并释放锁的 Lua 脚本（彻底消除超时后前序请求误删后序请求锁的竞态）
     */
    private static final String COMPARE_AND_DELETE_LUA = """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """;

    private final StringRedisTemplate redisTemplate;
    private final RedisScript<Long> compareAndDeleteScript;

    /**
     * 构造基于 StringRedisTemplate 的幂等存储
     *
     * @param redisTemplate Spring Redis 模板
     */
    public RedisIdempotentKeyStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.compareAndDeleteScript = new DefaultRedisScript<>(COMPARE_AND_DELETE_LUA, Long.class);
    }

    @Override
    public boolean supportsOwnerToken() {
        return true;
    }

    @Override
    public boolean tryLock(String key, long timeout, TimeUnit unit) {
        Assert.hasText(key, "idempotent key must not be blank");
        Objects.requireNonNull(unit, "time unit must not be null");
        if (timeout <= 0) {
            throw new IllegalArgumentException("idempotent timeout must be positive");
        }
        try {
            Boolean success = redisTemplate.opsForValue().setIfAbsent(key, LOCK_VALUE, timeout, unit);
            return Boolean.TRUE.equals(success);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redis 幂等锁加锁失败", e);
        }
    }

    @Override
    public boolean tryLock(String key, String ownerToken, long timeout, TimeUnit unit) {
        Assert.hasText(key, "idempotent key must not be blank");
        Objects.requireNonNull(unit, "time unit must not be null");
        if (timeout <= 0) {
            throw new IllegalArgumentException("idempotent timeout must be positive");
        }
        String token = (ownerToken != null && !ownerToken.isBlank()) ? ownerToken : LOCK_VALUE;
        long ttlMillis = Math.max(1L, unit.toMillis(timeout));
        try {
            Boolean success = redisTemplate.opsForValue().setIfAbsent(key, token, ttlMillis, TimeUnit.MILLISECONDS);
            return Boolean.TRUE.equals(success);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redis 幂等锁加锁失败", e);
        }
    }

    @Override
    public void unlock(String key) {
        Assert.hasText(key, "idempotent key must not be blank");
        try {
            redisTemplate.delete(key);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redis 幂等锁释放失败", e);
        }
    }

    @Override
    public void unlock(String key, String ownerToken) {
        Assert.hasText(key, "idempotent key must not be blank");
        if (ownerToken == null || ownerToken.isBlank()) {
            unlock(key);
            return;
        }
        try {
            redisTemplate.execute(compareAndDeleteScript, Collections.singletonList(key), ownerToken);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redis 幂等锁原子校验释放失败", e);
        }
    }

    @Override
    public boolean isLocked(String key) {
        Assert.hasText(key, "idempotent key must not be blank");
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(key));
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redis 幂等锁状态查询失败", e);
        }
    }
}
