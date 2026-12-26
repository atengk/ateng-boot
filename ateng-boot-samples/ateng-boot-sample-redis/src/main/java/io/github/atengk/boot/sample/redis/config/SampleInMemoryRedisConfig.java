package io.github.atengk.boot.sample.redis.config;

import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import org.redisson.api.*;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.*;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.*;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.Topic;
import org.springframework.data.redis.serializer.RedisSerializer;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.stream.Collectors;

/**
 * 样例工程纯 JDK 原生动态代理内存仿真配置（零 Mockito 生产依赖）
 * <p>
 * 在未激活 {@code local} Profile 时自动装载，完整高保真仿真 {@code ateng-boot-redis} 加固后的全部原语：
 * <ul>
 *     <li>1-RTT 连续令牌桶 Lua、持有者令牌幂等 CAS Lua、精确十进制字符串原子操作 Lua 与滑动窗口 ZSet Lua；</li>
 *     <li>可过期租约信号量（{@code RPermitExpirableSemaphore}）、栅栏锁（{@code RFencedLock}）与自旋锁；</li>
 *     <li>延时队列与死信列表（{@code RBlockingQueue} / {@code RList} / 取消墓碑 {@code RBucket}）及双槽原子重建布隆过滤器；</li>
 *     <li>Redis Stream 定长 {@code xAdd(XAddOptions)}、{@code Limit} 截断读取、游标重放与消费者清理。</li>
 * </ul>
 * 激活 {@code local} Profile 时本配置完全退场，直连真实物理 Redis 中间件。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-08
 */
@Configuration(proxyBeanMethods = false)
@Profile("!local")
public class SampleInMemoryRedisConfig {

    // ==================== 1. 内存仿真状态存储 ====================

    private static final Map<String, Object> VALUE_STORE = new ConcurrentHashMap<>();
    private static final Map<String, Long> EXPIRE_AT_STORE = new ConcurrentHashMap<>();
    private static final Map<String, Map<Object, Object>> HASH_STORE = new ConcurrentHashMap<>();
    private static final Map<String, ConcurrentSkipListMap<Double, Set<Object>>> ZSET_STORE = new ConcurrentHashMap<>();
    private static final Map<String, LinkedBlockingQueue<Object>> QUEUE_STORE = new ConcurrentHashMap<>();
    private static final Map<String, List<MapRecord<String, Object, Object>>> STREAM_LOG = new ConcurrentHashMap<>();
    private static final Map<String, BlockingQueue<MapRecord<String, Object, Object>>> STREAM_STORE = new ConcurrentHashMap<>();
    private static final Map<String, BloomState> BLOOM_STORE = new ConcurrentHashMap<>();
    private static final Map<String, AtomicInteger> SEMAPHORE_STORE = new ConcurrentHashMap<>();
    private static final Map<String, ExpirableSemaphoreState> EXPIRABLE_SEMAPHORE_STORE = new ConcurrentHashMap<>();
    private static final Map<String, TokenBucketState> TOKEN_BUCKET_STORE = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> RATE_LIMITER_STORE = new ConcurrentHashMap<>();
    private static final Map<String, Long> RATE_LIMITER_EXPIRE_AT = new ConcurrentHashMap<>();
    private static final Map<String, ReentrantLock> LOCK_STORE = new ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> FENCING_TOKEN_STORE = new ConcurrentHashMap<>();
    private static final Map<String, ReentrantReadWriteLock> RW_LOCK_STORE = new ConcurrentHashMap<>();
    private static final Map<MessageListener, Collection<? extends Topic>> LISTENER_STORE = new ConcurrentHashMap<>();
    private static final AtomicLong STREAM_SEQ = new AtomicLong(0);
    private static final AtomicLong PERMIT_SEQ = new AtomicLong(0);

    private static final class BloomState {
        final Set<Object> elements = ConcurrentHashMap.newKeySet();
        volatile long expectedInsertions = 50_000L;
        volatile double falseProbability = 0.01;
        volatile boolean initialized = false;
    }

    private static final class ExpirableSemaphoreState {
        final ReentrantLock lock = new ReentrantLock();
        int totalPermits = 0;
        boolean initialized = false;
        final Set<String> activePermits = new LinkedHashSet<>();
    }

    private static final class TokenBucketState {
        final ReentrantLock lock = new ReentrantLock();
        double tokens;
        long lastTimeMs;
        long rate;
        long intervalMs;
    }

    /**
     * 重置并清空业务数据缓存（保留注册的广播监听器以维持应用生命周期）
     */
    public static void clearAll() {
        VALUE_STORE.clear();
        EXPIRE_AT_STORE.clear();
        HASH_STORE.clear();
        ZSET_STORE.clear();
        QUEUE_STORE.clear();
        STREAM_LOG.clear();
        STREAM_STORE.clear();
        BLOOM_STORE.clear();
        SEMAPHORE_STORE.clear();
        EXPIRABLE_SEMAPHORE_STORE.clear();
        TOKEN_BUCKET_STORE.clear();
        RATE_LIMITER_STORE.clear();
        RATE_LIMITER_EXPIRE_AT.clear();
        LOCK_STORE.clear();
        FENCING_TOKEN_STORE.clear();
        RW_LOCK_STORE.clear();
    }

    private static boolean purgeIfExpired(String key) {
        if (key == null) {
            return false;
        }
        Long expireAt = EXPIRE_AT_STORE.get(key);
        if (expireAt != null && expireAt <= System.currentTimeMillis()) {
            EXPIRE_AT_STORE.remove(key);
            VALUE_STORE.remove(key);
            HASH_STORE.remove(key);
            ZSET_STORE.remove(key);
            TOKEN_BUCKET_STORE.remove(key);
            BLOOM_STORE.remove(key);
            return true;
        }
        return false;
    }

    private static void putExpireMillis(String key, long ttlMillis) {
        if (key == null) {
            return;
        }
        if (ttlMillis > 0) {
            EXPIRE_AT_STORE.put(key, System.currentTimeMillis() + ttlMillis);
        } else {
            EXPIRE_AT_STORE.remove(key);
        }
    }

    private static long remainTtlMillis(String key) {
        if (key == null) {
            return -2L;
        }
        purgeIfExpired(key);
        boolean exists = VALUE_STORE.containsKey(key)
                || HASH_STORE.containsKey(key)
                || ZSET_STORE.containsKey(key)
                || TOKEN_BUCKET_STORE.containsKey(key)
                || BLOOM_STORE.containsKey(key)
                || QUEUE_STORE.containsKey(key)
                || STREAM_LOG.containsKey(key);
        if (!exists) {
            return -2L;
        }
        Long expireAt = EXPIRE_AT_STORE.get(key);
        if (expireAt == null) {
            return -1L;
        }
        long remaining = expireAt - System.currentTimeMillis();
        if (remaining <= 0) {
            purgeIfExpired(key);
            return -2L;
        }
        return remaining;
    }

    private static boolean deleteKeyAllStores(String key) {
        boolean removed = VALUE_STORE.remove(key) != null;
        removed |= HASH_STORE.remove(key) != null;
        removed |= ZSET_STORE.remove(key) != null;
        removed |= TOKEN_BUCKET_STORE.remove(key) != null;
        removed |= STREAM_LOG.remove(key) != null;
        removed |= STREAM_STORE.remove(key) != null;
        removed |= QUEUE_STORE.remove(key) != null;
        removed |= BLOOM_STORE.remove(key) != null;
        EXPIRE_AT_STORE.remove(key);
        return removed;
    }

    // ==================== 2. Spring Data Redis ConnectionFactory 仿真 ====================

