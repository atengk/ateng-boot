package io.github.atengk.boot.redis.atomic;

import io.github.atengk.boot.core.constant.DatePattern;
import io.github.atengk.boot.redis.properties.RedisProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.serializer.RedisSerializer;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 分布式原子计数、发号与滑动窗口工具单元测试
 *
 * @author Ateng
 * @since 2026-10-16
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RedisAtomicUtil 单元测试")
class RedisAtomicUtilTest {

    private static final ZoneId SHANGHAI = ZoneId.of(DatePattern.DEFAULT_TIME_ZONE);

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private ValueOperations<String, Object> valueOperations;

    private RedisAtomicUtil atomicUtil;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        atomicUtil = new RedisAtomicUtil(redisTemplate);
    }

    @AfterEach
    void tearDown() {
        RedisAtomicUtil.reset();
    }

    @Test
    @DisplayName("无参构造器向后兼容实例化且传入 init 不清空既有静态门面模板")
    void testNoArgConstructorCompatibility() {
        RedisAtomicUtil util = new RedisAtomicUtil();
        assertThat(util).isNotNull();

        when(valueOperations.increment("counter:safe-init", 1L)).thenReturn(42L);
        RedisAtomicUtil.init(util);
        assertThat(RedisAtomicUtil.incr("counter:safe-init")).isEqualTo(42L);
    }

    @Test
    @DisplayName("原子自增与自减操作")
    void testIncrementAndDecrement() {
        when(valueOperations.increment("counter:hits", 1L)).thenReturn(101L);
        when(valueOperations.increment("counter:hits", 5L)).thenReturn(106L);
        when(valueOperations.decrement("counter:stock", 1L)).thenReturn(99L);
        when(valueOperations.decrement("counter:stock", 2L)).thenReturn(97L);

        assertThat(RedisAtomicUtil.increment("counter:hits")).isEqualTo(101L);
        assertThat(RedisAtomicUtil.increment("counter:hits", 5L)).isEqualTo(106L);
        assertThat(RedisAtomicUtil.decrement("counter:stock")).isEqualTo(99L);
        assertThat(RedisAtomicUtil.decrement("counter:stock", 2L)).isEqualTo(97L);
    }

    @Test
    @DisplayName("带毫秒精度 PEXPIRE 的原子递增操作")
    void testIncrementWithMillisecondTtl() {
        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq("1"), eq("500")))
                .thenReturn(1L);

        Long val = RedisAtomicUtil.increment("counter:code", 1L, Duration.ofMillis(500));
        assertThat(val).isEqualTo(1L);
        verify(redisTemplate).execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq("1"), eq("500"));
    }

    @Test
    @DisplayName("get 兼容数字与历史带双引号字符串，set / getAndSet 统一走纯十进制字符串脚本")
    void testGetSetAndGetAndSetPureDecimal() {
        when(valueOperations.get("num:test")).thenReturn(42L);
        assertThat(RedisAtomicUtil.get("num:test")).isEqualTo(42L);

        // 兼容历史被 JSON 引号包裹的数字字符串
        when(valueOperations.get("num:legacy")).thenReturn("\"1800000000000000009\"");
        assertThat(RedisAtomicUtil.get("num:legacy")).isEqualTo(1800000000000000009L);

        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq("100"), eq("-1"))).thenReturn(1L);
        RedisAtomicUtil.set("num:test", 100L);

        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq("200"), eq("30000"))).thenReturn(1L);
        RedisAtomicUtil.set("num:test", 200L, Duration.ofSeconds(30));

        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq("200"))).thenReturn("100");
        assertThat(RedisAtomicUtil.getAndSet("num:gas", 200L)).isEqualTo(100L);
    }

    @Test
    @DisplayName("64位雪花精确字符串 CAS（KEEPTTL 与毫秒 PX 精度）")
    void testCompareAndSetPrecisionAndKeepTtl() {
        long snowflake1 = 1800000000000000001L;
        long snowflake2 = 1800000000000000002L;

        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq("1"), eq(String.valueOf(snowflake1)), eq(String.valueOf(snowflake2)), eq("-1")))
                .thenReturn(1L);
        assertThat(RedisAtomicUtil.compareAndSet("cas:snowflake", snowflake1, snowflake2)).isTrue();

        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq("0"), eq("0"), eq("50"), eq("1500")))
                .thenReturn(1L);
        assertThat(RedisAtomicUtil.compareAndSet("cas:init", null, 50L, Duration.ofMillis(1500))).isTrue();
    }

    @Test
    @DisplayName("按日与按月业务流水号发号：东八区基准且按月自动使用 62 天保留期防撞号")
    void testGenerateDailyAndMonthlySeq() {
        String today = LocalDate.now(SHANGHAI).format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq(String.valueOf(Duration.ofDays(2).toSeconds()))))
                .thenReturn(1L);
        assertThat(RedisAtomicUtil.generateDailySeq("ORD", 6)).isEqualTo("ORD" + today + "000001");

        String month = LocalDate.now(SHANGHAI).format(DateTimeFormatter.ofPattern("yyyyMM"));
        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq(String.valueOf(Duration.ofDays(62).toSeconds()))))
                .thenReturn(7L);
        assertThat(RedisAtomicUtil.generateDailySeq("INV", "yyyyMM", 5)).isEqualTo("INV" + month + "00007");
    }

    @Test
    @DisplayName("服务端 TIME 滑动窗口校验、剩余配额与只读 ZCOUNT 计数")
    void testSlidingWindowCheckAndReadOnlyCount() {
        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq("10000"), eq("5"), eq("20000"), any()))
                .thenReturn(List.of(1L, 3L), List.of(0L, 5L));

        assertThat(RedisAtomicUtil.slidingWindowCheckWithRemaining("ratelimit:ip:127.0.0.1", 5, Duration.ofSeconds(10)))
                .isEqualTo(2L);
        assertThat(RedisAtomicUtil.slidingWindowCheck("ratelimit:ip:127.0.0.1", 5, Duration.ofSeconds(10)))
                .isFalse();

        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                anyList(), eq("60000")))
                .thenReturn(8L);
        assertThat(RedisAtomicUtil.getSlidingWindowCount("sliding:count", Duration.ofMinutes(1))).isEqualTo(8L);
    }

    @Test
    @DisplayName("入参防御性校验（零/负时长、非法位宽、非法窗口）")
    void testValidation() {
        assertThatThrownBy(() -> RedisAtomicUtil.increment("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisAtomicUtil.increment("k", 1L, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisAtomicUtil.set("k", 1L, Duration.ofSeconds(-1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisAtomicUtil.compareAndSet("k", 1L, 2L, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisAtomicUtil.generateDailySeq("", 6)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisAtomicUtil.generateDailySeq("ORD", -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisAtomicUtil.generateDailySeq("ORD", 100)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisAtomicUtil.slidingWindowCheck("key", 0, Duration.ofSeconds(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisAtomicUtil.slidingWindowCheck("key", 5, Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RedisAtomicUtil.getSlidingWindowCount("key", Duration.ofMillis(-1))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("全局 keyPrefix 规范化拼接与幂等去重")
    void testKeyPrefixFormatting() {
        RedisProperties props = new RedisProperties();
        props.setKeyPrefix("prod");
        new RedisAtomicUtil(redisTemplate, props);

        assertThat(RedisAtomicUtil.formatKey("counter:hits")).isEqualTo("prod:counter:hits");
        assertThat(RedisAtomicUtil.formatKey("prod:counter:hits")).isEqualTo("prod:counter:hits");
        assertThat(RedisAtomicUtil.formatKey(":counter:hits")).isEqualTo("prod:counter:hits");

        String today = LocalDate.now(SHANGHAI).format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);
        when(redisTemplate.execute(any(RedisScript.class), any(RedisSerializer.class), any(RedisSerializer.class),
                keysCaptor.capture(), eq(String.valueOf(Duration.ofDays(2).toSeconds()))))
                .thenReturn(1L);
        RedisAtomicUtil.generateDailySeq("ORD", 6);
        assertThat(keysCaptor.getValue()).containsExactly("prod:seq:ORD:" + today);
    }
}
