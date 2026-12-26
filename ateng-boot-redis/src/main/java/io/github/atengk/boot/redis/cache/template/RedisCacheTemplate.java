package io.github.atengk.boot.redis.cache.template;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.BatchSliceUtil;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import org.redisson.RedissonMultiLock;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * 工业级防击穿、防穿透、防雪崩缓存安全执行模板
 * <p>
 * 深度融合五大生产级护栏：
 * <ul>
 *     <li><b>单机单飞（Single-Flight）+ 分布式锁 DCL 双防击穿</b>：同 JVM 并发热点先在内存折叠为 1 次锁竞争，跨节点由 Redisson 互斥锁串行回源；</li>
 *     <li><b>防穿透</b>：短 TTL 空值哨兵缓存，命中直接返回 {@code null} 不查库；</li>
 *     <li><b>防雪崩</b>：逐键独立随机 Jitter 抖动（包括 Pipeline 批量回写亦按每键独立采样），打散热点集体失效；</li>
 *     <li><b>批量防 N+1 与分片锁保护</b>：受 {@code maxBatchKeys} 与 {@code batchLockSliceSize} 双护栏切片，MultiLock 子锁逆序独立隔离释放防租约过期引发连锁泄漏；</li>
 *     <li><b>事务提交后删缓存</b>：提供 {@link #evictAfterCommit} 与 {@link #batchEvictAfterCommit} 复用 Core {@link TransactionUtil} 彻底消除写库未提交提前删缓存导致的脏读覆盖。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
public class RedisCacheTemplate {

    private static final Logger log = LoggerFactory.getLogger(RedisCacheTemplate.class);

    /**
     * 空值防穿透特殊哨兵标记字符串
     */
    public static final String NULL_SENTINEL = "__ATENG_CACHE_NULL__";

    private static final Object IN_FLIGHT_NULL = new Object();

    private final RedisTemplate<String, Object> redisTemplate;
    private final RedissonClient redissonClient;
    private final ObjectMapper objectMapper;
    private final RedisProperties redisProperties;
    private final RedisMetricsRecorder metricsRecorder;
    private final ConcurrentHashMap<String, CompletableFuture<Object>> singleFlightMap = new ConcurrentHashMap<>();

    public RedisCacheTemplate(RedisTemplate<String, Object> redisTemplate,
                              RedissonClient redissonClient,
                              ObjectMapper objectMapper,
                              RedisProperties redisProperties) {
        this(redisTemplate, redissonClient, objectMapper, redisProperties, RedisMetricsRecorder.NOOP);
    }

    public RedisCacheTemplate(RedisTemplate<String, Object> redisTemplate,
                              RedissonClient redissonClient,
                              ObjectMapper objectMapper,
                              RedisProperties redisProperties,
                              RedisMetricsRecorder metricsRecorder) {
        Assert.notNull(redisTemplate, "RedisTemplate 不能为空");
        Assert.notNull(redissonClient, "RedissonClient 不能为空");
        Assert.notNull(objectMapper, "ObjectMapper 不能为空");
        this.redisTemplate = redisTemplate;
        this.redissonClient = redissonClient;
        this.objectMapper = objectMapper;
        this.redisProperties = redisProperties != null ? redisProperties : new RedisProperties();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
    }

    // ==================== 1. 单键防卫门面 (getOrLoad) ====================

    @SuppressWarnings("unchecked")
    private <T> T doGetOrLoad(String key,
                              Function<Object, T> converter,
                              Function<String, T> loader,
                              Duration ttl,
                              Duration nullTtl) {
        Assert.hasText(key, "缓存 key 不能为空");
        Assert.notNull(loader, "回源 loader 不能为空");
        validateOptionalTtl(ttl, "ttl");
        validateOptionalTtl(nullTtl, "nullTtl");

        String realKey = buildKey(key);

        // 1. 第一重快速检查（Fast Path）
        Object rawVal = safeGet(realKey);
        if (NULL_SENTINEL.equals(rawVal)) {
            metricsRecorder.recordCache("template", "null_hit");
            return null;
        }
        if (rawVal != null) {
            metricsRecorder.recordCache("template", "hit");
            return converter.apply(rawVal);
        }
        metricsRecorder.recordCache("template", "miss");

        // 2. 单 JVM 单飞折叠（同键并发仅放行 1 个线程竞争分布式锁，极大降低 Redis 锁风暴）
        CompletableFuture<Object> createdFuture = new CompletableFuture<>();
        CompletableFuture<Object> existingFuture = singleFlightMap.putIfAbsent(realKey, createdFuture);
        if (existingFuture != null) {
            return awaitSingleFlight(existingFuture, key);
        }

        try {
            T value = loadWithDistributedLock(key, realKey, converter, loader, ttl, nullTtl);
            createdFuture.complete(value != null ? value : IN_FLIGHT_NULL);
            return value;
        } catch (Throwable ex) {
            createdFuture.completeExceptionally(ex);
            throw ex;
        } finally {
            singleFlightMap.remove(realKey, createdFuture);
        }
    }

    private <T> T loadWithDistributedLock(String key,
                                          String realKey,
                                          Function<Object, T> converter,
                                          Function<String, T> loader,
                                          Duration ttl,
                                          Duration nullTtl) {
        String lockKey = buildLockKey(key);
        RLock lock = redissonClient.getLock(lockKey);
        Duration waitTime = getLockWaitTime();

        boolean locked;
        try {
            locked = lock.tryLock(waitTime.toMillis(), -1L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            metricsRecorder.recordCache("template", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "争抢缓存防击穿锁线程被中断: key=" + key, e);
        } catch (Exception e) {
            metricsRecorder.recordCache("template", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "争抢缓存防击穿锁底层异常: key=" + key + ", error=" + e.getMessage(), e);
        }

        if (locked) {
            try {
                // DCL 第二重检查
                Object dclVal = safeGet(realKey);
                if (NULL_SENTINEL.equals(dclVal)) {
                    metricsRecorder.recordCache("template", "null_hit");
                    return null;
                }
                if (dclVal != null) {
                    metricsRecorder.recordCache("template", "hit");
                    return converter.apply(dclVal);
                }

                // 回源查库
                T loaded = loader.apply(key);
                if (loaded == null) {
                    if (isCacheNullValues()) {
                        Duration actualNullTtl = calculateTtl(nullTtl, true);
                        safeSet(realKey, NULL_SENTINEL, actualNullTtl);
                    }
                    return null;
                } else {
                    Duration actualTtl = calculateTtl(ttl, false);
                    safeSet(realKey, loaded, actualTtl);
                    return loaded;
                }
            } finally {
                unlockSafely(lock, lockKey);
            }
        }

        // 争锁超时容灾降级：再次读一次缓存（可能前一个持锁线程刚回填完成），仍未命中则穿透查库
        Object retryVal = safeGet(realKey);
        if (NULL_SENTINEL.equals(retryVal)) {
            metricsRecorder.recordCache("template", "null_hit");
            return null;
        }
        if (retryVal != null) {
            metricsRecorder.recordCache("template", "hit");
            return converter.apply(retryVal);
        }

        metricsRecorder.recordCache("template", "fallback");
        log.warn("[RedisCacheTemplate] 争抢防击穿分布式锁超时，平滑降级直接穿透查库: key={}, waitTime={}", key, waitTime);
        T fallbackLoaded = loader.apply(key);
        if (fallbackLoaded != null) {
            try {
                // 仅在键仍不存在时回填（setIfAbsent），避免降级旧数据覆写持锁线程已写入的新值
                Duration actualTtl = calculateTtl(ttl, false);
                redisTemplate.opsForValue().setIfAbsent(realKey, fallbackLoaded, actualTtl);
            } catch (Exception e) {
                log.debug("[RedisCacheTemplate] 容灾回填缓存异常（忽略）: key={}", key, e);
            }
        }
        return fallbackLoaded;
    }

    @SuppressWarnings("unchecked")
    private <T> T awaitSingleFlight(CompletableFuture<Object> future, String key) {
        try {
            Object val = future.get();
            return val == IN_FLIGHT_NULL ? null : (T) val;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "等待同键缓存回源被线程中断: key=" + key, e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException re) {
                throw re;
            }
            if (cause instanceof Error err) {
                throw err;
            }
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "同键缓存回源加载异常: key=" + key, cause);
        }
    }

    public <T> T getOrLoad(String key, Class<T> clazz, Function<String, T> loader, Duration ttl, Duration nullTtl) {
        Assert.notNull(clazz, "目标类型 clazz 不能为空");
        return doGetOrLoad(key, rawVal -> convertValue(rawVal, clazz), loader, ttl, nullTtl);
    }

    public <T> T getOrLoad(String key, Class<T> clazz, Function<String, T> loader) {
        return getOrLoad(key, clazz, loader, null, null);
    }

    public <T> T getOrLoad(String key, TypeReference<T> typeRef, Function<String, T> loader, Duration ttl, Duration nullTtl) {
        Assert.notNull(typeRef, "目标类型 typeRef 不能为空");
        return doGetOrLoad(key, rawVal -> convertValue(rawVal, typeRef), loader, ttl, nullTtl);
    }

    public <T> T getOrLoad(String key, TypeReference<T> typeRef, Function<String, T> loader) {
        return getOrLoad(key, typeRef, loader, null, null);
    }

    // ==================== 2. 批量防 N+1 门面 (batchGetOrLoad) ====================

    private <K, V> Map<K, V> doBatchGetOrLoad(List<K> keys,
                                              Function<K, String> keyMapper,
                                              Function<Object, V> converter,
                                              Function<List<K>, Map<K, V>> batchLoader,
                                              Duration ttl,
                                              Duration nullTtl) {
        if (CollectionUtils.isEmpty(keys)) {
            return Collections.emptyMap();
        }
        Assert.notNull(keyMapper, "keyMapper 不能为空");
        Assert.notNull(batchLoader, "batchLoader 不能为空");
        validateOptionalTtl(ttl, "ttl");
        validateOptionalTtl(nullTtl, "nullTtl");

        // 1. 去重保序并校验单次批量上限防大请求打爆 Redis
        List<K> uniqueKeys = new ArrayList<>(new LinkedHashSet<>(keys));
        int maxBatchKeys = getMaxBatchKeys();
        Assert.isTrue(uniqueKeys.size() <= maxBatchKeys,
                "批量缓存键数量超过允许上限 (" + maxBatchKeys + "): actual=" + uniqueKeys.size());

        Map<K, V> resultMap = new LinkedHashMap<>();
        List<String> realKeys = new ArrayList<>(uniqueKeys.size());
        for (K k : uniqueKeys) {
            realKeys.add(buildKey(keyMapper.apply(k)));
        }

        // 2. 批量 MGET 快速探测
        List<Object> rawValues = safeMultiGet(realKeys);
        List<K> missingKeys = new ArrayList<>();
        for (int i = 0; i < uniqueKeys.size(); i++) {
            K k = uniqueKeys.get(i);
            Object rawVal = (rawValues != null && i < rawValues.size()) ? rawValues.get(i) : null;
            if (NULL_SENTINEL.equals(rawVal)) {
                metricsRecorder.recordCache("template", "null_hit");
            } else if (rawVal != null) {
                metricsRecorder.recordCache("template", "hit");
                resultMap.put(k, converter.apply(rawVal));
            } else {
                metricsRecorder.recordCache("template", "miss");
                missingKeys.add(k);
            }
        }

        if (missingKeys.isEmpty()) {
            return resultMap;
        }

        // 3. 按 batchLockSliceSize 切片加锁（避免一次 MultiLock 锁定数百键引发高竞争全超时）
        int sliceSize = getBatchLockSliceSize();
        List<List<K>> missingSlices = (missingKeys.size() <= sliceSize)
                ? Collections.singletonList(missingKeys)
                : BatchSliceUtil.slice(missingKeys, sliceSize);

        for (List<K> slice : missingSlices) {
            loadMissingSlice(slice, keyMapper, converter, batchLoader, ttl, nullTtl, resultMap);
        }

        return resultMap;
    }

    private <K, V> void loadMissingSlice(List<K> sliceKeys,
                                         Function<K, String> keyMapper,
                                         Function<Object, V> converter,
                                         Function<List<K>, Map<K, V>> batchLoader,
                                         Duration ttl,
                                         Duration nullTtl,
                                         Map<K, V> resultMap) {
        List<String> sortedLockKeys = sliceKeys.stream()
                .map(k -> buildLockKey(keyMapper.apply(k)))
                .distinct()
                .sorted()
                .toList();

        List<RLock> subLocks = new ArrayList<>(sortedLockKeys.size());
        for (String lk : sortedLockKeys) {
            subLocks.add(redissonClient.getLock(lk));
        }

        RLock lock = (subLocks.size() == 1)
                ? subLocks.get(0)
                : redissonClient.getMultiLock(subLocks.toArray(RLock[]::new));
        Duration waitTime = getLockWaitTime();

        boolean locked;
        try {
            locked = lock.tryLock(waitTime.toMillis(), -1L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            metricsRecorder.recordCache("template", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "批量缓存防击穿加锁被线程中断: size=" + sliceKeys.size(), e);
        } catch (Exception e) {
            metricsRecorder.recordCache("template", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "批量缓存防击穿加锁底层异常: size=" + sliceKeys.size(), e);
        }

        if (locked) {
            try {
                // DCL 第二重 MGET
                List<String> sliceRealKeys = sliceKeys.stream()
                        .map(k -> buildKey(keyMapper.apply(k)))
                        .toList();
                List<Object> dclValues = safeMultiGet(sliceRealKeys);
                List<K> stillMissingKeys = new ArrayList<>();

                for (int i = 0; i < sliceKeys.size(); i++) {
                    K k = sliceKeys.get(i);
                    Object dclVal = (dclValues != null && i < dclValues.size()) ? dclValues.get(i) : null;
                    if (NULL_SENTINEL.equals(dclVal)) {
                        // 已被其他线程置为空值哨兵
                    } else if (dclVal != null) {
                        resultMap.put(k, converter.apply(dclVal));
                    } else {
                        stillMissingKeys.add(k);
                    }
                }

                if (!stillMissingKeys.isEmpty()) {
                    Map<K, V> loadedMap = batchLoader.apply(stillMissingKeys);
                    if (loadedMap == null) {
                        loadedMap = Collections.emptyMap();
                    }
                    pipelineWriteBack(stillMissingKeys, keyMapper, loadedMap, ttl, nullTtl, false, false);
                    resultMap.putAll(loadedMap);
                }
            } finally {
                unlockBatchSafely(lock, subLocks, sortedLockKeys);
            }
        } else {
            metricsRecorder.recordCache("template", "fallback");
            log.warn("[RedisCacheTemplate] 批量防击穿加锁超时，平滑降级批量查库: size={}", sliceKeys.size());
            Map<K, V> fallbackMap = batchLoader.apply(sliceKeys);
            if (fallbackMap == null) {
                fallbackMap = Collections.emptyMap();
            }
            resultMap.putAll(fallbackMap);
            try {
                // 降级无锁路径仅在键不存在时补填 (setIfAbsent)，防止并发旧值覆写已更新缓存
                pipelineWriteBack(sliceKeys, keyMapper, fallbackMap, ttl, nullTtl, true, true);
            } catch (Exception e) {
                log.debug("[RedisCacheTemplate] 批量降级回填缓存异常（忽略）: size={}", sliceKeys.size(), e);
            }
        }
    }

    /**
     * Pipeline 批量回写（每个键独立采样 Jitter 抖动，彻底消除批量回源后齐刷刷同一秒雪崩失效）
     */
    private <K, V> void pipelineWriteBack(List<K> targetKeys,
                                          Function<K, String> keyMapper,
                                          Map<K, V> loadedMap,
                                          Duration ttl,
                                          Duration nullTtl,
                                          boolean ignoreError,
                                          boolean onlyIfAbsent) {
        boolean cacheNull = isCacheNullValues();
        try {
            redisTemplate.executePipelined(new SessionCallback<Object>() {
                @Override
                @SuppressWarnings("unchecked")
                public Object execute(RedisOperations operations) throws DataAccessException {
                    for (K k : targetKeys) {
                        String rKey = buildKey(keyMapper.apply(k));
                        V val = loadedMap.get(k);
                        if (val != null) {
                            Duration perKeyTtl = calculateTtl(ttl, false);
                            if (onlyIfAbsent) {
                                operations.opsForValue().setIfAbsent(rKey, val, perKeyTtl);
                            } else {
                                operations.opsForValue().set(rKey, val, perKeyTtl);
                            }
                        } else if (cacheNull) {
                            Duration perKeyNullTtl = calculateTtl(nullTtl, true);
                            if (onlyIfAbsent) {
                                operations.opsForValue().setIfAbsent(rKey, NULL_SENTINEL, perKeyNullTtl);
                            } else {
                                operations.opsForValue().set(rKey, NULL_SENTINEL, perKeyNullTtl);
                            }
                        }
                    }
                    return null;
                }
            });
        } catch (Exception ex) {
            if (!ignoreError) {
                log.warn("[RedisCacheTemplate] Pipeline 批量回写缓存异常（回源结果仍正常返回）: size={}, error={}",
                        targetKeys.size(), ex.getMessage(), ex);
            }
        }
    }

    public <K, V> Map<K, V> batchGetOrLoad(List<K> keys, Function<K, String> keyMapper, Class<V> valueClass,
                                           Function<List<K>, Map<K, V>> batchLoader, Duration ttl, Duration nullTtl) {
        Assert.notNull(valueClass, "valueClass 不能为空");
        return doBatchGetOrLoad(keys, keyMapper, rawVal -> convertValue(rawVal, valueClass), batchLoader, ttl, nullTtl);
    }

    public <V> Map<String, V> batchGetOrLoad(List<String> keys, Class<V> valueClass,
                                             Function<List<String>, Map<String, V>> batchLoader, Duration ttl, Duration nullTtl) {
        return batchGetOrLoad(keys, Function.identity(), valueClass, batchLoader, ttl, nullTtl);
    }

    public <K, V> Map<K, V> batchGetOrLoad(List<K> keys, Function<K, String> keyMapper, Class<V> valueClass,
                                           Function<List<K>, Map<K, V>> batchLoader) {
        return batchGetOrLoad(keys, keyMapper, valueClass, batchLoader, null, null);
    }

    public <V> Map<String, V> batchGetOrLoad(List<String> keys, Class<V> valueClass,
                                             Function<List<String>, Map<String, V>> batchLoader) {
        return batchGetOrLoad(keys, Function.identity(), valueClass, batchLoader, null, null);
    }

    public <K, V> Map<K, V> batchGetOrLoad(List<K> keys, Function<K, String> keyMapper, TypeReference<V> typeRef,
                                           Function<List<K>, Map<K, V>> batchLoader, Duration ttl, Duration nullTtl) {
        Assert.notNull(typeRef, "typeRef 不能为空");
        return doBatchGetOrLoad(keys, keyMapper, rawVal -> convertValue(rawVal, typeRef), batchLoader, ttl, nullTtl);
    }

    public <K, V> Map<K, V> batchGetOrLoad(List<K> keys, Function<K, String> keyMapper, TypeReference<V> typeRef,
                                           Function<List<K>, Map<K, V>> batchLoader) {
        return batchGetOrLoad(keys, keyMapper, typeRef, batchLoader, null, null);
    }

    public <V> Map<String, V> batchGetOrLoad(List<String> keys, TypeReference<V> typeRef,
                                             Function<List<String>, Map<String, V>> batchLoader, Duration ttl, Duration nullTtl) {
        return batchGetOrLoad(keys, Function.identity(), typeRef, batchLoader, ttl, nullTtl);
    }

    public <V> Map<String, V> batchGetOrLoad(List<String> keys, TypeReference<V> typeRef,
                                             Function<List<String>, Map<String, V>> batchLoader) {
        return batchGetOrLoad(keys, Function.identity(), typeRef, batchLoader, null, null);
    }

    // ==================== 3. 对称基础运维门面 (防线 1 + 事务提交后淘汰) ====================

    public <T> T get(String key, Class<T> clazz) {
        Assert.hasText(key, "缓存 key 不能为空");
        Assert.notNull(clazz, "clazz 不能为空");
        Object val = safeGet(buildKey(key));
        if (NULL_SENTINEL.equals(val) || val == null) {
            return null;
        }
        return convertValue(val, clazz);
    }

    public <T> T get(String key, TypeReference<T> typeRef) {
        Assert.hasText(key, "缓存 key 不能为空");
        Assert.notNull(typeRef, "typeRef 不能为空");
        Object val = safeGet(buildKey(key));
        if (NULL_SENTINEL.equals(val) || val == null) {
            return null;
        }
        return convertValue(val, typeRef);
    }

    /**
     * 批量只读缓存查询（无回源），自动过滤空哨兵，空安全返回保序 Map
     */
    public <V> Map<String, V> batchGet(List<String> keys, Class<V> valueClass) {
        Assert.notNull(valueClass, "valueClass 不能为空");
        if (CollectionUtils.isEmpty(keys)) {
            return Collections.emptyMap();
        }
        List<String> uniqueKeys = new ArrayList<>(new LinkedHashSet<>(keys));
        List<String> realKeys = uniqueKeys.stream().map(this::buildKey).toList();
        List<Object> rawValues = safeMultiGet(realKeys);
        Map<String, V> result = new LinkedHashMap<>();
        for (int i = 0; i < uniqueKeys.size(); i++) {
            Object raw = (rawValues != null && i < rawValues.size()) ? rawValues.get(i) : null;
            if (raw != null && !NULL_SENTINEL.equals(raw)) {
                result.put(uniqueKeys.get(i), convertValue(raw, valueClass));
            }
        }
        return result;
    }

    /**
     * 主动写入缓存（自定义 TTL 并自动应用 Jitter 抖动；value 为 null 时若禁用空值缓存则同步驱逐旧键杜绝脏读）
     */
    public void put(String key, Object value, Duration ttl) {
        Assert.hasText(key, "缓存 key 不能为空");
        validateOptionalTtl(ttl, "ttl");
        String realKey = buildKey(key);
        if (value == null) {
            if (isCacheNullValues()) {
                Duration actualNullTtl = calculateTtl(ttl, true);
                safeSet(realKey, NULL_SENTINEL, actualNullTtl);
            } else {
                evict(key);
            }
        } else {
            Duration actualTtl = calculateTtl(ttl, false);
            safeSet(realKey, value, actualTtl);
        }
    }

    public void put(String key, Object value) {
        put(key, value, null);
    }

    /**
     * 批量 Pipeline 写入缓存（逐键独立 Jitter 抖动）
     */
    public void batchPut(Map<String, ?> entries, Duration ttl) {
        if (CollectionUtils.isEmpty(entries)) {
            return;
        }
        validateOptionalTtl(ttl, "ttl");
        boolean cacheNull = isCacheNullValues();
        try {
            redisTemplate.executePipelined(new SessionCallback<Object>() {
                @Override
                @SuppressWarnings("unchecked")
                public Object execute(RedisOperations operations) throws DataAccessException {
                    for (Map.Entry<String, ?> entry : entries.entrySet()) {
                        String rawKey = entry.getKey();
                        if (rawKey == null || rawKey.isBlank()) {
                            continue;
                        }
                        String realKey = buildKey(rawKey);
                        Object val = entry.getValue();
                        if (val != null) {
                            operations.opsForValue().set(realKey, val, calculateTtl(ttl, false));
                        } else if (cacheNull) {
                            operations.opsForValue().set(realKey, NULL_SENTINEL, calculateTtl(ttl, true));
                        } else {
                            operations.delete(realKey);
                        }
                    }
                    return null;
                }
            });
        } catch (Exception ex) {
            metricsRecorder.recordCache("template", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 批量写入缓存底层异常: size=" + entries.size(), ex);
        }
    }

    public boolean evict(String key) {
        Assert.hasText(key, "缓存 key 不能为空");
        try {
            Boolean deleted = redisTemplate.delete(buildKey(key));
            metricsRecorder.recordCache("template", "evict");
            return Boolean.TRUE.equals(deleted);
        } catch (Exception ex) {
            metricsRecorder.recordCache("template", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 驱逐缓存键底层异常: key=" + key, ex);
        }
    }

    public long batchEvict(Collection<String> keys) {
        if (CollectionUtils.isEmpty(keys)) {
            return 0L;
        }
        List<String> realKeys = keys.stream()
                .filter(k -> k != null && !k.isBlank())
                .map(this::buildKey)
                .distinct()
                .toList();
        if (realKeys.isEmpty()) {
            return 0L;
        }
        try {
            Long deleted = redisTemplate.delete(realKeys);
            metricsRecorder.recordCache("template", "evict");
            return deleted != null ? deleted : 0L;
        } catch (Exception ex) {
            metricsRecorder.recordCache("template", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 批量驱逐缓存键底层异常: size=" + realKeys.size(), ex);
        }
    }

    /**
     * 在当前数据库事务成功提交后驱逐指定缓存键（无活跃事务时平滑降级就地立即执行）
     * 彻底避免事务未提交前删缓存导致并发读回填旧数据的经典双写不一致问题
     */
    public void evictAfterCommit(String key) {
        Assert.hasText(key, "缓存 key 不能为空");
        TransactionUtil.executeAfterCommit(() -> evict(key));
    }

    /**
     * 在当前数据库事务成功提交后批量驱逐指定缓存键集合（无活跃事务时平滑降级就地立即执行）
     */
    public void batchEvictAfterCommit(Collection<String> keys) {
        if (CollectionUtils.isEmpty(keys)) {
            return;
        }
        List<String> snapshot = new ArrayList<>(keys);
        TransactionUtil.executeAfterCommit(() -> batchEvict(snapshot));
    }

    public boolean hasKey(String key) {
        Assert.hasText(key, "缓存 key 不能为空");
        Object val = safeGet(buildKey(key));
        return val != null && !NULL_SENTINEL.equals(val);
    }

    // ==================== 4. 辅助与防卫方法 ====================

    public String buildKey(String rawKey) {
        Assert.hasText(rawKey, "rawKey 不能为空");
        return redisProperties.buildKey(rawKey.trim());
    }

    public String buildLockKey(String rawKey) {
        Assert.hasText(rawKey, "rawKey 不能为空");
        return redisProperties.buildKey("lock:cache:", rawKey.trim());
    }

    public Duration calculateTtl(Duration specificTtl, boolean isNull) {
        RedisProperties.CacheProperties cacheProps = redisProperties.getCache();
        Duration baseTtl;
        if (isNull) {
            baseTtl = specificTtl != null ? specificTtl : cacheProps.getNullTtl();
        } else {
            baseTtl = specificTtl != null ? specificTtl : cacheProps.getDefaultTtl();
        }
        if (baseTtl == null) {
            baseTtl = isNull ? Duration.ofMinutes(5) : Duration.ofMinutes(30);
        }

        if (!cacheProps.isJitterEnabled() || isNull || baseTtl.isZero() || baseTtl.isNegative()) {
            return baseTtl;
        }

        Duration maxJitter = cacheProps.getMaxJitter();
        if (maxJitter == null || maxJitter.isZero() || maxJitter.isNegative()) {
            return baseTtl;
        }

        long maxJitterMillis = maxJitter.toMillis();
        if (maxJitterMillis <= 0L) {
            return baseTtl;
        }
        long bound = maxJitterMillis == Long.MAX_VALUE ? Long.MAX_VALUE : maxJitterMillis + 1L;
        long jitterMillis = ThreadLocalRandom.current().nextLong(1L, Math.max(2L, bound));
        return baseTtl.plusMillis(jitterMillis);
    }

    private Object safeGet(String realKey) {
        try {
            return redisTemplate.opsForValue().get(realKey);
        } catch (Exception ex) {
            metricsRecorder.recordCache("template", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 读取缓存底层异常: key=" + realKey, ex);
        }
    }

    private List<Object> safeMultiGet(List<String> realKeys) {
        try {
            return redisTemplate.opsForValue().multiGet(realKeys);
        } catch (Exception ex) {
            metricsRecorder.recordCache("template", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 批量读取缓存底层异常: size=" + realKeys.size(), ex);
        }
    }

    private void safeSet(String realKey, Object value, Duration ttl) {
        try {
            if (ttl != null && !ttl.isZero() && !ttl.isNegative()) {
                redisTemplate.opsForValue().set(realKey, value, ttl);
            } else {
                redisTemplate.opsForValue().set(realKey, value);
            }
        } catch (Exception ex) {
            metricsRecorder.recordCache("template", "error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis 写入缓存底层异常: key=" + realKey, ex);
        }
    }

    private static void unlockSafely(RLock lock, String lockKey) {
        try {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        } catch (Exception ex) {
            log.warn("[RedisCacheTemplate] 释放防击穿分布式锁异常: lockKey={}", lockKey, ex);
        }
    }

    private static void unlockBatchSafely(RLock lock, List<RLock> subLocks, List<String> lockKeys) {
        if (subLocks.size() > 1 && lock instanceof RedissonMultiLock) {
            for (int i = subLocks.size() - 1; i >= 0; i--) {
                RLock sub = subLocks.get(i);
                String lk = i < lockKeys.size() ? lockKeys.get(i) : "unknown";
                unlockSafely(sub, lk);
            }
            return;
        }
        unlockSafely(lock, lockKeys.isEmpty() ? "unknown" : lockKeys.get(0));
    }

    private static void validateOptionalTtl(Duration duration, String name) {
        if (duration != null) {
            Assert.isTrue(!duration.isNegative(), name + " 不能为负数");
        }
    }

    private <T> T convertValue(Object rawValue, Class<T> clazz) {
        if (rawValue == null || NULL_SENTINEL.equals(rawValue)) {
            return null;
        }
        if (clazz.isInstance(rawValue)) {
            return clazz.cast(rawValue);
        }
        return objectMapper.convertValue(rawValue, clazz);
    }

    private <T> T convertValue(Object rawValue, TypeReference<T> typeRef) {
        if (rawValue == null || NULL_SENTINEL.equals(rawValue)) {
            return null;
        }
        return objectMapper.convertValue(rawValue, typeRef);
    }

    private boolean isCacheNullValues() {
        return redisProperties.getCache().isCacheNullValues();
    }

    private Duration getLockWaitTime() {
        Duration waitTime = redisProperties.getCache().getLockWaitTime();
        return waitTime != null ? waitTime : Duration.ofSeconds(3);
    }

    private int getMaxBatchKeys() {
        int max = redisProperties.getCache().getMaxBatchKeys();
        return max > 0 ? max : 200;
    }

    private int getBatchLockSliceSize() {
        int slice = redisProperties.getCache().getBatchLockSliceSize();
        return slice > 0 ? slice : 32;
    }
}
