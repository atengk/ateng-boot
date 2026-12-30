package io.github.atengk.boot.redis.serializer;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.constant.DatePattern;
import io.github.atengk.boot.core.util.JsonUtil;
import org.redisson.client.codec.Codec;
import org.springframework.data.redis.serializer.Jackson2JsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;

import java.util.Collection;

/**
 * 安全的 Redis 纯净明文 JSON 序列化器工厂
 * <p>
 * 统一提供无 {@code @class} 多态污染、剥离 {@code @FieldSensitive} 脱敏注解（严守 ADR-0012 内存真明文不变量）
 * 且保留 {@code Long}/{@code BigInteger} 原生 JSON 数值精度（兼容读取历史字符串数字）的 {@link ObjectMapper} 与序列化器构建门面。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public final class RedisSerializerFactory {

    public static final String DEFAULT_DATE_TIME_FORMAT = DatePattern.NORM_DATETIME_PATTERN;
    public static final String DEFAULT_DATE_FORMAT = DatePattern.NORM_DATE_PATTERN;
    public static final String DEFAULT_TIME_FORMAT = DatePattern.NORM_TIME_PATTERN;
    public static final String DEFAULT_TIME_ZONE = DatePattern.DEFAULT_TIME_ZONE;

    /**
     * 共享只读的纯明文安全存储 ObjectMapper（避免重复构造沉重的序列化器元数据缓存）
     */
    private static final ObjectMapper SHARED_SAFE_OBJECT_MAPPER = createSafeObjectMapper();

    private RedisSerializerFactory() {
    }

    /**
     * 构建预配置好的纯净明文 JSON 序列化器
     *
     * @return Redis 序列化器
     */
    public static RedisSerializer<Object> createJsonSerializer() {
        return createJsonSerializer(SHARED_SAFE_OBJECT_MAPPER);
    }

    /**
     * 基于指定安全 {@link ObjectMapper} 构建纯净明文 JSON 序列化器
     *
     * @param objectMapper 预配置的安全 ObjectMapper（为 null 时使用共享默认实例）
     * @return Redis 序列化器
     */
    public static RedisSerializer<Object> createJsonSerializer(ObjectMapper objectMapper) {
        ObjectMapper effective = objectMapper != null ? objectMapper : SHARED_SAFE_OBJECT_MAPPER;
        return new Jackson2JsonRedisSerializer<>(effective, Object.class);
    }

    /**
     * 构建面向 Spring Cache 的递归白名单安全类型信封序列化器
     *
     * @param objectMapper        纯明文安全 ObjectMapper（为 null 时使用共享默认实例）
     * @param typeEnvelopeEnabled 是否开启复杂对象安全类型信封
     * @param allowedPackages     允许反序列化的业务包前缀集合
     * @return 安全缓存信封序列化器
     */
    public static SafeCacheEnvelopeSerializer createCacheEnvelopeSerializer(ObjectMapper objectMapper,
                                                                            boolean typeEnvelopeEnabled,
                                                                            Collection<String> allowedPackages) {
        ObjectMapper effective = objectMapper != null ? objectMapper : SHARED_SAFE_OBJECT_MAPPER;
        return new SafeCacheEnvelopeSerializer(effective, typeEnvelopeEnabled, allowedPackages);
    }

    /**
     * 构建零 {@code @class} 污染的 Redisson 安全 JSON 编解码器
     *
     * @return 安全的 Redisson Codec 实例
     */
    public static Codec createRedissonCodec() {
        return new SafeJsonJacksonCodec(SHARED_SAFE_OBJECT_MAPPER);
    }

    /**
     * 基于指定 {@link ObjectMapper} 构建零 {@code @class} 污染的 Redisson 安全 JSON 编解码器
     *
     * @param objectMapper 安全 ObjectMapper（为 null 时使用共享默认实例）
     * @return 安全的 Redisson Codec 实例
     */
    public static Codec createRedissonCodec(ObjectMapper objectMapper) {
        return new SafeJsonJacksonCodec(objectMapper != null ? objectMapper : SHARED_SAFE_OBJECT_MAPPER);
    }

    /**
     * 获取标准 UTF-8 字符串序列化器
     *
     * @return 字符串 Redis 序列化器
     */
    public static RedisSerializer<String> stringSerializer() {
        return RedisSerializer.string();
    }

    /**
     * 获取共享的纯明文安全存储 {@link ObjectMapper}（仅供内部只读序列化/反序列化，严禁修改其配置）
     *
     * @return 共享只读安全 ObjectMapper
     */
    public static ObjectMapper sharedSafeObjectMapper() {
        return SHARED_SAFE_OBJECT_MAPPER;
    }

    /**
     * 创建独立的安全、纯净明文且无 {@code @class} 污染的 {@link ObjectMapper} 实例
     * <p>
     * 委托 {@link JsonUtil#createCloneObjectMapper()}：保留东八区与 JSR-310 规范日期格式，
     * 过滤 {@code @FieldSensitive} 脱敏器以恪守 ADR-0012 内存真明文不变量，
     * 并保留 {@code Long}/{@code BigInteger} 原生 JSON 数值类型（同时无缝向下兼容读取历史字符串数字）。
     * </p>
     *
     * @return 预配置的独立 ObjectMapper 实例
     */
    public static ObjectMapper createSafeObjectMapper() {
        return JsonUtil.createCloneObjectMapper();
    }
}
