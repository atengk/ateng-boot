package io.github.atengk.boot.redis.serializer;

import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import io.github.atengk.boot.core.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.cache.support.NullValue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * SafeCacheEnvelopeSerializer 递归白名单安全缓存信封单元测试
 *
 * @author Ateng
 * @since 2026-12-26
 */
@DisplayName("SafeCacheEnvelopeSerializer 单元测试")
class SafeCacheEnvelopeSerializerTest {

    public static class ProfileVO {
        private Long userId;
        private String username;
        @FieldSensitive(SensitiveType.MOBILE_PHONE)
        private String phone;
        private BigDecimal balance;
        private LocalDateTime updatedAt;

        public ProfileVO() {
        }

        public ProfileVO(Long userId, String username, String phone, BigDecimal balance, LocalDateTime updatedAt) {
            this.userId = userId;
            this.username = username;
            this.phone = phone;
            this.balance = balance;
            this.updatedAt = updatedAt;
        }

        public Long getUserId() {
            return userId;
        }

        public void setUserId(Long userId) {
            this.userId = userId;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPhone() {
            return phone;
        }

        public void setPhone(String phone) {
            this.phone = phone;
        }

        public BigDecimal getBalance() {
            return balance;
        }

        public void setBalance(BigDecimal balance) {
            this.balance = balance;
        }

        public LocalDateTime getUpdatedAt() {
            return updatedAt;
        }

        public void setUpdatedAt(LocalDateTime updatedAt) {
            this.updatedAt = updatedAt;
        }
    }

    @Test
    @DisplayName("纯 String 标量零信封直存，100% 兼容 satoken 等外部字符串缓存")
    void shouldStorePlainStringWithoutEnvelope() {
        SafeCacheEnvelopeSerializer serializer = new SafeCacheEnvelopeSerializer();
        byte[] bytes = serializer.serialize("[\"admin\",\"editor\"]");
        String raw = new String(bytes, StandardCharsets.UTF_8);
        assertThat(raw).doesNotContain(SafeCacheEnvelopeSerializer.TYPE_FIELD);
        assertThat(serializer.deserialize(bytes)).isEqualTo("[\"admin\",\"editor\"]");
    }

    @Test
    @DisplayName("Spring NullValue.INSTANCE 安全编解码往返，杜绝 FAIL_ON_EMPTY_BEANS 崩溃")
    void shouldRoundTripSpringNullValueSafely() {
        SafeCacheEnvelopeSerializer serializer = new SafeCacheEnvelopeSerializer();
        byte[] bytes = serializer.serialize(NullValue.INSTANCE);
        assertThat(new String(bytes, StandardCharsets.UTF_8)).contains(SafeCacheEnvelopeSerializer.NULL_MARKER_FIELD);
        assertThat(serializer.deserialize(bytes)).isSameAs(NullValue.INSTANCE);
    }

