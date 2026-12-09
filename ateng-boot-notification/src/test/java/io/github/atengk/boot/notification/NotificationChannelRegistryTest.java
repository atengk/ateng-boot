package io.github.atengk.boot.notification;

import io.github.atengk.boot.notification.channel.NotificationChannel;
import io.github.atengk.boot.notification.channel.NotificationChannelProvider;
import io.github.atengk.boot.notification.channel.NotificationChannelRegistry;
import io.github.atengk.boot.notification.channel.NotificationChannelResolver;
import io.github.atengk.boot.notification.event.NotificationChannelEvictEvent;
import io.github.atengk.boot.notification.exception.NotificationException;
import io.github.atengk.boot.notification.exception.NotificationResultCode;
import io.github.atengk.boot.notification.model.Platform;
import io.github.atengk.boot.notification.properties.NotificationRegistryProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 通知多命名渠道注册中心单元测试
 *
 * @author Ateng
 * @since 2026-10-23
 */
@DisplayName("通知渠道注册中心单元测试")
class NotificationChannelRegistryTest {

    private NotificationChannelRegistry registry;

    @BeforeEach
    void setUp() {
        registry = new NotificationChannelRegistry("default-channel");
    }

    @Test
    @DisplayName("测试基础增删查与清空功能")
    void testBasicCrud() {
        NotificationChannel channel = NotificationChannel.builder()
                .name("ops-alert")
                .platform(Platform.DINGTALK)
                .webhook("https://oapi.dingtalk.com/robot/send?access_token=123")
                .build();

        registry.register(channel);
        assertThat(registry.has("ops-alert")).isTrue();
        assertThat(registry.size()).isEqualTo(1);
        assertThat(registry.get("ops-alert")).isEqualTo(channel);
        assertThat(registry.getAll()).containsKey("ops-alert");

        // 注销
        NotificationChannel removed = registry.unregister("ops-alert");
        assertThat(removed).isEqualTo(channel);
        assertThat(registry.has("ops-alert")).isFalse();
        assertThat(registry.size()).isEqualTo(0);

        // 清空
        registry.register(channel);
        registry.clear();
        assertThat(registry.size()).isEqualTo(0);
    }

    @Test
    @DisplayName("测试回退默认渠道")
    void testDefaultChannelFallback() {
        NotificationChannel defaultChannel = NotificationChannel.builder()
                .name("default-channel")
                .platform(Platform.WECOM)
                .webhook("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=123")
                .build();

        registry.register(defaultChannel);

        // 显式查询 null、空白或 "default" 均应命中 default-channel
        assertThat(registry.get(null)).isEqualTo(defaultChannel);
        assertThat(registry.get("")).isEqualTo(defaultChannel);
        assertThat(registry.get("default")).isEqualTo(defaultChannel);
        assertThat(registry.get("DEFAULT")).isEqualTo(defaultChannel);
    }

    @Test
    @DisplayName("测试动态解析器 SPI (NotificationChannelResolver) 介入路由")
    void testDynamicChannelResolver() {
        NotificationChannel tenantChannel = NotificationChannel.builder()
                .name("tenant-001")
                .platform(Platform.FEISHU)
                .webhook("https://open.feishu.cn/open-apis/bot/v2/hook/abc")
                .build();
        registry.register(tenantChannel);

        // 注册解析器，动态返回 tenant-001
        NotificationChannelResolver resolver = () -> "tenant-001";
        registry.addResolver(resolver);

        // 未传渠道名称时，解析器优先于默认渠道
        assertThat(registry.get(null)).isEqualTo(tenantChannel);

        // 移除解析器后回退默认渠道
        registry.removeResolver(resolver);
        assertThatThrownBy(() -> registry.get(null))
                .isInstanceOf(NotificationException.class)
                .extracting(ex -> ((NotificationException) ex).getResultCode())
                .isEqualTo(NotificationResultCode.NOTIFICATION_CHANNEL_NOT_FOUND);
    }

