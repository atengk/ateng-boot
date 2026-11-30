package io.github.atengk.boot.redis.ratelimit;

import io.github.atengk.boot.redis.properties.RedisProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RFuture;
import org.redisson.api.RRateLimiter;
import org.redisson.api.RateType;
import org.redisson.api.RedissonClient;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 业务级分布式并发限流客户端单元测试
 *
 * @author Ateng
 * @since 2026-10-16
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RedisRateLimiterClient 单元测试")
class RedisRateLimiterClientTest {

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RRateLimiter rateLimiter;

    private RedisRateLimiterClient rateLimiterClient;

    @BeforeEach
    void setUp() {
        rateLimiterClient = new RedisRateLimiterClient(redissonClient);
    }

    @Test
    @DisplayName("测试非阻塞 tryAcquire 令牌获取")
    void testTryAcquire() {
        when(redissonClient.getRateLimiter("api:order:create")).thenReturn(rateLimiter);
        when(rateLimiter.tryAcquire(1L)).thenReturn(true);
        when(rateLimiter.tryAcquire(5L)).thenReturn(false);

        boolean acquired1 = rateLimiterClient.tryAcquire("api:order:create", 100L, Duration.ofSeconds(1));
        assertThat(acquired1).isTrue();
        verify(rateLimiter).trySetRate(RateType.OVERALL, 100L, Duration.ofSeconds(1));

        boolean acquired5 = rateLimiterClient.tryAcquire("api:order:create", 100L, Duration.ofSeconds(1), 5L);
        assertThat(acquired5).isFalse();
    }

    @Test
    @DisplayName("测试超时阻塞 tryAcquire 令牌获取")
    void testTryAcquireWithTimeout() {
        when(redissonClient.getRateLimiter("rpc:payment")).thenReturn(rateLimiter);
        when(rateLimiter.tryAcquire(2L, Duration.ofMillis(500))).thenReturn(true);

        boolean acquired = rateLimiterClient.tryAcquire("rpc:payment", 10L, Duration.ofSeconds(1), 2L, Duration.ofMillis(500));
        assertThat(acquired).isTrue();
        verify(rateLimiter).tryAcquire(2L, Duration.ofMillis(500));
    }

    @Test
    @DisplayName("测试阻塞 acquire 令牌获取")
    void testAcquire() {
        when(redissonClient.getRateLimiter("batch:job")).thenReturn(rateLimiter);

        rateLimiterClient.acquire("batch:job", 50L, Duration.ofSeconds(1));
        verify(rateLimiter).acquire(1L);

        rateLimiterClient.acquire("batch:job", 50L, Duration.ofSeconds(1), 10L);
        verify(rateLimiter).acquire(10L);
    }

    @Test
    @DisplayName("测试查看可用令牌与删除配置")
    void testAvailablePermitsAndDelete() {
        when(redissonClient.getRateLimiter("sms:send")).thenReturn(rateLimiter);
        when(rateLimiter.availablePermits()).thenReturn(8L);
        when(rateLimiter.delete()).thenReturn(true);

        assertThat(rateLimiterClient.getAvailablePermits("sms:send")).isEqualTo(8L);
        assertThat(rateLimiterClient.delete("sms:send")).isTrue();
    }

    @Test
    @DisplayName("测试重置限流器状态配置 (reset)")
    void testReset() {
        when(redissonClient.getRateLimiter("sms:reset")).thenReturn(rateLimiter);
        when(rateLimiter.delete()).thenReturn(true);
        when(rateLimiter.trySetRate(RateType.OVERALL, 50L, Duration.ofSeconds(1))).thenReturn(true);

        assertThat(rateLimiterClient.reset("sms:reset")).isTrue();
        assertThat(rateLimiterClient.reset("sms:reset", 50L, Duration.ofSeconds(1))).isTrue();
        verify(rateLimiter).trySetRate(RateType.OVERALL, 50L, Duration.ofSeconds(1));
    }

