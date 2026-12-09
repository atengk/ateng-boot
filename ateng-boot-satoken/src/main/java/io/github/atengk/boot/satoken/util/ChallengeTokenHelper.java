package io.github.atengk.boot.satoken.util;

import com.fasterxml.jackson.core.type.TypeReference;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.ConvertUtil;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.satoken.model.ChallengeFailureResult;
import io.github.atengk.boot.satoken.model.ChallengeTokenSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 通用防并发双花与带试错上限的挑战令牌原语
 * <p>
 * 面向多阶段认证挑战、一次性扫码换票与一次性高敏操作确认等场景：
 * 1. 当容器存在可用 {@link StringRedisTemplate} 时，依托单键 Redis Hash 与 Lua 脚本原子实现创建、
 * 只读探查、单次消费核销（并发仅首次成功）以及失败计数满 {@code maxAttempts} 原子自毁，100% 兼容 Redis Cluster；
 * 2. 当无 Redis 可用时，自动降级为基于 64 分段 {@link ReentrantLock} 与有界容量的纯内存存储容器，
 * 杜绝 JDK 21+ 虚拟线程 Carrier Pinning 与恶意签发导致的 OOM 风险。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class ChallengeTokenHelper {

    /**
     * Redis 挑战令牌默认键前缀
     */
    public static final String DEFAULT_KEY_PREFIX = "ateng:satoken:challenge:";

    /**
     * 非 Redis 本地内存降级容器默认最大容量上限
     */
    public static final int DEFAULT_MAX_LOCAL_ENTRIES = 10_000;

    private static final int TOKEN_ENTROPY_BYTES = 32;
    private static final int STRIPE_COUNT = 64;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final TypeReference<Map<String, String>> METADATA_TYPE_REF = new TypeReference<>() {
    };
    private static final boolean REDIS_SCRIPT_SUPPORTED = isClassPresent(
            "org.springframework.data.redis.core.script.DefaultRedisScript");

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final StringRedisTemplate directRedisTemplate;
    private final String keyPrefix;
    private final int maxLocalEntries;

    private final ConcurrentHashMap<String, LocalChallengeEntry> localStore = new ConcurrentHashMap<>();
    private final ReentrantLock[] stripeLocks = new ReentrantLock[STRIPE_COUNT];
    private final ReentrantLock evictionLock = new ReentrantLock();

    /**
     * 构造纯内存有界回退模式的挑战令牌助手
     */
    public ChallengeTokenHelper() {
        this(null, null, DEFAULT_KEY_PREFIX, DEFAULT_MAX_LOCAL_ENTRIES);
    }

    /**
     * 使用显式 {@link StringRedisTemplate} 构造挑战令牌助手
     *
     * @param stringRedisTemplate Redis 操作模板（可为 null，为 null 时降级本地内存模式）
     */
    public ChallengeTokenHelper(StringRedisTemplate stringRedisTemplate) {
        this(null, stringRedisTemplate, DEFAULT_KEY_PREFIX, DEFAULT_MAX_LOCAL_ENTRIES);
    }

    /**
     * 使用 Spring {@link ObjectProvider} 自适应构造挑战令牌助手
     *
     * @param redisTemplateProvider Redis 模板延迟提供者（可为 null）
     */
    public ChallengeTokenHelper(ObjectProvider<StringRedisTemplate> redisTemplateProvider) {
        this(redisTemplateProvider, null, DEFAULT_KEY_PREFIX, DEFAULT_MAX_LOCAL_ENTRIES);
    }

    /**
     * 全参定制构造挑战令牌助手
     *
     * @param redisTemplateProvider Redis 模板延迟提供者（可为 null）
     * @param keyPrefix             Redis 存储键前缀（为空时采用默认前缀）
     * @param maxLocalEntries       非 Redis 本地内存降级容器最大容量上限（必须 {@code >= 1}）
     */
    public ChallengeTokenHelper(ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                String keyPrefix,
                                int maxLocalEntries) {
        this(redisTemplateProvider, null, keyPrefix, maxLocalEntries);
    }

    private ChallengeTokenHelper(ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                                 StringRedisTemplate directRedisTemplate,
                                 String keyPrefix,
                                 int maxLocalEntries) {
        if (maxLocalEntries < 1) {
            throw new IllegalArgumentException("本地挑战令牌最大容量上限 maxLocalEntries 必须大于 0: " + maxLocalEntries);
        }
        this.redisTemplateProvider = redisTemplateProvider;
        this.directRedisTemplate = directRedisTemplate;
        this.keyPrefix = (keyPrefix != null && !keyPrefix.isBlank()) ? keyPrefix.trim() : DEFAULT_KEY_PREFIX;
        this.maxLocalEntries = maxLocalEntries;
        for (int i = 0; i < STRIPE_COUNT; i++) {
            this.stripeLocks[i] = new ReentrantLock();
        }
    }

    /**
     * 签发带最大允许失败次数与有效期的挑战令牌
     *
     * @param payload     业务载荷（支持字符串与任意 POJO，零 {@code @class} 序列化）
     * @param maxAttempts 最大允许失败次数（必须 {@code >= 1}）
     * @param ttl         令牌有效期（必须为正数且至少 1 毫秒）
     * @return 高熵 URL 安全挑战令牌
     */
    public String create(Object payload, int maxAttempts, Duration ttl) {
        return create(payload, maxAttempts, ttl, null);
    }

    /**
     * 签发带扩展只读元数据、最大允许失败次数与有效期的挑战令牌
     *
     * @param payload     业务载荷（支持字符串与任意 POJO，零 {@code @class} 序列化）
     * @param maxAttempts 最大允许失败次数（必须 {@code >= 1}）
     * @param ttl         令牌有效期（必须为正数且至少 1 毫秒）
     * @param metadata    可选只读扩展元数据（如阶段、目标脱敏摘要等，可为 {@code null}，严禁包含 {@code null} 键）
     * @return 高熵 URL 安全挑战令牌
     */
    public String create(Object payload, int maxAttempts, Duration ttl, Map<String, String> metadata) {
        if (payload == null) {
            throw new IllegalArgumentException("签发挑战令牌失败：载荷 (payload) 不能为空");
        }
        if (payload instanceof CharSequence cs && cs.toString().isBlank()) {
            throw new IllegalArgumentException("签发挑战令牌失败：字符串载荷不能为空白");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("签发挑战令牌失败：maxAttempts 必须大于等于 1: " + maxAttempts);
        }
        long ttlMillis = validatePositiveDurationMillis(ttl, "签发挑战令牌");

        Map<String, String> normalizedMeta = normalizeMetadata(metadata);
        String rawPayload = serializePayload(payload);
        String metadataJson = normalizedMeta.isEmpty() ? "" : JsonUtil.toJsonString(normalizedMeta);
        String token = generateHighEntropyToken();

        StringRedisTemplate redis = resolveRedisTemplate();
        if (redis != null && REDIS_SCRIPT_SUPPORTED) {
            try {
                RedisScriptsHolder.executeCreate(
                        redis, buildKey(token), rawPayload, metadataJson, maxAttempts, ttlMillis);
                return token;
            } catch (Exception ex) {
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                        "签发 Redis 挑战令牌失败: " + ex.getMessage(), ex);
            }
        }

        evictIfNeeded(System.currentTimeMillis());
        long expireAt = System.currentTimeMillis() + ttlMillis;
        ReentrantLock lock = stripeLock(token);
        lock.lock();
        try {
            localStore.put(token, new LocalChallengeEntry(rawPayload, normalizedMeta, maxAttempts, expireAt));
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
        return token;
    }

    /**
     * 原子验证并消费挑战令牌，返回原始字符串载荷（成功消费后立即销毁，并发仅首次成功）
     *
     * @param token 挑战令牌
     * @return 原始字符串载荷；若令牌不存在、已过期、已被消费或已因耗尽自毁则返回 {@code null}
     */
    public String consume(String token) {
        return consumeIfValid(token, String.class);
    }

    /**
     * 原子验证并消费挑战令牌，还原为目标强类型对象（成功消费后立即销毁，并发仅首次成功）
     *
     * @param token 挑战令牌
     * @param clazz 目标反序列化类型 Class，不能为 {@code null}
     * @param <T>   目标载荷泛型
     * @return 强类型对象；若令牌不存在、已过期或已销毁则返回 {@code null}
     */
    public <T> T consume(String token, Class<T> clazz) {
        return consumeIfValid(token, clazz);
    }

    /**
     * 当挑战令牌存在且有效时原子读取并立刻销毁，还原目标强类型对象（并发场景仅首次调用成功）
     *
     * @param token 挑战令牌
     * @param clazz 目标反序列化类型 Class，不能为 {@code null}
     * @param <T>   目标载荷泛型
     * @return 强类型对象；若令牌不存在、已过期或已被销毁则返回 {@code null}
     */
    public <T> T consumeIfValid(String token, Class<T> clazz) {
        ChallengeTokenSnapshot<T> snapshot = consumeSnapshotIfValid(token, clazz);
        return snapshot != null ? snapshot.payload() : null;
    }

    /**
     * 当挑战令牌存在且有效时原子消费并立刻销毁，返回完整挑战快照（含载荷、只读元数据、试错次数与剩余 TTL）
     *
     * @param token 挑战令牌
     * @param clazz 目标反序列化类型 Class，不能为 {@code null}
     * @param <T>   目标载荷泛型
     * @return {@link ChallengeTokenSnapshot}；若令牌不存在、已过期、已达试错上限或已消费则返回 {@code null}
     */
    public <T> ChallengeTokenSnapshot<T> consumeSnapshotIfValid(String token, Class<T> clazz) {
        String normalizedToken = validateToken(token, "原子消费挑战令牌");
        if (clazz == null) {
            throw new IllegalArgumentException("原子消费挑战令牌失败：目标类型 (clazz) 不能为 null");
        }

        StringRedisTemplate redis = resolveRedisTemplate();
        if (redis != null && REDIS_SCRIPT_SUPPORTED) {
            List<?> rawList;
            try {
                rawList = RedisScriptsHolder.executeConsume(redis, buildKey(normalizedToken));
            } catch (Exception ex) {
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                        "原子消费 Redis 挑战令牌失败: " + ex.getMessage(), ex);
            }
            return parseSnapshotFromLuaResult(rawList, clazz);
        }

        long now = System.currentTimeMillis();
        ReentrantLock lock = stripeLock(normalizedToken);
        LocalChallengeEntry entry;
        lock.lock();
        try {
            entry = localStore.remove(normalizedToken);
            if (entry == null || isExpired(entry, now) || entry.failedAttempts >= entry.maxAttempts) {
                return null;
            }
            return buildLocalSnapshot(entry, now, clazz);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 原子记录一次挑战校验失败；若累计失败次数达到 {@code maxAttempts}，在同一原子事务中立即销毁挑战令牌
     *
     * @param token 挑战令牌
     * @return 包含状态（累计有效 / 已耗尽并自毁 / 不存在或已过期）、累计次数与剩余次数的结果对象
     */
    public ChallengeFailureResult recordFailureAndConsumeIfExhausted(String token) {
        String normalizedToken = validateToken(token, "记录挑战令牌失败");

        StringRedisTemplate redis = resolveRedisTemplate();
        if (redis != null && REDIS_SCRIPT_SUPPORTED) {
            List<?> rawList;
            try {
                rawList = RedisScriptsHolder.executeRecordFailure(redis, buildKey(normalizedToken));
            } catch (Exception ex) {
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                        "原子记录 Redis 挑战令牌失败次数异常: " + ex.getMessage(), ex);
            }
            return parseFailureResultFromLuaResult(rawList);
        }

        long now = System.currentTimeMillis();
        ReentrantLock lock = stripeLock(normalizedToken);
        lock.lock();
        try {
            LocalChallengeEntry entry = localStore.get(normalizedToken);
            if (entry == null || isExpired(entry, now)) {
                localStore.remove(normalizedToken, entry);
                return ChallengeFailureResult.notFound();
            }
            if (entry.failedAttempts >= entry.maxAttempts) {
                localStore.remove(normalizedToken, entry);
                return ChallengeFailureResult.notFound();
            }
            int nextAttempts = ++entry.failedAttempts;
            if (nextAttempts >= entry.maxAttempts) {
                localStore.remove(normalizedToken, entry);
                return ChallengeFailureResult.exhaustedDestroyed(nextAttempts, entry.maxAttempts);
            }
            return ChallengeFailureResult.recorded(nextAttempts, entry.maxAttempts);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 只读探查当前挑战令牌完整状态快照（不消费令牌、不递增失败计数）
     *
     * @param token 挑战令牌
     * @param clazz 目标反序列化类型 Class，不能为 {@code null}
     * @param <T>   目标载荷泛型
     * @return {@link ChallengeTokenSnapshot}；不存在或已过期返回 {@code null}
     */
    public <T> ChallengeTokenSnapshot<T> inspect(String token, Class<T> clazz) {
        String normalizedToken = validateToken(token, "探查挑战令牌");
        if (clazz == null) {
            throw new IllegalArgumentException("探查挑战令牌失败：目标类型 (clazz) 不能为 null");
        }

        StringRedisTemplate redis = resolveRedisTemplate();
        if (redis != null && REDIS_SCRIPT_SUPPORTED) {
            List<?> rawList;
            try {
                rawList = RedisScriptsHolder.executeInspect(redis, buildKey(normalizedToken));
            } catch (Exception ex) {
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                        "探查 Redis 挑战令牌状态失败: " + ex.getMessage(), ex);
            }
            return parseSnapshotFromLuaResult(rawList, clazz);
        }

        long now = System.currentTimeMillis();
        ReentrantLock lock = stripeLock(normalizedToken);
        lock.lock();
        try {
            LocalChallengeEntry entry = localStore.get(normalizedToken);
            if (entry == null || isExpired(entry, now)) {
                if (entry != null) {
                    localStore.remove(normalizedToken, entry);
                }
                return null;
            }
            return buildLocalSnapshot(entry, now, clazz);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 只读获取挑战令牌关联的扩展元数据（不存在或已过期时返回空不可变字典，绝不返回 {@code null}）
     *
     * @param token 挑战令牌
     * @return 不可变扩展元数据字典
     */
    public Map<String, String> getMetadata(String token) {
        ChallengeTokenSnapshot<String> snapshot = inspect(token, String.class);
        return snapshot != null ? snapshot.metadata() : Collections.emptyMap();
    }

    /**
     * 查询挑战令牌剩余有效时间（秒）
     *
     * @param token 挑战令牌
     * @return 剩余有效秒数；不存在或已过期时返回 {@code -2L}
     */
    public long getRemainingTimeout(String token) {
        String normalizedToken = validateToken(token, "查询挑战令牌有效期");
        StringRedisTemplate redis = resolveRedisTemplate();
        if (redis != null) {
            try {
                Long expire = redis.getExpire(buildKey(normalizedToken), java.util.concurrent.TimeUnit.SECONDS);
                return expire != null ? expire : -2L;
            } catch (Exception ex) {
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                        "查询 Redis 挑战令牌有效期失败: " + ex.getMessage(), ex);
            }
        }

        long now = System.currentTimeMillis();
        ReentrantLock lock = stripeLock(normalizedToken);
        lock.lock();
        try {
            LocalChallengeEntry entry = localStore.get(normalizedToken);
            if (entry == null || isExpired(entry, now)) {
                if (entry != null) {
                    localStore.remove(normalizedToken, entry);
                }
                return -2L;
            }
            return toCeilingSeconds(entry.expireAtMillis - now);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 主动销毁指定挑战令牌
     *
     * @param token 挑战令牌
     */
    public void delete(String token) {
        String normalizedToken = validateToken(token, "销毁挑战令牌");
        StringRedisTemplate redis = resolveRedisTemplate();
        if (redis != null) {
            try {
                redis.delete(buildKey(normalizedToken));
            } catch (Exception ex) {
                throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                        "销毁 Redis 挑战令牌失败: " + ex.getMessage(), ex);
            }
            return;
        }
        ReentrantLock lock = stripeLock(normalizedToken);
        lock.lock();
        try {
            localStore.remove(normalizedToken);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 获取当前本地内存降级容器中的活跃条目数量（仅非 Redis 模式有效）
     *
     * @return 本地缓存条目数
     */
    public int getLocalMemorySize() {
        return localStore.size();
    }

    /**
     * 清空本地内存降级容器中的全部条目（主要用于测试隔离）
     */
    public void clearLocalMemory() {
        localStore.clear();
    }

    private StringRedisTemplate resolveRedisTemplate() {
        if (directRedisTemplate != null) {
            return directRedisTemplate;
        }
        if (redisTemplateProvider == null) {
            return null;
        }
        try {
            return redisTemplateProvider.getIfAvailable();
        } catch (Exception ex) {
            log.debug("获取 StringRedisTemplate 失败，降级本地内存模式: {}", ex.getMessage());
            return null;
        }
    }

    private String buildKey(String token) {
        return keyPrefix + token;
    }

    private ReentrantLock stripeLock(String token) {
        return stripeLocks[Math.floorMod(token.hashCode(), STRIPE_COUNT)];
    }

    private void evictIfNeeded(long now) {
        if (localStore.size() < maxLocalEntries) {
            return;
        }
        evictionLock.lock();
        try {
            localStore.entrySet().removeIf(e -> isExpired(e.getValue(), now));
            while (localStore.size() >= maxLocalEntries) {
                String oldestKey = null;
                LocalChallengeEntry oldestEntry = null;
                long minExpireAt = Long.MAX_VALUE;
                for (Map.Entry<String, LocalChallengeEntry> item : localStore.entrySet()) {
                    long expireAt = item.getValue().expireAtMillis;
                    if (expireAt < minExpireAt) {
                        minExpireAt = expireAt;
                        oldestKey = item.getKey();
                        oldestEntry = item.getValue();
                    }
                }
                if (oldestKey == null) {
                    break;
                }
                localStore.remove(oldestKey, oldestEntry);
            }
        } finally {
            if (evictionLock.isHeldByCurrentThread()) {
                evictionLock.unlock();
            }
        }
    }

    private <T> ChallengeTokenSnapshot<T> buildLocalSnapshot(LocalChallengeEntry entry, long now, Class<T> clazz) {
        T payloadObj = deserializePayload(entry.rawPayload, clazz);
        int remaining = Math.max(0, entry.maxAttempts - entry.failedAttempts);
        long ttlSeconds = toCeilingSeconds(entry.expireAtMillis - now);
        return new ChallengeTokenSnapshot<>(
                payloadObj, entry.metadata, entry.maxAttempts, entry.failedAttempts, remaining, ttlSeconds);
    }

    private <T> ChallengeTokenSnapshot<T> parseSnapshotFromLuaResult(List<?> rawList, Class<T> clazz) {
        if (rawList == null || rawList.size() < 5 || rawList.get(0) == null) {
            return null;
        }
        String rawPayload = String.valueOf(rawList.get(0));
        String metaJson = rawList.get(1) != null ? String.valueOf(rawList.get(1)) : "";
        int maxAttempts = ConvertUtil.toInt(rawList.get(2), 0);
        int failedAttempts = ConvertUtil.toInt(rawList.get(3), 0);
        long pttlMillis = ConvertUtil.toLong(rawList.get(4), -2L);
        if (maxAttempts <= 0 || pttlMillis == -2L) {
            return null;
        }
        T payloadObj = deserializePayload(rawPayload, clazz);
        Map<String, String> metadata = deserializeMetadata(metaJson);
        int remaining = Math.max(0, maxAttempts - failedAttempts);
        long ttlSeconds = pttlMillis == -1L ? -1L : toCeilingSeconds(pttlMillis);
        return new ChallengeTokenSnapshot<>(
                payloadObj, metadata, maxAttempts, failedAttempts, remaining, ttlSeconds);
    }

    private ChallengeFailureResult parseFailureResultFromLuaResult(List<?> rawList) {
        if (rawList == null || rawList.size() < 4) {
            return ChallengeFailureResult.notFound();
        }
        int code = ConvertUtil.toInt(rawList.get(0), -1);
        int attempts = ConvertUtil.toInt(rawList.get(1), 0);
        int maxAttempts = ConvertUtil.toInt(rawList.get(2), 0);
        if (code == 2) {
            return ChallengeFailureResult.exhaustedDestroyed(attempts, maxAttempts);
        }
        if (code == 1) {
            return ChallengeFailureResult.recorded(attempts, maxAttempts);
        }
        return ChallengeFailureResult.notFound();
    }

    private static String serializePayload(Object payload) {
        return (payload instanceof CharSequence cs) ? cs.toString() : JsonUtil.toJsonString(payload);
    }

    private static <T> T deserializePayload(String rawPayload, Class<T> clazz) {
        if (rawPayload == null) {
            return null;
        }
        if (String.class.equals(clazz) || CharSequence.class.equals(clazz)) {
            return clazz.cast(rawPayload);
        }
        try {
            return JsonUtil.parseObject(rawPayload, clazz);
        } catch (Exception ex) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "挑战令牌载荷反序列化为 " + clazz.getSimpleName() + " 失败: " + ex.getMessage(), ex);
        }
    }

    private static Map<String, String> deserializeMetadata(String metadataJson) {
        if (metadataJson == null || metadataJson.isBlank()) {
            return Collections.emptyMap();
        }
        try {
            Map<String, String> parsed = JsonUtil.parseObject(metadataJson, METADATA_TYPE_REF);
            return parsed != null ? parsed : Collections.emptyMap();
        } catch (Exception ex) {
            log.warn("解析挑战令牌元数据失败，降级返回空字典: {}", ex.getMessage());
            return Collections.emptyMap();
        }
    }

    private static Map<String, String> normalizeMetadata(Map<String, String> metadata) {
        if (metadata == null || metadata.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> copy = new LinkedHashMap<>(metadata.size());
        for (Map.Entry<String, String> entry : metadata.entrySet()) {
            String key = entry.getKey();
            if (key == null || key.isBlank()) {
                throw new IllegalArgumentException("挑战令牌扩展元数据 metadata 不允许包含 null 或空白键");
            }
            if (entry.getValue() != null) {
                copy.put(key.trim(), entry.getValue());
            }
        }
        return copy.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(copy);
    }

    private static String generateHighEntropyToken() {
        byte[] bytes = new byte[TOKEN_ENTROPY_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return CryptoUtil.encodeBase64Url(bytes);
    }

    private static String validateToken(String token, String action) {
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException(action + "失败：token 不能为空");
        }
        return token.trim();
    }

    private static long validatePositiveDurationMillis(Duration ttl, String action) {
        if (ttl == null) {
            throw new IllegalArgumentException(action + "失败：有效期 (ttl) 不能为空");
        }
        if (ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException(action + "失败：有效期 (ttl) 必须为正数: " + ttl);
        }
        long millis = ttl.toMillis();
        if (millis <= 0L) {
            throw new IllegalArgumentException(action + "失败：有效期 (ttl) 不能小于 1 毫秒: " + ttl);
        }
        return millis;
    }

    private static long toCeilingSeconds(long remainingMillis) {
        if (remainingMillis <= 0L) {
            return 0L;
        }
        return (remainingMillis + 999L) / 1000L;
    }

    private static boolean isExpired(LocalChallengeEntry entry, long now) {
        return now >= entry.expireAtMillis;
    }

    private static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, ChallengeTokenHelper.class.getClassLoader());
            return true;
        } catch (Throwable ex) {
            return false;
        }
    }

    private static final class LocalChallengeEntry {
        private final String rawPayload;
        private final Map<String, String> metadata;
        private final int maxAttempts;
        private final long expireAtMillis;
        private int failedAttempts;

        private LocalChallengeEntry(String rawPayload,
                                    Map<String, String> metadata,
                                    int maxAttempts,
                                    long expireAtMillis) {
            this.rawPayload = rawPayload;
            this.metadata = metadata;
            this.maxAttempts = maxAttempts;
            this.expireAtMillis = expireAtMillis;
        }
    }

    /**
     * 延迟隔离加载 {@code spring-data-redis} Lua 脚本依赖，避免未引入 Redis 的应用触发 {@link NoClassDefFoundError}
     */
    private static final class RedisScriptsHolder {

        private static final DefaultRedisScript<Long> CREATE_SCRIPT = createCreateScript();
        @SuppressWarnings("rawtypes")
        private static final DefaultRedisScript<List> CONSUME_SCRIPT = createConsumeScript();
        @SuppressWarnings("rawtypes")
        private static final DefaultRedisScript<List> RECORD_FAILURE_SCRIPT = createRecordFailureScript();
        @SuppressWarnings("rawtypes")
        private static final DefaultRedisScript<List> INSPECT_SCRIPT = createInspectScript();

        private static DefaultRedisScript<Long> createCreateScript() {
            DefaultRedisScript<Long> script = new DefaultRedisScript<>();
            script.setScriptText("""
                    redis.call('HSET', KEYS[1], 'payload', ARGV[1], 'metadata', ARGV[2], 'maxAttempts', ARGV[3], 'attempts', '0')
                    redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[4]))
                    return 1
                    """);
            script.setResultType(Long.class);
            return script;
        }

        @SuppressWarnings("rawtypes")
        private static DefaultRedisScript<List> createConsumeScript() {
            DefaultRedisScript<List> script = new DefaultRedisScript<>();
            script.setScriptText("""
                    if redis.call('EXISTS', KEYS[1]) == 0 then
                        return nil
                    end
                    local vals = redis.call('HMGET', KEYS[1], 'payload', 'metadata', 'maxAttempts', 'attempts')
                    local pttl = redis.call('PTTL', KEYS[1])
                    redis.call('DEL', KEYS[1])
                    local maxAtt = tonumber(vals[3]) or 0
                    local curAtt = tonumber(vals[4]) or 0
                    if maxAtt <= 0 or curAtt >= maxAtt or pttl == -2 then
                        return nil
                    end
                    return {vals[1], vals[2], vals[3], vals[4], pttl}
                    """);
            script.setResultType(List.class);
            return script;
        }

        @SuppressWarnings("rawtypes")
        private static DefaultRedisScript<List> createRecordFailureScript() {
            DefaultRedisScript<List> script = new DefaultRedisScript<>();
            script.setScriptText("""
                    if redis.call('EXISTS', KEYS[1]) == 0 then
                        return {-1, 0, 0, 0}
                    end
                    local maxAtt = tonumber(redis.call('HGET', KEYS[1], 'maxAttempts'))
                    if not maxAtt or maxAtt <= 0 then
                        redis.call('DEL', KEYS[1])
                        return {-1, 0, 0, 0}
                    end
                    local curAtt = redis.call('HINCRBY', KEYS[1], 'attempts', 1)
                    if curAtt >= maxAtt then
                        redis.call('DEL', KEYS[1])
                        return {2, curAtt, maxAtt, 0}
                    end
                    return {1, curAtt, maxAtt, maxAtt - curAtt}
                    """);
            script.setResultType(List.class);
            return script;
        }

        @SuppressWarnings("rawtypes")
        private static DefaultRedisScript<List> createInspectScript() {
            DefaultRedisScript<List> script = new DefaultRedisScript<>();
            script.setScriptText("""
                    if redis.call('EXISTS', KEYS[1]) == 0 then
                        return nil
                    end
                    local vals = redis.call('HMGET', KEYS[1], 'payload', 'metadata', 'maxAttempts', 'attempts')
                    local pttl = redis.call('PTTL', KEYS[1])
                    if pttl == -2 then
                        return nil
                    end
                    return {vals[1], vals[2], vals[3], vals[4], pttl}
                    """);
            script.setResultType(List.class);
            return script;
        }

        static void executeCreate(StringRedisTemplate redis,
                                  String key,
                                  String rawPayload,
                                  String metadataJson,
                                  int maxAttempts,
                                  long ttlMillis) {
            redis.execute(
                    CREATE_SCRIPT,
                    Collections.singletonList(key),
                    rawPayload,
                    metadataJson,
                    String.valueOf(maxAttempts),
                    String.valueOf(ttlMillis)
            );
        }

        static List<?> executeConsume(StringRedisTemplate redis, String key) {
            return redis.execute(CONSUME_SCRIPT, Collections.singletonList(key));
        }

        static List<?> executeRecordFailure(StringRedisTemplate redis, String key) {
            return redis.execute(RECORD_FAILURE_SCRIPT, Collections.singletonList(key));
        }

        static List<?> executeInspect(StringRedisTemplate redis, String key) {
            return redis.execute(INSPECT_SCRIPT, Collections.singletonList(key));
        }
    }
}
