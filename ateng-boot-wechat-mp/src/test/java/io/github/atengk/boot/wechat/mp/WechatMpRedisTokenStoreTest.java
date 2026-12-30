package io.github.atengk.boot.wechat.mp;

import io.github.atengk.boot.wechat.mp.autoconfigure.AtengWechatMpAutoConfiguration;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.token.InMemoryWechatMpAccessTokenStore;
import io.github.atengk.boot.wechat.mp.token.RedisWechatMpAccessTokenStore;
import io.github.atengk.boot.wechat.mp.token.WechatMpAccessTokenProvider;
import io.github.atengk.boot.wechat.mp.token.WechatMpAccessTokenStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link RedisWechatMpAccessTokenStore} 分布式锁/Lua 释锁、Fail-Open 冷却降级与自动装配切换单元测试
 *
 * @author Ateng
 * @since 2026-12-24
 */
@DisplayName("WechatMp Redis 令牌存储与 Fail-Open 降级测试")
class WechatMpRedisTokenStoreTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengWechatMpAutoConfiguration.class));

    @Test
    @DisplayName("主令牌键纯 String 存储、独立冷却键、SET NX PX 锁与 Lua 原子解锁")
    @SuppressWarnings("unchecked")
    void redisKeysLockLuaUnlockAndCooldown() {
        Map<String, String> kv = new ConcurrentHashMap<>();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenAnswer(inv -> kv.get(inv.getArgument(0)));
        doAnswer(inv -> {
            kv.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(valueOps).set(anyString(), anyString(), any(Duration.class));
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            String val = inv.getArgument(1);
            return kv.putIfAbsent(key, val) == null;
        });
        when(redisTemplate.execute(any(RedisScript.class), anyList(), any())).thenAnswer(inv -> {
            List<String> keys = inv.getArgument(1);
            String expected = inv.getArgument(2);
            if (keys != null && !keys.isEmpty() && expected.equals(kv.get(keys.get(0)))) {
                kv.remove(keys.get(0));
                return 1L;
            }
            return 0L;
        });

        WechatMpProperties props = new WechatMpProperties();
        RedisWechatMpAccessTokenStore store = new RedisWechatMpAccessTokenStore(redisTemplate, props);

        store.put("app-r1", "plain-token-val", Duration.ofMinutes(10));
        assertThat(kv.get("ateng:wechat:mp:token:app-r1")).isEqualTo("plain-token-val");
        assertThat(store.get("app-r1")).isEqualTo("plain-token-val");

        assertThat(store.tryAcquireForceRefreshCooldown("app-r1", Duration.ofSeconds(30))).isTrue();
        assertThat(kv).containsKey("ateng:wechat:mp:token:cooldown:app-r1");
        assertThat(store.tryAcquireForceRefreshCooldown("app-r1", Duration.ofSeconds(30))).isFalse();

        String lockToken = store.tryLock("app-r1", Duration.ofSeconds(15));
        assertThat(lockToken).startsWith("redis:");
        assertThat(store.tryLock("app-r1", Duration.ofSeconds(15))).isNull();
        // 错误属主无法释放
        store.unlock("app-r1", "redis:wrong-owner");
        assertThat(kv).containsKey("ateng:wechat:mp:token:lock:app-r1");
        // 正确属主 Lua 原子释放
        store.unlock("app-r1", lockToken);
        assertThat(kv).doesNotContainKey("ateng:wechat:mp:token:lock:app-r1");
    }

    @Test
    @DisplayName("Redis 故障进入 5s Fail-Open 冷却降级到本地缓存并按 Clock 恢复")
    @SuppressWarnings("unchecked")
    void redisFailureCooldownFailOpen() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down secret=leak"));

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-24T00:00:00Z"));
        Clock clock = new Clock() {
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
                return now.get();
            }
        };

        WechatMpProperties props = new WechatMpProperties();
        props.getToken().setRedisFailureCooldown(Duration.ofSeconds(5));
        RedisWechatMpAccessTokenStore store = new RedisWechatMpAccessTokenStore(redisTemplate, props, clock);

        assertThat(store.get("app-f1")).isNull();
        assertThat(store.isDegraded()).isTrue();
        // 降级期内平滑读写本地兜底缓存
        store.put("app-f1", "fallback-tok", Duration.ofSeconds(30));
        assertThat(store.get("app-f1")).isEqualTo("fallback-tok");

        // 超过 5s 冷却后退出降级态，恢复探测 Redis
        now.set(now.get().plusSeconds(6));
        assertThat(store.isDegraded()).isFalse();
    }

    @Test
    @DisplayName("自动装配矩阵：无 Redis 内存兜底、有 StringRedisTemplate 切 Redis、自定义 Provider 覆盖")
    void autoConfigurationSwitching() {
        contextRunner.run(ctx -> {
            assertThat(ctx).hasSingleBean(InMemoryWechatMpAccessTokenStore.class);
            assertThat(ctx).doesNotHaveBean(RedisWechatMpAccessTokenStore.class);
        });

        contextRunner
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(RedisWechatMpAccessTokenStore.class);
                    assertThat(ctx).hasSingleBean(WechatMpAccessTokenStore.class);
                });

        WechatMpAccessTokenProvider customProvider = new WechatMpAccessTokenProvider() {
            @Override
            public String getAccessToken(WechatMpAppConfig config) {
                return "central-token";
            }

            @Override
            public String forceRefreshAccessToken(WechatMpAppConfig config) {
                return "central-token-refreshed";
            }

            @Override
            public String refreshIfMatches(WechatMpAppConfig config, String failedToken) {
                return "central-token-cas";
            }

            @Override
            public void invalidate(String appId) {
            }
        };
        contextRunner
                .withBean("centralTokenProvider", WechatMpAccessTokenProvider.class, () -> customProvider)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(WechatMpAccessTokenProvider.class);
                    assertThat(ctx.getBean(WechatMpAccessTokenProvider.class)).isSameAs(customProvider);
                });
    }
}
