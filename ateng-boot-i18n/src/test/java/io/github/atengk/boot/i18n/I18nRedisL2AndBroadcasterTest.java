package io.github.atengk.boot.i18n;

import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.i18n.autoconfigure.AtengI18nAutoConfiguration;
import io.github.atengk.boot.i18n.broadcaster.I18nInvalidationBroadcaster;
import io.github.atengk.boot.i18n.broadcaster.LocalI18nInvalidationBroadcaster;
import io.github.atengk.boot.i18n.broadcaster.RedisI18nInvalidationBroadcaster;
import io.github.atengk.boot.i18n.cache.I18nL2CacheStore;
import io.github.atengk.boot.i18n.cache.RedisI18nL2CacheStore;
import io.github.atengk.boot.i18n.core.DynamicMessageSource;
import io.github.atengk.boot.i18n.event.I18nMessageRefreshEvent;
import io.github.atengk.boot.i18n.properties.I18nProperties;
import io.github.atengk.boot.i18n.spi.I18nMessageLoader;
import io.github.atengk.boot.i18n.spi.I18nScopeResolver;
import io.github.atengk.boot.i18n.template.I18nTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 动态国际化 Redis L2 共享缓存、Fail-Open 冷却降级与防自回环集群广播测试
 *
 * @author Ateng
 * @since 2026-12-16
 */
