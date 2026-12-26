package io.github.atengk.boot.redis.serializer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import org.springframework.cache.support.NullValue;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.Period;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 面向 Spring Cache（单级 {@code RedisCacheManager} / 两级 {@code TwoLevelCache}）与幂等结果回放的
 * 递归白名单安全类型信封序列化器
 * <p>
 * 核心设计不变量：
 * <ol>
 *     <li>严禁开启 Jackson {@code DefaultTyping}，彻底免疫多态反序列化 RCE 漏洞；</li>
 *     <li>纯 JSON 标量（{@link String} / {@link Boolean} / {@link Integer} / {@link Double}）保持零信封裸值存储，
 *         100% 兼容外部直读与 {@code ateng-boot-satoken} 权限字符串缓存；</li>
 *     <li>Spring {@link NullValue#INSTANCE} 编码为显式哨兵 {@code {"__atengNull":true}}，根治 {@code FAIL_ON_EMPTY_BEANS} 崩溃；</li>
 *     <li>{@link Long} / {@link BigDecimal} / JSR-310 时间 / POJO / 泛型 {@link List} / {@link Set} / {@link Map}
 *         按最大深度上限 {@value #MAX_NESTING_DEPTH} 执行递归安全信封封装，彻底消除 {@code @Cacheable} 命中 L2 时的 {@code ClassCastException}；</li>
 *     <li>反序列化执行严格 Fail-Closed 类白名单校验 + 硬黑名单 Gadget 阻断，并平滑兼容读取历史无信封裸 JSON。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class SafeCacheEnvelopeSerializer implements RedisSerializer<Object> {

    /**
     * 显式空值哨兵字段名
     */
    public static final String NULL_MARKER_FIELD = "__atengNull";

    /**
     * 安全类型信封类名字段名
     */
    public static final String TYPE_FIELD = "__atengType";

    /**
     * 单值对象载荷字段名
     */
    public static final String VALUE_FIELD = "__atengVal";

    /**
     * 集合元素列表字段名
     */
    public static final String ITEMS_FIELD = "__atengItems";

    /**
     * Map 键值条目列表字段名
     */
    public static final String ENTRIES_FIELD = "__atengEntries";

    /**
     * 递归最大嵌套深度（防止恶意构造深层嵌套 JSON 触发栈溢出 DoS）
     */
    public static final int MAX_NESTING_DEPTH = 16;

    private static final String DEFAULT_ALLOWED_FRAMEWORK_PREFIX = "io.github.atengk.";

    /**
     * 内置允许的 JDK 安全不可变值类型与标准集合容器精确白名单（不放宽至整个 java.lang.*）
     */
    private static final Set<String> SAFE_JDK_CLASS_NAMES = Set.of(
            String.class.getName(),
            Boolean.class.getName(),
            Byte.class.getName(),
            Short.class.getName(),
            Integer.class.getName(),
            Long.class.getName(),
            Float.class.getName(),
            Double.class.getName(),
            Character.class.getName(),
            BigDecimal.class.getName(),
            BigInteger.class.getName(),
            UUID.class.getName(),
            Date.class.getName(),
            LocalDate.class.getName(),
            LocalTime.class.getName(),
            LocalDateTime.class.getName(),
            OffsetDateTime.class.getName(),
            ZonedDateTime.class.getName(),
            Instant.class.getName(),
            YearMonth.class.getName(),
            Duration.class.getName(),
            Period.class.getName(),
            Locale.class.getName(),
            ArrayList.class.getName(),
            LinkedHashSet.class.getName(),
            LinkedHashMap.class.getName(),
            byte[].class.getName()
    );

    /**
     * 高危反序列化 Gadget 硬黑名单前缀（无论用户如何配置白名单均无条件拦截）
     */
    private static final List<String> BLOCKED_GADGET_PREFIXES = List.of(
            "java.lang.Runtime",
            "java.lang.Process",
            "java.lang.Thread",
            "java.lang.ClassLoader",
            "java.lang.reflect.",
            "java.lang.invoke.",
            "java.net.",
            "java.io.",
            "java.nio.",
            "java.sql.",
            "javax.",
            "jakarta.",
            "com.sun.",
            "sun.",
            "jdk.",
            "org.springframework.",
            "org.apache.commons.",
            "org.apache.xalan.",
            "org.apache.tomcat.",
            "org.codehaus.groovy.",
            "groovy.",
            "ognl.",
            "bsh.",
            "com.mchange.",
            "com.zaxxer.",
            "org.hibernate.",
            "ch.qos.logback."
    );

    private final ObjectMapper objectMapper;
    private final boolean typeEnvelopeEnabled;
    private final List<String> allowedPackagePrefixes;

    /**
     * 使用默认纯明文安全 {@link ObjectMapper} 与默认白名单构建启用类型信封的序列化器
     */
    public SafeCacheEnvelopeSerializer() {
        this(RedisSerializerFactory.createSafeObjectMapper(), true, Collections.emptyList());
    }

    /**
     * 构建可控安全类型信封序列化器
     *
     * @param objectMapper        纯明文存储专用 ObjectMapper（非空）
     * @param typeEnvelopeEnabled 是否启用复杂对象类型信封（false 时仅保留 NullValue 哨兵保护，业务对象写裸 JSON）
     * @param allowedPackages     允许反序列化的业务包前缀集合（可为空，自动包含 {@code io.github.atengk.} 与内置 JDK 安全类）
     */
    public SafeCacheEnvelopeSerializer(ObjectMapper objectMapper,
                                       boolean typeEnvelopeEnabled,
                                       Collection<String> allowedPackages) {
        if (objectMapper == null) {
            throw new IllegalArgumentException("objectMapper 不能为空");
        }
        this.objectMapper = objectMapper;
        this.typeEnvelopeEnabled = typeEnvelopeEnabled;
        this.allowedPackagePrefixes = normalizeAllowedPrefixes(allowedPackages);
    }

    public boolean isTypeEnvelopeEnabled() {
        return typeEnvelopeEnabled;
    }

    public List<String> getAllowedPackagePrefixes() {
        return allowedPackagePrefixes;
    }

    public ObjectMapper getObjectMapper() {
        return objectMapper;
    }

    @Override
    public byte[] serialize(Object value) throws SerializationException {
        if (value == null) {
            return new byte[0];
        }
        try {
            if (isSpringNullValue(value)) {
                ObjectNode nullNode = objectMapper.createObjectNode();
                nullNode.put(NULL_MARKER_FIELD, true);
                return objectMapper.writeValueAsBytes(nullNode);
            }
            if (!typeEnvelopeEnabled || isDirectJsonScalar(value)) {
                return objectMapper.writeValueAsBytes(value);
            }
            JsonNode encoded = encodeNode(value, 0);
            return objectMapper.writeValueAsBytes(encoded);
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SerializationException("安全缓存信封序列化失败: " + ex.getMessage(), ex);
        }
    }

    @Override
    public Object deserialize(byte[] bytes) throws SerializationException {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(bytes);
            if (root == null || root.isNull()) {
                return null;
            }
            return decodeNode(root, 0);
        } catch (BusinessException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new SerializationException("安全缓存信封反序列化失败: " + ex.getMessage(), ex);
        }
    }

    /**
     * 将任意已由 {@code RedisTemplate} 读取出来的反序列化对象（如 {@code Map} 信封、裸 {@code String} 或原对象）还原为强类型实例
     * 专供 {@code DefaultTwoLevelCache} 在委托 {@code RedisTemplate<String, Object>} 场景下零重复反序列化使用
     *
     * @param raw 底层读取到的对象
     * @return 还原后的目标对象（含 {@link NullValue#INSTANCE}）
     */
    public Object unwrapRawObject(Object raw) {
        if (raw == null) {
            return null;
        }
        if (isSpringNullValue(raw)) {
            return NullValue.INSTANCE;
        }
        if (raw instanceof Map<?, ?> map) {
            if (Boolean.TRUE.equals(map.get(NULL_MARKER_FIELD)) && map.size() == 1) {
                return NullValue.INSTANCE;
            }
            if (map.containsKey(TYPE_FIELD)) {
                JsonNode node = objectMapper.valueToTree(map);
                return decodeNode(node, 0);
            }
        }
        return raw;
    }

    /**
     * 将任意业务对象按递归安全信封规则转换为可直接交由 {@code RedisTemplate} 存储的载荷结构
     *
     * @param value 待写入缓存的业务值
     * @return 编码后的纯标量或信封 {@link Map} 结构
     */
    public Object wrapForStorage(Object value) {
        if (value == null) {
            return null;
        }
        if (isSpringNullValue(value)) {
            return Collections.singletonMap(NULL_MARKER_FIELD, Boolean.TRUE);
        }
        if (!typeEnvelopeEnabled || isDirectJsonScalar(value)) {
            return value;
        }
        JsonNode node = encodeNode(value, 0);
        return objectMapper.convertValue(node, Object.class);
    }

    /**
     * 判断给定类型名是否通过严格 Fail-Closed 白名单与硬黑名单校验
     *
     * @param className 全限定类名
     * @return true 表示允许反序列化；false 表示拒绝
     */
    public boolean isTypeAllowed(String className) {
        if (!StringUtils.hasText(className)) {
            return false;
        }
        for (String blocked : BLOCKED_GADGET_PREFIXES) {
            if (className.startsWith(blocked)) {
                return false;
            }
        }
        if (SAFE_JDK_CLASS_NAMES.contains(className)) {
            return true;
        }
        for (String prefix : allowedPackagePrefixes) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private JsonNode encodeNode(Object value, int depth) {
        checkDepth(depth);
        if (value == null) {
            return objectMapper.nullNode();
        }
        if (isSpringNullValue(value)) {
            ObjectNode nullNode = objectMapper.createObjectNode();
            nullNode.put(NULL_MARKER_FIELD, true);
            return nullNode;
        }
        if (isDirectJsonScalar(value)) {
            return objectMapper.valueToTree(value);
        }

        // 1. 集合类型：保留 List / Set 形态并递归封包每个元素
        if (value instanceof Collection<?> collection) {
            ObjectNode wrapper = objectMapper.createObjectNode();
            String containerType = (value instanceof Set<?>) ? LinkedHashSet.class.getName() : ArrayList.class.getName();
            wrapper.put(TYPE_FIELD, containerType);
            ArrayNode items = wrapper.putArray(ITEMS_FIELD);
            for (Object element : collection) {
                items.add(encodeNode(element, depth + 1));
            }
            return wrapper;
        }

        // 2. Map 类型：保留顺序并递归封包键与值（完整支持 Long/Enum 等非 String 键与 VO 值）
        if (value instanceof Map<?, ?> map) {
            ObjectNode wrapper = objectMapper.createObjectNode();
            wrapper.put(TYPE_FIELD, LinkedHashMap.class.getName());
            ArrayNode entries = wrapper.putArray(ENTRIES_FIELD);
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                ObjectNode pair = objectMapper.createObjectNode();
                pair.set("k", encodeNode(entry.getKey(), depth + 1));
                pair.set("v", encodeNode(entry.getValue(), depth + 1));
                entries.add(pair);
            }
            return wrapper;
        }

        // 3. 精确数值、时间、枚举、字节数组与普通 POJO / Record
        Class<?> rawClass = value.getClass();
        Class<?> targetClass = rawClass.isEnum() ? rawClass : resolveSerializableClass(rawClass);
        ObjectNode wrapper = objectMapper.createObjectNode();
        wrapper.put(TYPE_FIELD, targetClass.getName());
        wrapper.set(VALUE_FIELD, objectMapper.valueToTree(value));
        return wrapper;
    }

    private Object decodeNode(JsonNode node, int depth) {
        checkDepth(depth);
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isObject()) {
            // 1. 显式空值哨兵还原为 NullValue.INSTANCE
            JsonNode nullMarker = node.get(NULL_MARKER_FIELD);
            if (nullMarker != null && nullMarker.isBoolean() && nullMarker.asBoolean() && node.size() == 1) {
                return NullValue.INSTANCE;
            }
            // 2. 安全类型信封解析
            JsonNode typeNode = node.get(TYPE_FIELD);
            if (typeNode != null && typeNode.isTextual()) {
                String className = typeNode.asText();
                // 集合容器还原
                if (ArrayList.class.getName().equals(className) && node.has(ITEMS_FIELD)) {
                    JsonNode items = node.get(ITEMS_FIELD);
                    List<Object> list = new ArrayList<>(items.size());
                    for (JsonNode item : items) {
                        list.add(decodeNode(item, depth + 1));
                    }
                    return list;
                }
                if (LinkedHashSet.class.getName().equals(className) && node.has(ITEMS_FIELD)) {
                    JsonNode items = node.get(ITEMS_FIELD);
                    Set<Object> set = new LinkedHashSet<>(items.size());
                    for (JsonNode item : items) {
                        set.add(decodeNode(item, depth + 1));
                    }
                    return set;
                }
                if (LinkedHashMap.class.getName().equals(className) && node.has(ENTRIES_FIELD)) {
                    JsonNode entries = node.get(ENTRIES_FIELD);
                    Map<Object, Object> map = new LinkedHashMap<>(entries.size());
                    for (JsonNode entry : entries) {
                        Object k = decodeNode(entry.get("k"), depth + 1);
                        Object v = decodeNode(entry.get("v"), depth + 1);
                        map.put(k, v);
                    }
                    return map;
                }
                // 单值 / POJO 白名单严格校验
                Class<?> targetClass = resolveAllowedClass(className);
                JsonNode valNode = node.get(VALUE_FIELD);
                if (valNode == null || valNode.isNull()) {
                    return null;
                }
                return objectMapper.convertValue(valNode, targetClass);
            }
        }
        // 3. 向下兼容：裸 JSON 标量或历史无信封 JSON 直接按标准类型转换
        return objectMapper.convertValue(node, Object.class);
    }

    private Class<?> resolveAllowedClass(String className) {
        if (!isTypeAllowed(className)) {
            throw new BusinessException(CommonResultCode.FORBIDDEN,
                    "安全缓存反序列化拒绝未授权类型 [" + className + "]，如需放行请将其包前缀加入 ateng.boot.redis.cache.allowed-type-packages");
        }
        try {
            Class<?> clazz = ClassUtils.forName(className, ClassUtils.getDefaultClassLoader());
            if (clazz.isInterface() || java.lang.reflect.Modifier.isAbstract(clazz.getModifiers())) {
                if (!clazz.isEnum() && !clazz.isArray()) {
                    throw new BusinessException(CommonResultCode.FORBIDDEN,
                            "安全缓存反序列化禁止直接实例化接口或抽象类型: " + className);
                }
            }
            return clazz;
        } catch (BusinessException ex) {
            throw ex;
        } catch (ClassNotFoundException | LinkageError ex) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "安全缓存反序列化无法加载目标类型 [" + className + "]", ex);
        }
    }

    private static Class<?> resolveSerializableClass(Class<?> rawClass) {
        // 枚举常量的匿名子类回退为其声明枚举类型
        if (rawClass.getSuperclass() != null && rawClass.getSuperclass().isEnum()) {
            return rawClass.getSuperclass();
        }
        return rawClass;
    }

    private static boolean isDirectJsonScalar(Object value) {
        return value instanceof String
                || value instanceof Boolean
                || value instanceof Integer
                || value instanceof Double;
    }

    private static boolean isSpringNullValue(Object value) {
        return value == NullValue.INSTANCE
                || NullValue.class.getName().equals(value.getClass().getName());
    }

    private static void checkDepth(int depth) {
        if (depth > MAX_NESTING_DEPTH) {
            throw new BusinessException(CommonResultCode.BAD_REQUEST,
                    "安全缓存信封嵌套深度超过允许上限 (" + MAX_NESTING_DEPTH + ")");
        }
    }

    private static List<String> normalizeAllowedPrefixes(Collection<String> configured) {
        Set<String> prefixes = new LinkedHashSet<>();
        prefixes.add(DEFAULT_ALLOWED_FRAMEWORK_PREFIX);
        if (configured != null) {
            for (String item : configured) {
                if (!StringUtils.hasText(item)) {
                    continue;
                }
                String trimmed = item.trim();
                // 防止误配根通配符或空包绕过白名单防线
                if ("*".equals(trimmed) || ".".equals(trimmed)) {
                    continue;
                }
                String normalized = trimmed.endsWith(".") ? trimmed : trimmed + ".";
                boolean blocked = false;
                for (String danger : BLOCKED_GADGET_PREFIXES) {
                    if (normalized.startsWith(danger) || danger.startsWith(normalized)) {
                        blocked = true;
                        break;
                    }
                }
                if (!blocked) {
                    prefixes.add(normalized);
                }
            }
        }
        return Collections.unmodifiableList(new ArrayList<>(prefixes));
    }
}
