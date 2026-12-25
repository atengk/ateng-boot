package io.github.atengk.boot.core.jackson;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.ContextualSerializer;
import com.fasterxml.jackson.databind.ser.std.StdScalarSerializer;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;

import java.io.IOException;
import java.io.Serial;

/**
 * 敏感数据出界动态脱敏 Jackson 序列化器
 * 基于 ContextualSerializer 动态感知字段级 @FieldSensitive 注解配置，在写出 JSON 时执行动态掩码；
 * 继承 {@link StdScalarSerializer} 以兼容 Jackson DefaultTyping 多态类型序列化（{@code serializeWithType}）；
 * 绝不修改 Java 内存实体的字段值，彻底消除内存脏数据与误写回风险，恪守 ADR-0012 内存真明文原则
 *
 * @author Ateng
 * @since 2026-10-17
 */
public class SensitiveJsonSerializer extends StdScalarSerializer<String> implements ContextualSerializer {

    @Serial
    private static final long serialVersionUID = 1L;

    private final SensitiveType type;
    private final int startInclude;
    private final int endExclude;
    private final int keepHead;
    private final int keepTail;
    private final char maskChar;

    /**
     * 默认无参构造（供 Jackson 注解反射实例化使用）
     */
    public SensitiveJsonSerializer() {
        this(SensitiveType.CUSTOM, 0, 0, 0, 0, '*');
    }

    /**
     * 基于脱敏策略与参数构造上下文绑定序列化器实例
     *
     * @param type         脱敏规则类型
     * @param startInclude 自定义掩码起始包含下标
     * @param endExclude   自定义掩码结束排除下标
     * @param keepHead     头部保留字符数
     * @param keepTail     尾部保留字符数
     * @param maskChar     掩码字符
     */
    public SensitiveJsonSerializer(SensitiveType type, int startInclude, int endExclude, int keepHead, int keepTail, char maskChar) {
        super(String.class);
        this.type = type != null ? type : SensitiveType.CUSTOM;
        this.startInclude = startInclude;
        this.endExclude = endExclude;
        this.keepHead = keepHead;
        this.keepTail = keepTail;
        this.maskChar = maskChar;
    }

    @Override
    public void serialize(String value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
        if (value == null) {
            gen.writeNull();
            return;
        }
        gen.writeString(mask(value));
    }

    @Override
    public JsonSerializer<?> createContextual(SerializerProvider prov, BeanProperty property) throws JsonMappingException {
        if (property == null) {
            return this;
        }
        JavaType propertyType = property.getType();
        // 非 String 字段安全回退至对应类型默认序列化器，且不传 property 防止递归触发自身
        if (propertyType == null || !propertyType.isTypeOrSubTypeOf(String.class)) {
            return propertyType != null ? prov.findValueSerializer(propertyType, null) : prov.findNullValueSerializer(null);
        }
        FieldSensitive sensitive = property.getAnnotation(FieldSensitive.class);
        if (sensitive == null) {
            sensitive = property.getContextAnnotation(FieldSensitive.class);
        }
        if (sensitive != null) {
            return new SensitiveJsonSerializer(
                    sensitive.value(),
                    sensitive.startInclude(),
                    sensitive.endExclude(),
                    sensitive.keepHead(),
                    sensitive.keepTail(),
                    sensitive.maskChar()
            );
        }
        return prov.findValueSerializer(propertyType, null);
    }

    /**
     * 根据配置的脱敏类型调用 SensitiveType 执行动态掩码转换
     *
     * @param value 原始真实明文字符串
     * @return 掩码后的字符串
     */
    public String mask(String value) {
        return type.mask(value, startInclude, endExclude, keepHead, keepTail, maskChar);
    }
}