    @Test
    @DisplayName("测试全局 key-prefix 前缀挂载与兼容性")
    void testKeyPrefixBehavior() {
        io.github.atengk.boot.redis.properties.RedisProperties properties = new io.github.atengk.boot.redis.properties.RedisProperties();
        properties.setKeyPrefix("sample:");
        RedisRateLimiterClient clientWithPrefix = new RedisRateLimiterClient(redissonClient, properties);

        when(redissonClient.getRateLimiter("sample:api:prefix")).thenReturn(rateLimiter);
        when(rateLimiter.tryAcquire(1L)).thenReturn(true);
        when(rateLimiter.availablePermits()).thenReturn(5L);
        when(rateLimiter.delete()).thenReturn(true);

        assertThat(clientWithPrefix.tryAcquire("api:prefix", 10L, Duration.ofSeconds(1))).isTrue();
        assertThat(clientWithPrefix.getAvailablePermits("api:prefix")).isEqualTo(5L);
        assertThat(clientWithPrefix.delete("api:prefix")).isTrue();
        verify(redissonClient, org.mockito.Mockito.times(3)).getRateLimiter("sample:api:prefix");
    }

    @Test
    @DisplayName("测试入参防御性校验")
    void testValidation() {
        assertThatThrownBy(() -> rateLimiterClient.tryAcquire("", 10, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> rateLimiterClient.tryAcquire("key", 0, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> rateLimiterClient.tryAcquire("key", 10, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("测试限流键名无冒号前缀规范化与幂等防重")
    void testKeyPrefixIdempotentNormalization() {
        io.github.atengk.boot.redis.properties.RedisProperties props = new io.github.atengk.boot.redis.properties.RedisProperties();
        props.setKeyPrefix("prod");
        RedisRateLimiterClient clientWithNoColon = new RedisRateLimiterClient(redissonClient, props);

        when(redissonClient.getRateLimiter("prod:api:limit")).thenReturn(rateLimiter);
        when(rateLimiter.tryAcquire(1L)).thenReturn(true);

        assertThat(clientWithNoColon.tryAcquire("api:limit", 10L, Duration.ofSeconds(1))).isTrue();
        assertThat(clientWithNoColon.tryAcquire("prod:api:limit", 10L, Duration.ofSeconds(1))).isTrue();
        verify(redissonClient, org.mockito.Mockito.times(2)).getRateLimiter("prod:api:limit");
    }

    @Test
    @DisplayName("测试 tryAcquire / acquire / reset 后按空闲 TTL 策略异步续期，且 getRateLimiter 不提前触发")
    void shouldRefreshIdleTtlAfterLimiterOperations() {
        when(redissonClient.getRateLimiter("ttl:api")).thenReturn(rateLimiter);
        when(rateLimiter.tryAcquire(1L)).thenReturn(true);
        when(rateLimiter.tryAcquire(2L, Duration.ofMillis(200))).thenReturn(true);

        // 1. tryAcquire 非阻塞短窗口 1s -> 默认保底 60s，且严格发生在 tryAcquire 之后
        assertThat(rateLimiterClient.tryAcquire("ttl:api", 10L, Duration.ofSeconds(1))).isTrue();
        InOrder inOrder = inOrder(rateLimiter);
        inOrder.verify(rateLimiter).trySetRate(RateType.OVERALL, 10L, Duration.ofSeconds(1));
        inOrder.verify(rateLimiter).tryAcquire(1L);
        inOrder.verify(rateLimiter).expireAsync(Duration.ofSeconds(60));

        // 2. tryAcquire 阻塞超时长窗口 45s -> 90s
        assertThat(rateLimiterClient.tryAcquire("ttl:api", 10L, Duration.ofSeconds(45), 2L, Duration.ofMillis(200))).isTrue();
        verify(rateLimiter).expireAsync(Duration.ofSeconds(90));

        // 3. acquire 阻塞获取后刷新 TTL
        rateLimiterClient.acquire("ttl:api", 10L, Duration.ofSeconds(50), 1L);
        verify(rateLimiter).expireAsync(Duration.ofSeconds(100));

        // 4. reset(key, rate, interval) 重设速率后刷新 TTL
        when(rateLimiter.trySetRate(RateType.OVERALL, 20L, Duration.ofSeconds(45))).thenReturn(true);
        assertThat(rateLimiterClient.reset("ttl:api", 20L, Duration.ofSeconds(45))).isTrue();
        verify(rateLimiter, org.mockito.Mockito.times(2)).expireAsync(Duration.ofSeconds(90));

        // 5. getRateLimiter 直接获取不提前调用 expireAsync
        clearInvocations(rateLimiter);
        rateLimiterClient.getRateLimiter("ttl:api", 10L, Duration.ofSeconds(10), RateType.OVERALL);
        verify(rateLimiter, never()).expireAsync(any(Duration.class));
    }

    @Test
    @DisplayName("测试 RateLimitProperties 显式覆写、纯 window*2 退化、禁用 TTL 及异常隔离")
    @SuppressWarnings("unchecked")
    void shouldHonorRateLimitTtlOverridesDisableAndFailureIsolation() {
        RedisProperties props = new RedisProperties();
        props.getRatelimit().setMinIdleTtl(Duration.ZERO);
        RedisRateLimiterClient pureDoubleClient = new RedisRateLimiterClient(redissonClient, props);
        when(redissonClient.getRateLimiter("ttl:override")).thenReturn(rateLimiter);
        when(rateLimiter.tryAcquire(1L)).thenReturn(true);

        // minIdleTtl = 0s -> 纯 window * 2
        assertThat(pureDoubleClient.tryAcquire("ttl:override", 5L, Duration.ofSeconds(10))).isTrue();
        verify(rateLimiter).expireAsync(Duration.ofSeconds(20));

        // 显式 idleTtl 正值与窗口下限保护
        props.getRatelimit().setIdleTtl(Duration.ofMinutes(3));
        assertThat(pureDoubleClient.tryAcquire("ttl:override", 5L, Duration.ofSeconds(10))).isTrue();
        verify(rateLimiter).expireAsync(Duration.ofMinutes(3));

        props.getRatelimit().setIdleTtl(Duration.ofSeconds(15));
        assertThat(pureDoubleClient.tryAcquire("ttl:override", 5L, Duration.ofSeconds(40))).isTrue();
        verify(rateLimiter).expireAsync(Duration.ofSeconds(40));

        // idleTtl = 0s 禁用过期
        props.getRatelimit().setIdleTtl(Duration.ZERO);
        clearInvocations(rateLimiter);
        assertThat(pureDoubleClient.tryAcquire("ttl:override", 5L, Duration.ofSeconds(10))).isTrue();
        verify(rateLimiter, never()).expireAsync(any(Duration.class));

        // 同步/异步 expireAsync 异常隔离不影响正常放行
        props.getRatelimit().setIdleTtl(Duration.ofSeconds(90));
        doThrow(new RuntimeException("sync expire failure"))
                .when(rateLimiter).expireAsync(Duration.ofSeconds(90));
        assertThat(pureDoubleClient.tryAcquire("ttl:override", 5L, Duration.ofSeconds(10))).isTrue();

        RFuture<Boolean> failedFuture = mock(RFuture.class);
        CompletableFuture<Boolean> completedFailure = CompletableFuture.failedFuture(new RuntimeException("async expire failure"));
        when(failedFuture.whenComplete(any())).thenAnswer(invocation -> {
            completedFailure.whenComplete(invocation.getArgument(0));
            return failedFuture;
        });
        doReturn(failedFuture).when(rateLimiter).expireAsync(Duration.ofSeconds(90));
        assertThat(pureDoubleClient.tryAcquire("ttl:override", 5L, Duration.ofSeconds(10))).isTrue();
    }
}
