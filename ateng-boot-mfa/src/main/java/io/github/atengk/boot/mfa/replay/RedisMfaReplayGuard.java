package io.github.atengk.boot.mfa.replay;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mfa.enums.MfaReplayFailurePolicy;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.util.Collections;

/**
 * 基于 Redis 单键 Lua 原子脚本的分布式 {@link MfaReplayGuard} 实现
 * <p>
 * 仅操作单个 {@code KEYS[1]} 键，100% 兼容 Redis Cluster；默认执行 {@link MfaReplayFailurePolicy#FAIL_CLOSED}
 * 策略以杜绝 Redis 通信异常导致防重放静默失效，同时支持显式配置为 {@link MfaReplayFailurePolicy#FAIL_OPEN}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class RedisMfaReplayGuard implements MfaReplayGuard {

    private static final String DEFAULT_KEY_PREFIX = "ateng:mfa:replay:";
    private static final DefaultRedisScript<Long> TRY_ACQUIRE_SCRIPT = createTryAcquireScript();

    private final StringRedisTemplate redisTemplate;
    private final String keyPrefix;
    private final MfaReplayFailurePolicy failurePolicy;

    /**
     * 使用默认键前缀与 {@link MfaReplayFailurePolicy#FAIL_CLOSED} 构造
     *
     * @param redisTemplate Redis 字符串操作模板
     */
    public RedisMfaReplayGuard(StringRedisTemplate redisTemplate) {
        this(redisTemplate, DEFAULT_KEY_PREFIX, MfaReplayFailurePolicy.FAIL_CLOSED);
    }

    /**
     * 全参定制构造分布式防重放守卫
     *
     * @param redisTemplate Redis 字符串操作模板（非空）
     * @param keyPrefix     键前缀（为空时回退默认前缀）
     * @param failurePolicy Redis 异常时的降级策略（为空时回退 {@link MfaReplayFailurePolicy#FAIL_CLOSED}）
     */
    public RedisMfaReplayGuard(StringRedisTemplate redisTemplate,
                               String keyPrefix,
                               MfaReplayFailurePolicy failurePolicy) {
        if (redisTemplate == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "StringRedisTemplate 不能为空");
        }
        this.redisTemplate = redisTemplate;
        this.keyPrefix = (keyPrefix != null && !keyPrefix.isBlank()) ? keyPrefix.trim() : DEFAULT_KEY_PREFIX;
        this.failurePolicy = failurePolicy != null ? failurePolicy : MfaReplayFailurePolicy.FAIL_CLOSED;
    }

    private static DefaultRedisScript<Long> createTryAcquireScript() {
        DefaultRedisScript<Long> script = new DefaultRedisScript<>();
        script.setScriptText("""
                local current = redis.call('GET', KEYS[1])
                local nextStep = tonumber(ARGV[1])
                if current and tonumber(current) >= nextStep then
                    return 0
                end
                redis.call('SET', KEYS[1], ARGV[1], 'PX', tonumber(ARGV[2]))
                return 1
                """);
        script.setResultType(Long.class);
        return script;
    }

    @Override
    public boolean tryAcquire(String subjectKey, long acceptedStep, Duration ttl) {
        String normalizedKey = InMemoryMfaReplayGuard.validateSubjectKey(subjectKey);
        InMemoryMfaReplayGuard.validateAcceptedStep(acceptedStep);
        long ttlMillis = InMemoryMfaReplayGuard.validatePositiveTtlMillis(ttl);

        String redisKey = buildKey(normalizedKey);
        try {
            Long result = redisTemplate.execute(
                    TRY_ACQUIRE_SCRIPT,
                    Collections.singletonList(redisKey),
                    String.valueOf(acceptedStep),
                    String.valueOf(ttlMillis)
            );
            if (result == null) {
                throw new IllegalStateException("Redis Lua 防重放脚本返回空值");
            }
            return result == 1L;
        } catch (Exception ex) {
            if (failurePolicy == MfaReplayFailurePolicy.FAIL_OPEN) {
                log.warn("MFA Redis 防重放校验异常，按 FAIL_OPEN 策略告警放行: subjectKey={}, step={}, reason={}",
                        normalizedKey, acceptedStep, ex.getMessage());
                return true;
            }
            throw new BusinessException(MfaResultCode.REPLAY_GUARD_UNAVAILABLE,
                    "MFA Redis 防重放校验失败: " + ex.getMessage(), ex);
        }
    }

    @Override
    public void clear(String subjectKey) {
        String normalizedKey = InMemoryMfaReplayGuard.validateSubjectKey(subjectKey);
        String redisKey = buildKey(normalizedKey);
        try {
            redisTemplate.delete(redisKey);
        } catch (Exception ex) {
            if (failurePolicy == MfaReplayFailurePolicy.FAIL_OPEN) {
                log.warn("MFA Redis 清理防重放状态异常，按 FAIL_OPEN 策略忽略: subjectKey={}, reason={}",
                        normalizedKey, ex.getMessage());
                return;
            }
            throw new BusinessException(MfaResultCode.REPLAY_GUARD_UNAVAILABLE,
                    "MFA Redis 清理防重放状态失败: " + ex.getMessage(), ex);
        }
    }

    @Override
    public Long getLastAcceptedStep(String subjectKey) {
        String normalizedKey = InMemoryMfaReplayGuard.validateSubjectKey(subjectKey);
        String redisKey = buildKey(normalizedKey);
        try {
            String raw = redisTemplate.opsForValue().get(redisKey);
            if (raw == null || raw.isBlank()) {
                return null;
            }
            return Long.parseLong(raw.trim());
        } catch (Exception ex) {
            if (failurePolicy == MfaReplayFailurePolicy.FAIL_OPEN) {
                log.warn("MFA Redis 查询防重放水位异常，按 FAIL_OPEN 策略返回 null: subjectKey={}, reason={}",
                        normalizedKey, ex.getMessage());
                return null;
            }
            throw new BusinessException(MfaResultCode.REPLAY_GUARD_UNAVAILABLE,
                    "MFA Redis 查询防重放水位失败: " + ex.getMessage(), ex);
        }
    }

    private String buildKey(String subjectKey) {
        return keyPrefix + subjectKey;
    }
}
