package io.github.atengk.boot.web.idempotent.store;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.util.Assert;

import java.time.Duration;
import java.util.Collections;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 基于 RedissonClient 的分布式接口幂等键存储实现
 * 使用 {@link StringCodec#INSTANCE} 与 Lua 脚本提供原子持有者令牌加锁与安全对比释放
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RedissonIdempotentKeyStore implements IdempotentKeyStore {

    /**
     * 幂等加锁默认占位标识值
     */
    private static final String LOCK_VALUE = "1";

    private static final String COMPARE_AND_DELETE_LUA = """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """;

    private final RedissonClient redissonClient;

    /**
     * 构造基于 RedissonClient 的幂等存储
     *
     * @param redissonClient Redisson 客户端
     */
    public RedissonIdempotentKeyStore(RedissonClient redissonClient) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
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
            RBucket<String> bucket = redissonClient.getBucket(key);
            return bucket.setIfAbsent(LOCK_VALUE, Duration.ofMillis(Math.max(1L, unit.toMillis(timeout))));
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 幂等锁加锁失败", e);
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
        try {
            RBucket<String> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
            return bucket.setIfAbsent(token, Duration.ofMillis(Math.max(1L, unit.toMillis(timeout))));
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 幂等锁加锁失败", e);
        }
    }

    @Override
    public void unlock(String key) {
        Assert.hasText(key, "idempotent key must not be blank");
        try {
            RBucket<String> bucket = redissonClient.getBucket(key);
            bucket.delete();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 幂等锁释放失败", e);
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
            redissonClient.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_WRITE,
                    COMPARE_AND_DELETE_LUA,
                    RScript.ReturnType.INTEGER,
                    Collections.singletonList(key),
                    ownerToken
            );
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 幂等锁原子校验释放失败", e);
        }
    }

    @Override
    public boolean isLocked(String key) {
        Assert.hasText(key, "idempotent key must not be blank");
        try {
            RBucket<String> bucket = redissonClient.getBucket(key);
            return bucket.isExists();
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 幂等锁状态查询失败", e);
        }
    }
}