    @Test
    @DisplayName("POJO、List<POJO>、Set<Long> 与 Map<Long, POJO> 递归往返零 ClassCastException 且保持真明文")
    @SuppressWarnings("unchecked")
    void shouldRoundTripPojoAndGenericCollectionsWithoutClassCastException() {
        SafeCacheEnvelopeSerializer serializer = new SafeCacheEnvelopeSerializer();
        LocalDateTime now = LocalDateTime.of(2026, 12, 26, 9, 30, 0);
        ProfileVO p1 = new ProfileVO(100000000000000001L, "Alice", "13812345678", new BigDecimal("99.95"), now);
        ProfileVO p2 = new ProfileVO(100000000000000002L, "Bob", "13987654321", new BigDecimal("18.50"), now);

        // 1. 单 POJO
        byte[] singleBytes = serializer.serialize(p1);
        assertThat(new String(singleBytes, StandardCharsets.UTF_8))
                .doesNotContain("@class")
                .contains("13812345678");
        Object singleRestored = serializer.deserialize(singleBytes);
        assertThat(singleRestored).isInstanceOf(ProfileVO.class);
        ProfileVO restoredVo = (ProfileVO) singleRestored;
        assertThat(restoredVo.getUserId()).isEqualTo(100000000000000001L);
        assertThat(restoredVo.getPhone()).isEqualTo("13812345678");
        assertThat(restoredVo.getBalance()).isEqualByComparingTo("99.95");
        assertThat(restoredVo.getUpdatedAt()).isEqualTo(now);

        // 2. List<ProfileVO>
        List<ProfileVO> listRestored = (List<ProfileVO>) serializer.deserialize(serializer.serialize(List.of(p1, p2)));
        assertThat(listRestored).hasSize(2).allSatisfy(item -> assertThat(item).isInstanceOf(ProfileVO.class));
        assertThat(listRestored.get(1).getUsername()).isEqualTo("Bob");

        // 3. Set<Long>
        Set<Long> ids = new LinkedHashSet<>(List.of(100000000000000001L, 100000000000000002L));
        Set<Long> setRestored = (Set<Long>) serializer.deserialize(serializer.serialize(ids));
        assertThat(setRestored).containsExactly(100000000000000001L, 100000000000000002L);

        // 4. Map<Long, ProfileVO>
        Map<Long, ProfileVO> map = new LinkedHashMap<>();
        map.put(p1.getUserId(), p1);
        Map<Long, ProfileVO> mapRestored = (Map<Long, ProfileVO>) serializer.deserialize(serializer.serialize(map));
        assertThat(mapRestored).containsKey(100000000000000001L);
        assertThat(mapRestored.get(100000000000000001L)).isInstanceOf(ProfileVO.class);
    }

    @Test
    @DisplayName("严格 Fail-Closed 白名单：拦截高危 Gadget 与未授权包类型")
    void shouldRejectBlockedGadgetAndUnauthorizedTypes() {
        SafeCacheEnvelopeSerializer serializer = new SafeCacheEnvelopeSerializer();

        byte[] gadgetPayload = "{\"__atengType\":\"java.lang.ProcessBuilder\",\"__atengVal\":{}}"
                .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> serializer.deserialize(gadgetPayload))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("拒绝未授权类型");

        byte[] unknownPayload = "{\"__atengType\":\"com.evil.ExploitGadget\",\"__atengVal\":{}}"
                .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> serializer.deserialize(unknownPayload))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("allowed-type-packages");

        // 即便误将高危包加入白名单，硬黑名单仍不可绕过
        SafeCacheEnvelopeSerializer hardened = new SafeCacheEnvelopeSerializer(
                RedisSerializerFactory.sharedSafeObjectMapper(), true, List.of("javax.naming", "*", "com.sun."));
        assertThat(hardened.isTypeAllowed("javax.naming.InitialContext")).isFalse();
        assertThat(hardened.isTypeAllowed("com.sun.rowset.JdbcRowSetImpl")).isFalse();
    }

    @Test
    @DisplayName("向下兼容平滑读取历史无信封裸 JSON，并拒绝超过最大嵌套深度的恶意载荷")
    void shouldFallbackForLegacyRawJsonAndEnforceMaxDepth() {
        SafeCacheEnvelopeSerializer serializer = new SafeCacheEnvelopeSerializer();

        byte[] legacyBytes = "{\"name\":\"legacy\",\"count\":3}".getBytes(StandardCharsets.UTF_8);
        Object legacy = serializer.deserialize(legacyBytes);
        assertThat(legacy).isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) legacy).get("name")).isEqualTo("legacy");

        // 构造超过 16 层的嵌套 List 触发深度保护
        List<Object> deep = List.of("leaf");
        for (int i = 0; i < SafeCacheEnvelopeSerializer.MAX_NESTING_DEPTH + 2; i++) {
            deep = List.of(deep);
        }
        List<Object> finalDeep = deep;
        assertThatThrownBy(() -> serializer.serialize(finalDeep))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("嵌套深度");
    }
}
