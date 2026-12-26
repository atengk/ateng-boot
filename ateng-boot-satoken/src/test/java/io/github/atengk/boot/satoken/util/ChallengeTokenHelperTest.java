package io.github.atengk.boot.satoken.util;

import io.github.atengk.boot.core.concurrent.NamedThreadFactory;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.satoken.model.ChallengeFailureResult;
import io.github.atengk.boot.satoken.model.ChallengeFailureStatus;
import io.github.atengk.boot.satoken.model.ChallengeTokenSnapshot;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * ChallengeTokenHelper 通用挑战令牌原语单元与并发对抗测试
 * 覆盖单次原子消费（100 线程争抢）、试错上限原子递增自毁（100 线程并发）、Redis Lua 原子语义、有界本地容量防 OOM 与参数边界
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("ChallengeTokenHelper 挑战令牌原语单元测试")
class ChallengeTokenHelperTest {

    private ChallengeTokenHelper localHelper;
    private ChallengeTokenHelper redisHelper;
    private InMemoryLuaChallengeRedisTemplate stubRedisTemplate;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    static class ChallengeTicket {
        private String scene;
        private String subjectId;
        private String expectedDigest;
    }

    @BeforeEach
    void setUp() {
        localHelper = new ChallengeTokenHelper();
        stubRedisTemplate = new InMemoryLuaChallengeRedisTemplate();
        redisHelper = new ChallengeTokenHelper(stubRedisTemplate);
    }

    @AfterEach
    void tearDown() {
        localHelper.clearLocalMemory();
        stubRedisTemplate.clear();
    }

    @Test
    @DisplayName("1. 本地模式生命周期：创建、只读探查、元数据获取、原子消费与主动销毁")
    void testLocalLifecycleAndMetadata() {
        ChallengeTicket ticket = new ChallengeTicket("STEP_UP_CONFIRM", "user-10086", "digest-abc");
        Map<String, String> meta = Map.of("stage", "SECOND_FACTOR", "maskedTarget", "138****5678");

        String token = localHelper.create(ticket, 3, Duration.ofMinutes(5), meta);
        assertThat(token).isNotBlank();
        assertThat(localHelper.getLocalMemorySize()).isEqualTo(1);
        assertThat(localHelper.getRemainingTimeout(token)).isGreaterThan(0L).isLessThanOrEqualTo(300L);
        assertThat(localHelper.getMetadata(token)).containsEntry("stage", "SECOND_FACTOR");

        // 只读探查不消耗次数、不销毁令牌
        ChallengeTokenSnapshot<ChallengeTicket> inspected = localHelper.inspect(token, ChallengeTicket.class);
        assertThat(inspected).isNotNull();
        assertThat(inspected.payload().getSubjectId()).isEqualTo("user-10086");
        assertThat(inspected.maxAttempts()).isEqualTo(3);
        assertThat(inspected.failedAttempts()).isZero();
        assertThat(inspected.remainingAttempts()).isEqualTo(3);

        // 单次原子消费成功并立刻销毁
        ChallengeTokenSnapshot<ChallengeTicket> consumed = localHelper.consumeSnapshotIfValid(token, ChallengeTicket.class);
        assertThat(consumed).isNotNull();
        assertThat(consumed.payload().getExpectedDigest()).isEqualTo("digest-abc");
        assertThat(consumed.metadata()).containsEntry("maskedTarget", "138****5678");

        // 二次消费及探查均失效
        assertThat(localHelper.consumeIfValid(token, ChallengeTicket.class)).isNull();
        assertThat(localHelper.inspect(token, ChallengeTicket.class)).isNull();
        assertThat(localHelper.getMetadata(token)).isEmpty();
        assertThat(localHelper.getRemainingTimeout(token)).isEqualTo(-2L);

        // 字符串直存与主动 delete
        String strToken = localHelper.create("raw-challenge-code", 2, Duration.ofMinutes(1));
        assertThat(localHelper.consume(strToken)).isEqualTo("raw-challenge-code");
        assertThat(localHelper.consume(strToken)).isNull();

        String toDelete = localHelper.create("pending-delete", 2, Duration.ofMinutes(1));
        localHelper.delete(toDelete);
        assertThat(localHelper.consume(toDelete)).isNull();
    }

