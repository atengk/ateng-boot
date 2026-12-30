package io.github.atengk.boot.redis.util;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.util.BatchSliceUtil;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metric;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.DataType;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.RedisClusterNode;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.data.redis.domain.geo.GeoShape;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 全能 Redis 统一操作门面与生产级防呆工具类
 * <p>
 * 支持 Spring Bean 依赖注入与全局静态门面双重调用范式：
 * <ul>
 *     <li>严禁暴露高危阻塞 {@code keys *}，统一以游标 {@code scan} 替代，且自动适配 Redis Cluster 全主节点遍历与 {@code maxKeys} 防 OOM 上限；</li>
 *     <li>提供非阻塞异步删除 {@link #unlink} 与基于游标分片的安全批量清理 {@link #deleteByPattern}；</li>
 *     <li>全入口参数防卫与零可空拆箱 NPE，底层 JSON 类型转换共享纯明文安全 {@link ObjectMapper}。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class RedisUtil {

    /**
     * 默认游标单批扫描条数
     */
    public static final long DEFAULT_SCAN_COUNT = 1000L;

    /**
     * {@link #scan(String, long)} 默认最大收集键数安全上限（防止在千万级大库中无界拉取导致 JVM OOM）
     */
    public static final int DEFAULT_SCAN_MAX_KEYS = 100_000;

    /**
     * 批量删除/异步解除链接的单次切片大小
     */
    private static final int DELETE_BATCH_SIZE = 500;

    private static volatile RedisTemplate<String, Object> staticTemplate;
    private static volatile RedisProperties staticProperties;
    private static final RedisProperties DEFAULT_PROPERTIES = new RedisProperties();
    private static final ObjectMapper OBJECT_MAPPER = RedisSerializerFactory.sharedSafeObjectMapper();

    private final RedisTemplate<String, Object> instanceTemplate;
    private final RedisProperties instanceProperties;

    /**
     * 容器实例化构造器，自动同步静态门面引用
     *
     * @param template RedisTemplate
     */
    public RedisUtil(RedisTemplate<String, Object> template) {
        this(template, null);
    }

    /**
     * 容器实例化构造器，同时注入配置属性以支持受管全局 KeyPrefix
     *
     * @param template   RedisTemplate
     * @param properties RedisProperties
     */
    public RedisUtil(RedisTemplate<String, Object> template, RedisProperties properties) {
        Assert.notNull(template, "template must not be null");
        this.instanceTemplate = template;
        this.instanceProperties = properties;
        RedisUtil.staticTemplate = template;
        RedisUtil.staticProperties = properties;
    }

    /**
     * 绑定静态门面引用（由自动装配在全量单例就绪后显式同步）
     *
     * @param util 受管 RedisUtil 实例
     */
    public static void init(RedisUtil util) {
        if (util == null) {
            reset();
            return;
        }
        RedisUtil.staticTemplate = util.instanceTemplate;
        RedisUtil.staticProperties = util.instanceProperties;
    }

    /**
     * 绑定静态门面引用（显式传入受管 Template 与配置属性）
     *
     * @param template   RedisTemplate
     * @param properties RedisProperties
     */
    public static void init(RedisTemplate<String, Object> template, RedisProperties properties) {
        Assert.notNull(template, "template must not be null");
        RedisUtil.staticTemplate = template;
        RedisUtil.staticProperties = properties;
    }

    /**
     * 对称解绑静态门面引用（在容器销毁或单元测试清理阶段调用，防止持有已关闭连接工厂引用）
     */
    public static void reset() {
        RedisUtil.staticTemplate = null;
        RedisUtil.staticProperties = null;
    }

    /**
     * 基于全局配置前缀 (ateng.boot.redis.key-prefix) 构建受管完整键名
     *
     * @param rawKey 业务原始键名
     * @return 附加前缀后的规范键名
     */
    public static String buildKey(String rawKey) {
        if (rawKey == null) {
            return null;
        }
        RedisProperties properties = staticProperties;
        if (properties != null) {
            return properties.buildKey(rawKey);
        }
        return rawKey;
    }

    /**
     * 拼接模块前缀与子键并结合全局前缀构建完整键名
     *
     * @param modulePrefix 模块前缀
     * @param keys         子键片段
     * @return 拼接后的规范键名
     */
    public static String buildKey(String modulePrefix, String... keys) {
        StringBuilder sb = new StringBuilder();
        if (keys != null) {
            for (String k : keys) {
                if (!StringUtils.hasText(k)) {
                    continue;
                }
                String trimmed = k.trim();
                while (trimmed.startsWith(":")) {
                    trimmed = trimmed.substring(1);
                }
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ':') {
                    sb.append(":");
                }
                sb.append(trimmed);
            }
        }
        RedisProperties properties = staticProperties != null ? staticProperties : DEFAULT_PROPERTIES;
        if (sb.length() == 0) {
            return properties.buildKey(modulePrefix != null ? modulePrefix : "");
        }
        return properties.buildKey(modulePrefix, sb.toString());
    }

    /**
     * 获取受管的 RedisTemplate 实例
     *
     * @return RedisTemplate
     */
    public static RedisTemplate<String, Object> getTemplate() {
        RedisTemplate<String, Object> template = staticTemplate;
        if (template == null) {
            throw new IllegalStateException("RedisUtil 尚未完成初始化，请确认 Spring 上下文已启动且 RedisTemplate 已装配。");
        }
        return template;
    }

    /**
     * 获取用于类型转换的安全纯明文 ObjectMapper 实例
     *
     * @return ObjectMapper
     */
    public static ObjectMapper getObjectMapper() {
        return OBJECT_MAPPER;
    }

    // ==================== 1. Key 基础、非阻塞删除与 Cluster 安全游标扫描 ====================

    /**
     * 判断 key 是否存在
     *
     * @param key 键名
     * @return 是否存在
     */
    public static boolean hasKey(String key) {
        Assert.hasText(key, "key must not be blank");
        Boolean exists = getTemplate().hasKey(key);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * 查询 key 存储的数据类型
     *
     * @param key 键名
     * @return 数据类型（不存在时返回 {@link DataType#NONE}）
     */
    public static DataType type(String key) {
        Assert.hasText(key, "key must not be blank");
        DataType dataType = getTemplate().type(key);
        return dataType != null ? dataType : DataType.NONE;
    }

    /**
     * 设置 key 过期时间
     *
     * @param key     键名
     * @param timeout 过期时长（必须大于 0）
     * @param unit    时间单位（不可为 null）
     * @return 是否设置成功
     */
    public static boolean expire(String key, long timeout, TimeUnit unit) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(unit, "unit must not be null");
        Assert.isTrue(timeout > 0, "timeout must be greater than 0");
        Boolean success = getTemplate().expire(key, timeout, unit);
        return Boolean.TRUE.equals(success);
    }

    /**
     * 设置 key 过期时间（毫秒精度，拒绝零或负数防止静默删除）
     *
     * @param key     键名
     * @param timeout 过期时长（null 返回 false，零或负数抛出异常）
     * @return 是否设置成功
     */
    public static boolean expire(String key, Duration timeout) {
        Assert.hasText(key, "key must not be blank");
        if (timeout == null) {
            return false;
        }
        Assert.isTrue(!timeout.isZero() && !timeout.isNegative(), "timeout must be greater than 0");
        long millis = Math.max(1L, timeout.toMillis());
        Boolean success = getTemplate().expire(key, millis, TimeUnit.MILLISECONDS);
        return Boolean.TRUE.equals(success);
    }

    /**
     * 设置 key 在指定绝对时间点过期
     *
     * @param key      键名
     * @param expireAt 过期绝对时间点（不可为 null）
     * @return 是否设置成功
     */
    public static boolean expireAt(String key, Instant expireAt) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(expireAt, "expireAt must not be null");
        Boolean success = getTemplate().expireAt(key, Date.from(expireAt));
        return Boolean.TRUE.equals(success);
    }

    /**
     * 获取 key 剩余存活时间（单位：秒）
     *
     * @param key 键名
     * @return 剩余时间（秒）；永不过期返回 -1，键不存在返回 -2
     */
    public static long getExpire(String key) {
        return getExpire(key, TimeUnit.SECONDS);
    }

    /**
     * 获取 key 剩余存活时间
     *
     * @param key  键名
     * @param unit 时间单位（不可为 null）
     * @return 剩余时间；永不过期返回 -1，键不存在或不可用返回 -2
     */
    public static long getExpire(String key, TimeUnit unit) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(unit, "unit must not be null");
        Long expire = getTemplate().getExpire(key, unit);
        return expire != null ? expire : -2L;
    }

    /**
     * 移除 key 的过期时间，使其永久保持有效
     *
     * @param key 键名
     * @return 是否移除成功
     */
    public static boolean persist(String key) {
        Assert.hasText(key, "key must not be blank");
        Boolean success = getTemplate().persist(key);
        return Boolean.TRUE.equals(success);
    }

    /**
     * 同步删除单一 key
     *
     * @param key 键名
     * @return 是否删除成功
     */
    public static boolean delete(String key) {
        Assert.hasText(key, "key must not be blank");
        Boolean success = getTemplate().delete(key);
        return Boolean.TRUE.equals(success);
    }

    /**
     * 批量删除 key 集合（自动分批切片防大包阻塞）
     *
     * @param keys 键名集合
     * @return 成功删除的数量
     */
    public static long delete(Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return 0L;
        }
        List<String> validKeys = filterBlankKeys(keys);
        if (validKeys.isEmpty()) {
            return 0L;
        }
        if (validKeys.size() <= DELETE_BATCH_SIZE) {
            Long count = getTemplate().delete(validKeys);
            return count != null ? count : 0L;
        }
        long total = 0L;
        for (List<String> batch : BatchSliceUtil.slice(validKeys, DELETE_BATCH_SIZE)) {
            Long count = getTemplate().delete(batch);
            if (count != null) {
                total += count;
            }
        }
        return total;
    }

    /**
     * 非阻塞异步解除链接单一 key（Redis 4.0+ UNLINK，推荐用于大 Hash/ZSet/List 删除防主线程卡顿）
     *
     * @param key 键名
     * @return 是否解除链接成功
     */
    public static boolean unlink(String key) {
        Assert.hasText(key, "key must not be blank");
        Boolean success = getTemplate().unlink(key);
        return Boolean.TRUE.equals(success);
    }

    /**
     * 批量非阻塞异步解除链接 key 集合（自动分批切片）
     *
     * @param keys 键名集合
     * @return 成功解除链接的数量
     */
    public static long unlink(Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return 0L;
        }
        List<String> validKeys = filterBlankKeys(keys);
        if (validKeys.isEmpty()) {
            return 0L;
        }
        if (validKeys.size() <= DELETE_BATCH_SIZE) {
            Long count = getTemplate().unlink(validKeys);
            return count != null ? count : 0L;
        }
        long total = 0L;
        for (List<String> batch : BatchSliceUtil.slice(validKeys, DELETE_BATCH_SIZE)) {
            Long count = getTemplate().unlink(batch);
            if (count != null) {
                total += count;
            }
        }
        return total;
    }

    /**
     * 基于安全游标 SCAN + 分批 UNLINK 按模式安全清理键（严禁使用阻塞 KEYS *）
     *
     * @param pattern 匹配模式串（非空，严禁裸传 "*" 误删全库）
     * @param count   单次游标步长
     * @return 实际清理的键总数
     */
    public static long deleteByPattern(String pattern, long count) {
        return deleteByPattern(pattern, count, DEFAULT_SCAN_MAX_KEYS);
    }

    /**
     * 基于安全游标 SCAN + 分批 UNLINK 按模式安全清理键（带最大清理上限护栏）
     *
     * @param pattern 匹配模式串（非空且不能为全库通配符 "*"）
     * @param count   单次游标步长
     * @param maxKeys 最大允许清理键总数上限（必须大于 0）
     * @return 实际清理的键总数
     */
    public static long deleteByPattern(String pattern, long count, int maxKeys) {
        Assert.hasText(pattern, "pattern must not be blank");
        Assert.isTrue(!"*".equals(pattern.trim()), "禁止对全局通配符 '*' 执行批量清理");
        Assert.isTrue(maxKeys > 0, "maxKeys must be greater than 0");

        List<String> buffer = new ArrayList<>(DELETE_BATCH_SIZE);
        long[] deleted = {0L};
        int[] seen = {0};
        scanInternal(pattern, count, maxKeys, key -> {
            seen[0]++;
            buffer.add(key);
            if (buffer.size() >= DELETE_BATCH_SIZE) {
                deleted[0] += unlinkOrDeleteBatch(buffer);
                buffer.clear();
            }
        });
        if (!buffer.isEmpty()) {
            deleted[0] += unlinkOrDeleteBatch(buffer);
            buffer.clear();
        }
        return deleted[0];
    }

    /**
     * 生产级安全游标扫描（严格替代 keys *，自动兼容单机与 Redis Cluster 全主节点，内置默认 100,000 条防 OOM 上限）
     *
     * @param pattern 匹配模式串（如 order:*）
     * @param count   每次游标拉取批次数量
     * @return 匹配的键集合
     */
    public static Set<String> scan(String pattern, long count) {
        return scan(pattern, count, DEFAULT_SCAN_MAX_KEYS);
    }

    /**
     * 生产级有界游标扫描（严格替代 keys *，兼容单机与 Redis Cluster 全主节点）
     *
     * @param pattern 匹配模式串（非空）
     * @param count   每次游标拉取批次数量
     * @param maxKeys 最大收集键数上限（必须大于 0，防止 OOM）
     * @return 匹配的键集合
     */
    public static Set<String> scan(String pattern, long count, int maxKeys) {
        Assert.hasText(pattern, "pattern must not be blank");
        Assert.isTrue(maxKeys > 0, "maxKeys must be greater than 0");
        Set<String> keys = new LinkedHashSet<>();
        scanInternal(pattern, count, maxKeys, keys::add);
        return keys;
    }

    /**
     * 生产级流式游标扫描（零内存堆积，自动遍历单机或 Redis Cluster 全部活跃主节点）
     *
     * @param pattern 匹配模式串（非空）
     * @param count   每次游标拉取批次数量
     * @param action  逐键消费回调（不可为 null）
     */
    public static void scan(String pattern, long count, Consumer<String> action) {
        Assert.hasText(pattern, "pattern must not be blank");
        Assert.notNull(action, "action must not be null");
        scanInternal(pattern, count, Integer.MAX_VALUE, action);
    }

    /**
     * 生产级安全游标扫描（scanKeys 别名方法，严格替代 keys *，分批安全迭代）
     *
     * @param pattern 匹配模式串（如 order:*）
     * @param count   每次游标拉取批次数量
     * @return 匹配的键集合
     */
    public static Set<String> scanKeys(String pattern, long count) {
        return scan(pattern, count);
    }

    /**
     * 流式游标扫描（调用方自行 try-with-resources 遍历）
     *
     * @param pattern 匹配模式串（非空）
     * @param count   每次游标拉取批次数量
     * @return 游标迭代器
     */
    public static Cursor<String> scanCursor(String pattern, long count) {
        Assert.hasText(pattern, "pattern must not be blank");
        ScanOptions options = ScanOptions.scanOptions()
                .match(pattern)
                .count(count > 0 ? count : DEFAULT_SCAN_COUNT)
                .build();
        return getTemplate().scan(options);
    }

    /**
     * 统一底层游标扫描引擎：检测到 Redis Cluster 时自动遍历全部在线 Master 节点，单机/哨兵复用 {@code RedisTemplate.scan}
     */
    private static void scanInternal(String pattern, long count, int maxKeys, Consumer<String> consumer) {
        ScanOptions options = ScanOptions.scanOptions()
                .match(pattern)
                .count(count > 0 ? count : DEFAULT_SCAN_COUNT)
                .build();
        RedisTemplate<String, Object> template = getTemplate();

        // 若连接工厂存在且返回集群连接，则遍历集群内全部活跃 Master 节点避免漏扫 (N-1)/N 分片
        RedisConnectionFactory connectionFactory = template.getConnectionFactory();
        if (connectionFactory != null) {
            try (RedisConnection connection = connectionFactory.getConnection()) {
                if (connection instanceof RedisClusterConnection clusterConnection) {
                    scanClusterMasters(clusterConnection, template, options, maxKeys, consumer);
                    return;
                }
            } catch (UnsupportedOperationException ignored) {
                // 非集群或内存仿真桩不支持直接 getConnection 时平滑回落至 template.scan
            }
        }

        int collected = 0;
        try (Cursor<String> cursor = template.scan(options)) {
            if (cursor == null) {
                return;
            }
            while (cursor.hasNext() && collected < maxKeys) {
                consumer.accept(cursor.next());
                collected++;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void scanClusterMasters(RedisClusterConnection clusterConnection,
                                           RedisTemplate<String, Object> template,
                                           ScanOptions options,
                                           int maxKeys,
                                           Consumer<String> consumer) {
        RedisSerializer<String> keySerializer = (RedisSerializer<String>) template.getKeySerializer();
        int collected = 0;
        Iterable<RedisClusterNode> nodes = clusterConnection.clusterGetNodes();
        if (nodes == null) {
            return;
        }
        for (RedisClusterNode node : nodes) {
            if (collected >= maxKeys) {
                break;
            }
            if (!node.isMaster() || !node.isConnected()) {
                continue;
            }
            try (Cursor<byte[]> cursor = clusterConnection.scan(node, options)) {
                if (cursor == null) {
                    continue;
                }
                while (cursor.hasNext() && collected < maxKeys) {
                    byte[] rawKey = cursor.next();
                    String decoded = keySerializer != null
                            ? keySerializer.deserialize(rawKey)
                            : new String(rawKey, StandardCharsets.UTF_8);
                    if (decoded != null) {
                        consumer.accept(decoded);
                        collected++;
                    }
                }
            }
        }
    }

    private static long unlinkOrDeleteBatch(List<String> keys) {
        Long unlinked = getTemplate().unlink(keys);
        if (unlinked != null) {
            return unlinked;
        }
        Long deleted = getTemplate().delete(keys);
        return deleted != null ? deleted : 0L;
    }

    // ==================== 2. String (Value) 基础操作 ====================

    /**
     * 写入缓存
     *
     * @param key   键名
     * @param value 缓存值
     */
    public static void set(String key, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        getTemplate().opsForValue().set(key, value);
    }

    /**
     * 写入带过期时间的缓存
     *
     * @param key     键名
     * @param value   缓存值
     * @param timeout 过期时长（必须大于 0）
     * @param unit    时间单位
     */
    public static void set(String key, Object value, long timeout, TimeUnit unit) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        Assert.notNull(unit, "unit must not be null");
        Assert.isTrue(timeout > 0, "timeout must be greater than 0");
        getTemplate().opsForValue().set(key, value, timeout, unit);
    }

    /**
     * 写入带过期时间的缓存
     *
     * @param key     键名
     * @param value   缓存值
     * @param timeout 过期时长（null 表示永不过期；非 null 时必须大于 0）
     */
    public static void set(String key, Object value, Duration timeout) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        if (timeout != null) {
            Assert.isTrue(!timeout.isZero() && !timeout.isNegative(), "timeout must be greater than 0");
            set(key, value, Math.max(1L, timeout.toMillis()), TimeUnit.MILLISECONDS);
        } else {
            set(key, value);
        }
    }

    /**
     * 仅当不存在时写入缓存 (SETNX)
     *
     * @param key   键名
     * @param value 缓存值
     * @return 是否写入成功
     */
    public static boolean setIfAbsent(String key, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        Boolean success = getTemplate().opsForValue().setIfAbsent(key, value);
        return Boolean.TRUE.equals(success);
    }

    /**
     * 仅当不存在时写入带过期时间的缓存
     *
     * @param key     键名
     * @param value   缓存值
     * @param timeout 过期时长（必须大于 0）
     * @param unit    时间单位
     * @return 是否写入成功
     */
    public static boolean setIfAbsent(String key, Object value, long timeout, TimeUnit unit) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        Assert.notNull(unit, "unit must not be null");
        Assert.isTrue(timeout > 0, "timeout must be greater than 0");
        Boolean success = getTemplate().opsForValue().setIfAbsent(key, value, timeout, unit);
        return Boolean.TRUE.equals(success);
    }

    /**
     * 仅当不存在时写入带过期时间的缓存
     *
     * @param key     键名
     * @param value   缓存值
     * @param timeout 过期时长（null 表示永不过期；非 null 时必须大于 0）
     * @return 是否写入成功
     */
    public static boolean setIfAbsent(String key, Object value, Duration timeout) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        if (timeout != null) {
            Assert.isTrue(!timeout.isZero() && !timeout.isNegative(), "timeout must be greater than 0");
            return setIfAbsent(key, value, Math.max(1L, timeout.toMillis()), TimeUnit.MILLISECONDS);
        }
        return setIfAbsent(key, value);
    }

    /**
     * 仅当键已存在时更新写入缓存 (SET XX)
     *
     * @param key     键名
     * @param value   新值
     * @param timeout 过期时长（null 表示不设置新过期时间）
     * @return 是否更新成功
     */
    public static boolean setIfPresent(String key, Object value, Duration timeout) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        Boolean success;
        if (timeout != null) {
            Assert.isTrue(!timeout.isZero() && !timeout.isNegative(), "timeout must be greater than 0");
            success = getTemplate().opsForValue().setIfPresent(key, value, Math.max(1L, timeout.toMillis()), TimeUnit.MILLISECONDS);
        } else {
            success = getTemplate().opsForValue().setIfPresent(key, value);
        }
        return Boolean.TRUE.equals(success);
    }

    /**
     * 读取通用对象缓存
     *
     * @param key 键名
     * @return 缓存对象
     */
    public static Object get(String key) {
        Assert.hasText(key, "key must not be blank");
        return getTemplate().opsForValue().get(key);
    }

    /**
     * 读取缓存并安全转换为目标类型
     *
     * @param key   键名
     * @param clazz 目标类型 Class
     * @param <T>   泛型
     * @return 强类型对象
     */
    public static <T> T get(String key, Class<T> clazz) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(clazz, "clazz must not be null");
        Object val = get(key);
        return convertValue(val, clazz);
    }

    /**
     * 读取缓存并安全转换为复杂泛型类型（如 List&lt;UserVO&gt;）
     *
     * @param key           键名
     * @param typeReference 泛型类型引用
     * @param <T>           泛型
     * @return 强类型对象
     */
    public static <T> T get(String key, TypeReference<T> typeReference) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(typeReference, "typeReference must not be null");
        Object val = get(key);
        if (val == null) {
            return null;
        }
        return OBJECT_MAPPER.convertValue(val, typeReference);
    }

    /**
     * 原子读取并删除键（Redis 6.2+ GETDEL，常用于一次性票据消费）
     *
     * @param key   键名
     * @param clazz 目标类型 Class
     * @param <T>   泛型
     * @return 删除前的旧值，不存在返回 null
     */
    public static <T> T getAndDelete(String key, Class<T> clazz) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(clazz, "clazz must not be null");
        Object val = getTemplate().opsForValue().getAndDelete(key);
        return convertValue(val, clazz);
    }

    /**
     * 原子读取并刷新键的过期时间（Redis 6.2+ GETEX，常用于滑动会话续期）
     *
     * @param key     键名
     * @param timeout 新过期时长（必须大于 0）
     * @param clazz   目标类型 Class
     * @param <T>     泛型
     * @return 读取到的值
     */
    public static <T> T getAndExpire(String key, Duration timeout, Class<T> clazz) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(timeout, "timeout must not be null");
        Assert.isTrue(!timeout.isZero() && !timeout.isNegative(), "timeout must be greater than 0");
        Assert.notNull(clazz, "clazz must not be null");
        Object val = getTemplate().opsForValue().getAndExpire(key, timeout);
        return convertValue(val, clazz);
    }

    /**
     * 设置新值并返回旧值
     *
     * @param key   键名
     * @param value 新值
     * @return 旧值
     */
    public static Object getAndSet(String key, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        return getTemplate().opsForValue().getAndSet(key, value);
    }

    /**
     * 设置新值并返回旧值并转换为目标类型
     *
     * @param key   键名
     * @param value 新值
     * @param clazz 目标类型 Class
     * @param <T>   泛型
     * @return 转换后的旧值
     */
    public static <T> T getAndSet(String key, Object value, Class<T> clazz) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(clazz, "clazz must not be null");
        return convertValue(getAndSet(key, value), clazz);
    }

    /**
     * 原子自增
     *
     * @param key   键名
     * @param delta 增量步长
     * @return 递增后的最新值
     */
    public static long incr(String key, long delta) {
        Assert.hasText(key, "key must not be blank");
        Long result = getTemplate().opsForValue().increment(key, delta);
        return result != null ? result : 0L;
    }

    /**
     * 原子自减
     *
     * @param key   键名
     * @param delta 减量步长
     * @return 递减后的最新值
     */
    public static long decr(String key, long delta) {
        Assert.hasText(key, "key must not be blank");
        Long result = getTemplate().opsForValue().decrement(key, delta);
        return result != null ? result : 0L;
    }

    /**
     * 浮点数自增
     *
     * @param key   键名
     * @param delta 增量
     * @return 递增后的最新值
     */
    public static double incrByFloat(String key, double delta) {
        Assert.hasText(key, "key must not be blank");
        Double result = getTemplate().opsForValue().increment(key, delta);
        return result != null ? result : 0.0;
    }

    /**
     * 批量获取
     *
     * @param keys 键集合
     * @return 值列表
     */
    public static List<Object> mGet(Collection<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return Collections.emptyList();
        }
        List<Object> list = getTemplate().opsForValue().multiGet(keys);
        return list != null ? list : Collections.emptyList();
    }

    /**
     * 批量获取并转换为强类型列表（保持与输入键一一对应位置，缺失位为 null）
     *
     * @param keys  键集合
     * @param clazz 目标类型 Class
     * @param <T>   泛型
     * @return 强类型值列表
     */
    public static <T> List<T> mGet(Collection<String> keys, Class<T> clazz) {
        Assert.notNull(clazz, "clazz must not be null");
        List<Object> rawList = mGet(keys);
        if (rawList.isEmpty()) {
            return Collections.emptyList();
        }
        List<T> result = new ArrayList<>(rawList.size());
        for (Object item : rawList) {
            result.add(convertValue(item, clazz));
        }
        return result;
    }

    /**
     * 批量设置
     *
     * @param map 键值对映射
     */
    public static void mSet(Map<String, Object> map) {
        if (map != null && !map.isEmpty()) {
            getTemplate().opsForValue().multiSet(map);
        }
    }

    /**
     * 仅当所有键均不存在时批量原子设置 (MSETNX)
     *
     * @param map 键值对映射
     * @return 是否全部写入成功
     */
    public static boolean mSetIfAbsent(Map<String, Object> map) {
        if (map == null || map.isEmpty()) {
            return false;
        }
        Boolean success = getTemplate().opsForValue().multiSetIfAbsent(map);
        return Boolean.TRUE.equals(success);
    }

    // ==================== 3. Hash 散列操作 ====================

    /**
     * 写入 Hash 字段
     *
     * @param key     键名
     * @param hashKey 散列字段名
     * @param value   散列值
     */
    public static void hSet(String key, String hashKey, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(hashKey, "hashKey must not be blank");
        Assert.notNull(value, "value must not be null");
        getTemplate().opsForHash().put(key, hashKey, value);
    }

    /**
     * 仅当 Hash 字段不存在时写入 (HSETNX)
     *
     * @param key     键名
     * @param hashKey 散列字段名
     * @param value   散列值
     * @return 是否写入成功
     */
    public static boolean hSetIfAbsent(String key, String hashKey, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(hashKey, "hashKey must not be blank");
        Assert.notNull(value, "value must not be null");
        Boolean success = getTemplate().opsForHash().putIfAbsent(key, hashKey, value);
        return Boolean.TRUE.equals(success);
    }

    /**
     * 读取 Hash 字段
     *
     * @param key     键名
     * @param hashKey 散列字段名
     * @return 散列值
     */
    public static Object hGet(String key, String hashKey) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(hashKey, "hashKey must not be blank");
        return getTemplate().opsForHash().get(key, hashKey);
    }

    /**
     * 读取 Hash 字段并安全转换为目标类型
     *
     * @param key     键名
     * @param hashKey 散列字段名
     * @param clazz   目标类型 Class
     * @param <T>     泛型
     * @return 目标类型对象
     */
    public static <T> T hGet(String key, String hashKey, Class<T> clazz) {
        Assert.notNull(clazz, "clazz must not be null");
        return convertValue(hGet(key, hashKey), clazz);
    }

    /**
     * 读取 Hash 字段并安全转换为复杂泛型类型
     *
     * @param key           键名
     * @param hashKey       散列字段名
     * @param typeReference 泛型类型引用
     * @param <T>           泛型
     * @return 目标类型对象
     */
    public static <T> T hGet(String key, String hashKey, TypeReference<T> typeReference) {
        Assert.notNull(typeReference, "typeReference must not be null");
        Object val = hGet(key, hashKey);
        if (val == null) {
            return null;
        }
        return OBJECT_MAPPER.convertValue(val, typeReference);
    }

    /**
     * 获取整个 Hash 字典
     *
     * @param key 键名
     * @return 字典 Map
     */
    public static Map<Object, Object> hGetAll(String key) {
        Assert.hasText(key, "key must not be blank");
        Map<Object, Object> entries = getTemplate().opsForHash().entries(key);
        return entries != null ? entries : Collections.emptyMap();
    }

    /**
     * 批量写入 Hash
     *
     * @param key 键名
     * @param map 键值对映射
     */
    public static void hMSet(String key, Map<String, Object> map) {
        Assert.hasText(key, "key must not be blank");
        if (map != null && !map.isEmpty()) {
            getTemplate().opsForHash().putAll(key, map);
        }
    }

    /**
     * 批量获取 Hash 字段值
     *
     * @param key      键名
     * @param hashKeys 字段集合
     * @return 值列表
     */
    public static List<Object> hMGet(String key, Collection<Object> hashKeys) {
        Assert.hasText(key, "key must not be blank");
        if (hashKeys == null || hashKeys.isEmpty()) {
            return Collections.emptyList();
        }
        List<Object> list = getTemplate().opsForHash().multiGet(key, hashKeys);
        return list != null ? list : Collections.emptyList();
    }

    /**
     * 删除 Hash 中的字段
     *
     * @param key      键名
     * @param hashKeys 字段名数组
     * @return 成功删除的数量
     */
    public static long hDel(String key, Object... hashKeys) {
        Assert.hasText(key, "key must not be blank");
        if (hashKeys == null || hashKeys.length == 0) {
            return 0L;
        }
        Long count = getTemplate().opsForHash().delete(key, hashKeys);
        return count != null ? count : 0L;
    }

    /**
     * 判断 Hash 字段是否存在
     *
     * @param key     键名
     * @param hashKey 字段名
     * @return 是否存在
     */
    public static boolean hHasKey(String key, String hashKey) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(hashKey, "hashKey must not be blank");
        Boolean exists = getTemplate().opsForHash().hasKey(key, hashKey);
        return Boolean.TRUE.equals(exists);
    }

    /**
     * Hash 字段原子自增
     *
     * @param key     键名
     * @param hashKey 字段名
     * @param delta   步长
     * @return 最新值
     */
    public static long hIncr(String key, String hashKey, long delta) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(hashKey, "hashKey must not be blank");
        Long result = getTemplate().opsForHash().increment(key, hashKey, delta);
        return result != null ? result : 0L;
    }

    /**
     * Hash 字段浮点原子自增
     *
     * @param key     键名
     * @param hashKey 字段名
     * @param delta   浮点步长
     * @return 最新值
     */
    public static double hIncrByFloat(String key, String hashKey, double delta) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(hashKey, "hashKey must not be blank");
        Double result = getTemplate().opsForHash().increment(key, hashKey, delta);
        return result != null ? result : 0.0;
    }

    /**
     * 获取 Hash 字段总数 (HLEN)
     *
     * @param key 键名
     * @return 字段总数
     */
    public static long hLen(String key) {
        Assert.hasText(key, "key must not be blank");
        Long size = getTemplate().opsForHash().size(key);
        return size != null ? size : 0L;
    }

    /**
     * 获取 Hash 所有的键集合
     *
     * @param key 键名
     * @return 散列键集合
     */
    public static Set<Object> hKeys(String key) {
        Assert.hasText(key, "key must not be blank");
        Set<Object> keys = getTemplate().opsForHash().keys(key);
        return keys != null ? keys : Collections.emptySet();
    }

    /**
     * 获取 Hash 所有的值列表
     *
     * @param key 键名
     * @return 散列值列表
     */
    public static List<Object> hValues(String key) {
        Assert.hasText(key, "key must not be blank");
        List<Object> values = getTemplate().opsForHash().values(key);
        return values != null ? values : Collections.emptyList();
    }

    /**
     * 渐进式游标遍历 Hash 键值对，避免阻塞 Redis
     *
     * @param key     键名
     * @param pattern 匹配模式（如 "*"）
     * @param count   每次遍历批次大小
     * @param action  回调处理函数
     */
    public static void hScan(String key, String pattern, long count, Consumer<Map.Entry<Object, Object>> action) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(pattern, "pattern must not be blank");
        Assert.notNull(action, "action must not be null");
        ScanOptions options = ScanOptions.scanOptions()
                .match(pattern)
                .count(count > 0 ? count : DEFAULT_SCAN_COUNT)
                .build();
        try (Cursor<Map.Entry<Object, Object>> cursor = getTemplate().opsForHash().scan(key, options)) {
            if (cursor == null) {
                return;
            }
            while (cursor.hasNext()) {
                action.accept(cursor.next());
            }
        }
    }

    // ==================== 4. List 列表操作 ====================

    public static long lPush(String key, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        Long len = getTemplate().opsForList().leftPush(key, value);
        return len != null ? len : 0L;
    }

    public static long lPushAll(String key, Object... values) {
        Assert.hasText(key, "key must not be blank");
        if (values == null || values.length == 0) {
            return 0L;
        }
        Long len = getTemplate().opsForList().leftPushAll(key, values);
        return len != null ? len : 0L;
    }

    public static long rPush(String key, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        Long len = getTemplate().opsForList().rightPush(key, value);
        return len != null ? len : 0L;
    }

    public static long rPushAll(String key, Object... values) {
        Assert.hasText(key, "key must not be blank");
        if (values == null || values.length == 0) {
            return 0L;
        }
        Long len = getTemplate().opsForList().rightPushAll(key, values);
        return len != null ? len : 0L;
    }

    public static Object lPop(String key) {
        Assert.hasText(key, "key must not be blank");
        return getTemplate().opsForList().leftPop(key);
    }

    public static <T> T lPop(String key, Class<T> clazz) {
        Assert.notNull(clazz, "clazz must not be null");
        return convertValue(lPop(key), clazz);
    }

    /**
     * 阻塞式从列表左侧弹出元素（显式超时防悬挂）
     *
     * @param key     键名
     * @param timeout 最大阻塞超时时长（必须大于 0）
     * @param clazz   目标类型 Class
     * @param <T>     泛型
     * @return 元素，超时返回 null
     */
    public static <T> T bLPop(String key, Duration timeout, Class<T> clazz) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(timeout, "timeout must not be null");
        Assert.isTrue(!timeout.isZero() && !timeout.isNegative(), "timeout must be greater than 0");
        Assert.notNull(clazz, "clazz must not be null");
        Object val = getTemplate().opsForList().leftPop(key, timeout);
        return convertValue(val, clazz);
    }

    public static Object rPop(String key) {
        Assert.hasText(key, "key must not be blank");
        return getTemplate().opsForList().rightPop(key);
    }

    public static <T> T rPop(String key, Class<T> clazz) {
        Assert.notNull(clazz, "clazz must not be null");
        return convertValue(rPop(key), clazz);
    }

    /**
     * 阻塞式从列表右侧弹出元素（显式超时防悬挂）
     *
     * @param key     键名
     * @param timeout 最大阻塞超时时长（必须大于 0）
     * @param clazz   目标类型 Class
     * @param <T>     泛型
     * @return 元素，超时返回 null
     */
    public static <T> T bRPop(String key, Duration timeout, Class<T> clazz) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(timeout, "timeout must not be null");
        Assert.isTrue(!timeout.isZero() && !timeout.isNegative(), "timeout must be greater than 0");
        Assert.notNull(clazz, "clazz must not be null");
        Object val = getTemplate().opsForList().rightPop(key, timeout);
        return convertValue(val, clazz);
    }

    public static List<Object> lRange(String key, long start, long end) {
        Assert.hasText(key, "key must not be blank");
        List<Object> range = getTemplate().opsForList().range(key, start, end);
        return range != null ? range : Collections.emptyList();
    }

    /**
     * 获取列表指定区间并转换为强类型列表
     *
     * @param key   键名
     * @param start 起始索引
     * @param end   终止索引
     * @param clazz 元素目标类型
     * @param <T>   泛型
     * @return 强类型元素列表
     */
    public static <T> List<T> lRange(String key, long start, long end, Class<T> clazz) {
        Assert.notNull(clazz, "clazz must not be null");
        List<Object> raw = lRange(key, start, end);
        if (raw.isEmpty()) {
            return Collections.emptyList();
        }
        List<T> result = new ArrayList<>(raw.size());
        for (Object item : raw) {
            result.add(convertValue(item, clazz));
        }
        return result;
    }

    public static long lLen(String key) {
        Assert.hasText(key, "key must not be blank");
        Long len = getTemplate().opsForList().size(key);
        return len != null ? len : 0L;
    }

    public static Object lIndex(String key, long index) {
        Assert.hasText(key, "key must not be blank");
        return getTemplate().opsForList().index(key, index);
    }

    public static void lTrim(String key, long start, long end) {
        Assert.hasText(key, "key must not be blank");
        getTemplate().opsForList().trim(key, start, end);
    }

    /**
     * 从列表中移除与 value 相等的元素 (LREM)
     *
     * @param key   键名
     * @param count 移除数量（{@code >0} 从头移除；{@code <0} 从尾移除；{@code 0} 全部移除）
     * @param value 目标元素
     * @return 实际移除数量
     */
    public static long lRem(String key, long count, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        Long removed = getTemplate().opsForList().remove(key, count, value);
        return removed != null ? removed : 0L;
    }

    // ==================== 5. Set 无序集合操作 ====================

    public static long sAdd(String key, Object... values) {
        Assert.hasText(key, "key must not be blank");
        if (values == null || values.length == 0) {
            return 0L;
        }
        Long count = getTemplate().opsForSet().add(key, values);
        return count != null ? count : 0L;
    }

    public static Set<Object> sMembers(String key) {
        Assert.hasText(key, "key must not be blank");
        Set<Object> members = getTemplate().opsForSet().members(key);
        return members != null ? members : Collections.emptySet();
    }

    public static boolean sIsMember(String key, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        Boolean member = getTemplate().opsForSet().isMember(key, value);
        return Boolean.TRUE.equals(member);
    }

    public static long sRem(String key, Object... values) {
        Assert.hasText(key, "key must not be blank");
        if (values == null || values.length == 0) {
            return 0L;
        }
        Long count = getTemplate().opsForSet().remove(key, values);
        return count != null ? count : 0L;
    }

    public static long sCard(String key) {
        Assert.hasText(key, "key must not be blank");
        Long card = getTemplate().opsForSet().size(key);
        return card != null ? card : 0L;
    }

    /**
     * 随机弹出一个集合成员 (SPOP)
     *
     * @param key 键名
     * @return 弹出成员，集合为空返回 null
     */
    public static Object sPop(String key) {
        Assert.hasText(key, "key must not be blank");
        return getTemplate().opsForSet().pop(key);
    }

    /**
     * 随机读取一个集合成员但不删除 (SRANDMEMBER)
     *
     * @param key 键名
     * @return 随机成员，集合为空返回 null
     */
    public static Object sRandMember(String key) {
        Assert.hasText(key, "key must not be blank");
        return getTemplate().opsForSet().randomMember(key);
    }

    public static void sScan(String key, String pattern, long count, Consumer<Object> action) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(pattern, "pattern must not be blank");
        Assert.notNull(action, "action must not be null");
        ScanOptions options = ScanOptions.scanOptions()
                .match(pattern)
                .count(count > 0 ? count : DEFAULT_SCAN_COUNT)
                .build();
        try (Cursor<Object> cursor = getTemplate().opsForSet().scan(key, options)) {
            if (cursor == null) {
                return;
            }
            while (cursor.hasNext()) {
                action.accept(cursor.next());
            }
        }
    }

    public static Set<Object> sIntersect(String key, String otherKey) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(otherKey, "otherKey must not be blank");
        Set<Object> intersect = getTemplate().opsForSet().intersect(key, otherKey);
        return intersect != null ? intersect : Collections.emptySet();
    }

    public static Set<Object> sUnion(String key, String otherKey) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(otherKey, "otherKey must not be blank");
        Set<Object> union = getTemplate().opsForSet().union(key, otherKey);
        return union != null ? union : Collections.emptySet();
    }

    public static Set<Object> sDifference(String key, String otherKey) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(otherKey, "otherKey must not be blank");
        Set<Object> difference = getTemplate().opsForSet().difference(key, otherKey);
        return difference != null ? difference : Collections.emptySet();
    }

    // ==================== 6. ZSet 有序集合操作 ====================

    public static boolean zAdd(String key, Object value, double score) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        Boolean added = getTemplate().opsForZSet().add(key, value, score);
        return Boolean.TRUE.equals(added);
    }

    public static Double zIncrBy(String key, Object value, double delta) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        return getTemplate().opsForZSet().incrementScore(key, value, delta);
    }

    public static Set<Object> zRange(String key, long start, long end) {
        Assert.hasText(key, "key must not be blank");
        Set<Object> range = getTemplate().opsForZSet().range(key, start, end);
        return range != null ? range : Collections.emptySet();
    }

    public static Set<Object> zRevRange(String key, long start, long end) {
        Assert.hasText(key, "key must not be blank");
        Set<Object> range = getTemplate().opsForZSet().reverseRange(key, start, end);
        return range != null ? range : Collections.emptySet();
    }

    public static Set<Object> zRangeByScore(String key, double min, double max) {
        Assert.hasText(key, "key must not be blank");
        Set<Object> range = getTemplate().opsForZSet().rangeByScore(key, min, max);
        return range != null ? range : Collections.emptySet();
    }

    public static Set<Object> zRevRangeByScore(String key, double min, double max) {
        Assert.hasText(key, "key must not be blank");
        Set<Object> range = getTemplate().opsForZSet().reverseRangeByScore(key, min, max);
        return range != null ? range : Collections.emptySet();
    }

    public static Set<ZSetOperations.TypedTuple<Object>> zRevRangeByScoreWithScores(String key, double min, double max) {
        Assert.hasText(key, "key must not be blank");
        Set<ZSetOperations.TypedTuple<Object>> range = getTemplate().opsForZSet().reverseRangeByScoreWithScores(key, min, max);
        return range != null ? range : Collections.emptySet();
    }

    public static Double zScore(String key, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        return getTemplate().opsForZSet().score(key, value);
    }

    public static Long zRank(String key, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        return getTemplate().opsForZSet().rank(key, value);
    }

    public static Long zRevRank(String key, Object value) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(value, "value must not be null");
        return getTemplate().opsForZSet().reverseRank(key, value);
    }

    public static long zRem(String key, Object... values) {
        Assert.hasText(key, "key must not be blank");
        if (values == null || values.length == 0) {
            return 0L;
        }
        Long count = getTemplate().opsForZSet().remove(key, values);
        return count != null ? count : 0L;
    }

    /**
     * 按分值闭区间批量移除有序集合成员 (ZREMRANGEBYSCORE)
     */
    public static long zRemRangeByScore(String key, double min, double max) {
        Assert.hasText(key, "key must not be blank");
        Long count = getTemplate().opsForZSet().removeRangeByScore(key, min, max);
        return count != null ? count : 0L;
    }

    /**
     * 按排名区间批量移除有序集合成员 (ZREMRANGEBYRANK)
     */
    public static long zRemRangeByRank(String key, long start, long end) {
        Assert.hasText(key, "key must not be blank");
        Long count = getTemplate().opsForZSet().removeRange(key, start, end);
        return count != null ? count : 0L;
    }

    public static long zCard(String key) {
        Assert.hasText(key, "key must not be blank");
        Long card = getTemplate().opsForZSet().zCard(key);
        return card != null ? card : 0L;
    }

    public static long zCount(String key, double min, double max) {
        Assert.hasText(key, "key must not be blank");
        Long count = getTemplate().opsForZSet().count(key, min, max);
        return count != null ? count : 0L;
    }

    public static Set<ZSetOperations.TypedTuple<Object>> zRangeWithScores(String key, long start, long end) {
        Assert.hasText(key, "key must not be blank");
        Set<ZSetOperations.TypedTuple<Object>> range = getTemplate().opsForZSet().rangeWithScores(key, start, end);
        return range != null ? range : Collections.emptySet();
    }

    public static Set<ZSetOperations.TypedTuple<Object>> zRevRangeWithScores(String key, long start, long end) {
        Assert.hasText(key, "key must not be blank");
        Set<ZSetOperations.TypedTuple<Object>> range = getTemplate().opsForZSet().reverseRangeWithScores(key, start, end);
        return range != null ? range : Collections.emptySet();
    }

    public static void zScan(String key, String pattern, long count, Consumer<ZSetOperations.TypedTuple<Object>> action) {
        Assert.hasText(key, "key must not be blank");
        Assert.hasText(pattern, "pattern must not be blank");
        Assert.notNull(action, "action must not be null");
        ScanOptions options = ScanOptions.scanOptions()
                .match(pattern)
                .count(count > 0 ? count : DEFAULT_SCAN_COUNT)
                .build();
        try (Cursor<ZSetOperations.TypedTuple<Object>> cursor = getTemplate().opsForZSet().scan(key, options)) {
            if (cursor == null) {
                return;
            }
            while (cursor.hasNext()) {
                action.accept(cursor.next());
            }
        }
    }

    // ==================== 7. Geo 空间位置计算 ====================

    public static long geoAdd(String key, Point point, Object member) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(point, "point must not be null");
        Assert.notNull(member, "member must not be null");
        Long count = getTemplate().opsForGeo().add(key, point, member);
        return count != null ? count : 0L;
    }

    public static long geoAdd(String key, double longitude, double latitude, Object member) {
        return geoAdd(key, new Point(longitude, latitude), member);
    }

    public static Distance geoDist(String key, Object member1, Object member2, Metric metric) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(member1, "member1 must not be null");
        Assert.notNull(member2, "member2 must not be null");
        Assert.notNull(metric, "metric must not be null");
        return getTemplate().opsForGeo().distance(key, member1, member2, metric);
    }

    public static List<Point> geoPos(String key, Object... members) {
        Assert.hasText(key, "key must not be blank");
        if (members == null || members.length == 0) {
            return Collections.emptyList();
        }
        List<Point> position = getTemplate().opsForGeo().position(key, members);
        return position != null ? position : Collections.emptyList();
    }

    public static long geoRemove(String key, Object... members) {
        Assert.hasText(key, "key must not be blank");
        if (members == null || members.length == 0) {
            return 0L;
        }
        Long removed = getTemplate().opsForGeo().remove(key, members);
        return removed != null ? removed : 0L;
    }

    /**
     * 现代空间搜索（Redis 6.2+ GEOSEARCH，替代已废弃的 GEORADIUS）
     *
     * @param key       键名
     * @param reference 中心参考点或成员
     * @param predicate 空间形状条件（如圆/矩形）
     * @param args      搜索排序与返回项参数
     * @return 空间搜索结果
     */
    public static GeoResults<RedisGeoCommands.GeoLocation<Object>> geoSearch(String key,
                                                                             GeoReference<Object> reference,
                                                                             GeoShape predicate,
                                                                             RedisGeoCommands.GeoSearchCommandArgs args) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(reference, "reference must not be null");
        Assert.notNull(predicate, "predicate must not be null");
        Assert.notNull(args, "args must not be null");
        return getTemplate().opsForGeo().search(key, reference, predicate, args);
    }

    public static GeoResults<RedisGeoCommands.GeoLocation<Object>> geoRadius(String key, Circle within, RedisGeoCommands.GeoRadiusCommandArgs args) {
        Assert.hasText(key, "key must not be blank");
        Assert.notNull(within, "within must not be null");
        Assert.notNull(args, "args must not be null");
        return getTemplate().opsForGeo().radius(key, within, args);
    }

    // ==================== 8. BitMap 位图计算 ====================

    public static boolean setBit(String key, long offset, boolean value) {
        Assert.hasText(key, "key must not be blank");
        Assert.isTrue(offset >= 0, "offset must be >= 0");
        Boolean previous = getTemplate().opsForValue().setBit(key, offset, value);
        return Boolean.TRUE.equals(previous);
    }

    public static boolean getBit(String key, long offset) {
        Assert.hasText(key, "key must not be blank");
        Assert.isTrue(offset >= 0, "offset must be >= 0");
        Boolean bit = getTemplate().opsForValue().getBit(key, offset);
        return Boolean.TRUE.equals(bit);
    }

    @SuppressWarnings("unchecked")
    public static long bitCount(String key) {
        Assert.hasText(key, "key must not be blank");
        RedisTemplate<String, Object> template = getTemplate();
        RedisSerializer<String> keySerializer = (RedisSerializer<String>) template.getKeySerializer();
        byte[] rawKey = keySerializer != null ? keySerializer.serialize(key) : key.getBytes(StandardCharsets.UTF_8);
        Long count = template.execute((RedisCallback<Long>) connection ->
                connection.stringCommands().bitCount(rawKey));
        return count != null ? count : 0L;
    }

    // ==================== 9. HyperLogLog 基数统计 ====================

    public static long pfAdd(String key, Object... values) {
        Assert.hasText(key, "key must not be blank");
        if (values == null || values.length == 0) {
            return 0L;
        }
        Long added = getTemplate().opsForHyperLogLog().add(key, values);
        return added != null ? added : 0L;
    }

    public static long pfCount(String... keys) {
        if (keys == null || keys.length == 0) {
            return 0L;
        }
        Long count = getTemplate().opsForHyperLogLog().size(keys);
        return count != null ? count : 0L;
    }

    /**
     * 合并多个 HyperLogLog 至目标键 (PFMERGE)
     *
     * @param destination 目标键
     * @param sourceKeys  源键数组
     * @return 合并后的近似基数大小
     */
    public static long pfMerge(String destination, String... sourceKeys) {
        Assert.hasText(destination, "destination must not be blank");
        if (sourceKeys == null || sourceKeys.length == 0) {
            return 0L;
        }
        Long count = getTemplate().opsForHyperLogLog().union(destination, sourceKeys);
        return count != null ? count : 0L;
    }

    // ==================== 10. Pipeline 批量执行 ====================

    public static List<Object> executePipelined(SessionCallback<?> session) {
        Assert.notNull(session, "session must not be null");
        List<Object> results = getTemplate().executePipelined(session);
        return results != null ? results : Collections.emptyList();
    }

    public static List<Object> executePipelined(Consumer<RedisOperations<String, Object>> action) {
        Assert.notNull(action, "action must not be null");
        List<Object> results = getTemplate().executePipelined(new SessionCallback<>() {
            @Override
            public <K, V> Object execute(RedisOperations<K, V> operations) {
                @SuppressWarnings("unchecked")
                RedisOperations<String, Object> ops = (RedisOperations<String, Object>) operations;
                action.accept(ops);
                return null;
            }
        });
        return results != null ? results : Collections.emptyList();
    }

    // ==================== 内部辅助方法 ====================

    private static <T> T convertValue(Object val, Class<T> clazz) {
        if (val == null) {
            return null;
        }
        if (clazz.isInstance(val)) {
            return clazz.cast(val);
        }
        return OBJECT_MAPPER.convertValue(val, clazz);
    }

    private static List<String> filterBlankKeys(Collection<String> keys) {
        List<String> valid = new ArrayList<>(keys.size());
        for (String key : keys) {
            if (StringUtils.hasText(key)) {
                valid.add(key);
            }
        }
        return valid;
    }
}
