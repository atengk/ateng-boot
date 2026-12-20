package io.github.atengk.boot.social.provider;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * WecomAccessTokenStore 双模缓存与隔离键单元测试
 *
 * @author Ateng
 * @since 2026-12-07
 */
class WecomAccessTokenStoreTest {

    @Test
    @DisplayName("严格按 (appKey, corpid, agentId) 隔离并支持可注入 Clock 确定性过期与驱逐")
    void testInMemoryIsolationAndClockExpiration() {
        AtomicLong nowMillis = new AtomicLong(1_700_000_000_000L);
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(nowMillis.get());
            }
        };

        InMemoryWecomAccessTokenStore store = new InMemoryWecomAccessTokenStore(100, mutableClock);
        String keyA = WecomAccessTokenStore.buildCacheKey("wecom_a", "corp_1", "10001");
        String keyB = WecomAccessTokenStore.buildCacheKey("wecom_a", "corp_1", "10002");
        String keyC = WecomAccessTokenStore.buildCacheKey("wecom_b", "corp_1", "10001");

        store.put(keyA, "tok_a", Duration.ofSeconds(100));
        store.put(keyB, "tok_b", Duration.ofSeconds(200));
        store.put(keyC, "tok_c", Duration.ofSeconds(200));
        // 非正 TTL 忽略缓存
        store.put("ignored_key", "tok_zero", Duration.ZERO);

        assertThat(store.get(keyA)).isEqualTo("tok_a");
        assertThat(store.get(keyB)).isEqualTo("tok_b");
        assertThat(store.get(keyC)).isEqualTo("tok_c");
        assertThat(store.get("ignored_key")).isNull();

        nowMillis.addAndGet(99_000L);
        assertThat(store.get(keyA)).isEqualTo("tok_a");

        nowMillis.addAndGet(1_000L);
        assertThat(store.get(keyA)).isNull();
        assertThat(store.get(keyB)).isEqualTo("tok_b");

        store.evict(keyB);
        assertThat(store.get(keyB)).isNull();
        store.clear();
        assertThat(store.size()).isZero();
    }

    @Test
    @DisplayName("RedisWecomAccessTokenStore 读写与驱逐带自定义前缀")
    @SuppressWarnings("unchecked")
    void testRedisStoreOperations() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        RedisWecomAccessTokenStore store = new RedisWecomAccessTokenStore(redisTemplate, "social:wecom:access_token:");
        String cacheKey = WecomAccessTokenStore.buildCacheKey("wecom_app", "ww_corp", "100001");
        String fullKey = "social:wecom:access_token:" + cacheKey;

        store.put(cacheKey, "corp_tok_001", Duration.ofSeconds(6900));
        verify(valueOperations).set(fullKey, "corp_tok_001", Duration.ofSeconds(6900));

        store.put(cacheKey, "corp_tok_zero", Duration.ZERO);
        verify(valueOperations, never()).set(fullKey, "corp_tok_zero", Duration.ZERO);

        when(valueOperations.get(fullKey)).thenReturn("corp_tok_001");
        assertThat(store.get(cacheKey)).isEqualTo("corp_tok_001");

        store.evict(cacheKey);
        verify(redisTemplate).delete(fullKey);
    }
}
