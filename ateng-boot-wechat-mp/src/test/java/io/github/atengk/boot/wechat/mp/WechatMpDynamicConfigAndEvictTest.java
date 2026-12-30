package io.github.atengk.boot.wechat.mp;

import io.github.atengk.boot.wechat.mp.event.WechatMpConfigEvictedEvent;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.registry.LocalWechatMpConfigEvictBroadcaster;
import io.github.atengk.boot.wechat.mp.registry.RedisWechatMpConfigEvictBroadcaster;
import io.github.atengk.boot.wechat.mp.registry.WechatMpConfigRegistry;
import io.github.atengk.boot.wechat.mp.spi.WechatMpConfigProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

/**
 * 动态配置 SPI、动静隔离 LRU+TTL 正负缓存、Single-Flight、级联驱逐与 Redis Pub/Sub 防自回环单元测试
 *
 * @author Ateng
 * @since 2026-12-24
 */
@DisplayName("WechatMp 动态配置缓存与集群热驱逐测试")
class WechatMpDynamicConfigAndEvictTest {

    @Test
    @DisplayName("动态 SPI 优先于静态配置、LRU+TTL 正负缓存与 16 线程 Single-Flight 防穿透")
    void dynamicPriorityLruTtlNegativeAndSingleFlight() throws Exception {
        Map<String, WechatMpAppConfig> db = new ConcurrentHashMap<>();
        db.put("shared", WechatMpAppConfig.of("shared", "dyn-shared-id", "dyn-shared-sec"));
        db.put("t1", WechatMpAppConfig.of("t1", "id-t1", "sec-t1"));
        db.put("t2", WechatMpAppConfig.of("t2", "id-t2", "sec-t2"));
        db.put("t3", WechatMpAppConfig.of("t3", "id-t3", "sec-t3"));

        AtomicInteger findCalls = new AtomicInteger();
        WechatMpConfigProvider provider = appKey -> {
            findCalls.incrementAndGet();
            return Optional.ofNullable(db.get(appKey));
        };

        MutableClock clock = new MutableClock(Instant.parse("2026-12-24T00:00:00Z"));
        WechatMpProperties props = new WechatMpProperties();
        props.getRegistry().setDynamicCacheMaxSize(2);
        props.getRegistry().setDynamicCacheTtl(Duration.ofMinutes(5));
        props.getRegistry().setNegativeCacheTtl(Duration.ofSeconds(30));
        props.getApps().put("shared", appProps("static-shared-id", "static-shared-sec"));
        props.getApps().put("static-only", appProps("static-only-id", "static-only-sec"));

        WechatMpConfigRegistry registry = new WechatMpConfigRegistry(props, provider, clock);

        // 动态优先覆写同名静态配置，未命中回退静态配置
        assertThat(registry.findByKeyWithSource("shared")).get().satisfies(r -> {
            assertThat(r.dynamic()).isTrue();
            assertThat(r.config().getAppId()).isEqualTo("dyn-shared-id");
        });
        assertThat(registry.findByKeyWithSource("static-only")).get().satisfies(r -> {
            assertThat(r.dynamic()).isFalse();
            assertThat(r.config().getAppId()).isEqualTo("static-only-id");
        });

        // 负缓存短 TTL 防穿透
        int beforeNeg = findCalls.get();
        assertThat(registry.findByKey("missing-key")).isEmpty();
        assertThat(registry.findByKey("missing-key")).isEmpty();
        assertThat(findCalls.get() - beforeNeg).isEqualTo(1);
        clock.advance(Duration.ofSeconds(31));
        assertThat(registry.findByKey("missing-key")).isEmpty();
        assertThat(findCalls.get() - beforeNeg).isEqualTo(2);

        // 正缓存容量上限为 2，插入 t1、t2、t3 后淘汰最早键
        registry.evictAll();
        int beforeLru = findCalls.get();
        assertThat(registry.findByKey("t1")).isPresent();
        assertThat(registry.findByKey("t2")).isPresent();
        assertThat(registry.findByKey("t3")).isPresent();
        assertThat(registry.dynamicCacheSize()).isEqualTo(2);
        assertThat(findCalls.get() - beforeLru).isEqualTo(3);

        // 正缓存 TTL 过期重载
        clock.advance(Duration.ofMinutes(6));
        int beforeReload = findCalls.get();
        assertThat(registry.findByKey("t3")).isPresent();
        assertThat(findCalls.get() - beforeReload).isEqualTo(1);

        // 16 线程 Single-Flight 并发回源仅触发 1 次 findByKey
        registry.evictAll();
        int beforeSf = findCalls.get();
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch gate = new CountDownLatch(1);
        try {
            List<Future<Optional<WechatMpAppConfig>>> futures = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                futures.add(pool.submit(() -> {
                    gate.await();
                    return registry.findByKey("t1");
                }));
            }
            gate.countDown();
            for (Future<Optional<WechatMpAppConfig>> f : futures) {
                assertThat(f.get()).isPresent();
            }
            assertThat(findCalls.get() - beforeSf).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("evictAll 保留静态配置；evict/evictByAppId 默认联动失效令牌且支持保留令牌重载")
    void evictIsolationAndTokenCascade() {
        List<String> invalidatedTokens = new ArrayList<>();
        List<String> spiEvicts = new ArrayList<>();
        List<WechatMpConfigEvictedEvent> events = new ArrayList<>();

        WechatMpConfigProvider provider = new WechatMpConfigProvider() {
            @Override
            public Optional<WechatMpAppConfig> findByKey(String appKey) {
                if ("dyn1".equals(appKey)) {
                    return Optional.of(WechatMpAppConfig.of("dyn1", "dyn-id-1", "dyn-secret-1"));
                }
                if ("dyn2".equals(appKey)) {
                    return Optional.of(WechatMpAppConfig.of("dyn2", "dyn-id-2", "dyn-secret-2"));
                }
                return Optional.empty();
            }

            @Override
            public Optional<WechatMpAppConfig> findByAppId(String appId) {
                return "dyn-id-2".equals(appId)
                        ? Optional.of(WechatMpAppConfig.of("dyn2", "dyn-id-2", "dyn-secret-2"))
                        : Optional.empty();
            }

            @Override
            public void evict(String appKey) {
                spiEvicts.add(appKey);
            }

            @Override
            public void evictAll() {
                spiEvicts.add("__ALL__");
            }
        };

        WechatMpProperties props = new WechatMpProperties();
        props.getApps().put("static1", appProps("static-id-1", "static-sec-1"));
        WechatMpConfigRegistry registry = new WechatMpConfigRegistry(props, provider);
        registry.setAccessTokenInvalidator(invalidatedTokens::add);
        registry.setEvictBroadcaster(new LocalWechatMpConfigEvictBroadcaster(ev -> {
            if (ev instanceof WechatMpConfigEvictedEvent w) {
                events.add(w);
            }
        }));

        assertThat(registry.findByKey("dyn1")).isPresent();
        assertThat(registry.findByAppId("dyn-id-2")).isPresent();

        // 显式保留令牌
        registry.evict("dyn1", false);
        assertThat(invalidatedTokens).isEmpty();
        assertThat(spiEvicts).contains("dyn1");

        // 按 AppId 默认联动失效令牌
        registry.evictByAppId("dyn-id-2");
        assertThat(invalidatedTokens).containsExactly("dyn-id-2");
        assertThat(spiEvicts).contains("dyn2");

        // evictAll 保留静态配置
        registry.evictAll();
        assertThat(registry.staticSize()).isEqualTo(1);
        assertThat(registry.dynamicCacheSize()).isZero();
        assertThat(registry.resolveByAppId("static-id-1").getAppKey()).isEqualTo("static1");
        assertThat(spiEvicts).contains("__ALL__");

        assertThat(events).hasSize(3);
        for (WechatMpConfigEvictedEvent event : events) {
            assertThat(event.toString()).doesNotContain("dyn-secret-1").doesNotContain("static-sec-1");
            assertThat(event.isFromCluster()).isFalse();
        }
    }

    @Test
    @DisplayName("双节点 Redis Pub/Sub 驱逐广播：nodeId 防自回环且远端节点不二次广播")
    void dualNodeRedisPubSubEvictBroadcaster() {
        List<String> published = new ArrayList<>();
        StringRedisTemplate redisA = mock(StringRedisTemplate.class);
        doAnswer(inv -> {
            published.add(inv.getArgument(1));
            return 1L;
        }).when(redisA).convertAndSend(anyString(), anyString());

        StringRedisTemplate redisB = mock(StringRedisTemplate.class);
        List<String> republishedByB = new ArrayList<>();
        doAnswer(inv -> {
            republishedByB.add(inv.getArgument(1));
            return 1L;
        }).when(redisB).convertAndSend(anyString(), anyString());

        List<WechatMpConfigEvictedEvent> eventsA = new ArrayList<>();
        List<WechatMpConfigEvictedEvent> eventsB = new ArrayList<>();

        WechatMpConfigProvider provider = key -> "tenant-x".equals(key)
                ? Optional.of(WechatMpAppConfig.of("tenant-x", "wx-x", "sec-x")) : Optional.empty();
        WechatMpProperties props = new WechatMpProperties();
        WechatMpConfigRegistry regA = new WechatMpConfigRegistry(props, provider);
        WechatMpConfigRegistry regB = new WechatMpConfigRegistry(props, provider);

        RedisWechatMpConfigEvictBroadcaster broadcasterA = new RedisWechatMpConfigEvictBroadcaster(
                redisA, regA, ev -> eventsA.add((WechatMpConfigEvictedEvent) ev), "ateng:wechat:mp:config:evict");
        RedisWechatMpConfigEvictBroadcaster broadcasterB = new RedisWechatMpConfigEvictBroadcaster(
                redisB, regB, ev -> eventsB.add((WechatMpConfigEvictedEvent) ev), "ateng:wechat:mp:config:evict");
        regA.setEvictBroadcaster(broadcasterA);
        regB.setEvictBroadcaster(broadcasterB);

        assertThat(regA.findByKey("tenant-x")).isPresent();
        assertThat(regB.findByKey("tenant-x")).isPresent();
        assertThat(regB.dynamicCacheSize()).isEqualTo(1);

        regA.evict("tenant-x");
        assertThat(published).hasSize(1);
        byte[] msgBytes = published.get(0).getBytes(StandardCharsets.UTF_8);
        DefaultMessage redisMsg = new DefaultMessage("ateng:wechat:mp:config:evict".getBytes(StandardCharsets.UTF_8), msgBytes);

        // 节点 A 收到自身广播按 nodeId 忽略
        broadcasterA.onMessage(redisMsg, null);
        assertThat(eventsA).hasSize(1);
        assertThat(eventsA.get(0).isFromCluster()).isFalse();

        // 节点 B 收到远端广播：清理本地动态缓存，发布 fromCluster=true 事件且不二次外发
        broadcasterB.onMessage(redisMsg, null);
        assertThat(regB.dynamicCacheSize()).isZero();
        assertThat(eventsB).hasSize(1);
        assertThat(eventsB.get(0).isFromCluster()).isTrue();
        assertThat(republishedByB).isEmpty();
    }

    private static WechatMpProperties.AppProperties appProps(String appId, String secret) {
        WechatMpProperties.AppProperties p = new WechatMpProperties.AppProperties();
        p.setAppId(appId);
        p.setAppSecret(secret);
        p.setEnabled(true);
        return p;
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> current;

        private MutableClock(Instant initial) {
            this.current = new AtomicReference<>(initial);
        }

        void advance(Duration delta) {
            current.updateAndGet(now -> now.plus(delta));
        }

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
            return current.get();
        }
    }
}
