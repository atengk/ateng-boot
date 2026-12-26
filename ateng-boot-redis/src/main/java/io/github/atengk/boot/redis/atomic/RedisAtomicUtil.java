package io.github.atengk.boot.redis.atomic;

import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.constant.DatePattern;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.redis.properties.RedisProperties;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.util.Assert;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 分布式原子计数、发号与滑动窗口工具类
 * <p>
 * 支持 Spring Bean 依赖注入与全局静态门面双重调用范式，底层全量采用 {@link StringRedisSerializer} 与纯十进制字符串语义：
 * <ul>
 *     <li>彻底消除 JSON 双引号包裹与 {@code INCRBY}/Lua CAS 的序列化分裂；</li>
 *     <li>Lua CAS 改用精确十进制字符串比对，杜绝 IEEE-754 double 53 位精度截断 64 位雪花 ID，且支持 {@code KEEPTTL} 与 {@code PEXPIRE} 毫秒精度；</li>
 *     <li>按日/按月/按年发号显式绑定默认东八区时区（防 K8s UTC 时区漂移）并按日期格式自适应安全保留 TTL；</li>
 *     <li>滑动窗口频控采用 Redis 服务端权威时钟 {@code TIME} 消除集群节点时钟偏移，且计数查询采用无写副作用的 {@code ZCOUNT}。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RedisAtomicUtil {

    private static final StringRedisSerializer STRING_SERIALIZER = StringRedisSerializer.UTF_8;

    private static final String DEFAULT_DATE_PATTERN = "yyyyMMdd";

    private static final ZoneId DEFAULT_ZONE_ID = ZoneId.of(DatePattern.DEFAULT_TIME_ZONE);

    /**
     * 按日流水号默认保留 TTL（2 天）
     */
    private static final Duration DAILY_SEQ_RETENTION = Duration.ofDays(2);

    /**
     * 按月流水号默认保留 TTL（62 天，防止按月发号第 3 天重置撞号）
     */
    private static final Duration MONTHLY_SEQ_RETENTION = Duration.ofDays(62);

    /**
     * 按年流水号默认保留 TTL（400 天）
     */
    private static final Duration YEARLY_SEQ_RETENTION = Duration.ofDays(400);

    /**
     * 流水号数字位宽安全上限（防误传超大位宽引发格式化 OOM）
     */
    private static final int MAX_SEQ_LENGTH = 18;

    /**
     * 有界 DateTimeFormatter 缓存，避免重复编译日期模板
     */
    private static final ConcurrentLruCache<String, DateTimeFormatter> FORMATTER_CACHE = new ConcurrentLruCache<>(64);

    /**
     * 原子递增并在首次创建或无 TTL 时以毫秒精度设置 PEXPIRE 的 Lua 脚本
     */
    private static final RedisScript<Long> INCR_EXPIRE_SCRIPT = new DefaultRedisScript<>(
            """
            local existed = redis.call('EXISTS', KEYS[1])
            local current = redis.call('INCRBY', KEYS[1], ARGV[1])
            local ttlMs = tonumber(ARGV[2])
            if ttlMs and ttlMs > 0 then
                if existed == 0 or redis.call('PTTL', KEYS[1]) == -1 then
                    redis.call('PEXPIRE', KEYS[1], ttlMs)
                end
            end
            return current
            """,
            Long.class
    );

    /**
     * 生成跨日/月/年自重置流水号并原子附加兜底 TTL 的 Lua 脚本（兼顾主从切换无 TTL 自愈）
     */
    private static final RedisScript<Long> DAILY_SEQ_SCRIPT = new DefaultRedisScript<>(
            """
            local seq = redis.call('INCR', KEYS[1])
            if seq == 1 or redis.call('TTL', KEYS[1]) == -1 then
                redis.call('EXPIRE', KEYS[1], ARGV[1])
            end
            return seq
            """,
            Long.class
    );

    /**
     * 基于 Redis 服务端权威时钟 {@code TIME} 与 ZSet 的高精度滑动窗口限流 Lua 脚本
     * ARGV[1] = 窗口时长毫秒数 (windowMs)
     * ARGV[2] = 窗口允许的最大请求数 (maxRequests)
     * ARGV[3] = 频控 Key 过期毫秒数 (expireMs)
     * ARGV[4] = 当前请求高熵唯一后缀 (nonce)
     * 返回：{allowed(1/0), currentCount}
     */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SLIDING_WINDOW_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.replicate_commands then
                redis.replicate_commands()
            end
            local timeArr = redis.call('TIME')
            local nowMs = tonumber(timeArr[1]) * 1000 + math.floor(tonumber(timeArr[2]) / 1000)
            local windowMs = math.max(1, tonumber(ARGV[1]))
            local maxRequests = tonumber(ARGV[2])
            local expireMs = math.max(windowMs + 1000, tonumber(ARGV[3]))
            local windowStart = nowMs - windowMs

            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', windowStart)
            local currentCount = redis.call('ZCARD', KEYS[1])
            if currentCount < maxRequests then
                local member = tostring(nowMs) .. ':' .. ARGV[4]
                redis.call('ZADD', KEYS[1], nowMs, member)
                redis.call('PEXPIRE', KEYS[1], expireMs)
                return {1, currentCount + 1}
            else
                return {0, currentCount}
            end
            """,
            List.class
    );

    /**
     * 基于 Redis 服务端权威时钟的只读滑动窗口计数脚本（ZCOUNT 无写副作用）
     */
    private static final RedisScript<Long> SLIDING_WINDOW_COUNT_SCRIPT = new DefaultRedisScript<>(
            """
            local timeArr = redis.call('TIME')
            local nowMs = tonumber(timeArr[1]) * 1000 + math.floor(tonumber(timeArr[2]) / 1000)
            local windowMs = math.max(1, tonumber(ARGV[1]))
            local windowStart = nowMs - windowMs
            return redis.call('ZCOUNT', KEYS[1], '(' .. tostring(windowStart), '+inf')
            """,
            Long.class
    );

    /**
     * 严格精确字符串比较并交换 (CAS) 原子脚本（彻底规避 Lua double 53 位精度截断 64 位雪花 ID；支持 KEEPTTL 与 PEXPIRE）
     * ARGV[1] = 是否校验期望值 (0: 要求 key 不存在时初始化, 1: 校验期望十进制字符串精确匹配)
     * ARGV[2] = 期望值十进制字符串 (expect)
     * ARGV[3] = 目标值十进制字符串 (update)
     * ARGV[4] = 过期时长毫秒数 (expireMs, <= 0 表示 KEEPTTL 保留原有 TTL)
     */
    private static final RedisScript<Long> CAS_SCRIPT = new DefaultRedisScript<>(
            """
            local hasExpect = tonumber(ARGV[1])
            local expectVal = ARGV[2]
            local update = ARGV[3]
            local expireMs = tonumber(ARGV[4])

            local current = redis.call('GET', KEYS[1])
            local matched = false

            if current == false then
                if hasExpect == 0 then
                    matched = true
                end
            else
                -- 兼容读取历史被 JSON 双引号包裹的数字字符串
                local normalized = string.gsub(tostring(current), '^"(.-)"$', '%1')
                if hasExpect == 1 and normalized == expectVal then
                    matched = true
                end
            end

            if matched then
                if expireMs and expireMs > 0 then
                    redis.call('SET', KEYS[1], update, 'PX', expireMs)
                else
                    redis.call('SET', KEYS[1], update, 'KEEPTTL')
                end
                return 1
            else
                return 0
            end
            """,
            Long.class
    );

    /**
     * 纯十进制字符串原子写入（防自定义 JSON 序列化器包裹双引号破坏 INCRBY/CAS）
     */
    private static final RedisScript<Long> SET_LONG_SCRIPT = new DefaultRedisScript<>(
            """
            local ttlMs = tonumber(ARGV[2])
            if ttlMs and ttlMs > 0 then
                redis.call('SET', KEYS[1], ARGV[1], 'PX', ttlMs)
            else
                redis.call('SET', KEYS[1], ARGV[1])
            end
            return 1
            """,
            Long.class
    );

    /**
     * 纯十进制字符串原子读取并置换旧值 (GETSET)
     */
    private static final RedisScript<String> GET_AND_SET_LONG_SCRIPT = new DefaultRedisScript<>(
            """
            local oldVal = redis.call('GETSET', KEYS[1], ARGV[1])
            if oldVal == false then
                return nil
            end
            return tostring(oldVal)
            """,
            String.class
    );

    private static volatile RedisTemplate<String, Object> staticTemplate;
    private static volatile RedisProperties staticProperties;
    private static volatile RedisAtomicUtil staticInstance;

    private final RedisTemplate<String, Object> instanceTemplate;
    private final RedisProperties instanceProperties;

    /**
     * 默认构造函数（保留无参构造器以保障反射与外部框架实例化向后兼容）
     */
    public RedisAtomicUtil() {
        this.instanceTemplate = null;
        this.instanceProperties = null;
    }

    public RedisAtomicUtil(RedisTemplate<String, Object> redisTemplate) {
        this(redisTemplate, null);
    }

    public RedisAtomicUtil(RedisTemplate<String, Object> redisTemplate, RedisProperties redisProperties) {
        this.instanceTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.instanceProperties = redisProperties;
        RedisAtomicUtil.staticTemplate = this.instanceTemplate;
        RedisAtomicUtil.staticProperties = redisProperties;
        RedisAtomicUtil.staticInstance = this;
    }

    /**
     * 绑定静态门面实例（由自动装配或显式构建时调用；若入参通过无参构造创建且未持有 RedisTemplate，则不覆盖既有静态引用）
     *
     * @param instance 实例
     */
    public static void init(RedisAtomicUtil instance) {
        if (instance == null) {
            reset();
            return;
        }
        if (instance.instanceTemplate == null) {
            if (RedisAtomicUtil.staticInstance == null) {
                RedisAtomicUtil.staticInstance = instance;
            }
            return;
        }
        RedisAtomicUtil.staticInstance = instance;
        RedisAtomicUtil.staticTemplate = instance.instanceTemplate;
        RedisAtomicUtil.staticProperties = instance.instanceProperties;
    }

    /**
     * 绑定静态门面引用（显式传入受管 Template 与配置属性）
     *
     * @param redisTemplate   RedisTemplate 实例
     * @param redisProperties Redis 配置属性
     */
    public static void init(RedisTemplate<String, Object> redisTemplate, RedisProperties redisProperties) {
        Assert.notNull(redisTemplate, "redisTemplate must not be null");
        RedisAtomicUtil.staticTemplate = redisTemplate;
        RedisAtomicUtil.staticProperties = redisProperties;
    }

    /**
     * 对称解绑静态门面引用（容器销毁或单测隔离时调用）
     */
    public static void reset() {
        RedisAtomicUtil.staticInstance = null;
        RedisAtomicUtil.staticTemplate = null;
        RedisAtomicUtil.staticProperties = null;
    }

    /**
     * 获取静态受管门面单例
     *
     * @return RedisAtomicUtil 实例
     */
    public static RedisAtomicUtil getInstance() {
        RedisAtomicUtil instance = staticInstance;
        Assert.state(instance != null, "RedisAtomicUtil尚未初始化，请确保已启用自动装配");
        return instance;
    }

    private static RedisTemplate<String, Object> getTemplate() {
        RedisTemplate<String, Object> template = staticTemplate;
        Assert.state(template != null, "RedisAtomicUtil尚未初始化，请确保已启用自动装配或通过构造器注入 RedisTemplate");
        return template;
    }

    /**
     * 格式化并附加全局 key-prefix 前缀
     */
    public static String formatKey(String key) {
        RedisProperties properties = staticProperties;
        if (properties == null || key == null) {
            return key;
        }
        return properties.buildKey(key);
    }

    // ==================== 1. 原子增减 ====================

    public static Long increment(String key) {
        return increment(key, 1L);
    }

    public static Long incr(String key) {
        return increment(key, 1L);
    }

    public static Long increment(String key, long delta) {
        Assert.hasText(key, "key must not be blank");
        return getTemplate().opsForValue().increment(formatKey(key), delta);
    }

    public static Long incr(String key, long delta) {
        return increment(key, delta);
    }

    /**
     * 原子递增 delta 并在首次创建或无 TTL 时以毫秒精度设置过期时间
     *
     * @param key     键
     * @param delta   增量步长
     * @param timeout 过期时长（null 表示不设过期时间；非 null 时必须大于 0）
     * @return 递增后的值
     */
    public static Long increment(String key, long delta, Duration timeout) {
        Assert.hasText(key, "key must not be blank");
        if (timeout == null) {
            return increment(key, delta);
        }
        Assert.isTrue(!timeout.isZero() && !timeout.isNegative(), "timeout must be greater than 0");
        long millis = Math.max(1L, timeout.toMillis());
        return executeScript(
                INCR_EXPIRE_SCRIPT,
                Collections.singletonList(formatKey(key)),
                String.valueOf(delta),
                String.valueOf(millis)
        );
    }

    public static Long incr(String key, long delta, Duration timeout) {
        return increment(key, delta, timeout);
    }

    public static Long incrWithExpire(String key, long delta, Duration timeout) {
        return increment(key, delta, timeout);
    }

    public static Long decrement(String key) {
        return decrement(key, 1L);
    }

    public static Long decr(String key) {
        return decrement(key, 1L);
    }

    public static Long decrement(String key, long delta) {
        Assert.hasText(key, "key must not be blank");
        return getTemplate().opsForValue().decrement(formatKey(key), delta);
    }

    public static Long decr(String key, long delta) {
        return decrement(key, delta);
    }

    // ==================== 2. 原子读写与 CAS ====================

    /**
     * 获取当前计数值（兼容原生数字与历史带双引号字符串数字）
     *
     * @param key 键
     * @return 当前值，不存在返回 null
     */
    public static Long get(String key) {
        Assert.hasText(key, "key must not be blank");
        Object val = getTemplate().opsForValue().get(formatKey(key));
        return parseLongValue(val);
    }

    /**
     * 以纯十进制字符串写入计数值（100% 兼容 INCRBY / DECRBY / Lua CAS）
     *
     * @param key   键
     * @param value 目标数值
     */
    public static void set(String key, long value) {
        set(key, value, null);
    }

    /**
     * 以纯十进制字符串写入计数值并指定毫秒精度过期时间
     *
     * @param key     键
     * @param value   目标数值
     * @param timeout 过期时长（null 表示永不过期；非 null 时必须大于 0）
     */
    public static void set(String key, long value, Duration timeout) {
        Assert.hasText(key, "key must not be blank");
        long ttlMs = -1L;
        if (timeout != null) {
            Assert.isTrue(!timeout.isZero() && !timeout.isNegative(), "timeout must be greater than 0");
            ttlMs = Math.max(1L, timeout.toMillis());
        }
        executeScript(
                SET_LONG_SCRIPT,
                Collections.singletonList(formatKey(key)),
                String.valueOf(value),
                String.valueOf(ttlMs)
        );
    }

    /**
     * 原子比较置换操作 (CAS)，保留原有 TTL ({@code KEEPTTL})
     *
     * @param key    键
     * @param expect 期望值（允许为 null，表示要求键不存在时才初始化）
     * @param update 新值
     * @return 是否置换成功
     */
    public static boolean compareAndSet(String key, Long expect, Long update) {
        return compareAndSet(key, expect, update, null);
    }

    /**
     * 原子比较置换操作 (CAS) 并以毫秒精度设置/刷新过期时间（timeout 为 null 时保留原 TTL）
     *
     * @param key     键
     * @param expect  期望值（允许为 null，表示要求键不存在时才初始化）
     * @param update  新值
     * @param timeout 过期时长（null 表示 KEEPTTL 保留原有 TTL；非 null 时必须大于 0）
     * @return 是否置换成功
     */
    public static boolean compareAndSet(String key, Long expect, Long update, Duration timeout) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(update, "update must not be null");
        long expireMillis = -1L;
        if (timeout != null) {
            Assert.isTrue(!timeout.isZero() && !timeout.isNegative(), "timeout must be greater than 0");
            expireMillis = Math.max(1L, timeout.toMillis());
        }
        String hasExpect = expect != null ? "1" : "0";
        String expectVal = expect != null ? String.valueOf(expect) : "0";
        Long result = executeScript(
                CAS_SCRIPT,
                Collections.singletonList(formatKey(key)),
                hasExpect,
                expectVal,
                String.valueOf(update),
                String.valueOf(expireMillis)
        );
        return Long.valueOf(1L).equals(result);
    }

    public static boolean compareAndSet(String key, long expect, long update) {
        return compareAndSet(key, Long.valueOf(expect), Long.valueOf(update), null);
    }

    public static Long getAndSet(String key, long update) {
        return getAndSet(key, Long.valueOf(update));
    }

    /**
     * 原子设置纯十进制新值并返回旧值 (getAndSet)
     *
     * @param key    键
     * @param update 新值
     * @return 更新前的旧值，若不存在返回 null
     */
    public static Long getAndSet(String key, Long update) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(update, "update must not be null");
        String oldVal = executeScript(
                GET_AND_SET_LONG_SCRIPT,
                Collections.singletonList(formatKey(key)),
                String.valueOf(update)
        );
        return parseLongValue(oldVal);
    }

    // ==================== 3. 业务日期流水号发号 ====================

    public static String generateDailySeq(String prefix, int length) {
        return generateDailySeq(prefix, DEFAULT_DATE_PATTERN, length);
    }

    public static String dailySeq(String prefix, int length) {
        return generateDailySeq(prefix, length);
    }

    /**
     * 生成自定义日期格式的业务递增流水号（默认东八区时区，按格式粒度自动推导安全最小保留期防重置撞号）
     *
     * @param prefix      业务前缀
     * @param datePattern 日期格式（如 yyyyMMdd、yyyyMM、yyyy）
     * @param length      尾部数字位宽（[1, 18]，不足左补零）
     * @return 格式化后的完整流水号
     */
    public static String generateDailySeq(String prefix, String datePattern, int length) {
        return generateDailySeq(prefix, datePattern, length, DEFAULT_ZONE_ID, null);
    }

    /**
     * 生成自定义日期格式、时区与保留期的业务递增流水号
     *
     * @param prefix      业务前缀
     * @param datePattern 日期格式（如 yyyyMMdd、yyyyMM、yyyy）
     * @param length      尾部数字位宽（[1, 18]）
     * @param zoneId      业务时区（null 时默认 Asia/Shanghai）
     * @param retention   自定义保留时长（null 时按日期格式自动推导：日=2天、月=62天、年=400天）
     * @return 格式化后的完整流水号
     */
    public static String generateDailySeq(String prefix, String datePattern, int length,
                                          ZoneId zoneId, Duration retention) {
        Assert.hasText(prefix, "prefix must not be blank");
        Assert.hasText(datePattern, "datePattern must not be blank");
        Assert.isTrue(length > 0 && length <= MAX_SEQ_LENGTH,
                "length must be between 1 and " + MAX_SEQ_LENGTH);
        if (retention != null) {
            Assert.isTrue(!retention.isZero() && !retention.isNegative(), "retention must be greater than 0");
        }

        ZoneId effectiveZone = zoneId != null ? zoneId : DEFAULT_ZONE_ID;
        DateTimeFormatter formatter = FORMATTER_CACHE.computeIfAbsent(datePattern, DateTimeFormatter::ofPattern);
        String dateStr = LocalDate.now(effectiveZone).format(formatter);
        String rawKey = "seq:" + prefix.trim() + ":" + dateStr;
        String key = formatKey(rawKey);
        Duration effectiveRetention = retention != null ? retention : resolveRetentionForPattern(datePattern);

        Long seq = executeScript(
                DAILY_SEQ_SCRIPT,
                Collections.singletonList(key),
                String.valueOf(Math.max(1L, effectiveRetention.toSeconds()))
        );

        String format = "%0" + length + "d";
        return prefix + dateStr + String.format(format, seq != null ? seq : 1L);
    }

    public static String dailySeq(String prefix, String datePattern, int length) {
        return generateDailySeq(prefix, datePattern, length);
    }

    // ==================== 4. 服务端权威时钟滑动窗口频控 ====================

    /**
     * 滑动窗口流控校验（基于 Redis 服务端 {@code TIME} 权威时钟原子执行 ZSet 淘汰、计数判定与高熵入库）
     *
     * @param key         频控键（如限流维度 ip/userId）
     * @param maxRequests 窗口内最大允许请求数（必须大于 0）
     * @param window      滑动时间窗口时长（必须大于 0）
     * @return true 表示在阈值内放行；false 表示超限拦截
     */
    public static boolean slidingWindowCheck(String key, int maxRequests, Duration window) {
        return slidingWindowCheckWithRemaining(key, maxRequests, window) >= 0L;
    }

    /**
     * 滑动窗口流控校验并返回剩余可用配额
     *
     * @param key         频控键
     * @param maxRequests 窗口内最大允许请求数（必须大于 0）
     * @param window      滑动时间窗口时长（必须大于 0）
     * @return {@code >= 0} 表示放行且返回本次后的剩余配额；{@code -1L} 表示已超限拒绝
     */
    public static long slidingWindowCheckWithRemaining(String key, int maxRequests, Duration window) {
        Assert.hasText(key, "key must not be blank");
        Assert.isTrue(maxRequests > 0, "maxRequests must be greater than 0");
        Assert.notNull(window, "window must not be null");
        Assert.isTrue(!window.isZero() && !window.isNegative(), "window must be greater than 0");

        long windowMillis = Math.max(1L, window.toMillis());
        long expireMillis = Math.max(windowMillis + 10_000L, 10_000L);
        String nonce = IdUtil.fastSimpleUUID();

        List<?> result = executeScript(
                SLIDING_WINDOW_SCRIPT,
                Collections.singletonList(formatKey(key)),
                String.valueOf(windowMillis),
                String.valueOf(maxRequests),
                String.valueOf(expireMillis),
                nonce
        );
        if (result == null || result.isEmpty()) {
            return -1L;
        }
        Long allowed = parseLongValue(result.get(0));
        if (!Long.valueOf(1L).equals(allowed)) {
            return -1L;
        }
        Long count = result.size() > 1 ? parseLongValue(result.get(1)) : 1L;
        return Math.max(0L, maxRequests - (count != null ? count : 1L));
    }

    public static boolean isAllowedBySlidingWindow(String key, int maxRequests, Duration window) {
        return slidingWindowCheck(key, maxRequests, window);
    }

    /**
     * 只读获取指定滑动时间窗口内的现存请求数（使用服务端 {@code TIME} 与 {@code ZCOUNT}，零写副作用）
     *
     * @param key    频控键
     * @param window 时间窗口（必须大于 0）
     * @return 窗口内请求数量
     */
    public static long getSlidingWindowCount(String key, Duration window) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(window, "window must not be null");
        Assert.isTrue(!window.isZero() && !window.isNegative(), "window must be greater than 0");

        long windowMillis = Math.max(1L, window.toMillis());
        Long count = executeScript(
                SLIDING_WINDOW_COUNT_SCRIPT,
                Collections.singletonList(formatKey(key)),
                String.valueOf(windowMillis)
        );
        return count != null ? count : 0L;
    }

    // ==================== 内部工具方法 ====================

    @SuppressWarnings("unchecked")
    private static <T> T executeScript(RedisScript<T> script, List<String> keys, Object... args) {
        return getTemplate().execute(
                script,
                STRING_SERIALIZER,
                (org.springframework.data.redis.serializer.RedisSerializer<T>) STRING_SERIALIZER,
                keys,
                args
        );
    }

    private static Duration resolveRetentionForPattern(String datePattern) {
        boolean hasDay = datePattern.contains("d") || datePattern.contains("D");
        boolean hasMonth = datePattern.contains("M");
        if (hasDay) {
            return DAILY_SEQ_RETENTION;
        }
        if (hasMonth) {
            return MONTHLY_SEQ_RETENTION;
        }
        return YEARLY_SEQ_RETENTION;
    }

    private static Long parseLongValue(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number num) {
            return num.longValue();
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return null;
        }
        if (text.length() >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
            text = text.substring(1, text.length() - 1).trim();
        }
        return text.isEmpty() ? null : Long.parseLong(text);
    }
}