    @Test
    @DisplayName("测试动态供给器 SPI (NotificationChannelProvider) 懒加载与自动缓存")
    void testDynamicChannelProviderLazyLoad() {
        NotificationChannel remoteChannel = NotificationChannel.builder()
                .name("remote-db-channel")
                .platform(Platform.GENERIC)
                .webhook("https://api.example.com/webhook")
                .build();

        NotificationChannelProvider provider = name -> {
            if ("remote-db-channel".equals(name)) {
                return remoteChannel;
            }
            return null;
        };

        registry.addProvider(provider);

        // 初始缓存中无此渠道
        assertThat(registry.has("remote-db-channel")).isFalse();

        // 查询时通过 provider 懒加载并自动存入动态缓存（不污染静态 getAll/size）
        NotificationChannel loaded = registry.get("remote-db-channel");
        assertThat(loaded).isEqualTo(remoteChannel);
        assertThat(registry.has("remote-db-channel")).isTrue();
        assertThat(registry.dynamicSize()).isEqualTo(1);
        assertThat(registry.size()).isEqualTo(0);
        assertThat(registry.getAll()).doesNotContainKey("remote-db-channel");
    }

    @Test
    @DisplayName("测试未找到渠道抛出语义化业务异常")
    void testChannelNotFoundException() {
        assertThatThrownBy(() -> registry.get("unknown-channel"))
                .isInstanceOf(NotificationException.class)
                .extracting(ex -> ((NotificationException) ex).getResultCode())
                .isEqualTo(NotificationResultCode.NOTIFICATION_CHANNEL_NOT_FOUND);
    }

    @Test
    @DisplayName("测试注销渠道时自动发布 NotificationChannelEvictEvent 事件")
    void testChannelUnregisterPublishesEvictEvent() {
        AtomicReference<NotificationChannelEvictEvent> capturedEvent = new AtomicReference<>();
        registry.setEventPublisher(event -> {
            if (event instanceof NotificationChannelEvictEvent evictEvent) {
                capturedEvent.set(evictEvent);
            }
        });

        NotificationChannel channel = NotificationChannel.builder()
                .name("test-evict-channel")
                .platform(Platform.FEISHU)
                .webhook("https://open.feishu.cn/open-apis/bot/v2/hook/xxx")
                .build();
        registry.register(channel);

        NotificationChannel removed = registry.unregister("test-evict-channel");
        assertThat(removed).isEqualTo(channel);
        assertThat(capturedEvent.get()).isNotNull();
        assertThat(capturedEvent.get().getChannelName()).isEqualTo("test-evict-channel");
        assertThat(capturedEvent.get().getEvictedChannel()).isEqualTo(channel);
    }

    @Test
    @DisplayName("测试热更新同名渠道时自动发布 NotificationChannelEvictEvent 驱逐旧配置")
    void testChannelOverwritePublishesEvictEvent() {
        AtomicReference<NotificationChannelEvictEvent> capturedEvent = new AtomicReference<>();
        registry.setEventPublisher(event -> {
            if (event instanceof NotificationChannelEvictEvent evictEvent) {
                capturedEvent.set(evictEvent);
            }
        });

        NotificationChannel oldChannel = NotificationChannel.builder()
                .name("hot-update-channel")
                .platform(Platform.DINGTALK)
                .webhook("https://oapi.dingtalk.com/robot/send?access_token=old")
                .build();
        NotificationChannel newChannel = NotificationChannel.builder()
                .name("hot-update-channel")
                .platform(Platform.DINGTALK)
                .webhook("https://oapi.dingtalk.com/robot/send?access_token=new")
                .build();

        registry.register(oldChannel);
        assertThat(capturedEvent.get()).isNull();

        registry.register(newChannel);
        assertThat(capturedEvent.get()).isNotNull();
        assertThat(capturedEvent.get().getChannelName()).isEqualTo("hot-update-channel");
        assertThat(capturedEvent.get().getEvictedChannel()).isEqualTo(oldChannel);
    }

    @Test
    @DisplayName("测试清空全部渠道时为所有已缓存渠道发布 NotificationChannelEvictEvent 事件")
    void testChannelClearPublishesEvictEventsForAllEntries() {
        List<NotificationChannelEvictEvent> capturedEvents = new ArrayList<>();
        registry.setEventPublisher(event -> {
            if (event instanceof NotificationChannelEvictEvent evictEvent) {
                capturedEvents.add(evictEvent);
            }
        });

        NotificationChannel ch1 = NotificationChannel.builder()
                .name("clear-channel-1")
                .platform(Platform.WECOM)
                .webhook("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=111")
                .build();
        NotificationChannel ch2 = NotificationChannel.builder()
                .name("clear-channel-2")
                .platform(Platform.FEISHU)
                .webhook("https://open.feishu.cn/open-apis/bot/v2/hook/222")
                .build();

        registry.register(ch1);
        registry.register(ch2);
        assertThat(capturedEvents).isEmpty();

        registry.clear();
        assertThat(registry.size()).isEqualTo(0);
        assertThat(capturedEvents)
                .extracting(NotificationChannelEvictEvent::getChannelName)
                .containsExactlyInAnyOrder("clear-channel-1", "clear-channel-2");
    }