@DisplayName("I18n Redis L2 与集群失效广播单元测试")
class I18nRedisL2AndBroadcasterTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AtengI18nAutoConfiguration.class,
                    MessageSourceAutoConfiguration.class
            ));

    @BeforeEach
    @AfterEach
    void cleanupLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    @DisplayName("无 Redis 环境平滑装配 LocalI18nInvalidationBroadcaster 并通过失效触发 I18nMessageRefreshEvent")
    void shouldFallbackToLocalBroadcasterWithoutRedis() {
        List<I18nMessageRefreshEvent> receivedEvents = new ArrayList<>();

        contextRunner
                .withBean("refreshEventCollector", org.springframework.context.ApplicationListener.class,
                        () -> (org.springframework.context.ApplicationListener<I18nMessageRefreshEvent>) receivedEvents::add)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(I18nL2CacheStore.class);
                    assertThat(context).hasSingleBean(LocalI18nInvalidationBroadcaster.class);
                    assertThat(context).hasSingleBean(I18nInvalidationBroadcaster.class);

                    I18nTemplate template = context.getBean(I18nTemplate.class);
                    template.invalidate("tenant:t1", Locale.US);

                    assertThat(receivedEvents).hasSize(1);
                    I18nMessageRefreshEvent event = receivedEvents.get(0);
                    assertThat(event.getScope()).isEqualTo("tenant:t1");
                    assertThat(event.getLocale()).isEqualTo(Locale.US);
                    assertThat(event.isFromCluster()).isFalse();
                });
    }

    @Test
    @DisplayName("存在 StringRedisTemplate 时自动装配 Redis L2 与集群广播器并验证空哨兵双 TTL 与 SCAN 清理")
    @SuppressWarnings("unchecked")
    void shouldUseRedisL2EmptySentinelDualTtlAndScanEviction() {
        Map<String, Map<String, String>> fakeRedisHashes = new ConcurrentHashMap<>();
        Map<String, Duration> fakeTtls = new ConcurrentHashMap<>();

        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        when(redisTemplate.opsForHash()).thenReturn(hashOps);

        when(hashOps.entries(anyString())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            Map<String, String> found = fakeRedisHashes.get(key);
            return found != null ? new HashMap<>(found) : new HashMap<>();
        });
        doAnswer(inv -> {
            String key = inv.getArgument(0);
            String field = inv.getArgument(1);
            String val = inv.getArgument(2);
            fakeRedisHashes.computeIfAbsent(key, k -> new ConcurrentHashMap<>()).put(field, val);
            return null;
        }).when(hashOps).put(anyString(), any(), any());
        doAnswer(inv -> {
            String key = inv.getArgument(0);
            Map<Object, Object> entries = inv.getArgument(1);
            Map<String, String> bucket = fakeRedisHashes.computeIfAbsent(key, k -> new ConcurrentHashMap<>());
            entries.forEach((k, v) -> bucket.put(String.valueOf(k), String.valueOf(v)));
            return null;
        }).when(hashOps).putAll(anyString(), anyMap());
        when(redisTemplate.delete(anyString())).thenAnswer(inv -> fakeRedisHashes.remove(inv.<String>getArgument(0)) != null);
        when(redisTemplate.delete(anyCollection())).thenAnswer(inv -> {
            long count = 0;
            for (Object key : inv.<java.util.Collection<?>>getArgument(0)) {
                if (fakeRedisHashes.remove(String.valueOf(key)) != null) {
                    count++;
                }
            }
            return count;
        });
        when(redisTemplate.expire(anyString(), any(Duration.class))).thenAnswer(inv -> {
            fakeTtls.put(inv.getArgument(0), inv.getArgument(1));
            return true;
        });
        when(redisTemplate.scan(any(ScanOptions.class))).thenAnswer(inv -> {
            List<String> keys = new ArrayList<>(fakeRedisHashes.keySet());
            Iterator<String> it = keys.iterator();
            Cursor<String> cursor = mock(Cursor.class);
            when(cursor.hasNext()).thenAnswer(i -> it.hasNext());
            when(cursor.next()).thenAnswer(i -> it.next());
            return cursor;
        });

        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
        org.springframework.data.redis.connection.RedisConnection mockConnection =
                mock(org.springframework.data.redis.connection.RedisConnection.class);
        org.springframework.data.redis.connection.Subscription mockSubscription =
                mock(org.springframework.data.redis.connection.Subscription.class);
        when(connectionFactory.getConnection()).thenReturn(mockConnection);
        when(mockConnection.getSubscription()).thenReturn(mockSubscription);
        org.mockito.Mockito.doAnswer(inv -> {
            Object listener = inv.getArgument(0);
            if (listener instanceof org.springframework.data.redis.connection.SubscriptionListener subListener) {
                for (int i = 1; i < inv.getArguments().length; i++) {
                    Object arg = inv.getArgument(i);
                    if (arg instanceof byte[] channel) {
                        subListener.onChannelSubscribed(channel, 1L);
                    } else if (arg instanceof byte[][] channels) {
                        for (byte[] channel : channels) {
                            subListener.onChannelSubscribed(channel, 1L);
                        }
                    }
                }
            }
            return null;
        }).when(mockConnection).subscribe(any(), any());
        AtomicInteger loaderCalls = new AtomicInteger(0);
        I18nMessageLoader loader = (scope, locale) -> {
            loaderCalls.incrementAndGet();
            if (Locale.US.equals(locale)) {
                return Map.of("hello", "Hello Redis L2");
            }
            return Map.of();
        };

        contextRunner
                .withBean(StringRedisTemplate.class, () -> redisTemplate)
                .withBean(RedisConnectionFactory.class, () -> connectionFactory)
                .withBean(I18nMessageLoader.class, () -> loader)
                .run(context -> {
                    assertThat(context).hasSingleBean(RedisI18nL2CacheStore.class);
                    assertThat(context).hasSingleBean(RedisI18nInvalidationBroadcaster.class);
                    assertThat(context).hasBean("i18nInvalidationRedisMessageListenerContainer");

                    DynamicMessageSource dms = context.getBean(DynamicMessageSource.class);
                    I18nTemplate template = context.getBean(I18nTemplate.class);

                    // 1. 冷加载写入 Redis L2（非空走 l2Ttl=1h，空集写入 __ATENG_I18N_EMPTY__ 哨兵并走 l2EmptyTtl=5m）
                    assertThat(template.getMessage("hello", null, Locale.US)).isEqualTo("Hello Redis L2");
                    assertThat(fakeRedisHashes.get("ateng:i18n:default:en-US")).containsEntry("hello", "Hello Redis L2");
                    assertThat(fakeTtls.get("ateng:i18n:default:en-US")).isEqualTo(Duration.ofHours(1));

                    assertThat(template.getMessage("missing", null, "fallback", Locale.JAPAN)).isEqualTo("fallback");
                    assertThat(fakeRedisHashes.get("ateng:i18n:default:ja-JP"))
                            .containsEntry(RedisI18nL2CacheStore.EMPTY_SENTINEL_FIELD, RedisI18nL2CacheStore.EMPTY_SENTINEL_VALUE);
                    assertThat(fakeTtls.get("ateng:i18n:default:ja-JP")).isEqualTo(Duration.ofMinutes(5));
                    assertThat(loaderCalls.get()).isEqualTo(2);

                    // 2. 清空 L1 模拟另一 Pod 命中 Redis L2 共享与空哨兵跳过 Loader 回源
                    dms.invalidateLocal(null, null);
                    assertThat(template.getMessage("hello", null, Locale.US)).isEqualTo("Hello Redis L2");
                    assertThat(template.getMessage("missing", null, "fallback", Locale.JAPAN)).isEqualTo("fallback");
                    assertThat(loaderCalls.get()).isEqualTo(2);

                    // 3. 全量失效必须通过游标 SCAN 清理而非 KEYS *
                    template.invalidateAll();
                    verify(redisTemplate, never()).keys(anyString());
                    verify(redisTemplate, times(1)).scan(any(ScanOptions.class));
                    assertThat(fakeRedisHashes).isEmpty();
                });
    }

    @Test
    @DisplayName("Redis 读写超限或异常时 Fail-Open 降级至 L1/Loader 并触发冷却窗口短路")
    @SuppressWarnings("unchecked")
    void shouldFailOpenAndEnterCooldownWhenRedisThrows() {
        StringRedisTemplate brokenRedis = mock(StringRedisTemplate.class);
        HashOperations<String, Object, Object> hashOps = mock(HashOperations.class);
        when(brokenRedis.opsForHash()).thenReturn(hashOps);
        when(hashOps.entries(anyString())).thenThrow(new RuntimeException("Redis connection timed out"));

        I18nProperties props = new I18nProperties();
        props.getCache().setL2FailureCooldown(Duration.ofSeconds(10));
        RedisI18nL2CacheStore l2Store = new RedisI18nL2CacheStore(brokenRedis, props);

        DynamicMessageSource dms = new DynamicMessageSource(
                (scope, locale) -> Map.of("msg.ok", "Fallback To Loader"),
                I18nScopeResolver.single("default"),
                props,
                l2Store
        );
        I18nTemplate template = new I18nTemplate(dms, props);

        // 首次触发异常后立即进入冷却，业务查词无损回退 Loader
        assertThat(template.getMessage("msg.ok", null, Locale.US)).isEqualTo("Fallback To Loader");
        assertThat(l2Store.isInCooldown()).isTrue();
        verify(hashOps, times(1)).entries("ateng:i18n:default:en-US");

        // 冷却期内即使清理 L1 再次查词也不再尝试同步打 Redis（防止连续阻塞超时）
        dms.invalidateLocal(null, null);
        assertThat(template.getMessage("msg.ok", null, Locale.US)).isEqualTo("Fallback To Loader");
        verify(hashOps, times(1)).entries("ateng:i18n:default:en-US");
    }

    @Test
    @DisplayName("RedisI18nInvalidationBroadcaster 过滤同 instanceId 自回环并响应远端失效清理 L1 与触发 fromCluster=true")
    void shouldIgnoreSelfEchoAndProcessRemoteInvalidation() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        AtomicReference<String> versionRef = new AtomicReference<>("v1");
        AtomicReference<String> msgRef = new AtomicReference<>("Old Message");

        I18nMessageLoader loader = new I18nMessageLoader() {
            @Override
            public Map<String, String> loadMessages(String scope, Locale locale) {
                return Map.of("k", msgRef.get());
            }

            @Override
            public String getVersion(String scope, Locale locale) {
                return versionRef.get();
            }
        };

        I18nProperties props = new I18nProperties();
        DynamicMessageSource dms = new DynamicMessageSource(loader, I18nScopeResolver.single("default"), props);
        List<I18nMessageRefreshEvent> publishedEvents = new ArrayList<>();
        ApplicationEventPublisher publisher = event -> {
            if (event instanceof I18nMessageRefreshEvent refreshEvent) {
                publishedEvents.add(refreshEvent);
            }
        };

        RedisI18nInvalidationBroadcaster broadcaster = new RedisI18nInvalidationBroadcaster(
                redisTemplate, dms, publisher, "ateng:i18n:cache:invalidate");
        I18nTemplate template = new I18nTemplate(dms, props, broadcaster);

        // 预热 L1（版本 v1）
        assertThat(template.getMessage("k", null, Locale.US)).isEqualTo("Old Message");

        // 1. 收到同 instanceId 自回环消息：完全忽略，L1 不失效、不发布事件
        msgRef.set("New Message");
        String selfEchoJson = JsonUtil.toJsonString(Map.of(
                "instanceId", broadcaster.getInstanceId(),
                "scope", "default",
                "localeTag", "en-US"
        ));
        broadcaster.onMessage(new DefaultMessage("ateng:i18n:cache:invalidate".getBytes(StandardCharsets.UTF_8),
                selfEchoJson.getBytes(StandardCharsets.UTF_8)), null);
        assertThat(template.getMessage("k", null, Locale.US)).isEqualTo("Old Message");
        assertThat(publishedEvents).isEmpty();

        // 2. 收到其他实例广播：清理 L1 并发布 fromCluster=true 本地事件（绝不再次调用 convertAndSend）
        String remoteJson = JsonUtil.toJsonString(Map.of(
                "instanceId", "remote-node-002",
                "scope", "default",
                "localeTag", "en-US"
        ));
        broadcaster.onMessage(new DefaultMessage("ateng:i18n:cache:invalidate".getBytes(StandardCharsets.UTF_8),
                remoteJson.getBytes(StandardCharsets.UTF_8)), null);
        assertThat(template.getMessage("k", null, Locale.US)).isEqualTo("New Message");
        assertThat(publishedEvents).hasSize(1);
        assertThat(publishedEvents.get(0).isFromCluster()).isTrue();
        assertThat(publishedEvents.get(0).getScope()).isEqualTo("default");
        assertThat(publishedEvents.get(0).getLocale()).isEqualTo(Locale.US);
        verify(redisTemplate, never()).convertAndSend(anyString(), anyString());

        // 3. 显式调用 refreshIfChanged：版本未变返回 false，版本变更为 v2 时失效并广播
        assertThat(template.refreshIfChanged("default", Locale.US)).isFalse();
        versionRef.set("v2");
        msgRef.set("V2 Message");
        assertThat(template.refreshIfChanged("default", Locale.US)).isTrue();
        assertThat(template.getMessage("k", null, Locale.US)).isEqualTo("V2 Message");
        verify(redisTemplate, times(1)).convertAndSend(anyString(), anyString());
        assertThat(publishedEvents).hasSize(2);
        assertThat(publishedEvents.get(1).isFromCluster()).isFalse();
    }
}
