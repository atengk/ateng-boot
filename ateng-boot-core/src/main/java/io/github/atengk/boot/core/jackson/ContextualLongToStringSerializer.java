package io.github.atengk.boot.core.jackson;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.ContextualSerializer;
import com.fasterxml.jackson.databind.ser.std.StdScalarSerializer;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;

import java.io.IOException;
import java.io.Serial;

/**
 * 上下文感知的长整型转字符串 Jackson 序列化器
 * 默认将 Long、long 与 BigInteger 序列化为 JSON string（防前端 53 位精度丢失）；
 * 继承 {@link StdScalarSerializer} 原生支持多态类型标识（如 Redisson {@code JsonJacksonCodec} 启用 DefaultTyping 时的 {@code serializeWithType}）；
 * 当字段或类型声明 {@code @JsonFormat(shape = JsonFormat.Shape.NUMBER)} 或 {@code NUMBER_INT} 时，
 * 自动让位给 {@link NumericLongSerializer} 输出 JSON number。
 * <p>
 * 注册提示：注册至 {@code SimpleModule} 时必须显式指定目标数值类型（如 {@code addSerializer(Long.class, INSTANCE)}），
 * 切勿使用无类型单参重载以免泛化覆盖 {@code Object.class}。
 *
 * @author Ateng
 * @since 2026-11-22
 */
public class ContextualLongToStringSerializer extends StdScalarSerializer<Object> implements ContextualSerializer {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 共享无状态单例实例
     */
    public static final ContextualLongToStringSerializer INSTANCE = new ContextualLongToStringSerializer();

    /**
     * 默认无参构造
     */
    public ContextualLongToStringSerializer() {
        super(Object.class);
    }

    /**
     * 指定目标处理类型的受保护构造方法
     *
     * @param handledType 目标数值类型（如 {@code Long.class}）
     */
    protected ContextualLongToStringSerializer(Class<?> handledType) {
        super(handledType, false);
    }

    @Override
    public void serialize(Object value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
        if (value == null) {
            gen.writeNull();
            return;
        }
        ToStringSerializer.instance.serialize(value, gen, serializers);
    }

    @Override
    public JsonSerializer<?> createContextual(SerializerProvider prov, BeanProperty property) throws JsonMappingException {
        Class<?> rawType = resolveTargetType(property);
        JsonFormat.Value format = findFormatOverrides(prov, property, rawType);
        if (isNumericShape(format)) {
            return NumericLongSerializer.INSTANCE;
        }
        if (property != null && property.getType() != null && property.getType().isContainerType()) {
            JavaType contentType = property.getType().getContentType();
            if (contentType != null) {
                JsonFormat.Value contentFormat = prov.getDefaultPropertyFormat(contentType.getRawClass());
                if (isNumericShape(contentFormat)) {
                    return NumericLongSerializer.INSTANCE;
                }
            }
        }
        return this;
    }

    private Class<?> resolveTargetType(BeanProperty property) {
        if (property != null && property.getType() != null) {
            return property.getType().getRawClass();
        }
        Class<?> type = handledType();
        return (type == null || type == Object.class) ? Long.class : type;
    }

    private static boolean isNumericShape(JsonFormat.Value format) {
        if (format == null) {
            return false;
        }
        JsonFormat.Shape shape = format.getShape();
        return shape == JsonFormat.Shape.NUMBER || shape == JsonFormat.Shape.NUMBER_INT;
    }
}
