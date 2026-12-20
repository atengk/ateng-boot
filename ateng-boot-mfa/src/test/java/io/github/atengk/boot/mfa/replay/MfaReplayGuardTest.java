package io.github.atengk.boot.mfa.replay;

import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mfa.enums.MfaReplayFailurePolicy;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link MfaReplayGuard} 双模实现（单机高水位、TTL、32 线程并发与 Redis Fail-Closed/Fail-Open）测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
class MfaReplayGuardTest {

    @Test
    void shouldEnforceStrictMonotonicHighWatermarkAndTtlExpiry() {
        MutableClock clock = new MutableClock(Instant.ofEpochSecond(1_700_000_000L));
        InMemoryMfaReplayGuard guard = new InMemoryMfaReplayGuard(100, clock);
        Duration ttl = Duration.ofSeconds(95);

        assertThat(guard.tryAcquire("user:1001", 0L, ttl)).isTrue();
        assertThat(guard.tryAcquire("user:1001", 0L, ttl)).isFalse();
        assertThat(guard.getLastAcceptedStep("user:1001")).isZero();

        assertThat(guard.tryAcquire("user:1001", 100L, ttl)).isTrue();
        assertThat(guard.tryAcquire("user:1001", 100L, ttl)).isFalse();
        assertThat(guard.tryAcquire("user:1001", 99L, ttl)).isFalse();
        assertThat(guard.tryAcquire("user:1001", 101L, ttl)).isTrue();
        assertThat(guard.getLastAcceptedStep("user:1001")).isEqualTo(101L);

        clock.advance(Duration.ofSeconds(95));
        assertThat(guard.getLastAcceptedStep("user:1001")).isNull();
        assertThat(guard.tryAcquire("user:1001", 99L, ttl)).isTrue();

        guard.clear("user:1001");
        assertThat(guard.getLastAcceptedStep("user:1001")).isNull();
        assertThat(guard.tryAcquire("user:1001", 99L, ttl)).isTrue();
    }

    @Test
    void shouldEvictExpiredAndEarliestEntriesWhenBoundedCapacityReached() {
        MutableClock clock = new MutableClock(Instant.ofEpochSecond(1_700_000_000L));
        InMemoryMfaReplayGuard guard = new InMemoryMfaReplayGuard(2, clock);

        assertThat(guard.tryAcquire("u1", 10L, Duration.ofSeconds(10))).isTrue();
        assertThat(guard.tryAcquire("u2", 20L, Duration.ofSeconds(30))).isTrue();
        assertThat(guard.tryAcquire("u3", 30L, Duration.ofSeconds(20))).isTrue();

        assertThat(guard.size()).isEqualTo(2);
        assertThat(guard.getLastAcceptedStep("u1")).isNull();
        assertThat(guard.getLastAcceptedStep("u2")).isEqualTo(20L);
        assertThat(guard.getLastAcceptedStep("u3")).isEqualTo(30L);
    }

    @Test
    void shouldAllowOnlyOneWinnerUnder32ConcurrentThreads() throws Exception {
        InMemoryMfaReplayGuard guard = new InMemoryMfaReplayGuard();
        int threads = 32;
        ExecutorService pool = new ThreadPoolExecutor(
                threads, threads, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), new NamedThreadFactory("mfa-replay-race-"));
        CountDownLatch readyGate = new CountDownLatch(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>(threads);
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    readyGate.countDown();
                    startGate.await();
                    return guard.tryAcquire("concurrent:user:1", 5000L, Duration.ofSeconds(90));
                }));
            }
            assertThat(readyGate.await(10, TimeUnit.SECONDS)).isTrue();
            startGate.countDown();
            int winners = 0;
            for (Future<Boolean> future : futures) {
                if (Boolean.TRUE.equals(future.get(15, TimeUnit.SECONDS))) {
                    winners++;
                }
            }
            assertThat(winners).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldExecuteRedisLuaAndHonorFailClosedAndFailOpenPolicies() {
        StringRedisTemplate redisTemplate = Mockito.mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = Mockito.mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        RedisMfaReplayGuard closedGuard = new RedisMfaReplayGuard(
                redisTemplate, "ateng:mfa:replay:", MfaReplayFailurePolicy.FAIL_CLOSED);

        when(redisTemplate.execute(any(RedisScript.class), anyList(), eq("12345"), eq("95000")))
                .thenReturn(1L, 0L);
        assertThat(closedGuard.tryAcquire("user:42", 12345L, Duration.ofSeconds(95))).isTrue();
        assertThat(closedGuard.tryAcquire("user:42", 12345L, Duration.ofSeconds(95))).isFalse();
        verify(redisTemplate, Mockito.times(2))
                .execute(any(RedisScript.class), eq(List.of("ateng:mfa:replay:user:42")), eq("12345"), eq("95000"));

        when(valueOps.get("ateng:mfa:replay:user:42")).thenReturn("12345");
        assertThat(closedGuard.getLastAcceptedStep("user:42")).isEqualTo(12345L);
        closedGuard.clear("user:42");
        verify(redisTemplate).delete("ateng:mfa:replay:user:42");

        RedisConnectionFailureException rootCause = new RedisConnectionFailureException("connection refused");
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any(), any())).thenThrow(rootCause);
        assertThatThrownBy(() -> closedGuard.tryAcquire("user:42", 12346L, Duration.ofSeconds(95)))
                .isInstanceOf(BusinessException.class)
                .hasCause(rootCause)
                .extracting("resultCode")
                .isEqualTo(MfaResultCode.REPLAY_GUARD_UNAVAILABLE);

        RedisMfaReplayGuard openGuard = new RedisMfaReplayGuard(
                redisTemplate, "ateng:mfa:replay:", MfaReplayFailurePolicy.FAIL_OPEN);
        assertThat(openGuard.tryAcquire("user:42", 12346L, Duration.ofSeconds(95))).isTrue();
    }

    private static final class MutableClock extends Clock {

        private final AtomicLong millis;

        private MutableClock(Instant initial) {
            this.millis = new AtomicLong(initial.toEpochMilli());
        }

        void advance(Duration duration) {
            millis.addAndGet(duration.toMillis());
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis.get());
        }

        @Override
        public long millis() {
            return millis.get();
        }
    }
}
