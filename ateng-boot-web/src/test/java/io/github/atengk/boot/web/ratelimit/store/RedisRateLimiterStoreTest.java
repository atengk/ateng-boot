package io.github.atengk.boot.web.ratelimit.store;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.Collections;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 基于 StringRedisTemplate 的分布式接口限流存储单元测试
 *
 * @author Ateng
 * @since 2026-11-09
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RedisRateLimiterStore 单元测试")
class RedisRateLimiterStoreTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    private RedisRateLimiterStore store;

    @BeforeEach
    void setUp() {
        store = new RedisRateLimiterStore(redisTemplate);
    }

    @Test
    @DisplayName("执行 1-RTT 原子连续令牌桶 Lua 脚本成功获取令牌并返回精确剩余配额")
    @SuppressWarnings("unchecked")
    void shouldReturnTrueWhenLuaScriptAcquires() {
        when(redisTemplate.execute(any(RedisScript.class), eq(Collections.singletonList("rate:key:1")),
                eq("5"), eq("10000"), eq("1"), eq("60000")))
                .thenReturn(java.util.List.of(1L, 4L, 0L));

        RateLimitResult result = store.tryAcquireWithResult("rate:key:1", 5, 10, TimeUnit.SECONDS);

        assertThat(result.acquired()).isTrue();
        assertThat(result.remaining()).isEqualTo(4L);
        assertThat(result.retryAfterMillis()).isZero();
    }

    @Test
    @DisplayName("配额超限时 Lua 脚本返回 [0, 0, retryAfterMs] 精确重试毫秒且 tryAcquire 返回 false")
    @SuppressWarnings("unchecked")
    void shouldReturnFalseWhenLuaScriptExceeds() {
        when(redisTemplate.execute(any(RedisScript.class), eq(Collections.singletonList("rate:key:1")),
                eq("5"), eq("10000"), eq("1"), eq("60000")))
                .thenReturn(java.util.List.of(0L, 0L, 2000L));

        RateLimitResult result = store.tryAcquireWithResult("rate:key:1", 5, 10, TimeUnit.SECONDS);

        assertThat(result.acquired()).isFalse();
        assertThat(result.remaining()).isZero();
        assertThat(result.retryAfterMillis()).isEqualTo(2000L);
        assertThat(store.tryAcquire("rate:key:1", 5, 10, TimeUnit.SECONDS)).isFalse();
    }

    @Test
    @DisplayName("测试 reset 重置配额与空白键校验")
    void shouldResetKeyAndFailFastOnBlankKey() {
        store.reset("rate:key:1");
        verify(redisTemplate, times(1)).delete("rate:key:1");

        assertThatThrownBy(() -> store.reset(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.reset("  "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("底层 Redis 故障时转译为脱敏并保留原始因果链的 BusinessException")
    @SuppressWarnings("unchecked")
    void shouldWrapRedisException() {
        when(redisTemplate.execute(any(RedisScript.class), anyList(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("Redis connection refused"));

        assertThatThrownBy(() -> store.tryAcquire("rate:err", 1, 1, TimeUnit.SECONDS))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Redis 限流许可获取失败")
                .hasCauseInstanceOf(RuntimeException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.INTERNAL_SERVER_ERROR.getCode());
    }

    @Test
    @DisplayName("getAvailablePermits 通过 Redis TIME 只读 Lua 查询配额，绝不写回且故障保留原因链")
    @SuppressWarnings("unchecked")
    void shouldQueryAvailablePermitsSafely() {
        when(redisTemplate.execute(any(RedisScript.class), eq(Collections.singletonList("rate:probe:1")), eq("5"), eq("10000")))
                .thenReturn(5L)
                .thenReturn(3L)
                .thenReturn(0L);

        assertThat(store.getAvailablePermits("rate:probe:1", 5, 10, TimeUnit.SECONDS)).isEqualTo(5L);
        assertThat(store.getAvailablePermits("rate:probe:1", 5, 10, TimeUnit.SECONDS)).isEqualTo(3L);
        assertThat(store.getAvailablePermits("rate:probe:1", 5, 10, TimeUnit.SECONDS)).isEqualTo(0L);
        verify(redisTemplate, times(3)).execute(
                argThat((RedisScript<?> s) -> s.getScriptAsString() != null
                        && s.getScriptAsString().contains("TIME")
                        && !s.getScriptAsString().contains("HMSET")
                        && !s.getScriptAsString().contains("PEXPIRE")),
                eq(Collections.singletonList("rate:probe:1")),
                eq("5"), eq("10000")
        );

        assertThatThrownBy(() -> store.getAvailablePermits(null, 5, 10, TimeUnit.SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.getAvailablePermits("  ", 5, 10, TimeUnit.SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.getAvailablePermits("rate:probe:1", 0, 10, TimeUnit.SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.getAvailablePermits("rate:probe:1", 5, 0, TimeUnit.SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.getAvailablePermits("rate:probe:1", 5, 10, null))
                .isInstanceOf(IllegalArgumentException.class);

        when(redisTemplate.execute(any(RedisScript.class), eq(Collections.singletonList("rate:probe:err")), anyString(), anyString()))
                .thenThrow(new RuntimeException("Redis timeout"));
        assertThatThrownBy(() -> store.getAvailablePermits("rate:probe:err", 5, 10, TimeUnit.SECONDS))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Redis 限流剩余配额查询失败")
                .hasCauseInstanceOf(RuntimeException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.INTERNAL_SERVER_ERROR.getCode());
    }
}