    @Bean
    @Primary
    public RedisConnectionFactory redisConnectionFactory() {
        return (RedisConnectionFactory) Proxy.newProxyInstance(
                RedisConnectionFactory.class.getClassLoader(),
                new Class<?>[]{RedisConnectionFactory.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("getConnection".equals(mName) || "getClusterConnection".equals(mName)) {
                        return createConnectionProxy();
                    }
                    if ("convertAndSend".equals(mName)) {
                        return 1L;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    private static RedisConnection createConnectionProxy() {
        RedisKeyCommands keyCommands = createKeyCommandsProxy();
        RedisStreamCommands streamCommands = createStreamCommandsProxy();
        RedisStringCommands stringCommands = createStringCommandsProxy();
        return (RedisConnection) Proxy.newProxyInstance(
                RedisConnection.class.getClassLoader(),
                new Class<?>[]{RedisConnection.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("keyCommands".equals(mName)) {
                        return keyCommands;
                    }
                    if ("streamCommands".equals(mName)) {
                        return streamCommands;
                    }
                    if ("stringCommands".equals(mName)) {
                        return stringCommands;
                    }
                    if ("isClosed".equals(mName)) {
                        return false;
                    }
                    if ("ping".equals(mName)) {
                        return "PONG";
                    }
                    if ("get".equals(mName) && args != null && args.length == 1 && args[0] instanceof byte[] bKey) {
                        String k = new String(bKey, StandardCharsets.UTF_8);
                        purgeIfExpired(k);
                        Object val = VALUE_STORE.get(k);
                        if (val instanceof byte[] bVal) {
                            return bVal;
                        } else if (val instanceof String sVal) {
                            return sVal.getBytes(StandardCharsets.UTF_8);
                        }
                        return null;
                    }
                    if ("set".equals(mName) && args != null && args.length >= 2 && args[0] instanceof byte[] bKey) {
                        String k = new String(bKey, StandardCharsets.UTF_8);
                        VALUE_STORE.put(k, args[1]);
                        return true;
                    }
                    if (("del".equals(mName) || "unlink".equals(mName) || "keys".equals(mName) || "scan".equals(mName))) {
                        return method.invoke(keyCommands, args);
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    private static RedisKeyCommands createKeyCommandsProxy() {
        return (RedisKeyCommands) Proxy.newProxyInstance(
                RedisKeyCommands.class.getClassLoader(),
                new Class<?>[]{RedisKeyCommands.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("scan".equals(mName)) {
                        String pattern = (args != null && args.length > 0 && args[0] instanceof ScanOptions opts)
                                ? opts.getPattern() : null;
                        Set<String> all = collectAllLiveKeys();
                        List<byte[]> list = new ArrayList<>();
                        for (String k : all) {
                            if (pattern == null || matchesPattern(k, pattern)) {
                                list.add(k.getBytes(StandardCharsets.UTF_8));
                            }
                        }
                        Iterator<byte[]> it = list.iterator();
                        return (Cursor<byte[]>) Proxy.newProxyInstance(
                                Cursor.class.getClassLoader(),
                                new Class<?>[]{Cursor.class},
                                (cProxy, cMethod, cArgs) -> {
                                    if ("hasNext".equals(cMethod.getName())) return it.hasNext();
                                    if ("next".equals(cMethod.getName())) return it.next();
                                    return defaultValue(cMethod.getReturnType());
                                }
                        );
                    }
                    if ("keys".equals(mName)) {
                        Set<byte[]> list = new HashSet<>();
                        byte[] patternBytes = (args != null && args.length > 0 && args[0] instanceof byte[]) ? (byte[]) args[0] : null;
                        String pattern = patternBytes != null ? new String(patternBytes, StandardCharsets.UTF_8) : "*";
                        for (String key : collectAllLiveKeys()) {
                            if (matchesPattern(key, pattern)) {
                                list.add(key.getBytes(StandardCharsets.UTF_8));
                            }
                        }
                        return list;
                    }
                    if ("del".equals(mName) || "unlink".equals(mName)) {
                        if (args != null && args.length > 0 && args[0] instanceof byte[][] bArr) {
                            long count = 0;
                            for (byte[] b : bArr) {
                                String key = new String(b, StandardCharsets.UTF_8);
                                if (deleteKeyAllStores(key)) {
                                    count++;
                                }
                            }
                            return count;
                        }
                        return 0L;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    private static Set<String> collectAllLiveKeys() {
        Set<String> keys = new LinkedHashSet<>();
        keys.addAll(VALUE_STORE.keySet());
        keys.addAll(HASH_STORE.keySet());
        keys.addAll(ZSET_STORE.keySet());
        keys.addAll(TOKEN_BUCKET_STORE.keySet());
        keys.removeIf(SampleInMemoryRedisConfig::purgeIfExpired);
        return keys;
    }

    private static RedisStringCommands createStringCommandsProxy() {
        return (RedisStringCommands) Proxy.newProxyInstance(
                RedisStringCommands.class.getClassLoader(),
                new Class<?>[]{RedisStringCommands.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("get".equals(mName) && args != null && args.length == 1 && args[0] instanceof byte[] bKey) {
                        String k = new String(bKey, StandardCharsets.UTF_8);
                        purgeIfExpired(k);
                        Object val = VALUE_STORE.get(k);
                        if (val instanceof byte[] bVal) {
                            return bVal;
                        } else if (val instanceof String sVal) {
                            return sVal.getBytes(StandardCharsets.UTF_8);
                        }
                        return null;
                    }
                    if ("set".equals(mName) && args != null && args.length >= 2 && args[0] instanceof byte[] bKey) {
                        String k = new String(bKey, StandardCharsets.UTF_8);
                        VALUE_STORE.put(k, args[1]);
                        return true;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    @SuppressWarnings("unchecked")
    private static RedisStreamCommands createStreamCommandsProxy() {
        return (RedisStreamCommands) Proxy.newProxyInstance(
                RedisStreamCommands.class.getClassLoader(),
                new Class<?>[]{RedisStreamCommands.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("xGroupDestroy".equals(mName)) return true;
                    if ("xGroupCreate".equals(mName)) return "OK";
                    if ("xAdd".equals(mName) && args != null && args.length >= 1 && args[0] instanceof MapRecord<?, ?, ?> rawRecord) {
                        String streamKey = rawRecord.getStream() instanceof byte[] b
                                ? new String(b, StandardCharsets.UTF_8)
                                : String.valueOf(rawRecord.getStream());
                        Map<Object, Object> decodedBody = new LinkedHashMap<>();
                        Map<?, ?> rawMap = (Map<?, ?>) rawRecord.getValue();
                        if (rawMap != null) {
                            rawMap.forEach((k, v) -> {
                                String ks = k instanceof byte[] kb ? new String(kb, StandardCharsets.UTF_8) : String.valueOf(k);
                                String vs = v instanceof byte[] vb ? new String(vb, StandardCharsets.UTF_8) : String.valueOf(v);
                                decodedBody.put(ks, vs);
                            });
                        }
                        RecordId id = nextRecordId(rawRecord.getId());
                        MapRecord<String, Object, Object> stored = MapRecord.create(streamKey, decodedBody).withId(id);
                        List<MapRecord<String, Object, Object>> logList = STREAM_LOG.computeIfAbsent(streamKey, k -> new CopyOnWriteArrayList<>());
                        logList.add(stored);
                        if (args.length >= 2 && args[1] instanceof RedisStreamCommands.XAddOptions options && options.hasMaxlen()) {
                            long maxLen = options.getMaxlen();
                            while (logList.size() > maxLen) {
                                logList.remove(0);
                            }
                        }
                        STREAM_STORE.computeIfAbsent(streamKey, k -> new LinkedBlockingQueue<>()).offer(stored);
                        return id;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    private static RecordId nextRecordId(RecordId candidate) {
        if (candidate != null && !RecordId.autoGenerate().equals(candidate) && !"*".equals(candidate.getValue())) {
            return candidate;
        }
        return RecordId.of(System.currentTimeMillis() + "-" + STREAM_SEQ.incrementAndGet());
    }

    // ==================== 3. RedissonClient 仿真 ====================

    @Bean
    @Primary
    public RedissonClient redissonClient() {
        RScript scriptProxy = createScriptProxy();
        return (RedissonClient) Proxy.newProxyInstance(
                RedissonClient.class.getClassLoader(),
                new Class<?>[]{RedissonClient.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("getScript".equals(mName)) {
                        return scriptProxy;
                    }
                    if ("getLock".equals(mName) || "getFairLock".equals(mName) || "getSpinLock".equals(mName)) {
                        return createLockProxy((String) args[0]);
                    }
                    if ("getFencedLock".equals(mName)) {
                        return createFencedLockProxy((String) args[0]);
                    }
                    if ("getReadWriteLock".equals(mName)) {
                        return createReadWriteLockProxy((String) args[0]);
                    }
                    if ("getMultiLock".equals(mName)) {
                        return createMultiLockProxy((RLock[]) args[0]);
                    }
                    if ("getSemaphore".equals(mName)) {
                        return createSemaphoreProxy((String) args[0]);
                    }
                    if ("getPermitExpirableSemaphore".equals(mName)) {
                        return createPermitExpirableSemaphoreProxy((String) args[0]);
                    }
                    if ("getRateLimiter".equals(mName)) {
                        return createRateLimiterProxy((String) args[0]);
                    }
                    if ("getBucket".equals(mName)) {
                        return createBucketProxy((String) args[0]);
                    }
                    if ("getMap".equals(mName)) {
                        return createMapProxy((String) args[0]);
                    }
                    if ("getBloomFilter".equals(mName)) {
                        return createBloomFilterProxy((String) args[0]);
                    }
                    if ("getBlockingQueue".equals(mName)) {
                        return createBlockingQueueProxy((String) args[0]);
                    }
                    if ("getList".equals(mName)) {
                        return createListProxy((String) args[0]);
                    }
                    if ("getDelayedQueue".equals(mName)) {
                        return createDelayedQueueProxy((RBlockingQueue<?>) args[0]);
                    }
                    if ("isShutdown".equals(mName) || "isShuttingDown".equals(mName)) {
                        return false;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    /**
     * 高保真仿真 Redisson RScript.eval，覆盖幂等 CAS、1-RTT 连续令牌桶与经典信号量重置脚本
     */
    @SuppressWarnings("unchecked")
    private static RScript createScriptProxy() {
        return (RScript) Proxy.newProxyInstance(
                RScript.class.getClassLoader(),
                new Class<?>[]{RScript.class},
                (proxy, method, args) -> {
                    if (!"eval".equals(method.getName()) && !"evalSha".equals(method.getName())) {
                        return defaultValue(method.getReturnType());
                    }
                    String lua = args != null && args.length >= 2 ? String.valueOf(args[1]) : "";
                    List<Object> keys = (args != null && args.length >= 4 && args[3] instanceof List<?> list)
                            ? (List<Object>) list : Collections.emptyList();
                    Object[] values = (args != null && args.length >= 5 && args[4] instanceof Object[] arr)
                            ? arr : new Object[0];
                    String key = keys.isEmpty() ? "" : String.valueOf(keys.get(0));

                    // 1. 幂等 1-RTT 原子抢占/探查脚本 (ACQUIRE_OR_INSPECT_SCRIPT)
                    if (lua.contains("'SET', KEYS[1], ARGV[1], 'PX'") && lua.contains("'NX'")) {
                        purgeIfExpired(key);
                        String val = values.length > 0 ? String.valueOf(values[0]) : "";
                        long ttlMs = values.length > 1 ? Long.parseLong(String.valueOf(values[1])) : 0L;
                        Object prev = VALUE_STORE.putIfAbsent(key, val);
                        if (prev == null) {
                            putExpireMillis(key, ttlMs);
                            return List.of(1L, "");
                        }
                        return List.of(0L, String.valueOf(prev));
                    }

                    // 2. 幂等持有者令牌 CAS 流转脚本 (CAS_TRANSITION_SCRIPT)
                    if (lua.contains("if cur == ARGV[1]") && lua.contains("'SET', KEYS[1], ARGV[2]")) {
                        purgeIfExpired(key);
                        String expected = values.length > 0 ? String.valueOf(values[0]) : "";
                        String nextVal = values.length > 1 ? String.valueOf(values[1]) : "";
                        long ttlMs = values.length > 2 ? Long.parseLong(String.valueOf(values[2])) : 0L;
                        Object cur = VALUE_STORE.get(key);
                        if (cur != null && Objects.equals(String.valueOf(cur), expected)) {
                            VALUE_STORE.put(key, nextVal);
                            putExpireMillis(key, ttlMs);
                            return 1L;
                        }
                        return 0L;
                    }

                    // 3. 幂等持有者令牌 CAS 删除脚本 (CAS_DELETE_SCRIPT)
                    if (lua.contains("if cur == ARGV[1]") && lua.contains("'DEL', KEYS[1]")) {
                        purgeIfExpired(key);
                        String expected = values.length > 0 ? String.valueOf(values[0]) : "";
                        Object cur = VALUE_STORE.get(key);
                        if (cur != null && Objects.equals(String.valueOf(cur), expected)) {
                            VALUE_STORE.remove(key);
                            EXPIRE_AT_STORE.remove(key);
                            return 1L;
                        }
                        return 0L;
                    }

                    // 4. 限流 1-RTT 连续令牌桶脚本 (TOKEN_BUCKET_LUA_SCRIPT)
                    if (lua.contains("'HMGET', key, 'tokens', 'last_time'") && lua.contains("requested")) {
                        return evalTokenBucketAcquire(key, values);
                    }

                    // 5. 限流只读可用令牌探查脚本 (READ_PERMITS_LUA_SCRIPT)
                    if (lua.contains("'HMGET', key, 'tokens', 'last_time', 'rate', 'interval_ms'")) {
                        return evalTokenBucketReadPermits(key, values);
                    }

                    // 6. 限流桶参数重置脚本 (RESET_BUCKET_LUA_SCRIPT)
                    if (lua.contains("'HMSET', key, 'tokens'") && !lua.contains("requested")) {
                        return evalTokenBucketReset(key, values);
                    }

                    // 7. 经典信号量重置脚本 (CLASSIC_RESET_SCRIPT)
                    if (lua.contains("redis.call('SET', KEYS[1], ARGV[1])")) {
                        int permits = values.length > 0 ? Integer.parseInt(String.valueOf(values[0])) : 0;
                        SEMAPHORE_STORE.computeIfAbsent(key, k -> new AtomicInteger()).set(permits);
                        return 1L;
                    }

                    return 1L;
                }
        );
    }

    private static List<Object> evalTokenBucketAcquire(String key, Object[] values) {
        long maxTokens = Long.parseLong(String.valueOf(values[0]));
        long windowMs = Math.max(1L, Long.parseLong(String.valueOf(values[1])));
        long requested = Math.max(1L, Long.parseLong(String.valueOf(values[2])));
        long idleTtlMs = values.length > 3 ? Long.parseLong(String.valueOf(values[3])) : 60_000L;
        long nowMs = System.currentTimeMillis();

        purgeIfExpired(key);
        TokenBucketState state = TOKEN_BUCKET_STORE.computeIfAbsent(key, k -> {
            TokenBucketState s = new TokenBucketState();
            s.tokens = maxTokens;
            s.lastTimeMs = nowMs;
            s.rate = maxTokens;
            s.intervalMs = windowMs;
            return s;
        });

        state.lock.lock();
        try {
            double current = state.tokens;
            if (current > maxTokens) {
                current = maxTokens;
            }
            long elapsed = Math.max(0L, nowMs - state.lastTimeMs);
            if (elapsed > 0) {
                double generated = elapsed * ((double) maxTokens / (double) windowMs);
                current = Math.min(maxTokens, current + generated);
                state.lastTimeMs = nowMs;
            }
            if (current >= requested) {
                current -= requested;
                state.tokens = current;
                state.rate = maxTokens;
                state.intervalMs = windowMs;
                if (idleTtlMs > 0) {
                    putExpireMillis(key, idleTtlMs);
                }
                long remaining = Math.max(0L, (long) Math.floor(current));
                double missing = Math.max(0.0, maxTokens - current);
                long refillMs = (long) Math.ceil(missing * windowMs / (double) maxTokens);
                return List.of(1L, remaining, maxTokens, 0L, nowMs + refillMs);
            } else {
                double deficit = requested - current;
                long retryAfterMs = Math.max(1L, (long) Math.ceil(deficit * windowMs / (double) maxTokens));
                double missing = Math.max(0.0, maxTokens - current);
                long refillMs = (long) Math.ceil(missing * windowMs / (double) maxTokens);
                return List.of(0L, Math.max(0L, (long) Math.floor(current)), maxTokens, retryAfterMs, nowMs + refillMs);
            }
        } finally {
            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
        }
    }

    private static Long evalTokenBucketReadPermits(String key, Object[] values) {
        purgeIfExpired(key);
        long argRate = values.length > 0 ? Long.parseLong(String.valueOf(values[0])) : 0L;
        long argWindow = values.length > 1 ? Long.parseLong(String.valueOf(values[1])) : 0L;
        TokenBucketState state = TOKEN_BUCKET_STORE.get(key);
        if (state == null) {
            return argRate > 0 ? argRate : 0L;
        }
        state.lock.lock();
        try {
            long maxTokens = argRate > 0 ? argRate : state.rate;
            long windowMs = argWindow > 0 ? argWindow : state.intervalMs;
            if (maxTokens <= 0 || windowMs <= 0) {
                return 0L;
            }
            double current = Math.min(maxTokens, state.tokens);
            long elapsed = Math.max(0L, System.currentTimeMillis() - state.lastTimeMs);
            if (elapsed > 0) {
                current = Math.min(maxTokens, current + elapsed * ((double) maxTokens / (double) windowMs));
            }
            return Math.max(0L, (long) Math.floor(current));
        } finally {
            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
        }
    }

    private static Long evalTokenBucketReset(String key, Object[] values) {
        long maxTokens = Long.parseLong(String.valueOf(values[0]));
        long windowMs = Math.max(1L, Long.parseLong(String.valueOf(values[1])));
        long idleTtlMs = values.length > 2 ? Long.parseLong(String.valueOf(values[2])) : 60_000L;
        long nowMs = System.currentTimeMillis();
        TokenBucketState state = TOKEN_BUCKET_STORE.computeIfAbsent(key, k -> new TokenBucketState());
        state.lock.lock();
        try {
            state.tokens = maxTokens;
            state.lastTimeMs = nowMs;
            state.rate = maxTokens;
            state.intervalMs = windowMs;
            if (idleTtlMs > 0) {
                putExpireMillis(key, idleTtlMs);
            }
            return 1L;
        } finally {
            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
        }
    }

    private static RLock createLockProxy(String name) {
        ReentrantLock jvmLock = LOCK_STORE.computeIfAbsent(name, k -> new ReentrantLock());
        return (RLock) Proxy.newProxyInstance(
                RLock.class.getClassLoader(),
                new Class<?>[]{RLock.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if (name.contains("timeout") || name.contains("fallback")) {
                        if (mName.startsWith("tryLock")) return false;
                    }
                    if ("tryLock".equals(mName)) {
                        if (args == null || args.length == 0) {
                            return jvmLock.tryLock();
                        }
                        if (args.length == 2 && args[0] instanceof Long waitTime && args[1] instanceof TimeUnit unit) {
                            return jvmLock.tryLock(waitTime, unit);
                        }
                        if (args.length == 3 && args[0] instanceof Long waitTime && args[2] instanceof TimeUnit unit) {
                            return jvmLock.tryLock(waitTime, unit);
                        }
                        return jvmLock.tryLock();
                    }
                    if ("lock".equals(mName)) {
                        jvmLock.lock();
                        return null;
                    }
                    if ("unlock".equals(mName)) {
                        if (jvmLock.isHeldByCurrentThread()) {
                            jvmLock.unlock();
                        }
                        return null;
                    }
                    if ("forceUnlock".equals(mName)) {
                        if (jvmLock.isHeldByCurrentThread()) {
                            while (jvmLock.isHeldByCurrentThread()) {
                                jvmLock.unlock();
                            }
                            return true;
                        }
                        return false;
                    }
                    if ("isHeldByCurrentThread".equals(mName)) {
                        return jvmLock.isHeldByCurrentThread();
                    }
                    if ("isLocked".equals(mName)) {
                        return jvmLock.isLocked();
                    }
                    if ("remainTimeToLive".equals(mName)) {
                        return jvmLock.isLocked() ? 30_000L : -2L;
                    }
                    if ("getName".equals(mName)) {
                        return name;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    private static RFencedLock createFencedLockProxy(String name) {
        ReentrantLock jvmLock = LOCK_STORE.computeIfAbsent(name, k -> new ReentrantLock());
        AtomicLong tokenGen = FENCING_TOKEN_STORE.computeIfAbsent(name, k -> new AtomicLong(0L));
        return (RFencedLock) Proxy.newProxyInstance(
                RFencedLock.class.getClassLoader(),
                new Class<?>[]{RFencedLock.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if (name.contains("timeout") || name.contains("fallback")) {
                        if ("tryLock".equals(mName)) return false;
                        if ("tryLockAndGetToken".equals(mName)) return null;
                    }
                    if ("tryLockAndGetToken".equals(mName)) {
                        boolean locked;
                        if (args == null || args.length == 0) {
                            locked = jvmLock.tryLock();
                        } else if (args.length == 2 && args[0] instanceof Long wait && args[1] instanceof TimeUnit unit) {
                            locked = jvmLock.tryLock(wait, unit);
                        } else if (args.length == 3 && args[0] instanceof Long wait && args[2] instanceof TimeUnit unit) {
                            locked = jvmLock.tryLock(wait, unit);
                        } else {
                            locked = jvmLock.tryLock();
                        }
                        return locked ? tokenGen.incrementAndGet() : null;
                    }
                    if ("lockAndGetToken".equals(mName)) {
                        jvmLock.lock();
                        return tokenGen.incrementAndGet();
                    }
                    if ("getToken".equals(mName)) {
                        return tokenGen.get();
                    }
                    if ("tryLock".equals(mName)) {
                        if (args == null || args.length == 0) return jvmLock.tryLock();
                        if (args.length == 2 && args[0] instanceof Long wait && args[1] instanceof TimeUnit unit) {
                            return jvmLock.tryLock(wait, unit);
                        }
                        if (args.length == 3 && args[0] instanceof Long wait && args[2] instanceof TimeUnit unit) {
                            return jvmLock.tryLock(wait, unit);
                        }
                        return jvmLock.tryLock();
                    }
                    if ("lock".equals(mName)) {
                        jvmLock.lock();
                        return null;
                    }
                    if ("unlock".equals(mName)) {
                        if (jvmLock.isHeldByCurrentThread()) {
                            jvmLock.unlock();
                        }
                        return null;
                    }
                    if ("isHeldByCurrentThread".equals(mName)) return jvmLock.isHeldByCurrentThread();
                    if ("isLocked".equals(mName)) return jvmLock.isLocked();
                    if ("remainTimeToLive".equals(mName)) return jvmLock.isLocked() ? 30_000L : -2L;
                    if ("getName".equals(mName)) return name;
                    return defaultValue(method.getReturnType());
                }
        );
    }

    private static RReadWriteLock createReadWriteLockProxy(String name) {
        ReentrantReadWriteLock rwLock = RW_LOCK_STORE.computeIfAbsent(name, k -> new ReentrantReadWriteLock());
        RLock readLock = (RLock) Proxy.newProxyInstance(
                RLock.class.getClassLoader(),
                new Class<?>[]{RLock.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("tryLock".equals(mName)) {
                        if (args == null || args.length == 0) return rwLock.readLock().tryLock();
                        if (args.length >= 2 && args[0] instanceof Long t && args[args.length - 1] instanceof TimeUnit u) {
                            return rwLock.readLock().tryLock(t, u);
                        }
                        return rwLock.readLock().tryLock();
                    }
                    if ("lock".equals(mName)) {
                        rwLock.readLock().lock();
                        return null;
                    }
                    if ("unlock".equals(mName)) {
                        rwLock.readLock().unlock();
                        return null;
                    }
                    if ("isHeldByCurrentThread".equals(mName)) {
                        return true;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
        RLock writeLock = (RLock) Proxy.newProxyInstance(
                RLock.class.getClassLoader(),
                new Class<?>[]{RLock.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("tryLock".equals(mName)) {
                        if (args == null || args.length == 0) return rwLock.writeLock().tryLock();
                        if (args.length >= 2 && args[0] instanceof Long t && args[args.length - 1] instanceof TimeUnit u) {
                            return rwLock.writeLock().tryLock(t, u);
                        }
                        return rwLock.writeLock().tryLock();
                    }
                    if ("lock".equals(mName)) {
                        rwLock.writeLock().lock();
                        return null;
                    }
                    if ("unlock".equals(mName)) {
                        if (rwLock.writeLock().isHeldByCurrentThread()) {
                            rwLock.writeLock().unlock();
                        }
                        return null;
                    }
                    if ("isHeldByCurrentThread".equals(mName)) {
                        return rwLock.writeLock().isHeldByCurrentThread();
                    }
                    return defaultValue(method.getReturnType());
                }
        );
        return (RReadWriteLock) Proxy.newProxyInstance(
                RReadWriteLock.class.getClassLoader(),
                new Class<?>[]{RReadWriteLock.class},
                (proxy, method, args) -> {
                    if ("readLock".equals(method.getName())) return readLock;
                    if ("writeLock".equals(method.getName())) return writeLock;
                    return defaultValue(method.getReturnType());
                }
        );
    }

    private static RLock createMultiLockProxy(RLock[] locks) {
        return (RLock) Proxy.newProxyInstance(
                RLock.class.getClassLoader(),
                new Class<?>[]{RLock.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("tryLock".equals(mName)) return true;
                    if ("isHeldByCurrentThread".equals(mName)) return true;
                    if ("unlock".equals(mName)) return null;
                    return defaultValue(method.getReturnType());
                }
        );
    }

    private static RSemaphore createSemaphoreProxy(String name) {
        AtomicInteger permits = SEMAPHORE_STORE.computeIfAbsent(name, k -> new AtomicInteger(10));
        return (RSemaphore) Proxy.newProxyInstance(
                RSemaphore.class.getClassLoader(),
                new Class<?>[]{RSemaphore.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    boolean shouldFail = name.contains("timeout") || name.contains("busy");
                    if ("tryAcquire".equals(mName)) {
                        if (shouldFail) return false;
                        int p = (args != null && args.length > 0 && args[0] instanceof Integer i) ? i : 1;
                        return permits.getAndUpdate(cur -> cur >= p ? cur - p : cur) >= p;
                    }
                    if ("release".equals(mName)) {
                        int p = (args != null && args.length > 0 && args[0] instanceof Integer i) ? i : 1;
                        permits.addAndGet(p);
                        return null;
                    }
                    if ("addPermits".equals(mName)) {
                        int p = (args != null && args.length > 0 && args[0] instanceof Integer i) ? i : 0;
                        permits.addAndGet(p);
                        return null;
                    }
                    if ("trySetPermits".equals(mName)) {
                        int p = (Integer) args[0];
                        permits.set(p);
                        return true;
                    }
                    if ("availablePermits".equals(mName)) {
                        return permits.get();
                    }
                    if ("isExists".equals(mName)) {
                        return SEMAPHORE_STORE.containsKey(name);
                    }
                    if ("delete".equals(mName)) {
                        SEMAPHORE_STORE.remove(name);
                        return true;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    @SuppressWarnings("unchecked")
    private static RPermitExpirableSemaphore createPermitExpirableSemaphoreProxy(String name) {
        ExpirableSemaphoreState state = EXPIRABLE_SEMAPHORE_STORE.computeIfAbsent(name, k -> new ExpirableSemaphoreState());
        return (RPermitExpirableSemaphore) Proxy.newProxyInstance(
                RPermitExpirableSemaphore.class.getClassLoader(),
                new Class<?>[]{RPermitExpirableSemaphore.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    boolean shouldFail = name.contains("timeout") || name.contains("busy");
                    if ("trySetPermits".equals(mName)) {
                        int p = (Integer) args[0];
                        state.lock.lock();
                        try {
                            if (!state.initialized) {
                                state.totalPermits = p;
                                state.initialized = true;
                                return true;
                            }
                            return false;
                        } finally {
                            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
                        }
                    }
                    if ("setPermits".equals(mName)) {
                        int p = (Integer) args[0];
                        state.lock.lock();
                        try {
                            state.totalPermits = p;
                            state.initialized = true;
                            return method.getReturnType() == boolean.class ? true : null;
                        } finally {
                            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
                        }
                    }
                    if ("addPermits".equals(mName)) {
                        int delta = (Integer) args[0];
                        state.lock.lock();
                        try {
                            state.totalPermits = Math.max(0, state.totalPermits + delta);
                            state.initialized = true;
                            return null;
                        } finally {
                            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
                        }
                    }
                    if ("tryAcquire".equals(mName)) {
                        if (shouldFail) {
                            return method.getReturnType() == List.class ? Collections.emptyList() : null;
                        }
                        boolean batch = method.getReturnType() == List.class
                                || (args != null && args.length == 4 && args[0] instanceof Integer);
                        int count = batch ? (Integer) args[0] : 1;
                        state.lock.lock();
                        try {
                            if (!state.initialized) {
                                return batch ? Collections.emptyList() : null;
                            }
                            int available = state.totalPermits - state.activePermits.size();
                            if (available < count) {
                                return batch ? Collections.emptyList() : null;
                            }
                            if (batch) {
                                List<String> ids = new ArrayList<>(count);
                                for (int i = 0; i < count; i++) {
                                    String id = "permit-" + PERMIT_SEQ.incrementAndGet();
                                    state.activePermits.add(id);
                                    ids.add(id);
                                }
                                return ids;
                            } else {
                                String id = "permit-" + PERMIT_SEQ.incrementAndGet();
                                state.activePermits.add(id);
                                return id;
                            }
                        } finally {
                            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
                        }
                    }
                    if ("tryRelease".equals(mName)) {
                        state.lock.lock();
                        try {
                            if (args != null && args.length == 1 && args[0] instanceof String id) {
                                return state.activePermits.remove(id);
                            }
                            if (args != null && args.length == 1 && args[0] instanceof Collection<?> ids) {
                                int released = 0;
                                for (Object id : ids) {
                                    if (state.activePermits.remove(String.valueOf(id))) {
                                        released++;
                                    }
                                }
                                return released;
                            }
                            return method.getReturnType() == int.class ? 0 : false;
                        } finally {
                            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
                        }
                    }
                    if ("release".equals(mName)) {
                        state.lock.lock();
                        try {
                            if (args != null && args.length == 1 && args[0] instanceof String id) {
                                state.activePermits.remove(id);
                            }
                            return null;
                        } finally {
                            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
                        }
                    }
                    if ("availablePermits".equals(mName)) {
                        state.lock.lock();
                        try {
                            return Math.max(0, state.totalPermits - state.activePermits.size());
                        } finally {
                            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
                        }
                    }
                    if ("acquiredPermits".equals(mName)) {
                        state.lock.lock();
                        try {
                            return state.activePermits.size();
                        } finally {
                            if (state.lock.isHeldByCurrentThread()) { state.lock.unlock(); }
                        }
                    }
                    if ("isExists".equals(mName)) {
                        return state.initialized;
                    }
                    if ("delete".equals(mName)) {
                        EXPIRABLE_SEMAPHORE_STORE.remove(name);
                        return true;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    private static RRateLimiter createRateLimiterProxy(String name) {
        AtomicLong rateLimiter = RATE_LIMITER_STORE.computeIfAbsent(name, k -> new AtomicLong(100));
        return (RRateLimiter) Proxy.newProxyInstance(
                RRateLimiter.class.getClassLoader(),
                new Class<?>[]{RRateLimiter.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("tryAcquire".equals(mName)) {
                        long p = (args != null && args.length > 0 && args[0] instanceof Long l) ? l : 1L;
                        return rateLimiter.getAndUpdate(cur -> cur >= p ? cur - p : cur) >= p;
                    }
                    if ("trySetRate".equals(mName)) {
                        if (args != null && args.length >= 2 && args[1] instanceof Long r) {
                            rateLimiter.set(r);
                        }
                        return true;
                    }
                    if ("availablePermits".equals(mName)) {
                        return rateLimiter.get();
                    }
                    if ("expire".equals(mName) && args != null && args.length > 0) {
                        long ttlMillis = args[0] instanceof Duration d ? d.toMillis()
                                : (args.length >= 2 && args[0] instanceof Long v && args[1] instanceof TimeUnit u ? u.toMillis(v) : -1L);
                        if (ttlMillis > 0) {
                            RATE_LIMITER_EXPIRE_AT.put(name, System.currentTimeMillis() + ttlMillis);
                            return true;
                        }
                        return false;
                    }
                    if ("expireAsync".equals(mName) && args != null && args.length > 0) {
                        long ttlMillis = args[0] instanceof Duration d ? d.toMillis()
                                : (args.length >= 2 && args[0] instanceof Long v && args[1] instanceof TimeUnit u ? u.toMillis(v) : -1L);
                        boolean updated = false;
                        if (ttlMillis > 0) {
                            RATE_LIMITER_EXPIRE_AT.put(name, System.currentTimeMillis() + ttlMillis);
                            updated = true;
                        }
                        return completedRFuture(updated);
                    }
                    if ("remainTimeToLive".equals(mName)) {
                        Long expireAt = RATE_LIMITER_EXPIRE_AT.get(name);
                        if (expireAt == null) {
                            return remainTtlMillis(name);
                        }
                        long remaining = expireAt - System.currentTimeMillis();
                        return remaining > 0 ? remaining : -2L;
                    }
                    if ("delete".equals(mName)) {
                        RATE_LIMITER_STORE.remove(name);
                        RATE_LIMITER_EXPIRE_AT.remove(name);
                        return true;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    @SuppressWarnings("unchecked")
    private static <V> RFuture<V> completedRFuture(V value) {
        CompletableFuture<V> future = CompletableFuture.completedFuture(value);
        return (RFuture<V>) Proxy.newProxyInstance(
                RFuture.class.getClassLoader(),
                new Class<?>[]{RFuture.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("isSuccess".equals(mName)) return !future.isCompletedExceptionally();
                    if ("cause".equals(mName)) return null;
                    if ("getNow".equals(mName)) return future.getNow(null);
                    if ("onComplete".equals(mName) && args != null && args.length == 1
                            && args[0] instanceof java.util.function.BiConsumer consumer) {
                        future.whenComplete(consumer);
                        return null;
                    }
                    if ("sync".equals(mName) || "syncUninterruptibly".equals(mName)
                            || "await".equals(mName) || "awaitUninterruptibly".equals(mName)) {
                        return method.getReturnType() == boolean.class ? true : proxy;
                    }
                    return method.invoke(future, args);
                }
        );
    }

    @SuppressWarnings("unchecked")
    private static RBucket<Object> createBucketProxy(String name) {
        return (RBucket<Object>) Proxy.newProxyInstance(
                RBucket.class.getClassLoader(),
                new Class<?>[]{RBucket.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("set".equals(mName) && args != null && args.length >= 1) {
                        VALUE_STORE.put(name, args[0]);
                        if (args.length >= 2 && args[1] instanceof Duration d) {
                            putExpireMillis(name, d.toMillis());
                        } else if (args.length >= 3 && args[1] instanceof Long v && args[2] instanceof TimeUnit u) {
                            putExpireMillis(name, u.toMillis(v));
                        }
                        return null;
                    }
                    if ("setIfAbsent".equals(mName) && args != null && args.length >= 1) {
                        purgeIfExpired(name);
                        boolean absent = VALUE_STORE.putIfAbsent(name, args[0]) == null;
                        if (absent) {
                            if (args.length >= 2 && args[1] instanceof Duration d) {
                                putExpireMillis(name, d.toMillis());
                            } else if (args.length >= 3 && args[1] instanceof Long v && args[2] instanceof TimeUnit u) {
                                putExpireMillis(name, u.toMillis(v));
                            }
                        }
                        return absent;
                    }
                    if ("get".equals(mName)) {
                        purgeIfExpired(name);
                        return VALUE_STORE.get(name);
                    }
                    if ("isExists".equals(mName)) {
                        purgeIfExpired(name);
                        return VALUE_STORE.containsKey(name) || TOKEN_BUCKET_STORE.containsKey(name);
                    }
                    if ("remainTimeToLive".equals(mName)) {
                        return remainTtlMillis(name);
                    }
                    if ("expire".equals(mName) && args != null && args.length >= 1) {
                        long ms = args[0] instanceof Duration d ? d.toMillis()
                                : (args.length >= 2 && args[0] instanceof Long v && args[1] instanceof TimeUnit u ? u.toMillis(v) : -1L);
                        putExpireMillis(name, ms);
                        return ms > 0;
                    }
                    if ("delete".equals(mName)) {
                        return deleteKeyAllStores(name);
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    @SuppressWarnings("unchecked")
    private static RMap<Object, Object> createMapProxy(String name) {
        return (RMap<Object, Object>) Proxy.newProxyInstance(
                RMap.class.getClassLoader(),
                new Class<?>[]{RMap.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("remainTimeToLive".equals(mName)) {
                        return remainTtlMillis(name);
                    }
                    if ("isExists".equals(mName)) {
                        purgeIfExpired(name);
                        return HASH_STORE.containsKey(name) || TOKEN_BUCKET_STORE.containsKey(name);
                    }
                    if ("delete".equals(mName)) {
                        return deleteKeyAllStores(name);
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    @SuppressWarnings("unchecked")
    private static RBloomFilter<Object> createBloomFilterProxy(String name) {
        return (RBloomFilter<Object>) Proxy.newProxyInstance(
                RBloomFilter.class.getClassLoader(),
                new Class<?>[]{RBloomFilter.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("add".equals(mName) && args != null && args.length == 1) {
                        BloomState state = BLOOM_STORE.computeIfAbsent(name, k -> new BloomState());
                        state.initialized = true;
                        if (args[0] instanceof Collection<?> col) {
                            long added = 0L;
                            for (Object item : col) {
                                if (state.elements.add(item)) {
                                    added++;
                                }
                            }
                            return added;
                        }
                        return state.elements.add(args[0]);
                    }
                    if ("contains".equals(mName)) {
                        BloomState state = BLOOM_STORE.get(name);
                        return state != null && state.elements.contains(args[0]);
                    }
                    if ("count".equals(mName)) {
                        BloomState state = BLOOM_STORE.get(name);
                        return state != null ? (long) state.elements.size() : 0L;
                    }
                    if ("tryInit".equals(mName)) {
                        BloomState state = BLOOM_STORE.computeIfAbsent(name, k -> new BloomState());
                        if (!state.initialized) {
                            if (args != null && args.length >= 2) {
                                state.expectedInsertions = ((Number) args[0]).longValue();
                                state.falseProbability = ((Number) args[1]).doubleValue();
                            }
                            state.initialized = true;
                            return true;
                        }
                        return false;
                    }
                    if ("getExpectedInsertions".equals(mName)) {
                        BloomState state = BLOOM_STORE.get(name);
                        return state != null ? state.expectedInsertions : 50_000L;
                    }
                    if ("getFalseProbability".equals(mName)) {
                        BloomState state = BLOOM_STORE.get(name);
                        return state != null ? state.falseProbability : 0.01;
                    }
                    if ("isExists".equals(mName)) {
                        purgeIfExpired(name);
                        BloomState state = BLOOM_STORE.get(name);
                        return state != null && state.initialized;
                    }
                    if ("expire".equals(mName) && args != null && args.length >= 1) {
                        long ms = args[0] instanceof Duration d ? d.toMillis()
                                : (args.length >= 2 && args[0] instanceof Long v && args[1] instanceof TimeUnit u ? u.toMillis(v) : -1L);
                        putExpireMillis(name, ms);
                        return ms > 0;
                    }
                    if ("rename".equals(mName) && args != null && args.length == 1 && args[0] instanceof String newName) {
                        BloomState state = BLOOM_STORE.remove(name);
                        if (state != null) {
                            BLOOM_STORE.put(newName, state);
                        }
                        Long exp = EXPIRE_AT_STORE.remove(name);
                        if (exp != null) {
                            EXPIRE_AT_STORE.put(newName, exp);
                        }
                        return null;
                    }
                    if ("delete".equals(mName)) {
                        EXPIRE_AT_STORE.remove(name);
                        return BLOOM_STORE.remove(name) != null;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    @SuppressWarnings("unchecked")
    private static RBlockingQueue<Object> createBlockingQueueProxy(String name) {
        LinkedBlockingQueue<Object> queue = QUEUE_STORE.computeIfAbsent(name, k -> new LinkedBlockingQueue<>());
        return (RBlockingQueue<Object>) Proxy.newProxyInstance(
                RBlockingQueue.class.getClassLoader(),
                new Class<?>[]{RBlockingQueue.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("getName".equals(mName)) return name;
                    if ("clear".equals(mName)) {
                        queue.clear();
                        return null;
                    }
                    if ("delete".equals(mName)) {
                        queue.clear();
                        return true;
                    }
                    if ("poll".equals(mName)) {
                        if (args != null && args.length >= 2 && args[0] instanceof Long timeout && args[1] instanceof TimeUnit unit) {
                            return queue.poll(timeout, unit);
                        }
                        return queue.poll();
                    }
                    if ("take".equals(mName)) return queue.take();
                    if ("peek".equals(mName)) return queue.peek();
                    if ("size".equals(mName)) return queue.size();
                    if ("offer".equals(mName)) return queue.offer(args[0]);
                    if ("remove".equals(mName) && args != null && args.length == 1) return queue.remove(args[0]);
                    if ("iterator".equals(mName)) return queue.iterator();
                    if ("toArray".equals(mName)) return queue.toArray();
                    if ("readAll".equals(mName)) return new ArrayList<>(queue);
                    return defaultValue(method.getReturnType());
                }
        );
    }

    @SuppressWarnings("unchecked")
    private static RList<Object> createListProxy(String name) {
        LinkedBlockingQueue<Object> queue = QUEUE_STORE.computeIfAbsent(name, k -> new LinkedBlockingQueue<>());
        return (RList<Object>) Proxy.newProxyInstance(
                RList.class.getClassLoader(),
                new Class<?>[]{RList.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("range".equals(mName) && args != null && args.length == 2) {
                        List<Object> snapshot = new ArrayList<>(queue);
                        int size = snapshot.size();
                        if (size == 0) return Collections.emptyList();
                        int from = ((Number) args[0]).intValue();
                        int to = ((Number) args[1]).intValue();
                        if (from < 0) from = Math.max(0, size + from);
                        if (to < 0) to = size + to;
                        if (from >= size || to < from) return Collections.emptyList();
                        int endExclusive = Math.min(size, to + 1);
                        return new ArrayList<>(snapshot.subList(from, endExclusive));
                    }
                    if ("trim".equals(mName) && args != null && args.length == 2) {
                        List<Object> snapshot = new ArrayList<>();
                        queue.drainTo(snapshot);
                        int size = snapshot.size();
                        int from = ((Number) args[0]).intValue();
                        int to = ((Number) args[1]).intValue();
                        if (from < 0) from = Math.max(0, size + from);
                        if (to < 0) to = size + to;
                        if (from < size && to >= from) {
                            int endExclusive = Math.min(size, to + 1);
                            queue.addAll(snapshot.subList(from, endExclusive));
                        }
                        return null;
                    }
                    if ("size".equals(mName)) return queue.size();
                    if ("clear".equals(mName)) {
                        queue.clear();
                        return null;
                    }
                    if ("delete".equals(mName)) {
                        queue.clear();
                        return true;
                    }
                    if ("readAll".equals(mName)) return new ArrayList<>(queue);
                    return defaultValue(method.getReturnType());
                }
        );
    }

    @SuppressWarnings("unchecked")
    private static RDelayedQueue<Object> createDelayedQueueProxy(RBlockingQueue<?> destQueue) {
        String destName = destQueue != null ? destQueue.getName() : "default";
        LinkedBlockingQueue<Object> queue = QUEUE_STORE.computeIfAbsent(destName, k -> new LinkedBlockingQueue<>());
        return (RDelayedQueue<Object>) Proxy.newProxyInstance(
                RDelayedQueue.class.getClassLoader(),
                new Class<?>[]{RDelayedQueue.class},
                (proxy, method, args) -> {
                    String mName = method.getName();
                    if ("offer".equals(mName)) {
                        queue.offer(args[0]);
                        return null;
                    }
                    if ("remove".equals(mName) && args != null && args.length == 1) {
                        return queue.remove(args[0]);
                    }
                    if ("size".equals(mName)) {
                        return queue.size();
                    }
                    if ("destroy".equals(mName)) {
                        return null;
                    }
                    return defaultValue(method.getReturnType());
                }
        );
    }

    // ==================== 4. PubSub 容器与 InMemoryRedisTemplate ====================

    @Bean
    @Primary
    public RedisMessageListenerContainer redisMessageListenerContainer(RedisConnectionFactory connectionFactory) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer() {
            private volatile boolean running = true;

            @Override
            public void addMessageListener(MessageListener listener, Collection<? extends Topic> topics) {
                LISTENER_STORE.put(listener, topics);
            }

            @Override
            public void addMessageListener(MessageListener listener, Topic topic) {
                LISTENER_STORE.put(listener, List.of(topic));
            }

            @Override
            public void removeMessageListener(MessageListener listener) {
                LISTENER_STORE.remove(listener);
            }

            @Override
            public void removeMessageListener(MessageListener listener, Collection<? extends Topic> topics) {
                LISTENER_STORE.remove(listener);
            }

            @Override
            public void removeMessageListener(MessageListener listener, Topic topic) {
                LISTENER_STORE.remove(listener);
            }

            @Override
            public void start() {
                this.running = true;
            }

            @Override
            public void stop() {
                this.running = false;
            }

            @Override
            public void stop(Runnable callback) {
                stop();
                if (callback != null) {
                    callback.run();
                }
            }

            @Override
            public boolean isRunning() {
                return this.running;
            }
        };
        container.setConnectionFactory(connectionFactory);
        return container;
    }

    @Bean(name = "redisTemplate")
    @Primary
    public RedisTemplate<String, Object> redisTemplate(RedisConnectionFactory connectionFactory) {
        return new InMemoryRedisTemplate(connectionFactory);
    }

    public static class InMemoryRedisTemplate extends RedisTemplate<String, Object> {

        private final RedisConnectionFactory factory;
        private final ValueOperations<String, Object> valueOps;
        private final HashOperations<String, Object, Object> hashOps;
        private final ZSetOperations<String, Object> zsetOps;
        private final StreamOperations<String, Object, Object> streamOps;

        public InMemoryRedisTemplate(RedisConnectionFactory factory) {
            this.factory = factory;
            setConnectionFactory(factory);
            this.valueOps = createValueOperations();
            this.hashOps = createHashOperations();
            this.zsetOps = createZSetOperations();
            this.streamOps = createStreamOperations();
        }

        @Override
        public ValueOperations<String, Object> opsForValue() {
            return this.valueOps;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <HK, HV> HashOperations<String, HK, HV> opsForHash() {
            return (HashOperations<String, HK, HV>) this.hashOps;
        }

        @Override
        public ZSetOperations<String, Object> opsForZSet() {
            return this.zsetOps;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <HK, HV> StreamOperations<String, HK, HV> opsForStream() {
            return (StreamOperations<String, HK, HV>) this.streamOps;
        }

        @Override
        @SuppressWarnings("unchecked")
        public RedisSerializer<String> getStringSerializer() {
            return (RedisSerializer<String>) (RedisSerializer<?>) RedisSerializer.string();
        }

        @Override
        public Boolean delete(String key) {
            return deleteKeyAllStores(key);
        }

        @Override
        public Long delete(Collection<String> keys) {
            long count = 0;
            if (keys != null) {
                for (String k : keys) {
                    if (delete(k)) count++;
                }
            }
            return count;
        }

        @Override
        public Boolean unlink(String key) {
            return delete(key);
        }

        @Override
        public Long unlink(Collection<String> keys) {
            return delete(keys);
        }

        @Override
        public Boolean expire(String key, long timeout, TimeUnit unit) {
            if (!Boolean.TRUE.equals(hasKey(key))) {
                return false;
            }
            putExpireMillis(key, unit.toMillis(timeout));
            return true;
        }

        @Override
        public Boolean expire(String key, Duration timeout) {
            return expire(key, timeout.toMillis(), TimeUnit.MILLISECONDS);
        }

        @Override
        public Long getExpire(String key) {
            long ms = remainTtlMillis(key);
            return ms >= 0 ? TimeUnit.MILLISECONDS.toSeconds(ms) : ms;
        }

        @Override
        public Long getExpire(String key, TimeUnit timeUnit) {
            long ms = remainTtlMillis(key);
            return ms >= 0 ? timeUnit.convert(ms, TimeUnit.MILLISECONDS) : ms;
        }

        @Override
        public Set<String> keys(String pattern) {
            Set<String> matched = new HashSet<>();
            for (String k : collectAllLiveKeys()) {
                if (matchesPattern(k, pattern)) {
                    matched.add(k);
                }
            }
            return matched;
        }

        @Override
        public Boolean hasKey(String key) {
            purgeIfExpired(key);
            return VALUE_STORE.containsKey(key)
                    || HASH_STORE.containsKey(key)
                    || ZSET_STORE.containsKey(key)
                    || TOKEN_BUCKET_STORE.containsKey(key);
        }

        @Override
        public Cursor<String> scan(ScanOptions options) {
            List<String> matched = new ArrayList<>();
            String pattern = options != null ? options.getPattern() : null;
            for (String k : collectAllLiveKeys()) {
                if (pattern == null || matchesPattern(k, pattern)) {
                    matched.add(k);
                }
            }
            Iterator<String> it = matched.iterator();
            return (Cursor<String>) Proxy.newProxyInstance(
                    Cursor.class.getClassLoader(),
                    new Class<?>[]{Cursor.class},
                    (proxy, method, args) -> {
                        if ("hasNext".equals(method.getName())) return it.hasNext();
                        if ("next".equals(method.getName())) return it.next();
                        return defaultValue(method.getReturnType());
                    }
            );
        }

        @Override
        public <T> T execute(RedisCallback<T> action) {
            try {
                RedisConnection conn = factory.getConnection();
                return action.doInRedis(conn);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            String lua = script != null ? script.getScriptAsString() : "";
            String key = (keys != null && !keys.isEmpty()) ? keys.get(0) : "";

            // 1. 优惠券原子核销 Lua (scripts/coupon_deduct.lua)
            if (lua.contains("coupon") || key.contains("coupon")) {
                long deduct = args != null && args.length > 0 ? Long.parseLong(String.valueOf(args[0])) : 1L;
                purgeIfExpired(key);
                Object stockObj = VALUE_STORE.getOrDefault(key, 100L);
                long current = parseLongSafe(stockObj, 100L);
                if (current >= deduct) {
                    long remaining = current - deduct;
                    VALUE_STORE.put(key, String.valueOf(remaining));
                    return (T) Long.valueOf(remaining);
                }
                return (T) Long.valueOf(-1L);
            }

            // 2. RedisAtomicUtil.CAS_SCRIPT (严格十进制字符串比较)
            if (lua.contains("hasExpect") && lua.contains("expectVal")) {
                purgeIfExpired(key);
                long hasExpect = Long.parseLong(String.valueOf(args[0]));
                String expectVal = String.valueOf(args[1]);
                String updateVal = String.valueOf(args[2]);
                long expireMs = args.length > 3 ? Long.parseLong(String.valueOf(args[3])) : 0L;
                Object curObj = VALUE_STORE.get(key);
                boolean matched = false;
                if (curObj == null) {
                    if (hasExpect == 0L) matched = true;
                } else {
                    String normalized = unquote(String.valueOf(curObj));
                    if (hasExpect == 1L && normalized.equals(expectVal)) matched = true;
                }
                if (matched) {
                    VALUE_STORE.put(key, updateVal);
                    if (expireMs > 0) {
                        putExpireMillis(key, expireMs);
                    }
                    return (T) Long.valueOf(1L);
                }
                return (T) Long.valueOf(0L);
            }

            // 3. RedisAtomicUtil.GET_AND_SET_LONG_SCRIPT
            if (lua.contains("'GETSET', KEYS[1], ARGV[1]")) {
                purgeIfExpired(key);
                String newVal = String.valueOf(args[0]);
                Object oldVal = VALUE_STORE.put(key, newVal);
                return oldVal == null ? null : (T) String.valueOf(oldVal);
            }

            // 4. RedisAtomicUtil.SET_LONG_SCRIPT
            if (lua.contains("'SET', KEYS[1], ARGV[1]") && !lua.contains("INCR")) {
                String newVal = String.valueOf(args[0]);
                long ttlMs = args.length > 1 ? Long.parseLong(String.valueOf(args[1])) : 0L;
                VALUE_STORE.put(key, newVal);
                if (ttlMs > 0) {
                    putExpireMillis(key, ttlMs);
                } else {
                    EXPIRE_AT_STORE.remove(key);
                }
                return (T) Long.valueOf(1L);
            }

            // 5. RedisAtomicUtil.INCR_EXPIRE_SCRIPT
            if (lua.contains("'INCRBY', KEYS[1], ARGV[1]")) {
                purgeIfExpired(key);
                boolean existed = VALUE_STORE.containsKey(key);
                long delta = Long.parseLong(String.valueOf(args[0]));
                long ttlMs = args.length > 1 ? Long.parseLong(String.valueOf(args[1])) : 0L;
                long next = parseLongSafe(VALUE_STORE.get(key), 0L) + delta;
                VALUE_STORE.put(key, String.valueOf(next));
                if (ttlMs > 0 && (!existed || !EXPIRE_AT_STORE.containsKey(key))) {
                    putExpireMillis(key, ttlMs);
                }
                return (T) Long.valueOf(next);
            }

            // 6. RedisAtomicUtil.DAILY_SEQ_SCRIPT
            if (lua.contains("'INCR', KEYS[1]") && lua.contains("'TTL', KEYS[1]")) {
                purgeIfExpired(key);
                long next = parseLongSafe(VALUE_STORE.get(key), 0L) + 1L;
                VALUE_STORE.put(key, String.valueOf(next));
                long ttlSec = args.length > 0 ? Long.parseLong(String.valueOf(args[0])) : 0L;
                if (ttlSec > 0 && (next == 1L || !EXPIRE_AT_STORE.containsKey(key))) {
                    putExpireMillis(key, ttlSec * 1000L);
                }
                return (T) Long.valueOf(next);
            }

            // 7. RedisAtomicUtil.SLIDING_WINDOW_SCRIPT
            if (lua.contains("ZREMRANGEBYSCORE") && lua.contains("ZCARD")) {
                long nowMs = System.currentTimeMillis();
                long windowMs = Math.max(1L, Long.parseLong(String.valueOf(args[0])));
                long maxReq = Long.parseLong(String.valueOf(args[1]));
                long expireMs = Math.max(windowMs + 1000L, Long.parseLong(String.valueOf(args[2])));
                String nonce = args.length > 3 ? String.valueOf(args[3]) : UUID.randomUUID().toString();
                double windowStart = nowMs - windowMs;

                ConcurrentSkipListMap<Double, Set<Object>> zset = ZSET_STORE.computeIfAbsent(key, k -> new ConcurrentSkipListMap<>());
                zset.headMap(windowStart, true).clear();
                long count = zset.values().stream().mapToLong(Set::size).sum();
                if (count < maxReq) {
                    zset.computeIfAbsent((double) nowMs, s -> ConcurrentHashMap.newKeySet()).add(nowMs + ":" + nonce);
                    putExpireMillis(key, expireMs);
                    return (T) List.of(1L, count + 1L);
                }
                return (T) List.of(0L, count);
            }

            // 8. RedisAtomicUtil.SLIDING_WINDOW_COUNT_SCRIPT
            if (lua.contains("'ZCOUNT', KEYS[1]")) {
                long nowMs = System.currentTimeMillis();
                long windowMs = Math.max(1L, Long.parseLong(String.valueOf(args[0])));
                double windowStart = nowMs - windowMs;
                ConcurrentSkipListMap<Double, Set<Object>> zset = ZSET_STORE.get(key);
                if (zset == null) {
                    return (T) Long.valueOf(0L);
                }
                long count = zset.tailMap(windowStart, false).values().stream().mapToLong(Set::size).sum();
                return (T) Long.valueOf(count);
            }

            // 9. 通用内联测试脚本 (例如 return ARGV[1] / return 1)
            if (lua.contains("return ARGV[1]") && args != null && args.length > 0) {
                Class<T> resultType = script.getResultType();
                if (resultType == String.class) {
                    return (T) String.valueOf(args[0]);
                }
                if (resultType == Long.class) {
                    return (T) Long.valueOf(String.valueOf(args[0]));
                }
            }
            if (script != null && script.getResultType() == String.class) {
                return (T) "OK";
            }
            return (T) Long.valueOf(1L);
        }

        @Override
        public <T> T execute(RedisScript<T> script, RedisSerializer<?> argsSerializer, RedisSerializer<T> resultSerializer, List<String> keys, Object... args) {
            return execute(script, keys, args);
        }

        @Override
        public List<Object> executePipelined(SessionCallback<?> session) {
            session.execute(this);
            return Collections.emptyList();
        }

        @Override
        public Long convertAndSend(String channel, Object message) {
            try {
                byte[] bodyBytes;
                if (message instanceof String s) {
                    bodyBytes = s.getBytes(StandardCharsets.UTF_8);
                } else if (message instanceof byte[] b) {
                    bodyBytes = b;
                } else {
                    bodyBytes = RedisSerializerFactory.sharedSafeObjectMapper().writeValueAsBytes(message);
                }
                byte[] chBytes = channel.getBytes(StandardCharsets.UTF_8);
                DefaultMessage redisMsg = new DefaultMessage(chBytes, bodyBytes);

                LISTENER_STORE.forEach((listener, topics) -> {
                    for (Topic topic : topics) {
                        if (topic instanceof ChannelTopic ct && ct.getTopic().equals(channel)) {
                            listener.onMessage(redisMsg, null);
                            break;
                        } else if (topic instanceof PatternTopic pt && matchesPattern(channel, pt.getTopic())) {
                            listener.onMessage(redisMsg, pt.getTopic().getBytes(StandardCharsets.UTF_8));
                            break;
                        }
                    }
                });
                return 1L;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @SuppressWarnings("unchecked")
        private ValueOperations<String, Object> createValueOperations() {
            return (ValueOperations<String, Object>) Proxy.newProxyInstance(
                    ValueOperations.class.getClassLoader(),
                    new Class<?>[]{ValueOperations.class},
                    (proxy, method, args) -> {
                        String mName = method.getName();
                        if ("get".equals(mName)) {
                            String k = (String) args[0];
                            purgeIfExpired(k);
                            return VALUE_STORE.get(k);
                        }
                        if ("set".equals(mName)) {
                            String k = (String) args[0];
                            VALUE_STORE.put(k, args[1]);
                            if (args.length == 3 && args[2] instanceof Duration d) {
                                putExpireMillis(k, d.toMillis());
                            } else if (args.length == 4 && args[2] instanceof Long t && args[3] instanceof TimeUnit u) {
                                putExpireMillis(k, u.toMillis(t));
                            } else {
                                EXPIRE_AT_STORE.remove(k);
                            }
                            return null;
                        }
                        if ("setIfAbsent".equals(mName)) {
                            String k = (String) args[0];
                            purgeIfExpired(k);
                            boolean absent = VALUE_STORE.putIfAbsent(k, args[1]) == null;
                            if (absent) {
                                if (args.length == 3 && args[2] instanceof Duration d) {
                                    putExpireMillis(k, d.toMillis());
                                } else if (args.length == 4 && args[2] instanceof Long t && args[3] instanceof TimeUnit u) {
                                    putExpireMillis(k, u.toMillis(t));
                                }
                            }
                            return absent;
                        }
                        if ("multiGet".equals(mName)) {
                            Collection<String> keys = (Collection<String>) args[0];
                            List<Object> list = new ArrayList<>();
                            for (String k : keys) {
                                purgeIfExpired(k);
                                list.add(VALUE_STORE.get(k));
                            }
                            return list;
                        }
                        if ("getAndSet".equals(mName)) {
                            String k = (String) args[0];
                            purgeIfExpired(k);
                            return VALUE_STORE.put(k, args[1]);
                        }
                        if ("increment".equals(mName)) {
                            String k = (String) args[0];
                            purgeIfExpired(k);
                            long delta = (args.length > 1 && args[1] instanceof Long l) ? l : 1L;
                            long next = parseLongSafe(VALUE_STORE.get(k), 0L) + delta;
                            VALUE_STORE.put(k, next);
                            return next;
                        }
                        if ("decrement".equals(mName)) {
                            String k = (String) args[0];
                            purgeIfExpired(k);
                            long delta = (args.length > 1 && args[1] instanceof Long l) ? l : 1L;
                            long next = parseLongSafe(VALUE_STORE.get(k), 0L) - delta;
                            VALUE_STORE.put(k, next);
                            return next;
                        }
                        return defaultValue(method.getReturnType());
                    }
            );
        }

        @SuppressWarnings("unchecked")
        private HashOperations<String, Object, Object> createHashOperations() {
            return (HashOperations<String, Object, Object>) Proxy.newProxyInstance(
                    HashOperations.class.getClassLoader(),
                    new Class<?>[]{HashOperations.class},
                    (proxy, method, args) -> {
                        String mName = method.getName();
                        if ("put".equals(mName)) {
                            HASH_STORE.computeIfAbsent((String) args[0], k -> new ConcurrentHashMap<>()).put(args[1], args[2]);
                            return null;
                        }
                        if ("putAll".equals(mName)) {
                            HASH_STORE.computeIfAbsent((String) args[0], k -> new ConcurrentHashMap<>()).putAll((Map<?, ?>) args[1]);
                            return null;
                        }
                        if ("get".equals(mName)) {
                            Map<Object, Object> map = HASH_STORE.get((String) args[0]);
                            return map != null ? map.get(args[1]) : null;
                        }
                        if ("entries".equals(mName)) {
                            Map<Object, Object> map = HASH_STORE.get((String) args[0]);
                            return map != null ? new HashMap<>(map) : new HashMap<>();
                        }
                        if ("delete".equals(mName)) {
                            Map<Object, Object> map = HASH_STORE.get((String) args[0]);
                            if (map != null && args.length > 1) {
                                long count = 0;
                                Object[] hk = (Object[]) args[1];
                                for (Object k : hk) {
                                    if (map.remove(k) != null) count++;
                                }
                                return count;
                            }
                            return 0L;
                        }
                        if ("hasKey".equals(mName)) {
                            Map<Object, Object> map = HASH_STORE.get((String) args[0]);
                            return map != null && map.containsKey(args[1]);
                        }
                        if ("size".equals(mName)) {
                            Map<Object, Object> map = HASH_STORE.get((String) args[0]);
                            return map != null ? (long) map.size() : 0L;
                        }
                        if ("values".equals(mName)) {
                            Map<Object, Object> map = HASH_STORE.get((String) args[0]);
                            return map != null ? new ArrayList<>(map.values()) : Collections.emptyList();
                        }
                        if ("keys".equals(mName)) {
                            Map<Object, Object> map = HASH_STORE.get((String) args[0]);
                            return map != null ? new HashSet<>(map.keySet()) : Collections.emptySet();
                        }
                        return defaultValue(method.getReturnType());
                    }
            );
        }

        @SuppressWarnings("unchecked")
        private ZSetOperations<String, Object> createZSetOperations() {
            return (ZSetOperations<String, Object>) Proxy.newProxyInstance(
                    ZSetOperations.class.getClassLoader(),
                    new Class<?>[]{ZSetOperations.class},
                    (proxy, method, args) -> {
                        String mName = method.getName();
                        if ("add".equals(mName)) {
                            String k = (String) args[0];
                            Object v = args[1];
                            double score = ((Number) args[2]).doubleValue();
                            ConcurrentSkipListMap<Double, Set<Object>> map = ZSET_STORE.computeIfAbsent(k, key -> new ConcurrentSkipListMap<>());
                            for (Map.Entry<Double, Set<Object>> entry : map.entrySet()) {
                                entry.getValue().remove(v);
                            }
                            map.computeIfAbsent(score, s -> ConcurrentHashMap.newKeySet()).add(v);
                            return true;
                        }
                        if ("incrementScore".equals(mName)) {
                            String k = (String) args[0];
                            Object v = args[1];
                            double delta = ((Number) args[2]).doubleValue();
                            ConcurrentSkipListMap<Double, Set<Object>> map = ZSET_STORE.computeIfAbsent(k, key -> new ConcurrentSkipListMap<>());
                            double oldScore = 0.0;
                            for (Map.Entry<Double, Set<Object>> entry : map.entrySet()) {
                                if (entry.getValue().remove(v)) {
                                    oldScore = entry.getKey();
                                    break;
                                }
                            }
                            double newScore = oldScore + delta;
                            map.computeIfAbsent(newScore, s -> ConcurrentHashMap.newKeySet()).add(v);
                            return newScore;
                        }
                        if ("score".equals(mName)) {
                            String k = (String) args[0];
                            Object v = args[1];
                            ConcurrentSkipListMap<Double, Set<Object>> map = ZSET_STORE.get(k);
                            if (map != null) {
                                for (Map.Entry<Double, Set<Object>> entry : map.entrySet()) {
                                    if (entry.getValue().contains(v)) return entry.getKey();
                                }
                            }
                            return null;
                        }
                        if ("reverseRank".equals(mName)) {
                            return 0L;
                        }
                        if ("reverseRangeWithScores".equals(mName)) {
                            String k = (String) args[0];
                            long start = ((Number) args[1]).longValue();
                            long end = ((Number) args[2]).longValue();
                            List<ZSetOperations.TypedTuple<Object>> all = new ArrayList<>();
                            ConcurrentSkipListMap<Double, Set<Object>> map = ZSET_STORE.get(k);
                            if (map != null) {
                                map.descendingMap().forEach((score, members) -> {
                                    for (Object m : members) {
                                        all.add(new DefaultTypedTuple<>(m, score));
                                    }
                                });
                            }
                            int s = (int) Math.max(0, start);
                            int e = end < 0 ? all.size() - 1 : (int) Math.min(all.size() - 1, end);
                            if (s > e || s >= all.size()) {
                                return Collections.emptySet();
                            }
                            return new LinkedHashSet<>(all.subList(s, e + 1));
                        }
                        if ("removeRangeByScore".equals(mName)) {
                            return 0L;
                        }
                        if ("zCard".equals(mName) || "size".equals(mName)) {
                            String k = (String) args[0];
                            ConcurrentSkipListMap<Double, Set<Object>> map = ZSET_STORE.get(k);
                            if (map == null) return 0L;
                            long total = 0;
                            for (Set<Object> members : map.values()) total += members.size();
                            return total;
                        }
                        if ("count".equals(mName)) {
                            return 1L;
                        }
                        return defaultValue(method.getReturnType());
                    }
            );
        }

        @SuppressWarnings("unchecked")
        private StreamOperations<String, Object, Object> createStreamOperations() {
            return (StreamOperations<String, Object, Object>) Proxy.newProxyInstance(
                    StreamOperations.class.getClassLoader(),
                    new Class<?>[]{StreamOperations.class},
                    (proxy, method, args) -> {
                        String mName = method.getName();
                        if ("createGroup".equals(mName)) return "OK";
                        if ("acknowledge".equals(mName)) return 1L;
                        if ("deleteConsumer".equals(mName)) return true;
                        if ("delete".equals(mName)) {
                            if (args != null && args.length >= 2) {
                                String streamKey = (String) args[0];
                                List<MapRecord<String, Object, Object>> list = STREAM_LOG.get(streamKey);
                                if (list != null) {
                                    if (args[1] instanceof RecordId[] ids) {
                                        Set<String> idSet = Arrays.stream(ids)
                                                .map(RecordId::getValue).collect(Collectors.toSet());
                                        list.removeIf(r -> idSet.contains(r.getId().getValue()));
                                    } else if (args[1] instanceof RecordId id) {
                                        list.removeIf(r -> r.getId().getValue().equals(id.getValue()));
                                    }
                                }
                            }
                            return 1L;
                        }
                        if ("trim".equals(mName)) {
                            String streamKey = (String) args[0];
                            long count = ((Number) args[1]).longValue();
                            List<MapRecord<String, Object, Object>> list = STREAM_LOG.get(streamKey);
                            if (list != null && list.size() > count) {
                                long trimmed = 0;
                                while (list.size() > count) {
                                    list.remove(0);
                                    trimmed++;
                                }
                                return trimmed;
                            }
                            return 0L;
                        }
                        if ("size".equals(mName)) {
                            String streamKey = (String) args[0];
                            List<MapRecord<String, Object, Object>> list = STREAM_LOG.get(streamKey);
                            return list != null ? (long) list.size() : 0L;
                        }
                        if ("pending".equals(mName)) {
                            if (args != null && args.length == 2) {
                                String group = (String) args[1];
                                return new PendingMessagesSummary(group, 0L, Range.closed("0-0", "0-0"), Collections.emptyMap());
                            }
                            if (args != null && args.length >= 4) {
                                String group = (String) args[1];
                                return new PendingMessages(group, Range.closed("0-0", "0-0"), Collections.emptyList());
                            }
                        }
                        if ("claim".equals(mName)) {
                            if (args != null && args.length >= 5 && args[4] instanceof RecordId[] ids) {
                                List<MapRecord<String, Object, Object>> claimedList = new ArrayList<>();
                                for (RecordId id : ids) {
                                    Map<Object, Object> map = new HashMap<>();
                                    map.put("claimedId", id.getValue());
                                    claimedList.add(MapRecord.create(String.valueOf(args[0]), map).withId(id));
                                }
                                return claimedList;
                            }
                            return Collections.emptyList();
                        }
                        if ("range".equals(mName)) {
                            String streamKey = (String) args[0];
                            List<MapRecord<String, Object, Object>> list = STREAM_LOG.get(streamKey);
                            if (list == null || list.isEmpty()) {
                                return Collections.emptyList();
                            }
                            List<MapRecord<String, Object, Object>> filtered = new ArrayList<>(list);
                            if (args.length >= 2 && args[1] instanceof Range<?> r) {
                                String lower = r.getLowerBound().getValue().map(Object::toString).orElse("-");
                                String upper = r.getUpperBound().getValue().map(Object::toString).orElse("+");
                                boolean lowerExclusive = r.getLowerBound().isBounded() && !r.getLowerBound().isInclusive();
                                if (!"-".equals(lower) && lower.equals(upper)) {
                                    filtered = filtered.stream()
                                            .filter(item -> item.getId().getValue().equals(lower))
                                            .collect(Collectors.toList());
                                } else if (lowerExclusive && !"-".equals(lower)) {
                                    int idx = -1;
                                    for (int i = 0; i < filtered.size(); i++) {
                                        if (filtered.get(i).getId().getValue().equals(lower)) {
                                            idx = i;
                                            break;
                                        }
                                    }
                                    if (idx >= 0) {
                                        filtered = new ArrayList<>(filtered.subList(idx + 1, filtered.size()));
                                    }
                                }
                            }
                            if (args.length >= 3 && args[2] instanceof Limit limit && !limit.isUnlimited()) {
                                int max = Math.max(0, limit.getCount());
                                if (filtered.size() > max) {
                                    filtered = new ArrayList<>(filtered.subList(0, max));
                                }
                            }
                            return filtered;
                        }
                        if ("add".equals(mName)) {
                            RecordId recordId;
                            MapRecord<String, Object, Object> record;
                            if (args[0] instanceof MapRecord rec) {
                                recordId = nextRecordId(rec.getId());
                                record = MapRecord.create(String.valueOf(rec.getStream()), (Map<Object, Object>) rec.getValue()).withId(recordId);
                            } else {
                                String streamKey = (String) args[0];
                                Map<Object, Object> body = (Map<Object, Object>) args[1];
                                recordId = nextRecordId(null);
                                record = MapRecord.create(streamKey, body).withId(recordId);
                            }
                            String sKey = String.valueOf(record.getStream());
                            STREAM_LOG.computeIfAbsent(sKey, k -> new CopyOnWriteArrayList<>()).add(record);
                            STREAM_STORE.computeIfAbsent(sKey, k -> new LinkedBlockingQueue<>()).offer(record);
                            return recordId;
                        }
                        if ("read".equals(mName)) {
                            if (args != null && args.length >= 3) {
                                Object offsetArg = args[2];
                                String streamKey = null;
                                if (offsetArg instanceof StreamOffset<?> offset) {
                                    streamKey = String.valueOf(offset.getKey());
                                } else if (offsetArg instanceof StreamOffset<?>[] offsetArr && offsetArr.length > 0) {
                                    streamKey = String.valueOf(offsetArr[0].getKey());
                                } else if (offsetArg instanceof Object[] arr && arr.length > 0 && arr[0] instanceof StreamOffset<?> s) {
                                    streamKey = String.valueOf(s.getKey());
                                }
                                if (streamKey != null) {
                                    BlockingQueue<MapRecord<String, Object, Object>> q = STREAM_STORE.get(streamKey);
                                    if (q != null) {
                                        MapRecord<String, Object, Object> polled = q.poll(200, TimeUnit.MILLISECONDS);
                                        if (polled != null) return List.of(polled);
                                    }
                                }
                            }
                            return Collections.emptyList();
                        }
                        return defaultValue(method.getReturnType());
                    }
            );
        }
    }

    // ==================== 5. 通用解析辅助 ====================

    private static String unquote(String raw) {
        if (raw == null) return "";
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            return raw.substring(1, raw.length() - 1);
        }
        return raw;
    }

    private static long parseLongSafe(Object val, long defaultVal) {
        if (val == null) return defaultVal;
        if (val instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(unquote(String.valueOf(val)));
        } catch (NumberFormatException ex) {
            return defaultVal;
        }
    }

    private static boolean matchesPattern(String ch, String pattern) {
        if (pattern == null || ch == null) return false;
        if ("*".equals(pattern)) return true;
        if (pattern.endsWith("*")) {
            String prefix = pattern.substring(0, pattern.length() - 1);
            return ch.startsWith(prefix);
        }
        return ch.equals(pattern);
    }

    private static Object defaultValue(Class<?> returnType) {
        if (returnType == void.class || returnType == Void.class) return null;
        if (returnType == boolean.class) return false;
        if (returnType == Boolean.class) return Boolean.FALSE;
        if (returnType == int.class || returnType == Integer.class) return 0;
        if (returnType == long.class || returnType == Long.class) return 0L;
        if (returnType == double.class || returnType == Double.class) return 0.0;
        if (returnType == float.class || returnType == Float.class) return 0.0f;
        if (returnType == byte.class || returnType == Byte.class) return (byte) 0;
        if (returnType == short.class || returnType == Short.class) return (short) 0;
        if (returnType == char.class || returnType == Character.class) return '\0';
        if (returnType == String.class) return "";
        if (returnType == List.class) return Collections.emptyList();
        if (returnType == Set.class) return Collections.emptySet();
        if (returnType == Map.class) return Collections.emptyMap();
        return null;
    }
}