    @Test
    @DisplayName("2. 试错上限原子递增与满次数自毁")
    void testFailureCountAndAutoDestroyOnExhausted() {
        ChallengeTicket ticket = new ChallengeTicket("QR_EXCHANGE", "device-01", "hash-xyz");
        String token = localHelper.create(ticket, 3, Duration.ofMinutes(2));

        // 第 1 次失败
        ChallengeFailureResult r1 = localHelper.recordFailureAndConsumeIfExhausted(token);
        assertThat(r1.status()).isEqualTo(ChallengeFailureStatus.RECORDED);
        assertThat(r1.isRecorded()).isTrue();
        assertThat(r1.failedAttempts()).isEqualTo(1);
        assertThat(r1.maxAttempts()).isEqualTo(3);
        assertThat(r1.remainingAttempts()).isEqualTo(2);
        assertThat(r1.destroyed()).isFalse();

        // 第 2 次失败：只读探查可观测剩余 1 次
        ChallengeFailureResult r2 = localHelper.recordFailureAndConsumeIfExhausted(token);
        assertThat(r2.isRecorded()).isTrue();
        assertThat(r2.remainingAttempts()).isEqualTo(1);
        ChallengeTokenSnapshot<ChallengeTicket> midSnapshot = localHelper.inspect(token, ChallengeTicket.class);
        assertThat(midSnapshot).isNotNull();
        assertThat(midSnapshot.failedAttempts()).isEqualTo(2);
        assertThat(midSnapshot.remainingAttempts()).isEqualTo(1);

        // 第 3 次失败：达到上限 3，原子自毁
        ChallengeFailureResult r3 = localHelper.recordFailureAndConsumeIfExhausted(token);
        assertThat(r3.status()).isEqualTo(ChallengeFailureStatus.EXHAUSTED_DESTROYED);
        assertThat(r3.isExhausted()).isTrue();
        assertThat(r3.failedAttempts()).isEqualTo(3);
        assertThat(r3.remainingAttempts()).isZero();
        assertThat(r3.destroyed()).isTrue();

        // 已销毁后不可再消费、不可再记错
        assertThat(localHelper.consumeIfValid(token, ChallengeTicket.class)).isNull();
        ChallengeFailureResult r4 = localHelper.recordFailureAndConsumeIfExhausted(token);
        assertThat(r4.status()).isEqualTo(ChallengeFailureStatus.NOT_FOUND_OR_EXPIRED);
        assertThat(r4.isNotFoundOrExpired()).isTrue();
    }

    @Test
    @DisplayName("3. 100 线程并发争抢消费挑战令牌：严格仅 1 次成功、99 次返回 null")
    void testConcurrentConsume100Threads() throws Exception {
        String token = localHelper.create(new ChallengeTicket("WS_HANDSHAKE", "conn-99", "nonce"), 5, Duration.ofMinutes(2));

        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger nullCount = new AtomicInteger();
        runConcurrentRace(100, () -> {
            ChallengeTicket res = localHelper.consumeIfValid(token, ChallengeTicket.class);
            if (res != null) {
                successCount.incrementAndGet();
            } else {
                nullCount.incrementAndGet();
            }
        });

        assertThat(successCount.get()).isEqualTo(1);
        assertThat(nullCount.get()).isEqualTo(99);
        assertThat(localHelper.getLocalMemorySize()).isZero();
    }

    @Test
    @DisplayName("4. 100 线程并发记错：精确累计 4 次 RECORDED、1 次 EXHAUSTED_DESTROYED、95 次 NOT_FOUND_OR_EXPIRED")
    void testConcurrentRecordFailure100Threads() throws Exception {
        String token = localHelper.create("challenge-payload", 5, Duration.ofMinutes(2));

        AtomicInteger recordedCount = new AtomicInteger();
        AtomicInteger exhaustedCount = new AtomicInteger();
        AtomicInteger notFoundCount = new AtomicInteger();

        runConcurrentRace(100, () -> {
            ChallengeFailureResult result = localHelper.recordFailureAndConsumeIfExhausted(token);
            switch (result.status()) {
                case RECORDED -> recordedCount.incrementAndGet();
                case EXHAUSTED_DESTROYED -> exhaustedCount.incrementAndGet();
                case NOT_FOUND_OR_EXPIRED -> notFoundCount.incrementAndGet();
            }
        });

        assertThat(recordedCount.get()).isEqualTo(4);
        assertThat(exhaustedCount.get()).isEqualTo(1);
        assertThat(notFoundCount.get()).isEqualTo(95);
        assertThat(localHelper.consume(token)).isNull();
    }