    @Test
    @DisplayName("测试动态缓存有界 LRU 淘汰、TTL 惰性过期重载及动态驱逐集群广播标记")
    void testDynamicCacheBoundedLruTtlAndEvictEvents() {
        NotificationRegistryProperties regProps = new NotificationRegistryProperties();
        regProps.setDynamicCacheMaxSize(2);
        regProps.setDynamicCacheTtl(Duration.ofMinutes(5));

        AtomicReference<Instant> nowRef = new AtomicReference<>(Instant.parse("2026-12-10T00:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneId.of("UTC");
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return nowRef.get();
            }
        };

        NotificationChannelRegistry boundedRegistry = new NotificationChannelRegistry("default-channel", regProps, mutableClock);
        List<NotificationChannelEvictEvent> events = new ArrayList<>();
        boundedRegistry.setEventPublisher(e -> {
            if (e instanceof NotificationChannelEvictEvent evict) {
                events.add(evict);
            }
        });

        AtomicInteger loadCount = new AtomicInteger(0);
        boundedRegistry.addProvider(name -> {
            loadCount.incrementAndGet();
            return NotificationChannel.builder()
                    .name(name)
                    .platform(Platform.GENERIC)
                    .webhook("https://api.example.com/webhook/" + name + "?v=" + loadCount.get())
                    .build();
        });

        // 1. 静态注册永远独立于动态缓存，且不随动态驱逐清空
        boundedRegistry.register(NotificationChannel.builder()
                .name("static-ops")
                .platform(Platform.WECOM)
                .webhook("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=static1")
                .build());

        // 2. 加载 3 个动态渠道超出 maxSize=2，最早访问的 dyn-1 被 LRU 淘汰
        boundedRegistry.get("dyn-1");
        boundedRegistry.get("dyn-2");
        boundedRegistry.get("dyn-1"); // 刷新 dyn-1 最近访问
        boundedRegistry.get("dyn-3"); // 淘汰 dyn-2
        assertThat(boundedRegistry.dynamicSize()).isEqualTo(2);
        assertThat(boundedRegistry.has("dyn-1")).isTrue();
        assertThat(boundedRegistry.has("dyn-2")).isFalse();
        assertThat(boundedRegistry.has("dyn-3")).isTrue();
        assertThat(boundedRegistry.size()).isEqualTo(1);

        // 3. TTL 过期后下次 get 自动惰性淘汰并回源重新加载
        int beforeExpiryLoads = loadCount.get();
        boundedRegistry.get("dyn-1");
        assertThat(loadCount.get()).isEqualTo(beforeExpiryLoads);

        nowRef.set(nowRef.get().plus(Duration.ofMinutes(6)));
        assertThat(boundedRegistry.has("dyn-1")).isFalse();
        assertThat(boundedRegistry.dynamicSize()).isEqualTo(0);
        NotificationChannel reloaded = boundedRegistry.get("dyn-1");
        assertThat(loadCount.get()).isEqualTo(beforeExpiryLoads + 1);
        assertThat(reloaded.getWebhook()).contains("v=" + loadCount.get());

        // 4. evictDynamic / evictAllDynamic 发布 broadcastCluster=true，而静态池安然无恙
        events.clear();
        boundedRegistry.evictDynamic("dyn-1");
        assertThat(events).hasSize(1);
        assertThat(events.get(0).isBroadcastCluster()).isTrue();
        assertThat(events.get(0).isFromCluster()).isFalse();
        assertThat(events.get(0).isClearAll()).isFalse();

        boundedRegistry.evictAllDynamic();
        assertThat(events).hasSize(2);
        assertThat(events.get(1).isClearAll()).isTrue();
        assertThat(events.get(1).isBroadcastCluster()).isTrue();
        assertThat(boundedRegistry.size()).isEqualTo(1);
    }
}
