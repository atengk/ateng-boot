package io.github.atengk.boot.sms;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.sms.event.SmsBudgetExceededEvent;
import io.github.atengk.boot.sms.exception.SmsBudgetExceededException;
import io.github.atengk.boot.sms.exception.SmsException;
import io.github.atengk.boot.sms.exception.SmsSendException;
import io.github.atengk.boot.sms.guard.InMemoryDailyBudgetBreaker;
import io.github.atengk.boot.sms.guard.InMemorySmsQuotaGuard;
import io.github.atengk.boot.sms.guard.RedisDailyBudgetBreaker;
import io.github.atengk.boot.sms.guard.SmsChannelCircuitBreaker;
import io.github.atengk.boot.sms.model.BatchSmsRequest;
import io.github.atengk.boot.sms.model.BatchSmsResult;
import io.github.atengk.boot.sms.model.SmsChannel;
import io.github.atengk.boot.sms.model.SmsParam;
import io.github.atengk.boot.sms.model.SmsQuotaResetCycle;
import io.github.atengk.boot.sms.model.SmsRequest;
import io.github.atengk.boot.sms.model.SmsResult;
import io.github.atengk.boot.sms.model.SmsSupplier;
import io.github.atengk.boot.sms.properties.SmsGuardProperties;
import io.github.atengk.boot.sms.properties.SmsProperties;
import io.github.atengk.boot.sms.provider.MockSmsProvider;
import io.github.atengk.boot.sms.provider.SmsProvider;
import io.github.atengk.boot.sms.registry.SmsChannelRegistry;
import io.github.atengk.boot.sms.template.SmsTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工单 #1226 新特性全维对抗与边界测试
 * <p>
 * 覆盖 {@code SmsTemplate#sendWithChannel*} 临时渠道直发隔离性（零注册、零熔断、零配额、无容灾顺延）、
 * 异步四维上下文透传、{@link InMemoryDailyBudgetBreaker} / {@link RedisDailyBudgetBreaker}
 * 分作用域日预算隔离与高并发竞态，以及多租户/渠道级日预算自动路由。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@DisplayName("SmsTemplate 临时渠道直发与分作用域日预算熔断测试")
class SmsTicket1226FeaturesTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-09T04:00:00Z");

    @AfterEach
    void tearDownContext() {
        TenantContextHolder.clear();
        UserContextHolder.clear();
        MDC.clear();
    }

    @Test
    @DisplayName("sendWithChannel 命名与未命名临时渠道均可直发成功且不污染注册中心")
    void sendWithChannelShouldSupportNamedAndUnnamedWithoutRegistryPollution() {
        SmsProperties props = new SmsProperties();
        MockSmsProvider mockProvider = new MockSmsProvider();
        SmsChannelRegistry registry = new SmsChannelRegistry(props);
        SmsTemplate template = new SmsTemplate(props, List.of(mockProvider), registry, null, null, null, null, null);

        SmsChannel namedTransient = SmsChannel.builder()
                .name("transient-admin-test")
                .supplier(SmsSupplier.MOCK)
                .signName("后台测试签名")
                .defaultTemplateId("SMS_ADMIN_CHECK")
                .build();

        SmsResult namedResult = template.sendWithChannel(namedTransient, SmsRequest.builder()
                .phone("13800138000")
                .params(SmsParam.of("code", "654321"))
                .build());

        assertNotNull(namedResult);
        assertTrue(namedResult.isSuccess());
        assertEquals("transient-admin-test", namedResult.getChannel());
        assertFalse(registry.contains("transient-admin-test"), "命名临时渠道不应写入注册中心");

        SmsChannel unnamedTransient = SmsChannel.builder()
                .supplier(SmsSupplier.MOCK)
                .signName("匿名测试签名")
                .build();

        SmsResult unnamedResult = template.sendWithChannel(unnamedTransient, SmsRequest.builder()
                .phone("13800138001")
                .content("匿名临时渠道直发连通性验证")
                .build());

        assertNotNull(unnamedResult);
        assertTrue(unnamedResult.isSuccess());
        assertEquals("transient-channel", unnamedResult.getChannel());
        assertFalse(registry.contains("transient-channel"), "未命名临时渠道不应写入注册中心");
        assertEquals(2, mockProvider.getSentCount());
    }

    @Test
    @DisplayName("sendWithChannel 支持 CUSTOM 多 providerCode 自定义驱动直发路由")
    void sendWithChannelShouldRouteCustomProviderCodeDirectly() {
        AtomicInteger customInvocations = new AtomicInteger(0);
        SmsProvider customProvider = new SmsProvider() {
            @Override
            public SmsSupplier getSupplier() {
                return SmsSupplier.CUSTOM;
            }

            @Override
            public String getProviderCode() {
                return "custom-gateway-v2";
            }

            @Override
            public SmsResult send(SmsRequest request, SmsChannel channel) {
                customInvocations.incrementAndGet();
                return SmsResult.success(channel.getName(), SmsSupplier.CUSTOM, "CUSTOM_BIZ_1", "CUSTOM_REQ_1", 1);
            }
        };

        SmsProperties props = new SmsProperties();
        SmsTemplate template = new SmsTemplate(props, List.of(customProvider));

        SmsChannel customChannel = SmsChannel.builder()
                .name("transient-custom-gw")
                .supplier(SmsSupplier.CUSTOM)
                .providerCode("custom-gateway-v2")
                .signName("自建网关")
                .defaultTemplateId("TPL_GW_01")
                .build();

        SmsResult result = template.sendWithChannel(customChannel, SmsRequest.builder()
                .phone("13900139000")
                .build());

        assertTrue(result.isSuccess());
        assertEquals(1, customInvocations.get());
        assertEquals("CUSTOM_BIZ_1", result.getBizId());
        assertFalse(template.getChannelRegistry().contains("transient-custom-gw"));
    }

    @Test
    @DisplayName("sendWithChannel 异常与成功均不污染渠道熔断器、单渠道配额守卫，且绝不触发容灾顺延切换")
    void sendWithChannelShouldIsolateCircuitBreakerQuotaGuardAndFailover() {
        SmsProperties props = new SmsProperties();
        props.getGuard().setCircuitBreakerEnabled(true);
        props.getGuard().setCircuitBreakerFailureThreshold(2);

        MockSmsProvider backupMockProvider = new MockSmsProvider();
        SmsProvider failingAliyunProvider = new SmsProvider() {
            @Override
            public SmsSupplier getSupplier() {
                return SmsSupplier.ALIYUN;
            }

            @Override
            public SmsResult send(SmsRequest request, SmsChannel channel) {
                throw new SmsSendException(channel.getName(), "INVALID_CREDENTIALS", "测试凭据校验失败", null, "Invalid AK");
            }
        };

        SmsChannelRegistry registry = new SmsChannelRegistry(props);
        registry.register(SmsChannel.builder()
                .name("backup-mock")
                .supplier(SmsSupplier.MOCK)
                .signName("备用签名")
                .defaultTemplateId("TPL_BACKUP")
                .build());

        SmsChannelCircuitBreaker circuitBreaker = new SmsChannelCircuitBreaker(props.getGuard());
        // 预先将同名称渠道在常规熔断器置为开路，验证直发通道不会被常规熔断阻断
        circuitBreaker.recordFailure("pre-opened-channel");
        circuitBreaker.recordFailure("pre-opened-channel");
        assertTrue(circuitBreaker.isOpen("pre-opened-channel"));

        InMemorySmsQuotaGuard quotaGuard = new InMemorySmsQuotaGuard();

        SmsTemplate template = new SmsTemplate(
                props,
                List.of(failingAliyunProvider, backupMockProvider),
                registry,
                null,
                null,
                null,
                null,
                circuitBreaker,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                quotaGuard,
                null,
                null
        );

        // 1. 测试已处于常规 OPEN 态的名称搭配 Mock 渠道仍可直接走直发通道，且不消耗 QuotaGuard
        SmsChannel preOpenedMock = SmsChannel.builder()
                .name("pre-opened-channel")
                .supplier(SmsSupplier.MOCK)
                .maxQuota(1L)
                .quotaResetCycle(SmsQuotaResetCycle.DAILY)
                .signName("直发签名")
                .defaultTemplateId("TPL_DIRECT")
                .build();

        assertTrue(template.sendWithChannel(preOpenedMock, SmsRequest.builder().phone("13800001111").build()).isSuccess());
        assertTrue(template.sendWithChannel(preOpenedMock, SmsRequest.builder().phone("13800001112").build()).isSuccess());
        assertEquals(0L, quotaGuard.getUsedQuota(preOpenedMock), "临时直发不得消耗单渠道配额守卫");

        backupMockProvider.clear();

        // 2. 测试临时渠道失败：抛出 SmsSendException、绝不顺延切换至 backup-mock、绝不累计渠道熔断失败次数
        SmsChannel failingTransient = SmsChannel.builder()
                .name("failing-transient-aliyun")
                .supplier(SmsSupplier.ALIYUN)
                .failoverChannel("backup-mock")
                .signName("临时签名")
                .defaultTemplateId("TPL_FAIL")
                .build();

        assertThrows(SmsSendException.class, () -> template.sendWithChannel(
                failingTransient,
                SmsRequest.builder().phone("13800002222").build()
        ));
        assertEquals(0, backupMockProvider.getSentCount(), "直发失败禁止静默触发 failoverChannel 容灾顺延");
        assertEquals(0, circuitBreaker.getConsecutiveFailures("failing-transient-aliyun"), "直发失败不得污染渠道熔断计数");
        assertFalse(circuitBreaker.isOpen("failing-transient-aliyun"));
        assertFalse(registry.contains("failing-transient-aliyun"));
    }

    @Test
    @DisplayName("sendWithChannel 参数缺失与驱动未匹配时 Fail-Fast 拦截")
    void sendWithChannelShouldFailFastOnInvalidInputsAndMissingProvider() {
        SmsProperties props = new SmsProperties();
        SmsTemplate template = new SmsTemplate(props, List.of(new MockSmsProvider()));
        SmsRequest validReq = SmsRequest.builder().phone("13800138000").templateId("TPL_1").build();

        assertThrows(RuntimeException.class, () -> template.sendWithChannel(null, validReq));
        assertThrows(RuntimeException.class, () -> template.sendWithChannel(
                SmsChannel.builder().supplier(SmsSupplier.MOCK).build(), null));

        SmsChannel noDriverChannel = SmsChannel.builder().name("no-driver").build();
        assertThrows(SmsException.class, () -> template.sendWithChannel(noDriverChannel, validReq));

        SmsChannel missingProviderChannel = SmsChannel.builder()
                .name("unknown-custom")
                .supplier(SmsSupplier.CUSTOM)
                .providerCode("not-registered-code")
                .build();
        assertThrows(SmsSendException.class, () -> template.sendWithChannel(missingProviderChannel, validReq));
    }

    @Test
    @DisplayName("sendWithChannelAsync 与 sendBatchWithChannel* 支持全链路四维上下文透传与隔离聚合")
    void sendWithChannelAsyncAndBatchShouldPropagateContextAndAggregateCleanly() throws Exception {
        ThreadPoolTaskExecutor executor = createManagedPool(4, "sms-async-direct-");
        try {
            SmsProperties props = new SmsProperties();
            AtomicReference<String> observedTenant = new AtomicReference<>();
            AtomicReference<String> observedUser = new AtomicReference<>();
            AtomicReference<String> observedTrace = new AtomicReference<>();

            MockSmsProvider inspectingMock = new MockSmsProvider() {
                @Override
                public SmsResult send(SmsRequest request, SmsChannel channel) {
                    observedTenant.compareAndSet(null, TenantContextHolder.getTenantId());
                    observedUser.compareAndSet(null, UserContextHolder.getUserId());
                    observedTrace.compareAndSet(null, MDC.get("traceId"));
                    return super.send(request, channel);
                }
            };

            SmsTemplate template = new SmsTemplate(
                    props,
                    List.of(inspectingMock),
                    new SmsChannelRegistry(props),
                    null,
                    null,
                    null,
                    null,
                    executor
            );

            SmsChannel transientChannel = SmsChannel.builder()
                    .name("async-transient-channel")
                    .supplier(SmsSupplier.MOCK)
                    .signName("异步直发签名")
                    .defaultTemplateId("TPL_ASYNC")
                    .build();

            TenantContextHolder.setTenantId("tenant-ctx-01");
            UserContextHolder.setUserId("admin-9527");
            MDC.put("traceId", "trace-async-direct-1226");

            SmsResult asyncResult = template.sendWithChannelAsync(
                    transientChannel,
                    SmsRequest.builder().phone("13800138009").build()
            ).get(5, TimeUnit.SECONDS);

            assertTrue(asyncResult.isSuccess());
            assertEquals("tenant-ctx-01", observedTenant.get());
            assertEquals("admin-9527", observedUser.get());
            assertEquals("trace-async-direct-1226", observedTrace.get());

            BatchSmsRequest batchReq = BatchSmsRequest.create(
                    List.of("13811110001", "13811110002", "13811110003"),
                    "TPL_BATCH",
                    SmsParam.of("code", "888")
            );
            BatchSmsResult batchResult = template.sendBatchWithChannelAsync(transientChannel, batchReq)
                    .get(5, TimeUnit.SECONDS);

            assertTrue(batchResult.isSuccess());
            assertEquals(3, batchResult.getSuccessCount());
            assertFalse(template.getChannelRegistry().contains("async-transient-channel"));
        } finally {
            executor.shutdown();
        }
    }

    @Test
    @DisplayName("InMemoryDailyBudgetBreaker 分作用域隔离、覆盖配额、事件发布、重置与跨日翻转")
    void inMemoryDailyBudgetBreakerShouldIsolateScopesAndRollover() {
        SmsGuardProperties guardProps = new SmsGuardProperties();
        guardProps.setDailyMaxQuota(3L);
        List<SmsBudgetExceededEvent> capturedEvents = Collections.synchronizedList(new ArrayList<>());
        ApplicationEventPublisher publisher = event -> {
            if (event instanceof SmsBudgetExceededEvent exceeded) {
                capturedEvents.add(exceeded);
            }
        };
        MutableClock mutableClock = new MutableClock(FIXED_INSTANT, ZoneId.of("UTC"));
        InMemoryDailyBudgetBreaker breaker = new InMemoryDailyBudgetBreaker(guardProps, publisher, mutableClock);

        // 全局作用域与命名作用域完全隔离
        assertTrue(breaker.tryAcquire("tenant-a", 2L));
        assertTrue(breaker.tryAcquire("tenant-a", 1L));
        assertFalse(breaker.tryAcquire("tenant-a", 1L), "tenant-a 达默认配额 3 后应拒绝第 4 条");
        assertEquals(3L, breaker.getCurrentDailyCount("tenant-a"));

        // tenant-b 与全局计数均仍为 0，互不侵占
        assertEquals(0L, breaker.getCurrentDailyCount("tenant-b"));
        assertEquals(0L, breaker.getCurrentDailyCount());
        assertTrue(breaker.tryAcquire("tenant-b", 2L));
        assertTrue(breaker.tryAcquire(2L));
        assertEquals(2L, breaker.getCurrentDailyCount());

        // 显式 quota 覆盖阈值测试
        assertTrue(breaker.tryAcquire("vip-tenant", 3L, 5L));
        assertTrue(breaker.tryAcquire("vip-tenant", 2L, 5L));
        assertFalse(breaker.tryAcquire("vip-tenant", 1L, 5L));
        assertEquals(5L, breaker.getCurrentDailyCount("vip-tenant"));

        // 触发异常抛出并核对 SmsBudgetExceededEvent.getScope()
        assertThrows(SmsBudgetExceededException.class, () -> breaker.checkAndIncrement("tenant-a", 1));
        assertFalse(capturedEvents.isEmpty());
        SmsBudgetExceededEvent lastEvent = capturedEvents.get(capturedEvents.size() - 1);
        assertEquals("tenant-a", lastEvent.getScope());
        assertEquals(3L, lastEvent.getDailyQuota());
        assertEquals(3L, lastEvent.getCurrentSent());

        // 局部 reset 仅清零指定 scope
        breaker.reset("tenant-a");
        assertEquals(0L, breaker.getCurrentDailyCount("tenant-a"));
        assertEquals(2L, breaker.getCurrentDailyCount("tenant-b"));
        assertEquals(2L, breaker.getCurrentDailyCount());

        // 跨日自然翻转后各作用域自动归零
        assertTrue(breaker.tryAcquire("tenant-a", 3L));
        mutableClock.advance(Duration.ofDays(1));
        assertEquals(0L, breaker.getCurrentDailyCount("tenant-a"));
        assertEquals(0L, breaker.getCurrentDailyCount("tenant-b"));
        assertEquals(0L, breaker.getCurrentDailyCount());
        assertTrue(breaker.tryAcquire("tenant-a", 1L));
    }

    @Test
    @DisplayName("InMemoryDailyBudgetBreaker 16 线程并发竞态压测严格守恒配额上限 10")
    void inMemoryDailyBudgetBreakerShouldBeThreadSafeUnderConcurrency() throws Exception {
        SmsGuardProperties guardProps = new SmsGuardProperties();
        guardProps.setDailyMaxQuota(10L);
        InMemoryDailyBudgetBreaker breaker = new InMemoryDailyBudgetBreaker(guardProps);

        ThreadPoolTaskExecutor pool = createManagedPool(16, "budget-race-");
        try {
            int workers = 16;
            CountDownLatch ready = new CountDownLatch(workers);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger successCounter = new AtomicInteger(0);
            List<CompletableFuture<Void>> futures = new ArrayList<>(workers);

            for (int i = 0; i < workers; i++) {
                futures.add(CompletableFuture.runAsync(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (breaker.tryAcquire("concurrent-tenant", 1L)) {
                        successCounter.incrementAndGet();
                    }
                }, pool));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);

            assertEquals(10, successCounter.get(), "并发竞争场景仅允许精准放行 10 条");
            assertEquals(10L, breaker.getCurrentDailyCount("concurrent-tenant"));
        } finally {
            pool.shutdown();
        }
    }

    @Test
    @DisplayName("RedisDailyBudgetBreaker 分作用域 Key 格式、配额覆盖、事件发布、重置与异常 Fail-Open")
    @SuppressWarnings("unchecked")
    void redisDailyBudgetBreakerShouldBuildScopedKeysAndEnforceLimits() {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        Map<String, String> store = new ConcurrentHashMap<>();
        when(redisTemplate.execute(any(), anyList(), any(), any())).thenAnswer(invocation -> {
            List<String> keys = invocation.getArgument(1);
            String key = keys.get(0);
            long count = Long.parseLong(String.valueOf(invocation.<Object>getArgument(2)));
            long quota = Long.parseLong(String.valueOf(invocation.<Object>getArgument(3)));
            long current = store.containsKey(key) ? Long.parseLong(store.get(key)) : 0L;
            if (quota > 0 && current + count > quota) {
                return -1L;
            }
            long updated = current + count;
            store.put(key, String.valueOf(updated));
            return updated;
        });
        when(valueOps.get(anyString())).thenAnswer(invocation -> store.get(invocation.<String>getArgument(0)));
        when(redisTemplate.delete(anyString())).thenAnswer(invocation -> store.remove(invocation.<String>getArgument(0)) != null);

        SmsGuardProperties guardProps = new SmsGuardProperties();
        guardProps.setDailyMaxQuota(2L);
        List<SmsBudgetExceededEvent> events = new ArrayList<>();
        Clock fixedClock = Clock.fixed(FIXED_INSTANT, ZoneId.of("UTC"));
        RedisDailyBudgetBreaker breaker = new RedisDailyBudgetBreaker(redisTemplate, guardProps, event -> {
            if (event instanceof SmsBudgetExceededEvent exceeded) {
                events.add(exceeded);
            }
        }, fixedClock);

        assertTrue(breaker.tryAcquire("tenant-alpha", 2L));
        assertFalse(breaker.tryAcquire("tenant-alpha", 1L));
        assertTrue(breaker.tryAcquire(2L));
        assertTrue(breaker.tryAcquire("tenant-vip", 3L, 4L));
        assertFalse(breaker.tryAcquire("tenant-vip", 2L, 4L));

        assertEquals(2L, breaker.getCurrentDailyCount("tenant-alpha"));
        assertEquals(2L, breaker.getCurrentDailyCount());
        assertEquals(3L, breaker.getCurrentDailyCount("tenant-vip"));
        assertTrue(store.containsKey("ateng:sms:guard:budget:2026-12-09"));
        assertTrue(store.containsKey("ateng:sms:guard:budget:tenant-alpha:2026-12-09"));
        assertTrue(store.containsKey("ateng:sms:guard:budget:tenant-vip:2026-12-09"));

        assertThrows(SmsBudgetExceededException.class, () -> breaker.checkAndIncrement("tenant-alpha", 1));
        assertFalse(events.isEmpty());
        assertEquals("tenant-alpha", events.get(events.size() - 1).getScope());

        breaker.reset("tenant-alpha");
        assertEquals(0L, breaker.getCurrentDailyCount("tenant-alpha"));
        assertEquals(2L, breaker.getCurrentDailyCount());

        // 验证 Redis 通信异常 Fail-Open 降级放行不阻塞主发信链路
        doThrow(new RuntimeException("Redis down")).when(redisTemplate).execute(any(), anyList(), any(), any());
        assertTrue(breaker.tryAcquire("tenant-fail-open", 1L));
        verify(redisTemplate, times(1)).delete("ateng:sms:guard:budget:tenant-alpha:2026-12-09");
        ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);
        verify(redisTemplate, times(7)).execute(any(), keysCaptor.capture(), any(), any());
    }

    @Test
    @DisplayName("RedisDailyBudgetBreaker 16 线程并发竞态限额验证（原子 Lua 语义下严格放行配额上限 10）")
    @SuppressWarnings("unchecked")
    void redisDailyBudgetBreakerShouldEnforceScopedLimitUnderConcurrency() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);

        ReentrantLock luaAtomicLock = new ReentrantLock();
        Map<String, Long> store = new ConcurrentHashMap<>();
        when(redisTemplate.execute(any(), anyList(), any(), any())).thenAnswer(invocation -> {
            List<String> keys = invocation.getArgument(1);
            String key = keys.get(0);
            long count = Long.parseLong(String.valueOf(invocation.<Object>getArgument(2)));
            long quota = Long.parseLong(String.valueOf(invocation.<Object>getArgument(3)));
            luaAtomicLock.lock();
            try {
                long current = store.getOrDefault(key, 0L);
                if (quota > 0 && current + count > quota) {
                    return -1L;
                }
                long updated = current + count;
                store.put(key, updated);
                return updated;
            } finally {
                if (luaAtomicLock.isHeldByCurrentThread()) {
                    luaAtomicLock.unlock();
                }
            }
        });
        when(valueOps.get(anyString())).thenAnswer(invocation -> {
            Long val = store.get(invocation.<String>getArgument(0));
            return val != null ? String.valueOf(val) : null;
        });

        SmsGuardProperties guardProps = new SmsGuardProperties();
        guardProps.setDailyMaxQuota(10L);
        Clock fixedClock = Clock.fixed(FIXED_INSTANT, ZoneId.of("UTC"));
        RedisDailyBudgetBreaker breaker = new RedisDailyBudgetBreaker(redisTemplate, guardProps, null, fixedClock);

        ThreadPoolTaskExecutor pool = createManagedPool(16, "redis-budget-race-");
        try {
            int workers = 16;
            CountDownLatch ready = new CountDownLatch(workers);
            CountDownLatch start = new CountDownLatch(1);
            AtomicInteger successCounter = new AtomicInteger(0);
            List<CompletableFuture<Void>> futures = new ArrayList<>(workers);

            for (int i = 0; i < workers; i++) {
                futures.add(CompletableFuture.runAsync(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (breaker.tryAcquire("redis-concurrent-tenant", 1L)) {
                        successCounter.incrementAndGet();
                    }
                }, pool));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);

            assertEquals(10, successCounter.get(), "Redis 并发限额竞态场景仅允许精准放行 10 条");
            assertEquals(10L, breaker.getCurrentDailyCount("redis-concurrent-tenant"));
        } finally {
            pool.shutdown();
        }
    }

    @Test
    @DisplayName("SmsTemplate 开启 dailyBudgetTenantIsolationEnabled 后自动按租户上下文/渠道名隔离日预算")
    void smsTemplateShouldIsolateDailyBudgetByTenantOrChannelWhenEnabled() {
        SmsProperties props = new SmsProperties();
        props.getGuard().setDailyMaxQuota(2L);
        props.getGuard().setDailyBudgetTenantIsolationEnabled(true);

        MockSmsProvider mockProvider = new MockSmsProvider();
        InMemoryDailyBudgetBreaker budgetBreaker = new InMemoryDailyBudgetBreaker(props.getGuard());
        SmsChannelRegistry registry = new SmsChannelRegistry(props);
        registry.register(SmsChannel.builder()
                .name("chan-a")
                .supplier(SmsSupplier.MOCK)
                .defaultTemplateId("TPL_DEFAULT")
                .build());
        registry.register(SmsChannel.builder()
                .name("chan-b")
                .supplier(SmsSupplier.MOCK)
                .defaultTemplateId("TPL_DEFAULT")
                .build());

        SmsTemplate template = new SmsTemplate(props, List.of(mockProvider), registry, null, null, null, budgetBreaker, null);

        // 1. 按 TenantContextHolder 租户隔离
        TenantContextHolder.setTenantId("t-one");
        template.send(SmsRequest.builder().phone("13800001001").channel("chan-a").build());
        template.send(SmsRequest.builder().phone("13800001002").channel("chan-a").build());
        assertThrows(SmsBudgetExceededException.class, () ->
                template.send(SmsRequest.builder().phone("13800001003").channel("chan-a").build()));

        // 切换至另一租户，预算独立放行
        TenantContextHolder.setTenantId("t-two");
        assertTrue(template.send(SmsRequest.builder().phone("13800002001").channel("chan-a").build()).isSuccess());

        // 2. 无租户上下文时回落至渠道名称作用域隔离
        TenantContextHolder.clear();
        template.send(SmsRequest.builder().phone("13800003001").channel("chan-a").build());
        template.send(SmsRequest.builder().phone("13800003002").channel("chan-a").build());
        assertThrows(SmsBudgetExceededException.class, () ->
                template.send(SmsRequest.builder().phone("13800003003").channel("chan-a").build()));
        assertTrue(template.send(SmsRequest.builder().phone("13800004001").channel("chan-b").build()).isSuccess());
    }

    private static ThreadPoolTaskExecutor createManagedPool(int size, String prefix) {
        ThreadPoolTaskExecutor pool = new ThreadPoolTaskExecutor();
        pool.setCorePoolSize(size);
        pool.setMaxPoolSize(size);
        pool.setQueueCapacity(64);
        pool.setThreadNamePrefix(prefix);
        pool.initialize();
        return pool;
    }

    private static final class MutableClock extends Clock {

        private final AtomicReference<Instant> currentInstant;
        private final ZoneId zone;

        private MutableClock(Instant initialInstant, ZoneId zone) {
            this.currentInstant = new AtomicReference<>(initialInstant);
            this.zone = zone;
        }

        private void advance(Duration duration) {
            currentInstant.updateAndGet(instant -> instant.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(currentInstant.get(), zone);
        }

        @Override
        public Instant instant() {
            return currentInstant.get();
        }
    }
}
