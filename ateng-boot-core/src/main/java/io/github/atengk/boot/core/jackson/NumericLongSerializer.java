package io.github.atengk.boot.core.jackson;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.type.WritableTypeId;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.jsonFormatVisitors.JsonFormatVisitorWrapper;
import com.fasterxml.jackson.databind.jsontype.TypeSerializer;
import com.fasterxml.jackson.databind.ser.std.NumberSerializer;
import com.fasterxml.jackson.databind.ser.std.StdScalarSerializer;

import java.io.IOException;
import java.io.Serial;
import java.math.BigDecimal;
import java.math.BigInteger;

/**
 * 数值保真长整型 Jackson 序列化器
 * 始终将 Long、long 及 BigInteger 等数值按 JSON number 原样输出，用于覆盖全局 longToString 策略；
 * 继承 {@link StdScalarSerializer} 以兼容 Jackson DefaultTyping 多态类型序列化（{@code serializeWithType}）
 *
 * @author Ateng
 * @since 2026-11-22
 */
public class NumericLongSerializer extends StdScalarSerializer<Number> {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 共享无状态单例实例
     */
    public static final NumericLongSerializer INSTANCE = new NumericLongSerializer();

    /**
     * 公开无参构造方法，供 Jackson @JsonSerialize(using = NumericLongSerializer.class) 反射实例化
     */
    public NumericLongSerializer() {
        super(Number.class);
    }

    @Override
    public void serialize(Number value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
        if (value == null) {
            gen.writeNull();
            return;
        }
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            gen.writeNumber(value.longValue());
            return;
        }
        if (value instanceof BigInteger bigInteger) {
            gen.writeNumber(bigInteger);
            return;
        }
        NumberSerializer.instance.serialize(value, gen, serializers);
    }

    @Override
    public void serializeWithType(Number value, JsonGenerator gen, SerializerProvider provider, TypeSerializer typeSer) throws IOException {
        JsonToken shape = (value instanceof Double || value instanceof Float || value instanceof BigDecimal)
                ? JsonToken.VALUE_NUMBER_FLOAT
                : JsonToken.VALUE_NUMBER_INT;
        WritableTypeId typeIdDef = typeSer.writeTypePrefix(gen, typeSer.typeId(value, shape));
        serialize(value, gen, provider);
        typeSer.writeTypeSuffix(gen, typeIdDef);
    }

    @Override
    public void acceptJsonFormatVisitor(JsonFormatVisitorWrapper visitor, JavaType typeHint) throws JsonMappingException {
        Class<?> rawClass = typeHint != null ? typeHint.getRawClass() : null;
        if (BigInteger.class.equals(rawClass)) {
            visitIntFormat(visitor, typeHint, JsonParser.NumberType.BIG_INTEGER);
            return;
        }
        if (Long.class.equals(rawClass) || long.class.equals(rawClass)) {
            visitIntFormat(visitor, typeHint, JsonParser.NumberType.LONG);
            return;
        }
        if (Integer.class.equals(rawClass) || int.class.equals(rawClass)
                || Short.class.equals(rawClass) || short.class.equals(rawClass)
                || Byte.class.equals(rawClass) || byte.class.equals(rawClass)) {
            visitIntFormat(visitor, typeHint, JsonParser.NumberType.INT);
            return;
        }
        NumberSerializer.instance.acceptJsonFormatVisitor(visitor, typeHint);
    }
}
