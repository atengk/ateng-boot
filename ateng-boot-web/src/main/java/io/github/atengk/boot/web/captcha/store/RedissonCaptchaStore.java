package io.github.atengk.boot.web.captcha.store;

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

/**
 * 基于 {@link RedissonClient} 的分布式图形验证码存储实现
 * 显式绑定 {@link StringCodec#INSTANCE} 并采用全版本兼容的原子 {@code GET + DEL} Lua 脚本保障集群单次消费，
 * 彻底消除默认编解码冲突与 Redis 6.2 以下版本不支持 {@code GETDEL} 命令的隐患
 *
 * @author Ateng
 * @since 2026-11-17
 */
public class RedissonCaptchaStore implements CaptchaStore {

    private static final String GET_AND_DELETE_LUA = """
            local val = redis.call('GET', KEYS[1])
            if val then
                redis.call('DEL', KEYS[1])
            end
            return val
            """;

    private final RedissonClient redissonClient;

    /**
     * 构造基于 RedissonClient 的验证码存储
     *
     * @param redissonClient Redisson 客户端
     */
    public RedissonCaptchaStore(RedissonClient redissonClient) {
        this.redissonClient = Objects.requireNonNull(redissonClient, "redissonClient must not be null");
    }

    @Override
    public void save(String key, String answer, Duration ttl) {
        Assert.hasText(key, "captcha key must not be blank");
        Assert.hasText(answer, "captcha answer must not be blank");
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("captcha ttl must be positive");
        }
        Duration effectiveTtl = ttl.toMillis() < 1L ? Duration.ofMillis(1L) : ttl;
        try {
            RBucket<String> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
            bucket.set(answer, effectiveTtl);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 图形验证码保存失败", ex);
        }
    }

    @Override
    public String getAndDelete(String key) {
        Assert.hasText(key, "captcha key must not be blank");
        try {
            Object val = redissonClient.getScript(StringCodec.INSTANCE).eval(
                    RScript.Mode.READ_WRITE,
                    GET_AND_DELETE_LUA,
                    RScript.ReturnType.VALUE,
                    Collections.singletonList(key)
            );
            return val != null ? String.valueOf(val) : null;
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 图形验证码核验读取失败", ex);
        }
    }

    @Override
    public void delete(String key) {
        Assert.hasText(key, "captcha key must not be blank");
        try {
            RBucket<String> bucket = redissonClient.getBucket(key, StringCodec.INSTANCE);
            bucket.delete();
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR.getCode(),
                    "Redisson 图形验证码删除失败", ex);
        }
    }
}
