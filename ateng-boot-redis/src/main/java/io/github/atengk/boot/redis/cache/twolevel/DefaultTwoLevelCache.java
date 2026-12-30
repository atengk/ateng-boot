package io.github.atengk.boot.redis.cache.twolevel;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.redis.cache.spi.TwoLevelCache;
import io.github.atengk.boot.redis.cache.twolevel.l1.L1MemoryCache;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.SafeCacheEnvelopeSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.interceptor.SimpleKey;
import org.springframework.cache.support.SimpleValueWrapper;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.RedisClusterNode;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 工业级生产就绪两级缓存默认实现 ({@code DefaultTwoLevelCache})
 * <p>
 * 全面加固六大生产防线：
 * <ul>
 *     <li><b>零 {@code ClassCastException} 安全类型信封</b>：L2 读写统一经 {@link SafeCacheEnvelopeSerializer#wrapForStorage}
 *         与 {@link SafeCacheEnvelopeSerializer#unwrapRawObject}，POJO / {@code List<VO>} / {@code Map<K, VO>} 跨节点反序列化零类型丢失，
 *         纯 {@code String}（如 {@code ateng-boot-satoken}）零包裹直存 100% 兼容；</li>
 *     <li><b>L2 剩余 PTTL 同步裁剪 L1</b>：{@code l1.syncL2Ttl=true} 时回填 L1 按 Redis 真实剩余 PTTL 裁剪防超期脏读；</li>
 *     <li><b>统一键规范化</b>：条带锁、L1 键、L2 键与跨节点广播消息（含 {@link SimpleKey}）采用完全一致的规范化键，杜绝类型漂移与条带失配；</li>
 *     <li><b>Cluster 全分片安全清理与防复活序</b>：{@code clear()} 严格按“先清 L2 全分片 -> 再清本机 L1 -> 最后广播远端”顺序执行，消除清空竞态脏读复活；</li>
 *     <li><b>可选 L1 防御深拷贝与事务后淘汰</b>：按需开启 {@code l1.defensiveCopy=true} 隔离共享可变对象，提供 {@link #evictAfterCommit}；</li>
 *     <li><b>键空间防误删分隔符</b>：可配置 {@code two-level.keySeparator}（默认 {@code "::"}），彻底杜绝 {@code user} 空间清理误伤 {@code user:role}。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
public class DefaultTwoLevelCache implements TwoLevelCache {

    private static final Logger log = LoggerFactory.getLogger(DefaultTwoLevelCache.class);

    /**
     * 空值防穿透特殊哨兵标记字符串
     */
    public static final String NULL_SENTINEL = "__ATENG_CACHE_NULL__";

    /**
     * 分段并发条带锁槽位数量（消除实例级全局锁引发的队头阻塞）
     */
    private static final int STRIPE_COUNT = 64;

    private static final int CLEAR_SCAN_MAX_KEYS = 50_000;
    private static final int CLEAR_BATCH_SIZE = 100;

    private final String name;
    private final L1MemoryCache l1Cache;
    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectMapper objectMapper;
    private final SafeCacheEnvelopeSerializer envelopeSerializer;
    private final RedisMetricsRecorder metricsRecorder;
    private final String instanceId;
    private final String topic;
    private final RedisProperties redisProperties;
    private final Duration defaultL2Ttl;
    private final boolean cacheNullValues;
    private final Duration nullTtl;
    private final String keySeparator;
    private final ReentrantLock[] stripeLocks;

    /**
     * 10 参兼容构造器（100% 保留兼容 {@code ateng-boot-satoken} 及既有历史单测调用方）
     * 键分隔符优先读取 {@code redisProperties.getTwoLevel().getKeySeparator()}，未显式配置时默认采用 Spring Cache 标准 {@code "::"}
     */
    public DefaultTwoLevelCache(String name,
                                L1MemoryCache l1Cache,
                                RedisTemplate<String, Object> redisTemplate,
                                ObjectMapper objectMapper,
                                String instanceId,
                                String topic,
                                RedisProperties redisProperties,
                                Duration defaultL2Ttl,
                                boolean cacheNullValues,
                                Duration nullTtl) {
        this(name, l1Cache, redisTemplate, objectMapper, null, RedisMetricsRecorder.NOOP,
                instanceId, topic, redisProperties, defaultL2Ttl, cacheNullValues, nullTtl,
                resolveSeparator(redisProperties));
    }

    /**
     * 完整构造器（由 {@link TwoLevelCacheManager} 装配，注入安全信封序列化器、指标记录器与分隔符）
     */
    public DefaultTwoLevelCache(String name,
                                L1MemoryCache l1Cache,
                                RedisTemplate<String, Object> redisTemplate,
                                ObjectMapper objectMapper,
                                SafeCacheEnvelopeSerializer envelopeSerializer,
                                RedisMetricsRecorder metricsRecorder,
                                String instanceId,
                                String topic,
                                RedisProperties redisProperties,
                                Duration defaultL2Ttl,
                                boolean cacheNullValues,
                                Duration nullTtl,
                                String keySeparator) {
        Assert.hasText(name, "cacheName 不能为空");
        Assert.notNull(l1Cache, "l1Cache 不能为空");
        Assert.notNull(redisTemplate, "redisTemplate 不能为空");
        Assert.notNull(objectMapper, "objectMapper 不能为空");
        Assert.hasText(instanceId, "instanceId 不能为空");
        Assert.hasText(topic, "topic 不能为空");

        this.name = name;
        this.l1Cache = l1Cache;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.envelopeSerializer = envelopeSerializer;
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
        this.instanceId = instanceId;
        this.topic = topic;
        this.redisProperties = redisProperties;
        this.defaultL2Ttl = defaultL2Ttl != null ? defaultL2Ttl : Duration.ofMinutes(30);
        this.cacheNullValues = cacheNullValues;
        this.nullTtl = nullTtl != null ? nullTtl : Duration.ofMinutes(5);
        this.keySeparator = StringUtils.hasText(keySeparator) ? keySeparator : "::";

        this.stripeLocks = new ReentrantLock[STRIPE_COUNT];
        for (int i = 0; i < STRIPE_COUNT; i++) {
            this.stripeLocks[i] = new ReentrantLock();
        }
    }

    private static String resolveSeparator(RedisProperties props) {
        if (props != null && props.getTwoLevel() != null && StringUtils.hasText(props.getTwoLevel().getKeySeparator())) {
            return props.getTwoLevel().getKeySeparator();
        }
        return "::";
    }

    @Override
    public String getName() {
        return this.name;
    }

    @Override
    public Object getNativeCache() {
        return this.l1Cache;
    }

    @Override
    public ValueWrapper get(Object key) {
        Assert.notNull(key, "key 不能为空");
        Object l1Key = toL1Key(key);

        // 1. 优先探测本地 L1 内存缓存
        Object l1Val = l1Cache.get(l1Key);
        if (l1Val != null) {
            metricsRecorder.recordCache("l1", NULL_SENTINEL.equals(l1Val) ? "null_hit" : "hit");
            return toValueWrapper(defensiveCopyIfNeeded(l1Val));
        }
        metricsRecorder.recordCache("l1", "miss");

        // 2. 本地未命中，穿透查询 L2 Redis（保持调用 opsForValue().get(redisKey) 100% 兼容 satoken 契约）
        String redisKey = buildRedisKey(key);
        Object rawL2Val = redisTemplate.opsForValue().get(redisKey);
        if (rawL2Val != null) {
            Object restored = unwrapFromL2(rawL2Val);
            metricsRecorder.recordCache("l2", NULL_SENTINEL.equals(restored) ? "null_hit" : "hit");

            // 按 L2 剩余 PTTL 裁剪回填 L1，防止 L1 活得比 L2 长产生陈旧脏读
            Duration remainingTtl = resolveRemainingL2Ttl(redisKey);
            if (remainingTtl != null) {
                l1Cache.put(l1Key, restored, remainingTtl);
            } else {
                l1Cache.put(l1Key, restored);
            }
            return toValueWrapper(defensiveCopyIfNeeded(restored));
        }

        metricsRecorder.recordCache("l2", "miss");
        return null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Class<T> type) {
        ValueWrapper wrapper = get(key);
        if (wrapper == null) {
            return null;
        }
        Object val = wrapper.get();
        if (val == null) {
            return null;
        }
        if (type == null || type.isInstance(val)) {
            return (T) val;
        }
        return objectMapper.convertValue(val, type);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(Object key, Callable<T> valueLoader) {
        Assert.notNull(key, "key 不能为空");
        Assert.notNull(valueLoader, "valueLoader 不能为空");

        ValueWrapper wrapper = get(key);
        if (wrapper != null) {
            return (T) wrapper.get();
        }

        // 先规范化键再映射到条带锁，彻底消除 1001L 与 "1001" 落在不同条带锁上的并发穿透隐患
        Object normalizedKey = toL1Key(key);
        ReentrantLock lock = getStripeLock(normalizedKey);
        lock.lock();
        try {
            wrapper = get(key);
            if (wrapper != null) {
                return (T) wrapper.get();
            }

            T value;
            try {
                value = valueLoader.call();
            } catch (Exception ex) {
                throw new ValueRetrievalException(key, valueLoader, ex);
            }

            put(key, value);
            return value;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    public void put(Object key, Object value) {
        put(key, value, this.defaultL2Ttl);
    }

    @Override
    public void put(Object key, Object value, Duration ttl) {
        Assert.notNull(key, "key 不能为空");
        Object l1Key = toL1Key(key);
        String redisKey = buildRedisKey(key);

        if (value == null) {
            if (this.cacheNullValues) {
                Duration effectiveNullTtl = this.nullTtl != null ? this.nullTtl : Duration.ofMinutes(5);
                l1Cache.put(l1Key, NULL_SENTINEL, effectiveNullTtl);
                redisTemplate.opsForValue().set(redisKey, NULL_SENTINEL, effectiveNullTtl);
                publishEvictMessage(l1Key, false);
            } else {
                evict(key);
            }
            return;
        }

        Duration actualTtl = calculateTtl(ttl);

        // 1. 写入本地 L1（按 L2 目标 TTL 上限裁剪 + 可选防御深拷贝隔离外部后续原地修改）
        Object l1Stored = defensiveCopyIfNeeded(value);
        if (actualTtl != null && !actualTtl.isZero() && !actualTtl.isNegative()) {
            l1Cache.put(l1Key, l1Stored, actualTtl);
        } else {
            l1Cache.put(l1Key, l1Stored);
        }

        // 2. 写入分布式 L2 Redis（通过递归白名单安全信封保真 POJO/泛型集合，纯 String 零包裹）
        Object l2Payload = wrapForL2(value);
        if (actualTtl != null && !actualTtl.isZero() && !actualTtl.isNegative()) {
            redisTemplate.opsForValue().set(redisKey, l2Payload, actualTtl);
        } else {
            redisTemplate.opsForValue().set(redisKey, l2Payload);
        }

        // 3. 广播跨节点失效通知
        publishEvictMessage(l1Key, false);
    }

    @Override
    public ValueWrapper putIfAbsent(Object key, Object value) {
        Assert.notNull(key, "key 不能为空");
        Object normalizedKey = toL1Key(key);
        ReentrantLock lock = getStripeLock(normalizedKey);
        lock.lock();
        try {
            ValueWrapper existing = get(key);
            if (existing != null) {
                return existing;
            }
            put(key, value);
            return null;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    @Override
    public void evict(Object key) {
        Assert.notNull(key, "key 不能为空");
        Object l1Key = toL1Key(key);

        // 1. 先删 L2 再清 L1，最后发跨节点广播，最大化压缩并发脏读复活窗口
        String redisKey = buildRedisKey(key);
        redisTemplate.delete(redisKey);

        l1Cache.evict(l1Key);
        if (!key.equals(l1Key)) {
            l1Cache.evict(key);
        }
        metricsRecorder.recordCache("l2", "evict");

        publishEvictMessage(l1Key, false);
    }

    /**
     * 在当前数据库事务提交后执行两级淘汰与跨节点失效广播（无活跃事务时立即同步执行）
     *
     * @param key 缓存键
     */
    public void evictAfterCommit(Object key) {
        Assert.notNull(key, "key 不能为空");
        TransactionUtil.executeAfterCommit(() -> evict(key));
    }

    @Override
    public boolean evictIfPresent(Object key) {
        Assert.notNull(key, "key 不能为空");
        boolean present = (get(key) != null);
        evict(key);
        return present;
    }

    @Override
    public void clear() {
        // 严格顺序：先清理 L2（Cluster 全分片游标扫描 + 批量删除），再清本机 L1，最后广播远端清 L1，杜绝清空期间其他线程读 L2 复活 L1
        String pattern = buildRedisKey("*");
        deleteKeysByPattern(pattern);

        l1Cache.clear();
        metricsRecorder.recordCache("l2", "clear");

        publishEvictMessage(null, true);
    }

    @Override
    public boolean invalidate() {
        clear();
        return true;
    }

    @Override
    public void evictLocal(Object key) {
        if (key != null) {
            Object l1Key = toL1Key(key);
            l1Cache.evict(l1Key);
            if (!key.equals(l1Key)) {
                l1Cache.evict(key);
            }
            metricsRecorder.recordCache("l1", "evict");
        }
    }

    @Override
    public void clearLocal() {
        l1Cache.clear();
        metricsRecorder.recordCache("l1", "clear");
    }

    // ==================== 内部核心辅助与编解码 ====================

    private Object wrapForL2(Object value) {
        if (envelopeSerializer == null || value == null || NULL_SENTINEL.equals(value)) {
            return value;
        }
        return envelopeSerializer.wrapForStorage(value);
    }

    private Object unwrapFromL2(Object rawL2Val) {
        if (rawL2Val == null || NULL_SENTINEL.equals(rawL2Val)) {
            return rawL2Val;
        }
        if (envelopeSerializer != null) {
            return envelopeSerializer.unwrapRawObject(rawL2Val);
        }
        return rawL2Val;
    }

    private Object defensiveCopyIfNeeded(Object value) {
        if (value == null || NULL_SENTINEL.equals(value) || !isDefensiveCopyEnabled()) {
            return value;
        }
        if (value instanceof String || value instanceof Number || value instanceof Boolean
                || value instanceof Character || value.getClass().isEnum()) {
            return value;
        }
        try {
            return JsonUtil.deepClone(value);
        } catch (Exception ex) {
            log.debug("两级缓存 L1 防御深拷贝跳过（不可克隆类型 {}）: {}", value.getClass().getName(), ex.getMessage());
            return value;
        }
    }

    private boolean isDefensiveCopyEnabled() {
        return redisProperties != null
                && redisProperties.getTwoLevel() != null
                && redisProperties.getTwoLevel().getL1() != null
                && redisProperties.getTwoLevel().getL1().isDefensiveCopy();
    }

    private boolean isSyncL2TtlEnabled() {
        return redisProperties == null
                || redisProperties.getTwoLevel() == null
                || redisProperties.getTwoLevel().getL1() == null
                || redisProperties.getTwoLevel().getL1().isSyncL2Ttl();
    }

    private Duration resolveRemainingL2Ttl(String redisKey) {
        if (!isSyncL2TtlEnabled()) {
            return null;
        }
        try {
            Long pttlMs = redisTemplate.getExpire(redisKey, TimeUnit.MILLISECONDS);
            if (pttlMs != null && pttlMs > 0L) {
                return Duration.ofMillis(pttlMs);
            }
        } catch (Exception ex) {
            log.debug("读取 L2 剩余 PTTL 跳过 [key={}]: {}", redisKey, ex.getMessage());
        }
        return null;
    }

    private ValueWrapper toValueWrapper(Object val) {
        if (val == null) {
            return null;
        }
        if (NULL_SENTINEL.equals(val)) {
            return new SimpleValueWrapper(null);
        }
        return new SimpleValueWrapper(val);
    }

    /**
     * 将缓存键规范化为跨节点稳定可序列化的规范键（覆盖基本类型、数值、枚举及 Spring {@link SimpleKey}）
     * 彻底消除 {@code Long} 变 {@code Integer} 漂移及 {@code SimpleKey} 跨节点广播失效不匹配问题
     *
     * @param key 原始缓存键
     * @return 规范化后的 L1 键对象
     */
    protected Object toL1Key(Object key) {
        if (key == null) {
            return null;
        }
        if (key instanceof String || key instanceof Number || key instanceof Boolean || key instanceof Character) {
            return String.valueOf(key);
        }
        if (key instanceof Enum<?> enumVal) {
            return enumVal.name();
        }
        if (key instanceof SimpleKey) {
            return "SimpleKey:" + key;
        }
        if (key.getClass().isArray()) {
            return Arrays.deepToString(new Object[]{key});
        }
        return String.valueOf(key);
    }

    private ReentrantLock getStripeLock(Object normalizedKey) {
        int hash = normalizedKey != null ? normalizedKey.hashCode() : 0;
        hash = hash ^ (hash >>> 16);
        int index = (hash & 0x7fffffff) % STRIPE_COUNT;
        return stripeLocks[index];
    }

    private void publishEvictMessage(Object normalizedKey, boolean clearAll) {
        try {
            CacheEvictMessage msg = new CacheEvictMessage(this.name, normalizedKey, this.instanceId, clearAll);
            String actualTopic = redisProperties != null ? redisProperties.buildKey(this.topic) : this.topic;
            redisTemplate.convertAndSend(actualTopic, msg);
            metricsRecorder.recordCache("broadcast", clearAll ? "clear" : "evict");
        } catch (Exception ex) {
            log.warn("两级缓存广播失效消息失败 [topic={}, cacheName={}, key={}, clearAll={}]",
                    topic, name, normalizedKey, clearAll, ex);
        }
    }

    /**
     * 构建受管 Redis 键名，格式为 {@code {keyPrefix}{cacheName}{keySeparator}{key}}（默认分隔符 {@code "::"}）
     */
    public String buildRedisKey(Object key) {
        String rawKey = this.name + this.keySeparator + toL1Key(key);
        return redisProperties != null ? redisProperties.buildKey(rawKey) : rawKey;
    }

    /**
     * 基于游标 SCAN 安全分批清理 Redis 键（原生支持 Cluster 全主分片遍历与 Standalone 回退，严格杜绝阻塞 {@code KEYS *}）
     */
    private void deleteKeysByPattern(String pattern) {
        try {
            ScanOptions options = ScanOptions.scanOptions().match(pattern).count(CLEAR_BATCH_SIZE).build();
            List<String> keysToDelete = new ArrayList<>(CLEAR_BATCH_SIZE);
            boolean clusterHandled = Boolean.TRUE.equals(redisTemplate.execute((RedisCallback<Boolean>) connection -> {
                if (connection instanceof RedisClusterConnection clusterConn) {
                    int scanned = 0;
                    for (RedisClusterNode node : clusterConn.clusterGetNodes()) {
                        if (node == null || !node.isMaster()) {
                            continue;
                        }
                        try (Cursor<byte[]> cursor = clusterConn.scan(node, options)) {
                            while (cursor.hasNext() && scanned < CLEAR_SCAN_MAX_KEYS) {
                                String k = decodeKey(cursor.next());
                                if (k != null) {
                                    keysToDelete.add(k);
                                    scanned++;
                                    if (keysToDelete.size() >= CLEAR_BATCH_SIZE) {
                                        unlinkOrDelete(keysToDelete);
                                        keysToDelete.clear();
                                    }
                                }
                            }
                        }
                        if (scanned >= CLEAR_SCAN_MAX_KEYS) {
                            log.warn("两级缓存 Cluster 清理触发单次上限保护 ({} 键) [pattern={}]", CLEAR_SCAN_MAX_KEYS, pattern);
                            break;
                        }
                    }
                    if (!keysToDelete.isEmpty()) {
                        unlinkOrDelete(keysToDelete);
                        keysToDelete.clear();
                    }
                    return Boolean.TRUE;
                }
                return Boolean.FALSE;
            }));

            if (clusterHandled) {
                return;
            }

            try (Cursor<String> cursor = redisTemplate.scan(options)) {
                if (cursor == null) {
                    return;
                }
                int scanned = 0;
                while (cursor.hasNext() && scanned < CLEAR_SCAN_MAX_KEYS) {
                    keysToDelete.add(cursor.next());
                    scanned++;
                    if (keysToDelete.size() >= CLEAR_BATCH_SIZE) {
                        unlinkOrDelete(keysToDelete);
                        keysToDelete.clear();
                    }
                }
                if (!keysToDelete.isEmpty()) {
                    unlinkOrDelete(keysToDelete);
                }
            }
        } catch (Exception ex) {
            log.warn("两级缓存按模式清理 Redis 键失败 [pattern={}]", pattern, ex);
        }
    }

    private void unlinkOrDelete(List<String> batch) {
        try {
            Long unlinked = redisTemplate.unlink(batch);
            if (unlinked == null) {
                redisTemplate.delete(batch);
            }
        } catch (Exception ex) {
            redisTemplate.delete(batch);
        }
    }

    @SuppressWarnings("unchecked")
    private String decodeKey(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return null;
        }
        RedisSerializer<?> keySerializer = redisTemplate.getKeySerializer();
        if (keySerializer != null) {
            Object deserialized = keySerializer.deserialize(raw);
            if (deserialized != null) {
                return String.valueOf(deserialized);
            }
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    private Duration calculateTtl(Duration specificTtl) {
        RedisProperties.TwoLevelCacheProperties.L2Properties l2Props =
                (redisProperties != null && redisProperties.getTwoLevel() != null)
                        ? redisProperties.getTwoLevel().getL2() : null;

        Duration baseTtl = specificTtl != null ? specificTtl : (l2Props != null ? l2Props.getDefaultTtl() : defaultL2Ttl);
        if (baseTtl == null || baseTtl.isZero() || baseTtl.isNegative()) {
            return baseTtl;
        }

        if (l2Props != null && l2Props.isJitterEnabled()) {
            Duration maxJitter = l2Props.getMaxJitter();
            if (maxJitter != null && !maxJitter.isZero() && !maxJitter.isNegative()) {
                long maxJitterMillis = maxJitter.toMillis();
                if (maxJitterMillis > 0L) {
                    long bound = maxJitterMillis == Long.MAX_VALUE ? Long.MAX_VALUE : maxJitterMillis + 1L;
                    long jitterMillis = ThreadLocalRandom.current().nextLong(1L, Math.max(2L, bound));
                    return baseTtl.plusMillis(jitterMillis);
                }
            }
        }

        return baseTtl;
    }

    public L1MemoryCache getL1Cache() {
        return l1Cache;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public String getKeySeparator() {
        return keySeparator;
    }
}
