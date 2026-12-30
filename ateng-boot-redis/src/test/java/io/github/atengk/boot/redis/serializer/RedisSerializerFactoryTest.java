package io.github.atengk.boot.redis.serializer;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.serializer.RedisSerializer;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Redis 纯净明文安全序列化工厂与零 @class Redisson Codec 单元测试
 *
 * @author Ateng
 * @since 2026-10-16
 */
@DisplayName("RedisSerializerFactory 单元测试")
class RedisSerializerFactoryTest {

    static class UserDemo {
        private Long id;
        private BigInteger bigId;
        private String username;
        @FieldSensitive(SensitiveType.MOBILE_PHONE)
        private String mobile;
        private LocalDateTime createTime;
        private LocalDate birthDate;
        private LocalTime checkinTime;

        public UserDemo() {
        }

        public UserDemo(Long id, BigInteger bigId, String username, String mobile,
                        LocalDateTime createTime, LocalDate birthDate, LocalTime checkinTime) {
            this.id = id;
            this.bigId = bigId;
            this.username = username;
            this.mobile = mobile;
            this.createTime = createTime;
            this.birthDate = birthDate;
            this.checkinTime = checkinTime;
        }

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public BigInteger getBigId() {
            return bigId;
        }

        public void setBigId(BigInteger bigId) {
            this.bigId = bigId;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getMobile() {
            return mobile;
        }

        public void setMobile(String mobile) {
            this.mobile = mobile;
        }

        public LocalDateTime getCreateTime() {
            return createTime;
        }

        public void setCreateTime(LocalDateTime createTime) {
            this.createTime = createTime;
        }

        public LocalDate getBirthDate() {
            return birthDate;
        }

        public void setBirthDate(LocalDate birthDate) {
            this.birthDate = birthDate;
        }

        public LocalTime getCheckinTime() {
            return checkinTime;
        }

        public void setCheckinTime(LocalTime checkinTime) {
            this.checkinTime = checkinTime;
        }
    }

    @Test
    @DisplayName("验证序列化产物为纯净明文 JSON：零 @class、剥离 @FieldSensitive 防污染且保留 Long 原生数值")
    void shouldSerializeToCleanPlaintextJsonWithoutAtClassOrMasking() {
        RedisSerializer<Object> serializer = RedisSerializerFactory.createJsonSerializer();

        UserDemo user = new UserDemo(
                1234567890123456789L,
                new BigInteger("9876543210987654321"),
                "Ateng",
                "13812345678",
                LocalDateTime.of(2026, 10, 16, 12, 30, 45),
                LocalDate.of(2026, 10, 16),
                LocalTime.of(12, 30, 45)
        );

        byte[] bytes = serializer.serialize(user);
        assertThat(bytes).isNotNull();

        String json = new String(bytes, StandardCharsets.UTF_8);

        // 1. 严格杜绝 @class 多态注入
        assertThat(json).doesNotContain("@class");

        // 2. 严守 ADR-0012 内存真明文不变量，绝不将 @FieldSensitive 字段打星号写入 Redis
        assertThat(json).contains("\"mobile\":\"13812345678\"");
        assertThat(json).doesNotContain("138****5678");

        // 3. Long 与 BigInteger 保留原生 JSON 数值（避免破坏 INCRBY / Lua 数值运算）
        assertThat(json).contains("\"id\":1234567890123456789");
        assertThat(json).contains("\"bigId\":9876543210987654321");

        // 4. Java 8 时间符合标准化格式
        assertThat(json).contains("\"createTime\":\"2026-10-16 12:30:45\"");
        assertThat(json).contains("\"birthDate\":\"2026-10-16\"");
        assertThat(json).contains("\"checkinTime\":\"12:30:45\"");
    }

    @Test
    @DisplayName("验证反序列化同时兼容原生数值与历史字符串格式 Long，并忽略未知属性")
    void shouldDeserializeSuccessfullyWithBackwardCompatibleStringLong() throws Exception {
        ObjectMapper objectMapper = RedisSerializerFactory.createSafeObjectMapper();

        String legacyJson = "{\"id\":\"1001\",\"bigId\":\"2002\",\"username\":\"Alice\",\"mobile\":\"13900001111\",\"createTime\":\"2026-10-16 08:00:00\",\"birthDate\":\"2026-10-16\",\"checkinTime\":\"08:00:00\",\"extraField\":\"ignored\"}";

        UserDemo user = objectMapper.readValue(legacyJson, UserDemo.class);

        assertThat(user).isNotNull();
        assertThat(user.getId()).isEqualTo(1001L);
        assertThat(user.getBigId()).isEqualTo(new BigInteger("2002"));
        assertThat(user.getUsername()).isEqualTo("Alice");
        assertThat(user.getMobile()).isEqualTo("13900001111");
        assertThat(user.getCreateTime()).isEqualTo(LocalDateTime.of(2026, 10, 16, 8, 0, 0));
        assertThat(user.getBirthDate()).isEqualTo(LocalDate.of(2026, 10, 16));
        assertThat(user.getCheckinTime()).isEqualTo(LocalTime.of(8, 0, 0));
    }

    @Test
    @DisplayName("验证 SafeJsonJacksonCodec 彻底切除 Redisson 默认 @class 多态写入且保持明文")
    void shouldEncodeWithoutAtClassInSafeJsonJacksonCodec() throws Exception {
        SafeJsonJacksonCodec codec = new SafeJsonJacksonCodec();
        UserDemo user = new UserDemo(
                8888L, BigInteger.TEN, "Bob", "13688889999",
                LocalDateTime.of(2026, 12, 26, 9, 0, 0),
                LocalDate.of(2026, 12, 26),
                LocalTime.of(9, 0, 0)
        );

        ByteBuf encoded = codec.getValueEncoder().encode(user);
        try {
            String json = encoded.toString(StandardCharsets.UTF_8);
            assertThat(json).doesNotContain("@class");
            assertThat(json).contains("\"mobile\":\"13688889999\"");
            assertThat(json).contains("\"id\":8888");
        } finally {
            encoded.release();
        }
    }

    @Test
    @DisplayName("验证 stringSerializer 门面序列化与反序列化语义正确")
    void shouldSerializeAndDeserializeStringCorrectly() {
        RedisSerializer<String> serializer = RedisSerializerFactory.stringSerializer();
        assertThat(serializer).isNotNull();

        byte[] bytes = serializer.serialize("test-string-key");
        assertThat(bytes).isEqualTo("test-string-key".getBytes(StandardCharsets.UTF_8));
        assertThat(serializer.deserialize(bytes)).isEqualTo("test-string-key");
    }
}
