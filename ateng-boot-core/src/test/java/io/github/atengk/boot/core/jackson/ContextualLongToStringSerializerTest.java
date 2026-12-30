package io.github.atengk.boot.core.jackson;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.jsontype.impl.LaissezFaireSubTypeValidator;
import com.fasterxml.jackson.databind.module.SimpleModule;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Jackson 长整型序列化器与视图层动态脱敏序列化器单元测试
 * 覆盖 {@link ContextualLongToStringSerializer}、{@link NumericLongSerializer} 与 {@link SensitiveJsonSerializer}
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("Jackson 数值保真与敏感脱敏序列化器测试")
class ContextualLongToStringSerializerTest {

    static class OrderPayload {
        public Long id;

        @JsonFormat(shape = JsonFormat.Shape.NUMBER)
        public Long totalCount;

        @JsonSerialize(using = NumericLongSerializer.class)
        public Long elapsedMs;

        public BigInteger bigSeq;
    }

    static class CustomerMaskPayload {
        @FieldSensitive(SensitiveType.MOBILE_PHONE)
        public String phone;

        @FieldSensitive(SensitiveType.EMAIL)
        public String email;

        @FieldSensitive(value = SensitiveType.KEEP_HEAD_TAIL, keepHead = 2, keepTail = 2, maskChar = '#')
        public String customToken;

        @FieldSensitive(SensitiveType.PASSWORD)
        public String emptyPassword;
    }

    @Test
    @DisplayName("默认将 Long 与 BigInteger 输出为字符串，同时尊重 @JsonFormat(NUMBER) 与 @JsonSerialize(NumericLongSerializer)")
    void shouldRespectContextualNumericShapeAndNumericLongSerializer() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        SimpleModule module = new SimpleModule();
        module.addSerializer(Long.class, ContextualLongToStringSerializer.INSTANCE);
        module.addSerializer(Long.TYPE, ContextualLongToStringSerializer.INSTANCE);
        module.addSerializer(BigInteger.class, ContextualLongToStringSerializer.INSTANCE);
        mapper.registerModule(module);

        OrderPayload payload = new OrderPayload();
        payload.id = 900719925474099312L;
        payload.totalCount = 42L;
        payload.elapsedMs = 128L;
        payload.bigSeq = new BigInteger("1234567890123456789012345");

        String json = mapper.writeValueAsString(payload);
        assertThat(json)
                .contains("\"id\":\"900719925474099312\"")
                .contains("\"totalCount\":42")
                .contains("\"elapsedMs\":128")
                .contains("\"bigSeq\":\"1234567890123456789012345\"");
    }

    @Test
    @DisplayName("开启多态 DefaultTyping 时 NumericLongSerializer 与 ContextualLongToStringSerializer 支持 serializeWithType")
    void shouldSupportPolymorphicDefaultTyping() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        SimpleModule module = new SimpleModule();
        module.addSerializer(Long.class, ContextualLongToStringSerializer.INSTANCE);
        module.addSerializer(Long.TYPE, ContextualLongToStringSerializer.INSTANCE);
        mapper.registerModule(module);
        mapper.activateDefaultTyping(LaissezFaireSubTypeValidator.instance, ObjectMapper.DefaultTyping.NON_FINAL, JsonTypeInfo.As.PROPERTY);

        OrderPayload payload = new OrderPayload();
        payload.id = 100001L;
        payload.totalCount = 9L;
        payload.elapsedMs = 15L;

        String json = mapper.writeValueAsString(payload);
        assertThat(json)
                .contains("\"id\":\"100001\"")
                .contains("\"totalCount\":9")
                .contains("\"elapsedMs\":15");
    }

    @Test
    @DisplayName("SensitiveJsonSerializer 视图层按注解动态掩码且不破坏内存真明文")
    void shouldMaskSensitiveFieldsWithoutMutatingInMemoryPlaintext() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        CustomerMaskPayload payload = new CustomerMaskPayload();
        payload.phone = "13812345678";
        payload.email = "a@example.com";
        payload.customToken = "AB123456CD";
        payload.emptyPassword = "";

        String json = mapper.writeValueAsString(payload);
        assertThat(json)
                .contains("\"phone\":\"138****5678\"")
                .contains("\"email\":\"*@example.com\"")
                .contains("\"customToken\":\"AB######CD\"")
                .contains("\"emptyPassword\":\"\"");

        // 严格守卫内存真明文不变量
        assertThat(payload.phone).isEqualTo("13812345678");
        assertThat(payload.email).isEqualTo("a@example.com");
        assertThat(payload.customToken).isEqualTo("AB123456CD");
    }
}
