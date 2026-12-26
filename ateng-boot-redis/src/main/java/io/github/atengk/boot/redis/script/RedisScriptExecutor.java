package io.github.atengk.boot.redis.script;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.util.Assert;
import org.springframework.util.StreamUtils;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

/**
 * 受管原子 Lua 脚本执行器
 * <p>
 * 提供内联与 Classpath 脚本加载（含路径穿越防卫）、有界 LRU SHA1 预编译缓存（防动态拼装脚本 OOM）、
 * 智能参数编码（标量直走 UTF-8 纯字符串彻底消除双引号陷阱，复杂对象走纯明文 JSON）以及 {@link Class} / {@link TypeReference} 强类型结果转换。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
public class RedisScriptExecutor {

    /**
     * 默认预编译脚本最大缓存容量
     */
    public static final int DEFAULT_MAX_CACHE_SIZE = 1024;

    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectMapper objectMapper;
    private final RedisSerializer<Object> smartArgsSerializer;
    private final RedisSerializer<Object> stringArgsSerializer;
    private final ConcurrentLruCache<String, RedisScript<?>> scriptCache;
    private final ConcurrentLruCache<Class<?>, RedisSerializer<?>> resultSerializerCache;

    public RedisScriptExecutor(RedisTemplate<String, Object> redisTemplate) {
        this(redisTemplate, RedisSerializerFactory.sharedSafeObjectMapper(), DEFAULT_MAX_CACHE_SIZE);
    }

    public RedisScriptExecutor(RedisTemplate<String, Object> redisTemplate, ObjectMapper objectMapper) {
        this(redisTemplate, objectMapper, DEFAULT_MAX_CACHE_SIZE);
    }

    public RedisScriptExecutor(RedisTemplate<String, Object> redisTemplate,
                               ObjectMapper objectMapper,
                               int maxCacheSize) {
        Assert.notNull(redisTemplate, "redisTemplate must not be null");
        Assert.notNull(objectMapper, "objectMapper must not be null");
        Assert.isTrue(maxCacheSize > 0, "maxCacheSize must be greater than 0");
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.smartArgsSerializer = new SmartScriptArgsSerializer(objectMapper);
        this.stringArgsSerializer = new StringArgsSerializer();
        this.scriptCache = new ConcurrentLruCache<>(maxCacheSize);
        this.resultSerializerCache = new ConcurrentLruCache<>(256);
    }

    // ==================== 1. 内联与 Classpath 强类型执行 ====================

    /**
     * 执行内联 Lua 脚本并自动将结果反序列化为指定类型（默认智能参数编码：标量纯字符串，复杂对象纯明文 JSON）
     */
    @SuppressWarnings("unchecked")
    public <T> T execute(String scriptContent, Class<T> resultType, List<String> keys, Object... args) {
        Assert.hasText(scriptContent, "scriptContent must not be blank");
        Assert.notNull(resultType, "resultType must not be null");

        if (Integer.class.equals(resultType)) {
            Long longVal = execute(scriptContent, Long.class, keys, args);
            return (T) (longVal != null ? Integer.valueOf(Math.toIntExact(longVal)) : null);
        }

        String cacheKey = "inline:" + resultType.getName() + ":" + sha1(scriptContent);
        RedisScript<T> script = getOrCreateScript(cacheKey, scriptContent, resultType);
        RedisSerializer<T> resultSerializer = resolveResultSerializer(resultType);
        return execute(script, smartArgsSerializer, resultSerializer, keys, args);
    }

    /**
     * 执行内联 Lua 脚本并反序列化为复杂泛型类型（如 {@code List<OrderVO>}）
     */
    public <T> T execute(String scriptContent, TypeReference<T> typeReference, List<String> keys, Object... args) {
        Assert.notNull(typeReference, "typeReference must not be null");
        String rawJson = execute(scriptContent, String.class, keys, args);
        return parseTypeReference(rawJson, typeReference);
    }

    /**
     * 显式以纯 UTF-8 字符串参数编码执行内联 Lua 脚本（所有参数经 {@code String.valueOf} 转为无引号字符串）
     */
    @SuppressWarnings("unchecked")
    public <T> T executeWithStringArgs(String scriptContent, Class<T> resultType, List<String> keys, Object... args) {
        Assert.hasText(scriptContent, "scriptContent must not be blank");
        Assert.notNull(resultType, "resultType must not be null");

        if (Integer.class.equals(resultType)) {
            Long longVal = executeWithStringArgs(scriptContent, Long.class, keys, args);
            return (T) (longVal != null ? Integer.valueOf(Math.toIntExact(longVal)) : null);
        }

        String cacheKey = "inline:" + resultType.getName() + ":" + sha1(scriptContent);
        RedisScript<T> script = getOrCreateScript(cacheKey, scriptContent, resultType);
        RedisSerializer<T> resultSerializer = resolveResultSerializer(resultType);
        return execute(script, stringArgsSerializer, resultSerializer, keys, args);
    }

    /**
     * 执行 Classpath 路径下的 Lua 脚本并自动将结果反序列化为指定类型
     */
    @SuppressWarnings("unchecked")
    public <T> T executeClasspath(String classpathLocation, Class<T> resultType, List<String> keys, Object... args) {
        Assert.hasText(classpathLocation, "classpathLocation must not be blank");
        Assert.notNull(resultType, "resultType must not be null");

        if (Integer.class.equals(resultType)) {
            Long longVal = executeClasspath(classpathLocation, Long.class, keys, args);
            return (T) (longVal != null ? Integer.valueOf(Math.toIntExact(longVal)) : null);
        }

        String cleanLocation = cleanClasspathLocation(classpathLocation);
        String cacheKey = "classpath:" + resultType.getName() + ":" + cleanLocation;
        RedisScript<T> script = getOrCreateScript(cacheKey, () -> resolveScriptContentFromClasspath(cleanLocation), resultType);
        RedisSerializer<T> resultSerializer = resolveResultSerializer(resultType);
        return execute(script, smartArgsSerializer, resultSerializer, keys, args);
    }

    /**
     * 执行 Classpath 路径下的 Lua 脚本并反序列化为复杂泛型类型
     */
    public <T> T executeClasspath(String classpathLocation, TypeReference<T> typeReference, List<String> keys, Object... args) {
        Assert.notNull(typeReference, "typeReference must not be null");
        String rawJson = executeClasspath(classpathLocation, String.class, keys, args);
        return parseTypeReference(rawJson, typeReference);
    }

    /**
     * 显式以纯 UTF-8 字符串参数编码执行 Classpath 路径下的 Lua 脚本
     */
    @SuppressWarnings("unchecked")
    public <T> T executeClasspathWithStringArgs(String classpathLocation, Class<T> resultType, List<String> keys, Object... args) {
        Assert.hasText(classpathLocation, "classpathLocation must not be blank");
        Assert.notNull(resultType, "resultType must not be null");

        if (Integer.class.equals(resultType)) {
            Long longVal = executeClasspathWithStringArgs(classpathLocation, Long.class, keys, args);
            return (T) (longVal != null ? Integer.valueOf(Math.toIntExact(longVal)) : null);
        }

        String cleanLocation = cleanClasspathLocation(classpathLocation);
        String cacheKey = "classpath:" + resultType.getName() + ":" + cleanLocation;
        RedisScript<T> script = getOrCreateScript(cacheKey, () -> resolveScriptContentFromClasspath(cleanLocation), resultType);
        RedisSerializer<T> resultSerializer = resolveResultSerializer(resultType);
        return execute(script, stringArgsSerializer, resultSerializer, keys, args);
    }

    /**
     * 预加载 Lua 脚本至 Redis 服务端脚本缓存并返回其 SHA1 摘要 (SCRIPT LOAD)
     *
     * @param scriptContent Lua 脚本文本
     * @return Redis 服务端返回的 SHA1 摘要
     */
    public String scriptLoad(String scriptContent) {
        Assert.hasText(scriptContent, "scriptContent must not be blank");
        try {
            byte[] scriptBytes = scriptContent.getBytes(StandardCharsets.UTF_8);
            String sha1 = redisTemplate.execute((RedisCallback<String>) connection ->
                    connection.scriptingCommands().scriptLoad(scriptBytes));
            return sha1 != null ? sha1 : sha1(scriptContent);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "预加载 Redis Lua 脚本失败: " + e.getMessage(), e);
        }
    }

    /**
     * 执行指定 RedisScript 实例
     */
    public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
        Assert.notNull(script, "script must not be null");
        RedisSerializer<T> resultSerializer = resolveResultSerializer(script.getResultType());
        return execute(script, smartArgsSerializer, resultSerializer, keys, args);
    }

    /**
     * 底层执行方法，支持显式传入参数与返回值序列化器并完成异常体系受控转译
     */
    @SuppressWarnings("unchecked")
    public <T> T execute(RedisScript<T> script, RedisSerializer<?> argsSerializer, RedisSerializer<T> resultSerializer,
                         List<String> keys, Object... args) {
        Assert.notNull(script, "script must not be null");
        List<String> safeKeys = keys != null ? keys : Collections.emptyList();
        Object[] safeArgs = args != null ? args : new Object[0];

        try {
            if (argsSerializer == null && resultSerializer == null) {
                return redisTemplate.execute(script, safeKeys, safeArgs);
            }
            RedisSerializer<?> effectiveArgsSerializer = argsSerializer != null
                    ? argsSerializer
                    : smartArgsSerializer;
            RedisSerializer<T> effectiveResultSerializer = resultSerializer != null
                    ? resultSerializer
                    : (RedisSerializer<T>) redisTemplate.getValueSerializer();
            return redisTemplate.execute(script, effectiveArgsSerializer, effectiveResultSerializer, safeKeys, safeArgs);
        } catch (IllegalArgumentException | ArithmeticException | BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "执行 Redis Lua 脚本异常: " + e.getMessage(), e);
        }
    }

    // ==================== 2. 缓存运维查询 ====================

    public int getCacheSize() {
        return scriptCache.size();
    }

    public void clearCache() {
        scriptCache.clear();
    }

    public boolean containsCachedInlineScript(String scriptContent, Class<?> resultType) {
        if (!StringUtils.hasText(scriptContent) || resultType == null) {
            return false;
        }
        String cacheKey = "inline:" + resultType.getName() + ":" + sha1(scriptContent);
        return scriptCache.containsKey(cacheKey);
    }

    public boolean containsCachedClasspathScript(String classpathLocation, Class<?> resultType) {
        if (!StringUtils.hasText(classpathLocation) || resultType == null) {
            return false;
        }
        String cleanLocation = cleanClasspathLocation(classpathLocation);
        String cacheKey = "classpath:" + resultType.getName() + ":" + cleanLocation;
        return scriptCache.containsKey(cacheKey);
    }

    // ==================== 内部辅助方法 ====================

    private <T> RedisScript<T> getOrCreateScript(String cacheKey, String scriptContent, Class<T> resultType) {
        return getOrCreateScript(cacheKey, () -> scriptContent, resultType);
    }

    @SuppressWarnings("unchecked")
    private <T> RedisScript<T> getOrCreateScript(String cacheKey, Supplier<String> scriptContentSupplier, Class<T> resultType) {
        return (RedisScript<T>) scriptCache.computeIfAbsent(cacheKey, k -> {
            DefaultRedisScript<T> script = new DefaultRedisScript<>();
            script.setScriptText(scriptContentSupplier.get());
            if (!Void.class.equals(resultType)) {
                script.setResultType(resultType);
            }
            return script;
        });
    }

    @SuppressWarnings("unchecked")
    private <T> RedisSerializer<T> resolveResultSerializer(Class<T> resultType) {
        if (resultType == null || Void.class.equals(resultType)) {
            return null;
        }
        if (Long.class.equals(resultType) || Boolean.class.equals(resultType) || List.class.isAssignableFrom(resultType)) {
            return null;
        }
        if (String.class.equals(resultType)) {
            return (RedisSerializer<T>) StringRedisSerializer.UTF_8;
        }
        return (RedisSerializer<T>) resultSerializerCache.computeIfAbsent(resultType,
                clazz -> new Jackson2JsonRedisSerializer<>(objectMapper, clazz));
    }

    private <T> T parseTypeReference(String rawJson, TypeReference<T> typeReference) {
        if (rawJson == null || rawJson.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(rawJson, typeReference);
        } catch (Exception e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "Redis Lua 脚本返回值泛型反序列化失败: " + e.getMessage(), e);
        }
    }

    private String cleanClasspathLocation(String location) {
        Assert.hasText(location, "classpathLocation must not be blank");
        String path = location.trim();
        if (path.startsWith("classpath:")) {
            path = path.substring("classpath:".length());
        }
        // 严格防卫路径穿越与宿主反斜杠污染
        if (path.contains("\\") || path.contains("\0")) {
            throw new IllegalArgumentException("非法的 Lua 脚本 classpath 路径: " + location);
        }
        for (String segment : path.split("/")) {
            if ("..".equals(segment)) {
                throw new IllegalArgumentException("禁止在 Lua 脚本 classpath 路径中使用 '..' 穿越符: " + location);
            }
        }
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        Assert.hasText(path, "classpathLocation must not be blank");
        return path;
    }

    private String resolveScriptContentFromClasspath(String cleanLocation) {
        ClassPathResource resource = new ClassPathResource(cleanLocation);
        if (!resource.exists()) {
            throw new IllegalArgumentException("Lua 脚本文件在 classpath 下不存在: " + cleanLocation);
        }
        try (InputStream is = resource.getInputStream()) {
            return StreamUtils.copyToString(is, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "读取 classpath 下 Lua 脚本失败: " + cleanLocation, e);
        }
    }

    private static String sha1(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 algorithm not available", e);
        }
    }

    /**
     * 智能参数编码器：标量（String/Number/Boolean/Char/Enum）直出无引号 UTF-8 字节，复杂 POJO/集合走纯明文 JSON
     */
    private static final class SmartScriptArgsSerializer implements RedisSerializer<Object> {

        private final ObjectMapper mapper;

        private SmartScriptArgsSerializer(ObjectMapper mapper) {
            this.mapper = mapper;
        }

        @Override
        public byte[] serialize(Object value) throws SerializationException {
            if (value == null) {
                return new byte[0];
            }
            if (value instanceof byte[] bytes) {
                return bytes;
            }
            if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean || value instanceof Character) {
                return value.toString().getBytes(StandardCharsets.UTF_8);
            }
            if (value instanceof Enum<?> enumVal) {
                return enumVal.name().getBytes(StandardCharsets.UTF_8);
            }
            try {
                return mapper.writeValueAsBytes(value);
            } catch (Exception e) {
                throw new SerializationException("序列化 Lua 脚本复杂参数失败: " + e.getMessage(), e);
            }
        }

        @Override
        public Object deserialize(byte[] bytes) throws SerializationException {
            if (bytes == null || bytes.length == 0) {
                return null;
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /**
     * 纯字符串参数编码器：任意非空入参经 {@code String.valueOf} 转为 UTF-8 字节
     */
    private static final class StringArgsSerializer implements RedisSerializer<Object> {

        @Override
        public byte[] serialize(Object value) throws SerializationException {
            if (value == null) {
                return new byte[0];
            }
            if (value instanceof byte[] bytes) {
                return bytes;
            }
            return String.valueOf(value).getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public Object deserialize(byte[] bytes) throws SerializationException {
            if (bytes == null || bytes.length == 0) {
                return null;
            }
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }
}
