package io.github.atengk.boot.web.ratelimit.store;

import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.web.ratelimit.properties.RateLimiterProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 基于 RedissonClient 1-RTT 原子 Lua 连续令牌桶的分布式接口限流存储单元测试
 *
 * @author Ateng
 * @since 2026-11-09
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RedissonRateLimiterStore 单元测试")
class RedissonRateLimiterStoreTest {

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RScript rScript;

    @Mock
    private RBucket<Object> bucket;

    private RedissonRateLimiterStore store;

    @BeforeEach
    void setUp() {
        lenient().when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(rScript);
        lenient().when(redissonClient.getBucket(anyString(), eq(StringCodec.INSTANCE))).thenReturn(bucket);
        store = new RedissonRateLimiterStore(redissonClient);
    }

    @Test
    @DisplayName("Redisson 1-RTT Lua 原子获取令牌成功返回 true 及精确剩余配额")
    void shouldReturnTrueWhenRedissonAcquires() {
        when(rScript.<List<Object>>eval(
                eq(RScript.Mode.READ_WRITE),
                eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI),
                eq(Collections.singletonList("rate:redisson:1")),
                eq("5"), eq("10000"), eq("1"), eq("60000")))
                .thenReturn(List.of(1L, 4L, 0L));

        RateLimitResult result = store.tryAcquireWithResult("rate:redisson:1", 5, 10, TimeUnit.SECONDS);