    @Test
    @DisplayName("5. 并发消费与记错互斥竞态：50 线程消费 vs 50 线程记错（maxAttempts=1）")
    void testConcurrentConsumeVsExhaustionMutualExclusion() throws Exception {
        String token = localHelper.create("single-shot", 1, Duration.ofMinutes(2));

        AtomicInteger consumeSuccess = new AtomicInteger();
        AtomicInteger exhaustedDestroyed = new AtomicInteger();
        AtomicInteger seq = new AtomicInteger();

        runConcurrentRace(100, () -> {
            if ((seq.getAndIncrement() & 1) == 0) {
                if (localHelper.consume(token) != null) {
                    consumeSuccess.incrementAndGet();
                }
            } else {
                if (localHelper.recordFailureAndConsumeIfExhausted(token).isExhausted()) {
                    exhaustedDestroyed.incrementAndGet();
                }
            }
        });

        assertThat(consumeSuccess.get() + exhaustedDestroyed.get()).isEqualTo(1);
        assertThat(localHelper.consume(token)).isNull();
    }

    @Test
    @DisplayName("6. Redis Lua 模式全流程与 100 线程并发消费及试错自毁验证")
    void testRedisLuaFullLifecycleAndConcurrency() throws Exception {
        // 6.1 失败累计满 3 次经 Lua 原子自毁
        ChallengeTicket ticket = new ChallengeTicket("REDIS_CHALLENGE", "u-888", "sec-888");
        String failToken = redisHelper.create(ticket, 3, Duration.ofMinutes(5), Map.of("channel", "EMAIL"));
        assertThat(redisHelper.getRemainingTimeout(failToken)).isGreaterThan(0L).isLessThanOrEqualTo(300L);

        assertThat(redisHelper.recordFailureAndConsumeIfExhausted(failToken).isRecorded()).isTrue();
        ChallengeTokenSnapshot<ChallengeTicket> mid = redisHelper.inspect(failToken, ChallengeTicket.class);
        assertThat(mid).isNotNull();
        assertThat(mid.failedAttempts()).isEqualTo(1);
        assertThat(mid.remainingAttempts()).isEqualTo(2);
        assertThat(mid.metadata()).containsEntry("channel", "EMAIL");

        assertThat(redisHelper.recordFailureAndConsumeIfExhausted(failToken).remainingAttempts()).isEqualTo(1);
        ChallengeFailureResult finalFail = redisHelper.recordFailureAndConsumeIfExhausted(failToken);
        assertThat(finalFail.isExhausted()).isTrue();
        assertThat(redisHelper.consumeIfValid(failToken, ChallengeTicket.class)).isNull();
        assertThat(redisHelper.recordFailureAndConsumeIfExhausted(failToken).isNotFoundOrExpired()).isTrue();

        // 6.2 Redis Lua 100 线程并发消费仅 1 次成功
        String raceToken = redisHelper.create(ticket, 3, Duration.ofMinutes(5));
        AtomicInteger successCount = new AtomicInteger();
        runConcurrentRace(100, () -> {
            if (redisHelper.consumeIfValid(raceToken, ChallengeTicket.class) != null) {
                successCount.incrementAndGet();
            }
        });
        assertThat(successCount.get()).isEqualTo(1);
        assertThat(stubRedisTemplate.keyCount()).isZero();

        // 6.3 主动 delete
        String delToken = redisHelper.create("to-del", 2, Duration.ofMinutes(1));
        redisHelper.delete(delToken);
        assertThat(redisHelper.inspect(delToken, String.class)).isNull();
    }

    @Test
    @DisplayName("7. 有界本地容量上限防 OOM 与短 TTL 自动过期淘汰")
    void testBoundedCapacityAndTtlExpiration() throws Exception {
        ChallengeTokenHelper bounded = new ChallengeTokenHelper(null, "test:", 10);
        for (int i = 0; i < 40; i++) {
            bounded.create("payload-" + i, 2, Duration.ofMinutes(1));
        }
        assertThat(bounded.getLocalMemorySize()).isLessThanOrEqualTo(10);

        String shortToken = bounded.create("short-lived", 2, Duration.ofMillis(35));
        Thread.sleep(60L);
        assertThat(bounded.consume(shortToken)).isNull();
        assertThat(bounded.recordFailureAndConsumeIfExhausted(shortToken).isNotFoundOrExpired()).isTrue();
    }

