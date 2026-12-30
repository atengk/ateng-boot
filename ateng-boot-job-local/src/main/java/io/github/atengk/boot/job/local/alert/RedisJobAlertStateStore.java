package io.github.atengk.boot.job.local.alert;

import io.github.atengk.boot.job.local.alert.AntiStormJobAlertAggregator.JobAlertState;
import io.github.atengk.boot.job.local.util.JobIdentitySupport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 基于 Redis Hash 与 Lua 原子脚本的分布式告警防风暴状态存储实现
 * <p>
 * 保障同应用集群多实例部署下同一任务的异常首发、静默窗口抑制、阶段总结与唯一自愈恢复通知在全局仅按预期触发一次；
 * 当 Redis 网络或节点不可用时，按 Fail-Open 原则记录告警日志并无缝降级为本地内存状态存储，确保告警通道不静默失效。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class RedisJobAlertStateStore implements JobAlertStateStore {

    private static final Logger log = LoggerFactory.getLogger(RedisJobAlertStateStore.class);
    private static final long MIN_STATE_TTL_MS = Duration.ofHours(24).toMillis();
    private static final int MAX_REDIS_ERROR_MSG_LENGTH = 2000;
    private static final int MAX_REDIS_TRACE_ID_LENGTH = 128;

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> RECORD_FAILURE_SCRIPT;

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> CLEAR_ON_SUCCESS_SCRIPT;

    static {
        RECORD_FAILURE_SCRIPT = new DefaultRedisScript<>();
        RECORD_FAILURE_SCRIPT.setResultType(List.class);
        RECORD_FAILURE_SCRIPT.setScriptText(
                "local key = KEYS[1]\n"
                        + "local nowMs = tonumber(ARGV[1])\n"
                        + "local silenceMs = tonumber(ARGV[2])\n"
                        + "local ttlMs = tonumber(ARGV[3])\n"
                        + "local errorMsg = ARGV[4]\n"
                        + "local traceId = ARGV[5]\n"
                        + "if redis.call('EXISTS', key) == 0 then\n"
                        + "    redis.call('HSET', key,\n"
                        + "        'firstFailureMs', tostring(nowMs),\n"
                        + "        'lastFailureMs', tostring(nowMs),\n"
                        + "        'lastAlertMs', tostring(nowMs),\n"
                        + "        'failureCount', '1',\n"
                        + "        'latestErrorMsg', errorMsg,\n"
                        + "        'latestTraceId', traceId)\n"
                        + "    redis.call('PEXPIRE', key, ttlMs)\n"
                        + "    return {1, 1, tostring(nowMs), tostring(nowMs)}\n"
                        + "end\n"
                        + "local count = redis.call('HINCRBY', key, 'failureCount', 1)\n"
                        + "local firstFailureMs = tonumber(redis.call('HGET', key, 'firstFailureMs') or nowMs)\n"
                        + "local lastAlertMs = tonumber(redis.call('HGET', key, 'lastAlertMs') or 0)\n"
                        + "redis.call('HSET', key,\n"
                        + "    'lastFailureMs', tostring(nowMs),\n"
                        + "    'latestErrorMsg', errorMsg,\n"
                        + "    'latestTraceId', traceId)\n"
                        + "local action = 0\n"
                        + "if (nowMs - lastAlertMs) >= silenceMs then\n"
                        + "    redis.call('HSET', key, 'lastAlertMs', tostring(nowMs))\n"
                        + "    lastAlertMs = nowMs\n"
                        + "    action = 2\n"
                        + "end\n"
                        + "redis.call('PEXPIRE', key, ttlMs)\n"
                        + "return {action, count, tostring(firstFailureMs), tostring(lastAlertMs)}"
        );

        CLEAR_ON_SUCCESS_SCRIPT = new DefaultRedisScript<>();
        CLEAR_ON_SUCCESS_SCRIPT.setResultType(List.class);
        CLEAR_ON_SUCCESS_SCRIPT.setScriptText(
                "local key = KEYS[1]\n"
                        + "if redis.call('EXISTS', key) == 0 then\n"
                        + "    return {}\n"
                        + "end\n"
                        + "local firstFailureMs = redis.call('HGET', key, 'firstFailureMs') or ''\n"
                        + "local lastFailureMs = redis.call('HGET', key, 'lastFailureMs') or ''\n"
                        + "local lastAlertMs = redis.call('HGET', key, 'lastAlertMs') or ''\n"
                        + "local failureCount = redis.call('HGET', key, 'failureCount') or '0'\n"
                        + "local latestErrorMsg = redis.call('HGET', key, 'latestErrorMsg') or ''\n"
                        + "local latestTraceId = redis.call('HGET', key, 'latestTraceId') or ''\n"
                        + "redis.call('DEL', key)\n"
                        + "return {firstFailureMs, lastFailureMs, lastAlertMs, failureCount, latestErrorMsg, latestTraceId}"
        );
    }

    private final StringRedisTemplate redisTemplate;
    private final String keyPrefix;
    private final InMemoryJobAlertStateStore fallbackStore;

    public RedisJobAlertStateStore(StringRedisTemplate redisTemplate) {
        this(redisTemplate, JobIdentitySupport.DEFAULT_ALERT_KEY_PREFIX);
    }

    public RedisJobAlertStateStore(StringRedisTemplate redisTemplate, String keyPrefix) {
        this(redisTemplate, keyPrefix, new InMemoryJobAlertStateStore());
    }

    public RedisJobAlertStateStore(StringRedisTemplate redisTemplate,
                                   String keyPrefix,
                                   InMemoryJobAlertStateStore fallbackStore) {
        if (redisTemplate == null) {
            throw new IllegalArgumentException("StringRedisTemplate must not be null");
        }
        this.redisTemplate = redisTemplate;
        this.keyPrefix = normalizePrefix(keyPrefix);
        this.fallbackStore = fallbackStore != null ? fallbackStore : new InMemoryJobAlertStateStore();
    }

    @Override
    public AlertDecision recordFailure(String jobName,
                                       Instant now,
                                       Duration silenceWindow,
                                       String errorMsg,
                                       Throwable throwable,
                                       String traceId) {
        if (!StringUtils.hasText(jobName)) {
            return null;
        }
        String trimmedJobName = jobName.trim();
        Instant effectiveNow = now != null ? now : Instant.now();
        long nowMs = effectiveNow.toEpochMilli();
        long silenceMs = normalizeSilenceMs(silenceWindow);
        long tripleSilenceMs = (silenceMs > Long.MAX_VALUE / 3L) ? Long.MAX_VALUE : silenceMs * 3L;
        long ttlMs = Math.max(tripleSilenceMs, MIN_STATE_TTL_MS);
        String safeErrorMsg = truncateValue(errorMsg, MAX_REDIS_ERROR_MSG_LENGTH);
        String safeTraceId = truncateValue(traceId, MAX_REDIS_TRACE_ID_LENGTH);

        try {
            List<?> raw = redisTemplate.execute(
                    RECORD_FAILURE_SCRIPT,
                    Collections.singletonList(buildRedisKey(trimmedJobName)),
                    String.valueOf(nowMs),
                    String.valueOf(silenceMs),
                    String.valueOf(ttlMs),
                    safeErrorMsg,
                    safeTraceId
            );
            if (raw != null && raw.size() >= 4) {
                long actionCode = parseLong(raw.get(0), 0L);
                int count = (int) parseLong(raw.get(1), 1L);
                Instant firstFailureTime = Instant.ofEpochMilli(parseLong(raw.get(2), nowMs));
                Instant lastAlertTime = Instant.ofEpochMilli(parseLong(raw.get(3), nowMs));
                AlertAction action = switch ((int) actionCode) {
                    case 1 -> AlertAction.FIRST_STRIKE;
                    case 2 -> AlertAction.PERIODIC_SUMMARY;
                    default -> AlertAction.SUPPRESSED;
                };
                return new AlertDecision(
                        action,
                        count,
                        firstFailureTime,
                        effectiveNow,
                        lastAlertTime,
                        errorMsg,
                        traceId
                );
            }
            log.warn("Redis alert state Lua script returned unexpected payload for job [{}], falling back to local memory",
                    trimmedJobName);
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.warn("Failed to record job [{}] alert state in Redis (Fail-Open degrading to local memory): {}",
                    trimmedJobName, ex.getMessage());
        }
        return fallbackStore.recordFailure(trimmedJobName, effectiveNow, silenceWindow, errorMsg, throwable, traceId);
    }

    @Override
    public RecoverySnapshot clearOnSuccess(String jobName) {
        if (!StringUtils.hasText(jobName)) {
            return null;
        }
        String trimmedJobName = jobName.trim();
        try {
            List<?> raw = redisTemplate.execute(
                    CLEAR_ON_SUCCESS_SCRIPT,
                    Collections.singletonList(buildRedisKey(trimmedJobName))
            );
            if (raw != null && raw.size() >= 6) {
                fallbackStore.reset(trimmedJobName);
                long nowMs = System.currentTimeMillis();
                Instant firstFailureTime = Instant.ofEpochMilli(parseLong(raw.get(0), nowMs));
                Instant lastFailureTime = Instant.ofEpochMilli(parseLong(raw.get(1), nowMs));
                Instant lastAlertTime = Instant.ofEpochMilli(parseLong(raw.get(2), nowMs));
                int failureCount = (int) parseLong(raw.get(3), 1L);
                String latestErrorMsg = emptyToNull(asString(raw.get(4)));
                String latestTraceId = emptyToNull(asString(raw.get(5)));
                return new RecoverySnapshot(
                        trimmedJobName,
                        firstFailureTime,
                        lastFailureTime,
                        lastAlertTime,
                        failureCount,
                        latestErrorMsg,
                        latestTraceId
                );
            }
            return fallbackStore.clearOnSuccess(trimmedJobName);
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.warn("Failed to clear job [{}] alert state from Redis (Fail-Open checking local fallback): {}",
                    trimmedJobName, ex.getMessage());
            return fallbackStore.clearOnSuccess(trimmedJobName);
        }
    }

    @Override
    public JobAlertState getState(String jobName) {
        if (!StringUtils.hasText(jobName)) {
            return null;
        }
        String trimmedJobName = jobName.trim();
        try {
            Map<Object, Object> entries = redisTemplate.opsForHash().entries(buildRedisKey(trimmedJobName));
            if (entries != null && !entries.isEmpty()) {
                long nowMs = System.currentTimeMillis();
                Instant firstFailure = Instant.ofEpochMilli(parseLong(entries.get("firstFailureMs"), nowMs));
                Instant lastFailure = Instant.ofEpochMilli(parseLong(entries.get("lastFailureMs"), nowMs));
                Instant lastAlert = Instant.ofEpochMilli(parseLong(entries.get("lastAlertMs"), nowMs));
                int failureCount = Math.max(1, (int) parseLong(entries.get("failureCount"), 1L));
                String latestErrorMsg = emptyToNull(asString(entries.get("latestErrorMsg")));
                String latestTraceId = emptyToNull(asString(entries.get("latestTraceId")));
                return JobAlertState.restore(trimmedJobName, firstFailure, lastFailure, lastAlert,
                        failureCount, latestErrorMsg, latestTraceId);
            }
            return fallbackStore.getState(trimmedJobName);
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.warn("Failed to query job [{}] alert state from Redis (Fail-Open checking local fallback): {}",
                    trimmedJobName, ex.getMessage());
            return fallbackStore.getState(trimmedJobName);
        }
    }

    @Override
    public void reset(String jobName) {
        if (!StringUtils.hasText(jobName)) {
            return;
        }
        String trimmedJobName = jobName.trim();
        fallbackStore.reset(trimmedJobName);
        try {
            redisTemplate.delete(buildRedisKey(trimmedJobName));
        } catch (Throwable ex) {
            if (ex instanceof VirtualMachineError || ex instanceof LinkageError) {
                throw (Error) ex;
            }
            log.warn("Failed to delete job [{}] alert state from Redis: {}", trimmedJobName, ex.getMessage());
        }
    }

    /**
     * 清理本地 Fail-Open 降级兜底状态
     * <p>
     * 出于生产安全性考虑，不在 Redis 执行全库 {@code KEYS *} 扫描删键；如需清理单个任务状态请使用 {@link #reset(String)}。
     * </p>
     */
    @Override
    public void clearAll() {
        fallbackStore.clearAll();
    }

    @Override
    public String getStoreName() {
        return "REDIS";
    }

    public String getKeyPrefix() {
        return keyPrefix;
    }

    String buildRedisKey(String jobName) {
        return keyPrefix + jobName;
    }

    private static String normalizePrefix(String keyPrefix) {
        if (!StringUtils.hasText(keyPrefix)) {
            return JobIdentitySupport.DEFAULT_ALERT_KEY_PREFIX;
        }
        String trimmed = keyPrefix.trim();
        return trimmed.endsWith(":") ? trimmed : trimmed + ":";
    }

    private static long normalizeSilenceMs(Duration silenceWindow) {
        if (silenceWindow != null && !silenceWindow.isNegative() && !silenceWindow.isZero()) {
            return Math.max(1L, silenceWindow.toMillis());
        }
        return Duration.ofMinutes(5).toMillis();
    }

    private static long parseLong(Object raw, long defaultValue) {
        if (raw instanceof Number number) {
            return number.longValue();
        }
        String text = asString(raw);
        if (!StringUtils.hasText(text)) {
            return defaultValue;
        }
        try {
            return Long.parseLong(text.trim());
        } catch (NumberFormatException ex) {
            return defaultValue;
        }
    }

    private static String asString(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        return String.valueOf(raw);
    }

    private static String emptyToNull(String value) {
        return StringUtils.hasText(value) ? value : null;
    }

    private static String truncateValue(String raw, int maxLength) {
        if (raw == null) {
            return "";
        }
        if (raw.length() <= maxLength) {
            return raw;
        }
        return raw.substring(0, maxLength) + "...";
    }
}