        assertThat(result.acquired()).isTrue();
        assertThat(result.remaining()).isEqualTo(4L);
        assertThat(result.retryAfterMillis()).isZero();
        assertThat(store.supportsAtomicResult()).isTrue();
    }

    @Test
    @DisplayName("Redisson 1-RTT Lua 限流超限时返回 false 与精确 retryAfterMillis")
    void shouldReturnFalseWhenRedissonExceeds() {
        when(rScript.<List<Object>>eval(
                eq(RScript.Mode.READ_WRITE),
                eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI),
                eq(Collections.singletonList("rate:redisson:1")),
                eq("5"), eq("10000"), eq("1"), eq("60000")))
                .thenReturn(List.of(0L, 0L, 1800L));

        RateLimitResult result = store.tryAcquireWithResult("rate:redisson:1", 5, 10, TimeUnit.SECONDS);

        assertThat(result.acquired()).isFalse();
        assertThat(result.remaining()).isZero();
        assertThat(result.retryAfterMillis()).isEqualTo(1800L);
        assertThat(store.tryAcquire("rate:redisson:1", 5, 10, TimeUnit.SECONDS)).isFalse();
    }

    @Test
    @DisplayName("测试 reset 通过 StringCodec 删除底层限流桶键并校验空白键")
    void shouldResetKey() {
        store.reset("rate:redisson:1");
        verify(redissonClient, times(1)).getBucket("rate:redisson:1", StringCodec.INSTANCE);
        verify(bucket, times(1)).delete();

        assertThatThrownBy(() -> store.reset(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("底层 Redisson 故障时转译为脱敏并保留原始因果链的 BusinessException")
    void shouldWrapRedissonException() {
        when(rScript.eval(any(RScript.Mode.class), anyString(), any(RScript.ReturnType.class),
                anyList(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("Redisson timeout"));

        assertThatThrownBy(() -> store.tryAcquire("rate:redisson:err", 1, 1, TimeUnit.SECONDS))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Redisson 限流许可获取失败")
                .hasCauseInstanceOf(RuntimeException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.INTERNAL_SERVER_ERROR.getCode());
    }

    @Test
    @DisplayName("getAvailablePermits 通过只读 Lua 查询剩余配额，null 回退满配额且故障保留原因链")
    void shouldQueryAvailablePermitsSafely() {
        when(rScript.<Number>eval(
                eq(RScript.Mode.READ_ONLY),
                eq(RedisRateLimiterStore.READ_PERMITS_LUA_SCRIPT),
                eq(RScript.ReturnType.INTEGER),
                eq(Collections.singletonList("rate:redisson:probe")),
                eq("5"), eq("10000")))
                .thenReturn(null)
                .thenReturn(3L)
                .thenReturn(0L);

        assertThat(store.getAvailablePermits("rate:redisson:probe", 5, 10, TimeUnit.SECONDS)).isEqualTo(5L);
        assertThat(store.getAvailablePermits("rate:redisson:probe", 5, 10, TimeUnit.SECONDS)).isEqualTo(3L);
        assertThat(store.getAvailablePermits("rate:redisson:probe", 5, 10, TimeUnit.SECONDS)).isEqualTo(0L);

        assertThatThrownBy(() -> store.getAvailablePermits("  ", 5, 10, TimeUnit.SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.getAvailablePermits("rate:redisson:probe", 0, 10, TimeUnit.SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.getAvailablePermits("rate:redisson:probe", 5, 0, TimeUnit.SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.getAvailablePermits("rate:redisson:probe", 5, 10, null))
                .isInstanceOf(IllegalArgumentException.class);

        when(rScript.<Number>eval(
                eq(RScript.Mode.READ_ONLY),
                eq(RedisRateLimiterStore.READ_PERMITS_LUA_SCRIPT),
                eq(RScript.ReturnType.INTEGER),
                eq(Collections.singletonList("rate:redisson:probe")),
                eq("5"), eq("10000")))
                .thenThrow(new RuntimeException("Redisson connection lost"));
        assertThatThrownBy(() -> store.getAvailablePermits("rate:redisson:probe", 5, 10, TimeUnit.SECONDS))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Redisson 限流剩余配额查询失败")
                .hasCauseInstanceOf(RuntimeException.class)
                .extracting("code")
                .isEqualTo(CommonResultCode.INTERNAL_SERVER_ERROR.getCode());
    }

    @Test
    @DisplayName("1-RTT Lua 内部按 max(window * 2, minIdleTtl) 传递自适应 Idle TTL 参数，支持自定义覆写与禁用")
    void shouldRefreshIdleTtlAfterTryAcquireWithAdaptiveAndOverrideRules() {
        when(rScript.<List<Object>>eval(
                eq(RScript.Mode.READ_WRITE),
                eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI),
                anyList(), any(), any(), any(), any()))
                .thenReturn(List.of(1L, 4L, 0L));

        // 1. 默认短窗口 10s -> 保底 60s (60000ms)
        assertThat(store.tryAcquire("rate:redisson:short", 5, 10, TimeUnit.SECONDS)).isTrue();
        verify(rScript).eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(Collections.singletonList("rate:redisson:short")),
                eq("5"), eq("10000"), eq("1"), eq("60000"));

        // 2. 长窗口 120s -> window * 2 = 240s (240000ms)
        assertThat(store.tryAcquire("rate:redisson:long", 5, 120, TimeUnit.SECONDS)).isTrue();
        verify(rScript).eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(Collections.singletonList("rate:redisson:long")),
                eq("5"), eq("120000"), eq("1"), eq("240000"));

        // 3. minIdleTtl = 0s 时退化为纯 window * 2 = 20000ms
        RateLimiterProperties pureDoubleProps = new RateLimiterProperties();
        pureDoubleProps.setMinIdleTtl(Duration.ZERO);
        RedissonRateLimiterStore pureDoubleStore = new RedissonRateLimiterStore(redissonClient, pureDoubleProps);
        assertThat(pureDoubleStore.tryAcquire("rate:redisson:pure", 5, 10, TimeUnit.SECONDS)).isTrue();
        verify(rScript).eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(Collections.singletonList("rate:redisson:pure")),
                eq("5"), eq("10000"), eq("1"), eq("20000"));

        // 4. 显式配置固定 idleTtl 覆写（小于 window 时保底至少覆盖 window）
        RateLimiterProperties customProps = new RateLimiterProperties();
        customProps.setIdleTtl(Duration.ofMinutes(5));
        RedissonRateLimiterStore customStore = new RedissonRateLimiterStore(redissonClient, customProps);
        assertThat(customStore.tryAcquire("rate:redisson:custom", 5, 10, TimeUnit.SECONDS)).isTrue();
        verify(rScript).eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(Collections.singletonList("rate:redisson:custom")),
                eq("5"), eq("10000"), eq("1"), eq("300000"));

        RateLimiterProperties clampProps = new RateLimiterProperties();
        clampProps.setIdleTtl(Duration.ofSeconds(30));
        RedissonRateLimiterStore clampStore = new RedissonRateLimiterStore(redissonClient, clampProps);
        assertThat(clampStore.tryAcquire("rate:redisson:clamp", 5, 120, TimeUnit.SECONDS)).isTrue();
        verify(rScript).eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(Collections.singletonList("rate:redisson:clamp")),
                eq("5"), eq("120000"), eq("1"), eq("120000"));

        // 5. idleTtl = 0s 时向 Lua 传递 "0" 关闭 PEXPIRE
        RateLimiterProperties disabledProps = new RateLimiterProperties();
        disabledProps.setIdleTtl(Duration.ZERO);
        RedissonRateLimiterStore disabledStore = new RedissonRateLimiterStore(redissonClient, disabledProps);
        assertThat(disabledStore.tryAcquire("rate:redisson:disabled", 5, 10, TimeUnit.SECONDS)).isTrue();
        verify(rScript).eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(Collections.singletonList("rate:redisson:disabled")),
                eq("5"), eq("10000"), eq("1"), eq("0"));
    }

    @Test
    @DisplayName("动态修改限流速率参数实时传入 Lua 脚本即时生效，避免旧 RRateLimiter trySetRate 僵化缺陷")
    void shouldPassUpdatedRateParametersImmediatelyOnEveryCall() {
        when(rScript.<List<Object>>eval(
                eq(RScript.Mode.READ_WRITE),
                eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI),
                anyList(), any(), any(), any(), any()))
                .thenReturn(List.of(1L, 9L, 0L));

        assertThat(store.tryAcquire("rate:redisson:dynamic", 10, 5, TimeUnit.SECONDS)).isTrue();
        assertThat(store.tryAcquire("rate:redisson:dynamic", 20, 10, TimeUnit.SECONDS)).isTrue();

        verify(rScript).eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(Collections.singletonList("rate:redisson:dynamic")),
                eq("10"), eq("5000"), eq("1"), eq("60000"));
        verify(rScript).eval(eq(RScript.Mode.READ_WRITE), eq(RedisRateLimiterStore.TOKEN_BUCKET_LUA_SCRIPT),
                eq(RScript.ReturnType.MULTI), eq(Collections.singletonList("rate:redisson:dynamic")),
                eq("20"), eq("10000"), eq("1"), eq("60000"));
    }
}
