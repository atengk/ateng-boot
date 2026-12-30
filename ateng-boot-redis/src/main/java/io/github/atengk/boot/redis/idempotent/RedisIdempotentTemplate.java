package io.github.atengk.boot.redis.idempotent;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.exception.IdempotentException;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.redis.idempotent.enums.DuplicateStrategy;
import io.github.atengk.boot.redis.idempotent.enums.IdempotentStatus;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.SafeCacheEnvelopeSerializer;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.support.NullValue;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;

/**
 * 生产级通用业务分布式防重幂等执行模板
 * <p>
 * 基于持有者令牌（{@code ownerToken}）与 1-RTT Lua CAS 原子脚本驱动三态状态机（{@code TRYING -> SUCCESS / FAILED}）：
 * <ul>
 *     <li>严格校验持有者令牌后再执行状态流转或异常补偿删除，彻底根治长耗时任务超时后误删后续正常请求幂等锁的并发灾难；</li>
 *     <li>支持两阶段独立 TTL（{@code lockExpire} 执行占位超时 + {@code expire} 终态凭证保留时长）；</li>
 *     <li>支持 {@link DuplicateStrategy} 三种重复拦截策略（快速抛错、已完成静默跳过、带体积上限护栏的纯净安全结果重放）；</li>
 *     <li>自动清洗业务键中的控制字符并按 64 字符阈值 SHA-256 折叠，杜绝畸形超长键污染 Redis 内存。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
public class RedisIdempotentTemplate {

    private static final Logger log = LoggerFactory.getLogger(RedisIdempotentTemplate.class);

    private static final int MAX_PLAIN_KEY_LENGTH = 64;
    private static final String PREFIX_TRYING = "TRYING:";
    private static final String PREFIX_SUCCESS = "SUCCESS:";
    private static final String PREFIX_SUCCESS_RESULT = "SUCCESS_RESULT:";
    private static final String PREFIX_FAILED = "FAILED:";

    /**
     * 1-RTT 原子抢占或探查当前状态脚本
     * 返回二元数组：{1, ""} 表示抢占成功；{0, currentValue} 表示键已存在并返回当前值
     */
    static final String ACQUIRE_OR_INSPECT_SCRIPT = """
            local ok = redis.call('SET', KEYS[1], ARGV[1], 'PX', tonumber(ARGV[2]), 'NX')
            if ok then
                return {1, ''}
            end
            local cur = redis.call('GET', KEYS[1])
            return {0, cur or ''}
            """;

    /**
     * 持有者令牌校验 CAS 状态流转脚本（仅当当前值完全匹配预期 TRYING:<owner> 时更新为终态值与终态 TTL）
     */
    static final String CAS_TRANSITION_SCRIPT = """
            local cur = redis.call('GET', KEYS[1])
            if cur == ARGV[1] then
                redis.call('SET', KEYS[1], ARGV[2], 'PX', tonumber(ARGV[3]))
                return 1
            end
            return 0
            """;

    /**
     * 持有者令牌校验 CAS 删除脚本（仅当当前值完全匹配预期 TRYING:<owner> 时执行 DEL，严防跨线程误删）
     */
    static final String CAS_DELETE_SCRIPT = """
            local cur = redis.call('GET', KEYS[1])
            if cur == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            end
            return 0
            """;

    private final RedissonClient redissonClient;
    private final RedisProperties redisProperties;
    private final SafeCacheEnvelopeSerializer envelopeSerializer;
    private final RedisMetricsRecorder metricsRecorder;

    public RedisIdempotentTemplate(RedissonClient redissonClient, RedisProperties redisProperties) {
        this(redissonClient, redisProperties, new SafeCacheEnvelopeSerializer(), RedisMetricsRecorder.NOOP);
    }

    public RedisIdempotentTemplate(RedissonClient redissonClient,
                                   RedisProperties redisProperties,
                                   SafeCacheEnvelopeSerializer envelopeSerializer,
                                   RedisMetricsRecorder metricsRecorder) {
        Assert.notNull(redissonClient, "redissonClient must not be null");
        Assert.notNull(redisProperties, "redisProperties must not be null");
        this.redissonClient = redissonClient;
        this.redisProperties = redisProperties;
        this.envelopeSerializer = envelopeSerializer != null ? envelopeSerializer : new SafeCacheEnvelopeSerializer();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
    }

    // ==================== 1. 带返回值幂等执行闭包 ====================

    public <T, E extends Throwable> T execute(String key, IdempotentSupplier<T, E> supplier) throws E {
        return execute(null, key, null, null, isDefaultDeleteOnFailure(), resolveDefaultStrategy(), null, supplier);
    }

    public <T, E extends Throwable> T execute(String key, Duration ttl, IdempotentSupplier<T, E> supplier) throws E {
        return execute(null, key, ttl, null, isDefaultDeleteOnFailure(), resolveDefaultStrategy(), null, supplier);
    }

    public <T, E extends Throwable> T execute(String key, Duration ttl, boolean deleteOnFailure,
                                              IdempotentSupplier<T, E> supplier) throws E {
        return execute(null, key, ttl, null, deleteOnFailure, resolveDefaultStrategy(), null, supplier);
    }

    public <T, E extends Throwable> T execute(String key, Duration ttl, boolean deleteOnFailure,
                                              String message, IdempotentSupplier<T, E> supplier) throws E {
        return execute(null, key, ttl, null, deleteOnFailure, resolveDefaultStrategy(), message, supplier);
    }

    public <T, E extends Throwable> T execute(String prefix, String key, Duration ttl,
                                              boolean deleteOnFailure, String message,
                                              IdempotentSupplier<T, E> supplier) throws E {
        return execute(prefix, key, ttl, null, deleteOnFailure, resolveDefaultStrategy(), message, supplier);
    }

    /**
     * 完整企业级幂等执行闭包（支持两阶段独立 TTL、持有者令牌 Lua CAS 与 DuplicateStrategy 策略）
     *
     * @param prefix          自定义前缀（可选）
     * @param key             业务幂等键
     * @param expire          终态凭据保留时长（null 时继承全局 defaultExpire；非 null 时必须大于 0）
     * @param lockExpire      执行中占位锁超时时长（null 时继承全局 lockExpire，仍为 null 则对齐 expire；非 null 时必须大于 0）
     * @param deleteOnFailure 业务异常时是否按令牌 CAS 删除 Key 以允许重试
     * @param strategy        重复命中拦截策略（null 时继承全局配置）
     * @param message         自定义重复拦截提示文案（可为 null）
     * @param supplier        受保护业务闭包
     * @param <T>             返回值类型
     * @param <E>             业务受控异常类型
     * @return 业务结果或重放结果
     * @throws E 业务受控异常
     */
    public <T, E extends Throwable> T execute(String prefix,
                                              String key,
                                              Duration expire,
                                              Duration lockExpire,
                                              boolean deleteOnFailure,
                                              DuplicateStrategy strategy,
                                              String message,
                                              IdempotentSupplier<T, E> supplier) throws E {
        Assert.hasText(key, "idempotent key must not be blank");
        Assert.notNull(supplier, "supplier must not be null");

        Duration effectiveExpire = resolveEffectiveExpire(expire);
        Duration effectiveLockExpire = resolveEffectiveLockExpire(lockExpire, effectiveExpire);
        DuplicateStrategy effectiveStrategy = strategy != null ? strategy : resolveDefaultStrategy();

        String fullKey = formatKey(prefix, key);
        String ownerToken = IdUtil.fastSimpleUUID();
        String tryingValue = PREFIX_TRYING + ownerToken;

        // 1. 1-RTT Lua 原子抢占（同时在冲突时读回现存状态值）
        AcquireResult acquireResult = acquireOrInspect(fullKey, tryingValue, effectiveLockExpire);
        if (!acquireResult.acquired()) {
            return handleDuplicate(fullKey, acquireResult.existingValue(), effectiveStrategy, message);
        }
        metricsRecorder.recordIdempotent("acquired");

        // 2. 执行受保护业务逻辑，并通过持有者令牌 CAS 流转状态机
        try {
            T result = supplier.get();
            String successValue = buildSuccessValue(fullKey, ownerToken, result, effectiveStrategy);
            try {
                boolean transitioned = casTransition(fullKey, tryingValue, successValue, effectiveExpire);
                if (!transitioned) {
                    log.warn("[RedisIdempotent] 更新幂等状态为 SUCCESS 时 CAS 失配（可能占位锁已提前过期）: key={}", fullKey);
                }
            } catch (Exception e) {
                log.warn("[RedisIdempotent] 更新幂等状态为 SUCCESS 异常: key={}", fullKey, e);
            }
            return result;
        } catch (Throwable ex) {
            if (deleteOnFailure) {
                try {
                    boolean deleted = casDelete(fullKey, tryingValue);
                    if (deleted) {
                        log.debug("[RedisIdempotent] 业务执行失败，已按持有者令牌 CAS 删除幂等 Key: key={}", fullKey);
                    } else {
                        log.warn("[RedisIdempotent] 业务执行失败，CAS 删除幂等 Key 未命中（占位已过期或被新请求接管）: key={}", fullKey);
                    }
                } catch (Exception e) {
                    log.warn("[RedisIdempotent] 业务异常后 CAS 删除幂等 Key 失败: key={}", fullKey, e);
                }
            } else {
                try {
                    boolean transitioned = casTransition(fullKey, tryingValue, PREFIX_FAILED + ownerToken, effectiveExpire);
                    if (transitioned) {
                        log.debug("[RedisIdempotent] 业务执行失败，已按令牌 CAS 标记幂等状态为 FAILED: key={}", fullKey);
                    } else {
                        log.warn("[RedisIdempotent] 业务执行失败，CAS 标记 FAILED 未命中（占位已过期）: key={}", fullKey);
                    }
                } catch (Exception e) {
                    log.warn("[RedisIdempotent] 更新幂等状态为 FAILED 异常: key={}", fullKey, e);
                }
            }
            throw ex;
        }
    }

    // ==================== 2. 无返回值幂等执行闭包 ====================

    public <E extends Throwable> void execute(String key, IdempotentAction<E> action) throws E {
        execute(null, key, null, isDefaultDeleteOnFailure(), null, action);
    }

    public <E extends Throwable> void execute(String key, Duration ttl, IdempotentAction<E> action) throws E {
        execute(null, key, ttl, isDefaultDeleteOnFailure(), null, action);
    }

    public <E extends Throwable> void execute(String key, Duration ttl, boolean deleteOnFailure,
                                              IdempotentAction<E> action) throws E {
        execute(null, key, ttl, deleteOnFailure, null, action);
    }

    public <E extends Throwable> void execute(String key, Duration ttl, boolean deleteOnFailure,
                                              String message, IdempotentAction<E> action) throws E {
        execute(null, key, ttl, deleteOnFailure, message, action);
    }

    public <E extends Throwable> void execute(String prefix, String key, Duration ttl,
                                              boolean deleteOnFailure, String message,
                                              IdempotentAction<E> action) throws E {
        Assert.notNull(action, "action must not be null");
        execute(prefix, key, ttl, null, deleteOnFailure, resolveDefaultStrategy(), message, () -> {
            action.run();
            return null;
        });
    }

    // ==================== 3. 对称运维与状态查询门面 ====================

    public boolean tryAcquire(String key, Duration ttl) {
        return tryAcquire(null, key, ttl);
    }

    public boolean tryAcquire(String prefix, String key, Duration ttl) {
        Assert.hasText(key, "idempotent key must not be blank");
        Duration effectiveTtl = resolveEffectiveExpire(ttl);
        try {
            return getBucket(prefix, key).setIfAbsent(IdempotentStatus.TRYING.name(), effectiveTtl);
        } catch (Exception e) {
            metricsRecorder.recordIdempotent("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 幂等抢占底层异常: key=" + formatKey(prefix, key) + ", error=" + e.getMessage(), e);
        }
    }

    public void setSuccess(String key, Duration ttl) {
        setSuccess(null, key, ttl);
    }

    public void setSuccess(String prefix, String key, Duration ttl) {
        Assert.hasText(key, "idempotent key must not be blank");
        Duration effectiveTtl = resolveEffectiveExpire(ttl);
        try {
            getBucket(prefix, key).set(IdempotentStatus.SUCCESS.name(), effectiveTtl);
        } catch (Exception e) {
            metricsRecorder.recordIdempotent("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 更新幂等状态为 SUCCESS 底层异常: key=" + formatKey(prefix, key) + ", error=" + e.getMessage(), e);
        }
    }

    public void setFailed(String key, Duration ttl) {
        setFailed(null, key, ttl);
    }

    public void setFailed(String prefix, String key, Duration ttl) {
        Assert.hasText(key, "idempotent key must not be blank");
        Duration effectiveTtl = resolveEffectiveExpire(ttl);
        try {
            getBucket(prefix, key).set(IdempotentStatus.FAILED.name(), effectiveTtl);
        } catch (Exception e) {
            metricsRecorder.recordIdempotent("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 更新幂等状态为 FAILED 底层异常: key=" + formatKey(prefix, key) + ", error=" + e.getMessage(), e);
        }
    }

    public boolean delete(String key) {
        return delete(null, key);
    }

    public boolean delete(String prefix, String key) {
        Assert.hasText(key, "idempotent key must not be blank");
        try {
            return getBucket(prefix, key).delete();
        } catch (Exception e) {
            metricsRecorder.recordIdempotent("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 删除幂等 Key 底层异常: key=" + formatKey(prefix, key) + ", error=" + e.getMessage(), e);
        }
    }

    public IdempotentStatus getStatus(String key) {
        return getStatus(null, key);
    }

    public IdempotentStatus getStatus(String prefix, String key) {
        Assert.hasText(key, "idempotent key must not be blank");
        try {
            String value = getBucket(prefix, key).get();
            return IdempotentStatus.fromString(value);
        } catch (Exception e) {
            metricsRecorder.recordIdempotent("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 获取幂等状态底层异常: key=" + formatKey(prefix, key) + ", error=" + e.getMessage(), e);
        }
    }

    public boolean isSuccess(String key) {
        return isSuccess(null, key);
    }

    public boolean isSuccess(String prefix, String key) {
        return IdempotentStatus.SUCCESS == getStatus(prefix, key);
    }

    public boolean isTrying(String key) {
        return isTrying(null, key);
    }

    public boolean isTrying(String prefix, String key) {
        return IdempotentStatus.TRYING == getStatus(prefix, key);
    }

    public boolean isFailed(String key) {
        return isFailed(null, key);
    }

    public boolean isFailed(String prefix, String key) {
        return IdempotentStatus.FAILED == getStatus(prefix, key);
    }

    public RBucket<String> getBucket(String key) {
        return getBucket(null, key);
    }

    public RBucket<String> getBucket(String prefix, String key) {
        Assert.hasText(key, "idempotent key must not be blank");
        String fullKey = formatKey(prefix, key);
        return redissonClient.getBucket(fullKey, StringCodec.INSTANCE);
    }

    public String formatKey(String key) {
        return formatKey(null, key);
    }

    /**
     * 格式化生成完整 Redis 幂等 Key（支持控制字符清洗、超长键 SHA-256 折叠与全局/模块前缀幂等叠加）
     *
     * @param customPrefix 自定义业务前缀（可选）
     * @param key          业务幂等键
     * @return 完整 Redis Key
     */
    public String formatKey(String customPrefix, String key) {
        Assert.hasText(key, "idempotent key must not be blank");
        String cleaned = sanitizeBusinessKey(key);
        Assert.hasText(cleaned, "idempotent key must not be blank");

        String prefix = StringUtils.hasText(customPrefix)
                ? customPrefix
                : (redisProperties.getIdempotent() != null && redisProperties.getIdempotent().getPrefix() != null
                        ? redisProperties.getIdempotent().getPrefix()
                        : "idempotent:");

        String normalizedBizKey = cleaned.length() > MAX_PLAIN_KEY_LENGTH
                ? "sha256:" + sha256Hex(cleaned)
                : cleaned;
        return redisProperties.buildKey(prefix, normalizedBizKey);
    }

    // ==================== 4. 内部 Lua CAS 与重复分流逻辑 ====================

    private AcquireResult acquireOrInspect(String fullKey, String tryingValue, Duration lockExpire) {
        long lockExpireMs = Math.max(1L, lockExpire.toMillis());
        try {
            RScript script = redissonClient.getScript(StringCodec.INSTANCE);
            List<Object> result = script.eval(
                    RScript.Mode.READ_WRITE,
                    ACQUIRE_OR_INSPECT_SCRIPT,
                    RScript.ReturnType.MULTI,
                    Collections.singletonList(fullKey),
                    tryingValue,
                    String.valueOf(lockExpireMs)
            );
            if (result == null || result.isEmpty()) {
                return new AcquireResult(false, "");
            }
            long flag = toLong(result.get(0));
            String existing = result.size() > 1 && result.get(1) != null ? String.valueOf(result.get(1)) : "";
            return new AcquireResult(flag == 1L, existing);
        } catch (Exception e) {
            metricsRecorder.recordIdempotent("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 幂等抢占底层异常: key=" + fullKey + ", error=" + e.getMessage(), e);
        }
    }

    private boolean casTransition(String fullKey, String expectedTryingValue, String targetValue, Duration expire) {
        long expireMs = Math.max(1L, expire.toMillis());
        RScript script = redissonClient.getScript(StringCodec.INSTANCE);
        Number result = script.eval(
                RScript.Mode.READ_WRITE,
                CAS_TRANSITION_SCRIPT,
                RScript.ReturnType.INTEGER,
                Collections.singletonList(fullKey),
                expectedTryingValue,
                targetValue,
                String.valueOf(expireMs)
        );
        return result != null && result.longValue() == 1L;
    }

    private boolean casDelete(String fullKey, String expectedTryingValue) {
        RScript script = redissonClient.getScript(StringCodec.INSTANCE);
        Number result = script.eval(
                RScript.Mode.READ_WRITE,
                CAS_DELETE_SCRIPT,
                RScript.ReturnType.INTEGER,
                Collections.singletonList(fullKey),
                expectedTryingValue
        );
        return result != null && result.longValue() >= 1L;
    }

    @SuppressWarnings("unchecked")
    private <T> T handleDuplicate(String fullKey,
                                  String existingValue,
                                  DuplicateStrategy strategy,
                                  String customMessage) {
        IdempotentStatus status = IdempotentStatus.fromString(existingValue);

        // 1. 若原请求仍在处理中 (TRYING)，无论何种策略一律阻断（避免并发期间返回 null 误导上游）
        if (status == IdempotentStatus.TRYING) {
            metricsRecorder.recordIdempotent("duplicate_trying");
            String errorMsg = StringUtils.hasText(customMessage)
                    ? customMessage
                    : "请求正在处理中，请勿重复提交";
            log.warn("[RedisIdempotent] 并发重入请求已被拦截 (TRYING): key={}", fullKey);
            throw new IdempotentException(CommonResultCode.REPEAT_SUBMIT, errorMsg);
        }

        // 2. 若原请求已成功完成 (SUCCESS / SUCCESS_RESULT)
        if (status == IdempotentStatus.SUCCESS) {
            if (strategy == DuplicateStrategy.RETURN_NULL_ON_SUCCESS) {
                metricsRecorder.recordIdempotent("skipped");
                log.debug("[RedisIdempotent] 请求已处理完成，按 RETURN_NULL_ON_SUCCESS 静默跳过: key={}", fullKey);
                return null;
            }
            if (strategy == DuplicateStrategy.REPLAY_RESULT && existingValue != null
                    && existingValue.startsWith(PREFIX_SUCCESS_RESULT)) {
                String payloadJson = extractReplayPayload(existingValue);
                if (payloadJson != null) {
                    try {
                        Object restored = envelopeSerializer.deserialize(payloadJson.getBytes(StandardCharsets.UTF_8));
                        metricsRecorder.recordIdempotent("replayed");
                        log.debug("[RedisIdempotent] 命中已缓存成功结果，按 REPLAY_RESULT 原样重放: key={}", fullKey);
                        return (restored == NullValue.INSTANCE) ? null : (T) restored;
                    } catch (Exception e) {
                        metricsRecorder.recordIdempotent("error");
                        log.warn("[RedisIdempotent] 幂等重放结果反序列化失败，降级抛出重复拦截异常: key={}, error={}",
                                fullKey, e.getMessage(), e);
                    }
                }
            }
            metricsRecorder.recordIdempotent("duplicate_success");
            String errorMsg = StringUtils.hasText(customMessage)
                    ? customMessage
                    : CommonResultCode.REPEAT_SUBMIT.getMsg();
            log.warn("[RedisIdempotent] 重复请求已被拦截 (SUCCESS): key={}", fullKey);
            throw new IdempotentException(CommonResultCode.REPEAT_SUBMIT, errorMsg);
        }

        // 3. FAILED 或未知状态：严格拦截
        metricsRecorder.recordIdempotent("duplicate_success");
        String errorMsg = StringUtils.hasText(customMessage)
                ? customMessage
                : CommonResultCode.REPEAT_SUBMIT.getMsg();
        log.warn("[RedisIdempotent] 重复请求已被拦截 (status={}): key={}", status, fullKey);
        throw new IdempotentException(CommonResultCode.REPEAT_SUBMIT, errorMsg);
    }

    private String buildSuccessValue(String fullKey, String ownerToken, Object result, DuplicateStrategy strategy) {
        if (strategy != DuplicateStrategy.REPLAY_RESULT) {
            return PREFIX_SUCCESS + ownerToken;
        }
        try {
            Object toStore = (result == null) ? NullValue.INSTANCE : result;
            byte[] serialized = envelopeSerializer.serialize(toStore);
            long maxBytes = resolveMaxResultSizeBytes();
            if (serialized != null && serialized.length > maxBytes) {
                log.warn("[RedisIdempotent] REPLAY_RESULT 返回值体积 ({}B) 超过上限 ({}B)，降级为仅保留状态凭据防打爆 Redis: key={}",
                        serialized.length, maxBytes, fullKey);
                return PREFIX_SUCCESS + ownerToken;
            }
            String json = serialized != null ? new String(serialized, StandardCharsets.UTF_8) : "";
            return PREFIX_SUCCESS_RESULT + ownerToken + ":" + json;
        } catch (Exception e) {
            log.warn("[RedisIdempotent] REPLAY_RESULT 返回值安全编码失败，降级为仅保留状态凭据: key={}, error={}",
                    fullKey, e.getMessage());
            return PREFIX_SUCCESS + ownerToken;
        }
    }

    private static String extractReplayPayload(String existingValue) {
        int afterPrefix = PREFIX_SUCCESS_RESULT.length();
        int payloadColon = existingValue.indexOf(':', afterPrefix);
        if (payloadColon < 0 || payloadColon + 1 >= existingValue.length()) {
            return null;
        }
        return existingValue.substring(payloadColon + 1);
    }

    private Duration resolveEffectiveExpire(Duration expire) {
        if (expire != null) {
            Assert.isTrue(!expire.isZero() && !expire.isNegative(), "expire must be positive");
            return expire;
        }
        if (redisProperties.getIdempotent() != null && redisProperties.getIdempotent().getDefaultExpire() != null) {
            return redisProperties.getIdempotent().getDefaultExpire();
        }
        return Duration.ofMinutes(10);
    }

    private Duration resolveEffectiveLockExpire(Duration lockExpire, Duration fallbackExpire) {
        if (lockExpire != null) {
            Assert.isTrue(!lockExpire.isZero() && !lockExpire.isNegative(), "lockExpire must be positive");
            return lockExpire;
        }
        if (redisProperties.getIdempotent() != null && redisProperties.getIdempotent().getLockExpire() != null) {
            return redisProperties.getIdempotent().getLockExpire();
        }
        return fallbackExpire;
    }

    private boolean isDefaultDeleteOnFailure() {
        return redisProperties.getIdempotent() == null || redisProperties.getIdempotent().isDeleteOnFailure();
    }

    private DuplicateStrategy resolveDefaultStrategy() {
        if (redisProperties.getIdempotent() != null && redisProperties.getIdempotent().getDuplicateStrategy() != null) {
            return redisProperties.getIdempotent().getDuplicateStrategy();
        }
        return DuplicateStrategy.THROW_EXCEPTION;
    }

    private long resolveMaxResultSizeBytes() {
        if (redisProperties.getIdempotent() != null && redisProperties.getIdempotent().getMaxResultSize() != null) {
            long bytes = redisProperties.getIdempotent().getMaxResultSize().toBytes();
            if (bytes > 0L) {
                return bytes;
            }
        }
        return 64L * 1024L;
    }

    private static String sanitizeBusinessKey(String rawKey) {
        StringBuilder sb = new StringBuilder(rawKey.length());
        for (int i = 0; i < rawKey.length(); i++) {
            char c = rawKey.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0' || c < 0x20 || c == 0x7F) {
                continue;
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JDK 缺失 SHA-256 算法", e);
        }
    }

    private static long toLong(Object raw) {
        if (raw instanceof Number n) {
            return n.longValue();
        }
        if (raw != null) {
            try {
                return Long.parseLong(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return 0L;
    }

    private record AcquireResult(boolean acquired, String existingValue) {
    }
}