    @Test
    @DisplayName("8. 参数快速失败防卫与反序列化异常保留 cause")
    void testFailFastGuardsAndDeserializationCause() {
        assertThatThrownBy(() -> new ChallengeTokenHelper(null, "p:", 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> localHelper.create(null, 3, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> localHelper.create("   ", 3, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> localHelper.create("ok", 0, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> localHelper.create("ok", 3, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> localHelper.create("ok", 3, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> localHelper.create("ok", 3, Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);

        Map<String, String> badMeta = new HashMap<>();
        badMeta.put(null, "v");
        assertThatThrownBy(() -> localHelper.create("ok", 3, Duration.ofMinutes(1), badMeta))
                .isInstanceOf(IllegalArgumentException.class);

        String token = localHelper.create("plain-non-json", 3, Duration.ofMinutes(1));
        assertThatThrownBy(() -> localHelper.consumeIfValid(token, (Class<?>) null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> localHelper.consumeIfValid(token, (com.fasterxml.jackson.core.type.TypeReference<?>) null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(localHelper.inspect(token, String.class)).isNotNull();

        assertThatThrownBy(() -> localHelper.inspect(token, ChallengeTicket.class))
                .isInstanceOf(BusinessException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> localHelper.consume(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> localHelper.recordFailureAndConsumeIfExhausted(" "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> localHelper.delete("")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("9. 复杂泛型 TypeReference 与原子续期 extendTtl（本地与 Redis Lua 双模验证）")
    void testTypeReferenceAndExtendTtl() {
        var listRef = new com.fasterxml.jackson.core.type.TypeReference<List<ChallengeTicket>>() {
        };
        List<ChallengeTicket> payload = List.of(
                new ChallengeTicket("STEP_1", "u-1", "d-1"),
                new ChallengeTicket("STEP_2", "u-1", "d-2")
        );

        // 本地模式：extendTtl + inspect/consumeSnapshotIfValid(TypeReference)
        String localToken = localHelper.create(payload, 3, Duration.ofSeconds(10));
        assertThat(localHelper.extendTtl(localToken, Duration.ofMinutes(10))).isTrue();
        assertThat(localHelper.getRemainingTimeout(localToken)).isGreaterThan(300L);

        ChallengeTokenSnapshot<List<ChallengeTicket>> inspected = localHelper.inspect(localToken, listRef);
        assertThat(inspected).isNotNull();
        assertThat(inspected.payload()).hasSize(2);

        List<ChallengeTicket> consumed = localHelper.consumeIfValid(localToken, listRef);
        assertThat(consumed).hasSize(2);
        assertThat(localHelper.extendTtl(localToken, Duration.ofMinutes(5))).isFalse();

        // Redis Lua 模式：extendTtl + TypeReference
        String redisToken = redisHelper.create(payload, 2, Duration.ofSeconds(10));
        assertThat(redisHelper.extendTtl(redisToken, Duration.ofMinutes(8))).isTrue();
        assertThat(redisHelper.getRemainingTimeout(redisToken)).isGreaterThan(300L);
        assertThat(redisHelper.consumeIfValid(redisToken, listRef)).hasSize(2);
        assertThat(redisHelper.extendTtl(redisToken, Duration.ofMinutes(5))).isFalse();
    }

    private static void runConcurrentRace(int threads, Runnable task) throws Exception {
        ExecutorService executor = new ThreadPoolExecutor(
                threads, threads, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(), new NamedThreadFactory("challenge-race-"));
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>(threads);
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    try {
                        start.await();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ex);
                    }
                    task.run();
                }));
            }
            ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            for (Future<?> future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * 线程安全的纯内存 Lua 脚本状态机桩，精准复现 Redis 单线程原子语义
     */
    private static final class InMemoryLuaChallengeRedisTemplate extends StringRedisTemplate {
        private final ReentrantLock luaLock = new ReentrantLock();
        private final Map<String, Map<String, String>> hashes = new ConcurrentHashMap<>();
        private final Map<String, Long> expireAtMap = new ConcurrentHashMap<>();

        @Override
        public Boolean delete(String key) {
            luaLock.lock();
            try {
                expireAtMap.remove(key);
                return hashes.remove(key) != null;
            } finally {
                if (luaLock.isHeldByCurrentThread()) {
                    luaLock.unlock();
                }
            }
        }

        @Override
        public Long getExpire(String key, TimeUnit unit) {
            luaLock.lock();
            try {
                evictIfExpired(key);
                Long exp = expireAtMap.get(key);
                if (exp == null) {
                    return -2L;
                }
                long remSeconds = Math.max(0L, (exp - System.currentTimeMillis() + 999L) / 1000L);
                return unit.convert(remSeconds, TimeUnit.SECONDS);
            } finally {
                if (luaLock.isHeldByCurrentThread()) {
                    luaLock.unlock();
                }
            }
        }

        @Override
        public <T> T execute(RedisScript<T> script, List<String> keys, Object... args) {
            String lua = script.getScriptAsString();
            String key = keys.get(0);
            luaLock.lock();
            try {
                evictIfExpired(key);
                if (lua.contains("HSET") && lua.contains("PEXPIRE")) {
                    Map<String, String> entry = new HashMap<>();
                    entry.put("payload", String.valueOf(args[0]));
                    entry.put("metadata", String.valueOf(args[1]));
                    entry.put("maxAttempts", String.valueOf(args[2]));
                    entry.put("attempts", "0");
                    hashes.put(key, entry);
                    expireAtMap.put(key, System.currentTimeMillis() + Long.parseLong(String.valueOf(args[3])));
                    return script.getResultType().cast(1L);
                }
                if (lua.contains("PEXPIRE")) {
                    Map<String, String> entry = hashes.get(key);
                    if (entry == null) {
                        return script.getResultType().cast(0L);
                    }
                    long maxAtt = Long.parseLong(entry.get("maxAttempts"));
                    long curAtt = Long.parseLong(entry.get("attempts"));
                    if (maxAtt <= 0 || curAtt >= maxAtt) {
                        return script.getResultType().cast(0L);
                    }
                    expireAtMap.put(key, System.currentTimeMillis() + Long.parseLong(String.valueOf(args[0])));
                    return script.getResultType().cast(1L);
                }
                if (lua.contains("HINCRBY")) {
                    Map<String, String> entry = hashes.get(key);
                    if (entry == null) {
                        return script.getResultType().cast(List.of(-1L, 0L, 0L, 0L));
                    }
                    long maxAtt = Long.parseLong(entry.get("maxAttempts"));
                    long curAtt = Long.parseLong(entry.get("attempts")) + 1L;
                    entry.put("attempts", String.valueOf(curAtt));
                    if (curAtt >= maxAtt) {
                        hashes.remove(key);
                        expireAtMap.remove(key);
                        return script.getResultType().cast(List.of(2L, curAtt, maxAtt, 0L));
                    }
                    return script.getResultType().cast(List.of(1L, curAtt, maxAtt, maxAtt - curAtt));
                }
                if (lua.contains("DEL")) {
                    Map<String, String> entry = hashes.remove(key);
                    Long exp = expireAtMap.remove(key);
                    if (entry == null || exp == null) {
                        return null;
                    }
                    long maxAtt = Long.parseLong(entry.get("maxAttempts"));
                    long curAtt = Long.parseLong(entry.get("attempts"));
                    if (curAtt >= maxAtt) {
                        return null;
                    }
                    long pttl = Math.max(1L, exp - System.currentTimeMillis());
                    return script.getResultType().cast(List.of(
                            entry.get("payload"), entry.get("metadata"),
                            entry.get("maxAttempts"), entry.get("attempts"), pttl));
                }
                Map<String, String> entry = hashes.get(key);
                Long exp = expireAtMap.get(key);
                if (entry == null || exp == null) {
                    return null;
                }
                long pttl = Math.max(1L, exp - System.currentTimeMillis());
                return script.getResultType().cast(List.of(
                        entry.get("payload"), entry.get("metadata"),
                        entry.get("maxAttempts"), entry.get("attempts"), pttl));
            } finally {
                if (luaLock.isHeldByCurrentThread()) {
                    luaLock.unlock();
                }
            }
        }

        private void evictIfExpired(String key) {
            Long exp = expireAtMap.get(key);
            if (exp != null && System.currentTimeMillis() >= exp) {
                hashes.remove(key);
                expireAtMap.remove(key);
            }
        }

        int keyCount() {
            return hashes.size();
        }

        void clear() {
            hashes.clear();
            expireAtMap.clear();
        }
    }
}
