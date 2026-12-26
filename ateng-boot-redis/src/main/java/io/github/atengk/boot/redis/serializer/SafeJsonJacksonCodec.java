package io.github.atengk.boot.redis.serializer;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.redisson.codec.JsonJacksonCodec;

/**
 * 零 {@code @class} 多态污染的安全 Redisson JSON 编解码器
 * <p>
 * Redisson 原生 {@link JsonJacksonCodec} 在构造器内会无条件调用 {@link #initTypeInclusion(ObjectMapper)}
 * 强制激活 {@code DefaultTyping.NON_FINAL + JsonTypeInfo.Id.CLASS}，引入任意类反序列化 RCE 与跨服务类路径耦合隐患。
 * 本实现通过覆写 {@link #initTypeInclusion(ObjectMapper)} 为空操作彻底切除 {@code @class} 写入，
 * 并保持标准的 getter/setter/record 序列化能力与纯明文不变量。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-26
 */
public class SafeJsonJacksonCodec extends JsonJacksonCodec {

    /**
     * 使用默认纯明文安全 {@link ObjectMapper} 构造零 {@code @class} 编解码器
     */
    public SafeJsonJacksonCodec() {
        super(RedisSerializerFactory.createSafeObjectMapper(), true);
    }

    /**
     * 使用指定 {@link ObjectMapper} 构造零 {@code @class} 编解码器（内部安全拷贝，不污染外部实例）
     *
     * @param objectMapper 源 ObjectMapper（为 null 时使用默认安全副本）
     */
    public SafeJsonJacksonCodec(ObjectMapper objectMapper) {
        super(objectMapper != null ? objectMapper : RedisSerializerFactory.createSafeObjectMapper(), true);
    }

    /**
     * 遵循 Redisson 动态类加载器构造器契约
     *
     * @param classLoader 类加载器
     */
    public SafeJsonJacksonCodec(ClassLoader classLoader) {
        super(createObjectMapper(classLoader, RedisSerializerFactory.createSafeObjectMapper()), false);
    }

    /**
     * 遵循 Redisson 编解码器克隆构造器契约
     *
     * @param classLoader 类加载器
     * @param codec       源编解码器实例
     */
    public SafeJsonJacksonCodec(ClassLoader classLoader, SafeJsonJacksonCodec codec) {
        super(createObjectMapper(classLoader,
                codec != null ? codec.getObjectMapper().copy() : RedisSerializerFactory.createSafeObjectMapper()), false);
    }

    @Override
    protected void init(ObjectMapper objectMapper) {
        // 仅设置非空包含策略，保留标准 getter/setter/record 序列化语义，避免强制覆写字段可见性破坏复杂对象
        objectMapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
    }

    @Override
    protected void initTypeInclusion(ObjectMapper mapObjectMapper) {
        // 严格禁止开启 DefaultTyping / @class，根治 Jackson 多态反序列化 CVE 与跨服务类名耦合
    }
}
