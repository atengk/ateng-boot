package io.github.atengk.boot.social.state;

import io.github.atengk.boot.social.model.StateContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * InMemorySocialStateStore 纯 JDK 有界 TTL 与 CSPRNG 原子消费单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class InMemorySocialStateStoreTest {

    @Test
    @DisplayName("生成 256-bit Base64URL 高熵 State 与单次原子 consume 消费即焚")
    void testGenerateAndAtomicConsume() {
        InMemorySocialStateStore store = new InMemorySocialStateStore(100, Duration.ofMinutes(5));
        StateContext context = StateContext.builder()
                .appKey("github_app")
                .tenantId("t_01")
                .redirectUrl("https://example.com/ok")
                .codeVerifier("verifier_123")
                .nonce("nonce_456")
                .build();

        String state = store.generateState(context);
        assertThat(state).hasSize(43).matches("^[A-Za-z0-9_-]+$");
        assertThat(store.contains(state)).isTrue();
        assertThat(store.get(state)).isNotNull();
        assertThat(store.get(state).getAppKey()).isEqualTo("github_app");

        StateContext firstConsume = store.consume(state);
        assertThat(firstConsume).isNotNull();
        assertThat(firstConsume.getCodeVerifier()).isEqualTo("verifier_123");
        assertThat(firstConsume.getNonce()).isEqualTo("nonce_456");

        assertThat(store.contains(state)).isFalse();
        assertThat(store.consume(state)).isNull();
    }

    @Test
    @DisplayName("基于可注入 Clock 确定性验证 TTL 过期与有界容量淘汰")
    void testClockExpirationAndBoundedEviction() {
        AtomicLong currentMillis = new AtomicLong(1_700_000_000_000L);
        Clock mutableClock = new Clock() {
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
                return Instant.ofEpochMilli(currentMillis.get());
            }
        };

        InMemorySocialStateStore store = new InMemorySocialStateStore(2, Duration.ofSeconds(30), mutableClock);
        store.save("s1", StateContext.builder().appKey("a1").build(), Duration.ofSeconds(10));
        store.save("s2", StateContext.builder().appKey("a2").build(), Duration.ofSeconds(30));
        store.save("s3", StateContext.builder().appKey("a3").build(), Duration.ofSeconds(30));

        // 容量上限为 2，写入 s3 后最老条目 s1 已被淘汰
        assertThat(store.contains("s1")).isFalse();
        assertThat(store.contains("s2")).isTrue();
        assertThat(store.contains("s3")).isTrue();

        // 推进时间 31 秒，剩余条目全部过期
        currentMillis.addAndGet(31_000L);
        assertThat(store.contains("s2")).isFalse();
        assertThat(store.consume("s3")).isNull();
    }
}
