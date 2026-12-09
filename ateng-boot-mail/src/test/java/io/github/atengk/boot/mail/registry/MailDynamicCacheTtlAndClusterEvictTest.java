package io.github.atengk.boot.mail.registry;

import io.github.atengk.boot.mail.autoconfigure.AtengMailAutoConfiguration;
import io.github.atengk.boot.mail.event.MailAccountEvictEvent;
import io.github.atengk.boot.mail.listener.MailAccountEvictListener;
import io.github.atengk.boot.mail.model.AuthMode;
import io.github.atengk.boot.mail.model.MailAccount;
import io.github.atengk.boot.mail.properties.MailProperties;
import io.github.atengk.boot.mail.provider.MailAccountProvider;
import io.github.atengk.boot.mail.template.MailTemplate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * 工单 #1227 动态发信账号 TTL 过期淘汰、回源重载与 Redis Pub/Sub 集群驱逐广播测试
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("动态发信账号 TTL 淘汰与 Redis Pub/Sub 跨节点驱逐测试")
class MailDynamicCacheTtlAndClusterEvictTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AtengMailAutoConfiguration.class));

    @Test
    @DisplayName("MailAccountRegistry 超过 TTL 惰性淘汰并清理老 Sender，且静态账号永不过期")
    void shouldEvictExpiredDynamicAccountWithMutableClockAndPreserveStatic() {
        MutableClock mutableClock = new MutableClock(Instant.parse("2026-12-09T08:00:00Z"), ZoneOffset.UTC);
        MailProperties props = new MailProperties();
        props.setDynamicCacheMaxSize(10);
        props.setDynamicCacheTtl(Duration.ofMinutes(10));

        MailAccountRegistry registry = new MailAccountRegistry(
                "default", 10, props, null, mutableClock
        );

        // 1. 注册静态账号与动态账号
        MailAccount staticAcc = MailAccount.builder()
                .name("static-primary")
                .host("smtp.static.com")
                .port(465)
                .authMode(AuthMode.NONE)
                .build();
        registry.register(staticAcc);

        MailAccount rawDynamicV1 = MailAccount.builder()
                .name("tenant-vip")
                .host("smtp.v1.com")
                .port(465)
                .username("v1@example.com")
                .password("pwd-v1")
                .build();
        MailAccount cachedV1 = registry.getOrCreateDynamic("tenant-vip", rawDynamicV1, props);
        assertThat(cachedV1.getSender()).isNotNull();
        assertThat(registry.dynamicSize()).isEqualTo(1);

        // 2. 尚未达到 TTL（+9 分钟）仍命中缓存并复用同一 Sender
        mutableClock.advance(Duration.ofMinutes(9));
        MailAccount hitBeforeExpiry = registry.getDynamic("tenant-vip");
        assertThat(hitBeforeExpiry).isNotNull();
        assertThat(hitBeforeExpiry.getSender()).isSameAs(cachedV1.getSender());

        // 3. 超过 TTL（再前进 2 分钟，共 11 分钟）后惰性淘汰并返回 null，dynamicSize 归零，静态账号不受影响
        mutableClock.advance(Duration.ofMinutes(2));
        assertThat(registry.getDynamic("tenant-vip")).isNull();
        assertThat(registry.dynamicSize()).isZero();
        assertThat(registry.get("static-primary")).isSameAs(staticAcc);

        // 4. 以新凭据重新创建动态账号，生成新 Sender
        MailAccount rawDynamicV2 = MailAccount.builder()
                .name("tenant-vip")
                .host("smtp.v2.com")
                .port(465)
                .username("v2@example.com")
                .password("pwd-v2")
                .build();
        MailAccount cachedV2 = registry.getOrCreateDynamic("tenant-vip", rawDynamicV2, props);
        assertThat(cachedV2.getSender()).isNotNull();
        assertThat(cachedV2.getSender()).isNotSameAs(cachedV1.getSender());
        assertThat(cachedV2.getSender().getHost()).isEqualTo("smtp.v2.com");
    }

    @Test
    @DisplayName("MailAccountRegistry 同指纹多别名部分过期互不误删，TTL=0 永不过期，关闭缓存时直接直连构建")
    void shouldHandleSharedFingerprintAliasesZeroTtlAndDisabledCache() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T09:00:00Z"), ZoneOffset.UTC);
        MailProperties props = new MailProperties();
        props.setDynamicCacheTtl(Duration.ofMinutes(10));

        MailAccountRegistry registry = new MailAccountRegistry("default", 10, props, null, clock);

        MailAccount aliasA = MailAccount.builder().name("alias-a").host("smtp.shared.com").port(465).username("u").password("p").build();
        MailAccount aliasB = MailAccount.builder().name("alias-b").host("smtp.shared.com").port(465).username("u").password("p").build();

        MailAccount managedA = registry.getOrCreateDynamic("alias-a", aliasA, props);
        clock.advance(Duration.ofMinutes(6));
        MailAccount managedB = registry.getOrCreateDynamic("alias-b", aliasB, props);
        assertThat(managedB.getSender()).isSameAs(managedA.getSender());

        // +5 分钟（alias-a 经过 11m 过期，alias-b 仅经过 5m 未过期），先查 alias-b 再查 alias-a 仍互不误删
        clock.advance(Duration.ofMinutes(5));
        assertThat(registry.getDynamic("alias-b")).isNotNull();
        assertThat(registry.getDynamic("alias-b").getSender()).isSameAs(managedB.getSender());
        assertThat(registry.getDynamic("alias-a")).isNull();
        assertThat(registry.getDynamic("alias-b")).isNotNull();

        // 验证 TTL=0 表示不按时长过期
        MailProperties zeroTtlProps = new MailProperties();
        zeroTtlProps.setDynamicCacheTtl(Duration.ZERO);
        MailAccountRegistry neverExpireRegistry = new MailAccountRegistry("default", 10, zeroTtlProps, null, clock);
        neverExpireRegistry.getOrCreateDynamic("perm", aliasA, zeroTtlProps);
        clock.advance(Duration.ofDays(365));
        assertThat(neverExpireRegistry.getDynamic("perm")).isNotNull();
        assertThat(neverExpireRegistry.dynamicSize()).isEqualTo(1);

        // 验证 dynamicCacheEnabled=false 不入缓存
        MailProperties disabledProps = new MailProperties();
        disabledProps.getRegistry().setDynamicCacheEnabled(false);
        MailAccountRegistry disabledRegistry = new MailAccountRegistry("default", 10, disabledProps, null, clock);
        MailAccount uncached = disabledRegistry.getOrCreateDynamic("nocache", aliasA, disabledProps);
        assertThat(uncached.getSender()).isNotNull();
        assertThat(disabledRegistry.getDynamic("nocache")).isNull();
        assertThat(disabledRegistry.dynamicSize()).isZero();
    }

    @Test
    @DisplayName("MailAccountRegistry + MailAccountProvider 高并发访问与跨 TTL 回源重载线程安全")
    void shouldReloadFromProviderAfterTtlUnderConcurrency() throws Exception {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);
        MailProperties props = new MailProperties();
        props.setDynamicCacheTtl(Duration.ofMinutes(5));
        MailAccountRegistry registry = new MailAccountRegistry("default", 10, props, null, clock);

        AtomicInteger loadCount = new AtomicInteger(0);
        AtomicReference<String> currentHost = new AtomicReference<>("smtp.v1.local");
        MailAccountProvider provider = accountName -> {
            loadCount.incrementAndGet();
            return MailAccount.builder()
                    .name(accountName)
                    .host(currentHost.get())
                    .port(3025)
                    .authMode(AuthMode.NONE)
                    .ssl(false)
                    .build();
        };

        // 首次加载缓存
        MailAccount first = registry.getOrCreateDynamic("concurrent-acc", provider.loadAccount("concurrent-acc"), props);
        assertThat(first.getSender().getHost()).isEqualTo("smtp.v1.local");
        assertThat(loadCount.get()).isEqualTo(1);

        // 跨越 TTL 触发 8 线程并发读取与重载
        currentHost.set("smtp.v2.local");
        clock.advance(Duration.ofMinutes(6));

        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        pool.setCorePoolSize(8);
        pool.setMaxPoolSize(8);
        pool.setQueueCapacity(32);
        pool.setThreadNamePrefix("mail-cache-race-");
        pool.initialize();
        try {
            int workers = 8;
            CountDownLatch ready = new CountDownLatch(workers);
            CountDownLatch start = new CountDownLatch(1);
            List<CompletableFuture<String>> futures = new ArrayList<>(workers);
            for (int i = 0; i < workers; i++) {
                futures.add(CompletableFuture.supplyAsync(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                    MailAccount existing = registry.getDynamic("concurrent-acc");
                    if (existing != null) {
                        return existing.getSender().getHost();
                    }
                    MailAccount reloaded = provider.loadAccount("concurrent-acc");
                    return registry.getOrCreateDynamic("concurrent-acc", reloaded, props).getSender().getHost();
                }, pool));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
            for (CompletableFuture<String> future : futures) {
                assertThat(future.get()).isEqualTo("smtp.v2.local");
            }
        } finally {
            pool.shutdown();
        }
    }

    @Test
    @DisplayName("RedisMailAccountEvictBroadcaster 广播格式、防回环忽略、远端事件触发及异常 Fail-Open")
    void shouldBroadcastAndHandleClusterEvictSafelyWithoutLoopback() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ApplicationEventPublisher localPublisher = mock(ApplicationEventPublisher.class);
        RedisMailAccountEvictBroadcaster broadcaster = new RedisMailAccountEvictBroadcaster(
                redisTemplate, localPublisher, "ateng:mail:account:evict"
        );

        // 1. 测试 evict 与 evictAll 发送载荷包含唯一 nodeId 与规范化 accountName
        broadcaster.evict("tenant-mail-1");
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).convertAndSend(eq("ateng:mail:account:evict"), jsonCaptor.capture());
        String sentJson = jsonCaptor.getValue();
        assertThat(sentJson).contains(broadcaster.getNodeId()).contains("tenant-mail-1");

        // 2. 本节点自发回环消息直接忽略
        broadcaster.onMessage(new DefaultMessage(
                "ateng:mail:account:evict".getBytes(StandardCharsets.UTF_8),
                sentJson.getBytes(StandardCharsets.UTF_8)
        ), null);
        verifyNoInteractions(localPublisher);

        // 3. 远端节点精准驱逐消息 -> 触发 fromCluster=true 的本地事件
        String remoteSingle = "{\"nodeId\":\"remote-pod-2\",\"accountName\":\"  tenant-mail-1  \"}";
        broadcaster.onMessage(new DefaultMessage(
                "ateng:mail:account:evict".getBytes(StandardCharsets.UTF_8),
                remoteSingle.getBytes(StandardCharsets.UTF_8)
        ), null);
        ArgumentCaptor<MailAccountEvictEvent> evtCaptor = ArgumentCaptor.forClass(MailAccountEvictEvent.class);
        verify(localPublisher).publishEvent(evtCaptor.capture());
        assertThat(evtCaptor.getValue().isFromCluster()).isTrue();
        assertThat(evtCaptor.getValue().getAccountName()).isEqualTo("tenant-mail-1");
        assertThat(evtCaptor.getValue().isClearAll()).isFalse();

        // 4. 远端全量清空消息（accountName=null）与 evictAll
        broadcaster.evictAll();
        String remoteClearAll = "{\"nodeId\":\"remote-pod-3\",\"accountName\":null}";
        broadcaster.onMessage(new DefaultMessage(
                "ateng:mail:account:evict".getBytes(StandardCharsets.UTF_8),
                remoteClearAll.getBytes(StandardCharsets.UTF_8)
        ), null);
        verify(localPublisher, org.mockito.Mockito.times(2)).publishEvent(evtCaptor.capture());
        assertThat(evtCaptor.getValue().isClearAll()).isTrue();
        assertThat(evtCaptor.getValue().isFromCluster()).isTrue();

        // 5. 非法 JSON 与 Redis 异常 Fail-Open 不抛异常
        broadcaster.onMessage(new DefaultMessage(
                "ateng:mail:account:evict".getBytes(StandardCharsets.UTF_8),
                "{bad-json".getBytes(StandardCharsets.UTF_8)
        ), null);
        doThrow(new RuntimeException("Redis unreachable")).when(redisTemplate).convertAndSend(anyString(), anyString());
        broadcaster.publishEvict("tenant-mail-2");
    }

    @Test
    @DisplayName("MailAccountEvictListener 与 MailTemplate 联动驱逐且集群事件不再重复广播")
    void shouldAvoidBroadcastStormOnClusterEvictEvent() {
        MailAccountRegistry registry = new MailAccountRegistry("default");
        MailProperties props = new MailProperties();
        registry.getOrCreateDynamic("cluster-acc", MailAccount.builder()
                .name("cluster-acc").host("smtp.cluster.com").port(465).authMode(AuthMode.NONE).build(), props);
        assertThat(registry.dynamicSize()).isEqualTo(1);

        MailAccountEvictBroadcaster broadcaster = mock(MailAccountEvictBroadcaster.class);
        MailAccountEvictListener listener = new MailAccountEvictListener(registry, broadcaster);

        // 1. 源自远端集群的驱逐事件（fromCluster=true）：仅清理本地，绝不二次发布
        listener.onMailAccountEvict(new MailAccountEvictEvent(this, "cluster-acc", true));
        assertThat(registry.getDynamic("cluster-acc")).isNull();
        verifyNoInteractions(broadcaster);

        // 2. 通过 MailTemplate 发起驱逐并经由 Spring 事件总线分发：触发一次本地驱逐 + 一次跨节点广播
        ApplicationEventPublisher publisher = event -> {
            if (event instanceof MailAccountEvictEvent evictEvent) {
                listener.onMailAccountEvict(evictEvent);
            }
        };
        MailTemplate template = new MailTemplate(registry, props, null, null, null, null, publisher, null, null);
        try {
            registry.getOrCreateDynamic("local-acc", MailAccount.builder()
                    .name("local-acc").host("smtp.local.com").port(465).authMode(AuthMode.NONE).build(), props);

            MailAccount evicted = template.evictDynamicAccount("local-acc");
            assertThat(evicted).isNotNull();
            assertThat(registry.getDynamic("local-acc")).isNull();
            verify(broadcaster).publishEvict("local-acc");

            template.clearDynamicAccounts();
            verify(broadcaster).publishEvict(null);
            verifyNoMoreInteractions(broadcaster);
        } finally {
            template.destroy();
        }
    }

    @Test
    @DisplayName("AtengMailAutoConfiguration 支持按 Redis 存在与否及开关条件装配集群驱逐广播，并绑定新注册表配置")
    void shouldAutoConfigureBroadcasterAndBindRegistryPropertiesConditionally() {
        // 1. 存在 StringRedisTemplate 时自动装配 RedisMailAccountEvictBroadcaster 并注入 Listener
        contextRunner
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .withPropertyValues(
                        "ateng.boot.mail.host=smtp.example.com",
                        "ateng.boot.mail.dynamic-cache-max-size=64",
                        "ateng.boot.mail.dynamic-cache-ttl=15m",
                        "ateng.boot.mail.registry.evict-topic=custom:mail:evict"
                )
                .run(context -> {
                    assertThat(context).hasSingleBean(RedisMailAccountEvictBroadcaster.class);
                    RedisMailAccountEvictBroadcaster broadcaster = context.getBean(RedisMailAccountEvictBroadcaster.class);
                    assertThat(broadcaster.getTopic()).isEqualTo("custom:mail:evict");
                    assertThat(context).hasSingleBean(MailAccountEvictListener.class);

                    MailAccountRegistry registry = context.getBean(MailAccountRegistry.class);
                    assertThat(registry.getMaxDynamicAccounts()).isEqualTo(64);
                    assertThat(registry.getDynamicCacheTtl()).isEqualTo(Duration.ofMinutes(15));
                });

        // 2. 关闭 evict-pub-sub-enabled=false 时禁用广播器装配，降级为纯本地事件清理
        contextRunner
                .withBean(StringRedisTemplate.class, () -> mock(StringRedisTemplate.class))
                .withPropertyValues(
                        "ateng.boot.mail.host=smtp.example.com",
                        "ateng.boot.mail.registry.evict-pub-sub-enabled=false"
                )
                .run(context -> {
                    assertThat(context).doesNotHaveBean(RedisMailAccountEvictBroadcaster.class);
                    assertThat(context).hasSingleBean(MailAccountEvictListener.class);
                });

        // 3. 类路径缺失 Redis 依赖时零报错启动，本地 MailAccountEvictEvent 正常工作
        contextRunner
                .withClassLoader(new FilteredClassLoader("org.springframework.data.redis"))
                .withPropertyValues(
                        "ateng.boot.mail.host=smtp.example.com",
                        "ateng.boot.mail.registry.dynamic-cache-ttl=5m"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(MailAccountRegistry.class);
                    assertThat(context).hasSingleBean(MailAccountEvictListener.class);
                    assertThat(context.getBean(MailAccountRegistry.class).getDynamicCacheTtl())
                            .isEqualTo(Duration.ofMinutes(5));
                });
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> instantRef;
        private final ZoneId zone;

        private MutableClock(Instant initial, ZoneId zone) {
            this.instantRef = new AtomicReference<>(initial);
            this.zone = zone;
        }

        private void advance(Duration duration) {
            instantRef.updateAndGet(current -> current.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instantRef.get(), zone);
        }

        @Override
        public Instant instant() {
            return instantRef.get();
        }
    }
}
