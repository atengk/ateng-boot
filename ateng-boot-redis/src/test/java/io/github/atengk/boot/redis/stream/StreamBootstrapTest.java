package io.github.atengk.boot.redis.stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import io.github.atengk.boot.redis.stream.annotation.RedisStreamListener;
import io.github.atengk.boot.redis.stream.bootstrap.StreamBootstrap;
import io.github.atengk.boot.redis.stream.model.StreamDeadLetterMessage;
import io.github.atengk.boot.redis.stream.spi.LoggingStreamFailureHandler;
import io.github.atengk.boot.redis.stream.spi.StreamFailureHandler;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.RecordId;

import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * StreamBootstrap 容器调度器单元测试
 *
 * @author Ateng
 * @since 2026-10-27
 */
@DisplayName("StreamBootstrap 容器调度器单元测试")
class StreamBootstrapTest {

    private final RedisStreamTemplate streamTemplate = mock(RedisStreamTemplate.class);
    private final StreamFailureHandler failureHandler = mock(StreamFailureHandler.class);
    private final ObjectMapper objectMapper = RedisSerializerFactory.createSafeObjectMapper();

    private RedisProperties properties;
    private StreamBootstrap bootstrap;

    @BeforeEach
    void setUp() {
        properties = new RedisProperties();
        properties.getStream().setPollTimeout(Duration.ofMillis(50));
        properties.getStream().setRetryTimes(2);
        properties.getStream().setRetryDelay(Duration.ofMillis(10));
        bootstrap = new StreamBootstrap(streamTemplate, objectMapper, properties, failureHandler);
    }

    @AfterEach
    void tearDown() {
        if (bootstrap != null) {
            bootstrap.destroy();
        }
        MessageContextPropagator.setAllowInboundIgnoreTenant(false);
        TenantContextHolder.clear();
        UserContextHolder.clear();
        MDC.clear();
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    static class OrderEvent {
        private String orderId;
        private Double amount;
    }

    static class MapPayloadService {
        final List<Map<String, String>> receivedMaps = new CopyOnWriteArrayList<>();
        final CountDownLatch latch = new CountDownLatch(1);
        String capturedTraceId;
        String capturedTenantId;
        boolean capturedIgnoreTenant;
        String capturedUser;

        @RedisStreamListener(stream = "context-stream", group = "context-group", concurrency = 1, autoAck = true)
        public void handleContext(Map<String, String> map) {
            capturedTraceId = MDC.get("traceId");
            capturedTenantId = TenantContextHolder.getTenantId();
            capturedIgnoreTenant = TenantContextHolder.isIgnoreTenant();
            capturedUser = UserContextHolder.get();
            receivedMaps.add(map);
            latch.countDown();
        }
    }

    static class ManualAckService {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<StreamAcknowledgment> receivedAck = new AtomicReference<>();

        @RedisStreamListener(stream = "manual-stream", group = "manual-group", concurrency = 1, autoAck = false)
        public void handleManual(OrderEvent event, StreamAcknowledgment ack) {
            receivedAck.set(ack);
            ack.acknowledge();
            // 幂等二次调用应无额外 XACK
            ack.acknowledge();
            latch.countDown();
        }
    }

    static class FailingOrderService {
        final AtomicInteger attemptCount = new AtomicInteger(0);
        final CountDownLatch latch = new CountDownLatch(3);

        @RedisStreamListener(stream = "fail-stream", group = "fail-group", concurrency = 1, autoAck = true, retryTimes = 2)
        public void handleFailingOrder(OrderEvent event) {
            attemptCount.incrementAndGet();
            latch.countDown();
            throw new RuntimeException("模拟业务处理失败");
        }
    }

    private ApplicationContext mockContextWithBean(String beanName, Object bean) {
        ApplicationContext context = mock(ApplicationContext.class);
        ConfigurableListableBeanFactory beanFactory = mock(ConfigurableListableBeanFactory.class);
        when(context.getAutowireCapableBeanFactory()).thenReturn(beanFactory);
        when(beanFactory.getBeanDefinitionNames()).thenReturn(new String[]{beanName});
        when(beanFactory.getType(beanName)).thenAnswer(inv -> bean.getClass());
        when(context.getBean(beanName)).thenReturn(bean);
        when(context.getType(beanName)).thenAnswer(inv -> bean.getClass());
        when(context.containsBean(beanName)).thenReturn(true);
        return context;
    }

    @Test
    @DisplayName("测试手动确认 StreamAcknowledgment 幂等单次 XACK 与 SmartLifecycle 停机清理空载消费者")
    @SuppressWarnings("unchecked")
    void testManualAcknowledgmentAndShutdownConsumerCleanup() throws Exception {
        ManualAckService service = new ManualAckService();
        ApplicationContext context = mockContextWithBean("manualAckService", service);

        when(streamTemplate.formatStreamKey("manual-stream")).thenReturn("manual-stream");
        Map<String, Object> map = new HashMap<>();
        map.put("payload", new OrderEvent("ORD_MANUAL_1", 66.0));
        MapRecord<String, Object, Object> record = MapRecord.create("manual-stream", (Map) map).withId(RecordId.of("100-0"));

        AtomicInteger pollCount = new AtomicInteger(0);
        when(streamTemplate.read(any(), any(), any())).thenAnswer(inv ->
                pollCount.getAndIncrement() == 0 ? List.of(record) : Collections.emptyList());

        PendingMessagesSummary emptySummary = mock(PendingMessagesSummary.class);
        when(emptySummary.getPendingMessagesPerConsumer()).thenReturn(Collections.emptyMap());
        when(streamTemplate.pendingSummary("manual-stream", "manual-group")).thenReturn(emptySummary);

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        assertThat(bootstrap.isRunning()).isFalse();

        bootstrap.start();
        assertThat(bootstrap.isRunning()).isTrue();
        assertThat(service.latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(service.receivedAck.get().isAcknowledged()).isTrue();

        verify(streamTemplate, timeout(2000).times(1)).acknowledge("manual-stream", "manual-group", RecordId.of("100-0"));

        // 停机时应自动清理 pending=0 的临时消费者
        bootstrap.stop();
        assertThat(bootstrap.isRunning()).isFalse();
        verify(streamTemplate).deleteConsumer(eq("manual-stream"), eq("manual-group"), eq(bootstrap.getInstanceId() + ":1"));
    }

    @Test
    @DisplayName("测试失败重试耗尽转入死信流且 retryCount 精确为真实重试次数")
    @SuppressWarnings("unchecked")
    void testRetryExhaustionAndDeadLetterTransfer() throws Exception {
        FailingOrderService failingService = new FailingOrderService();
        CountDownLatch deadLetterLatch = new CountDownLatch(1);
        AtomicReference<StreamDeadLetterMessage> capturedDlm = new AtomicReference<>();
        doAnswer(inv -> {
            capturedDlm.set(inv.getArgument(0));
            deadLetterLatch.countDown();
            return null;
        }).when(failureHandler).onFailed(any(StreamDeadLetterMessage.class), any(Throwable.class));

        ApplicationContext context = mockContextWithBean("failingOrderService", failingService);
        when(streamTemplate.formatStreamKey("fail-stream")).thenReturn("fail-stream");

        Map<String, Object> map = new HashMap<>();
        map.put("payload", new OrderEvent("ORD_FAIL_99", 19.9));
        MapRecord<String, Object, Object> record = MapRecord.create("fail-stream", (Map) map).withId(RecordId.of("200-0"));

        AtomicInteger pollCount = new AtomicInteger(0);
        when(streamTemplate.read(any(), any(), any())).thenAnswer(inv ->
                pollCount.getAndIncrement() == 0 ? List.of(record) : Collections.emptyList());
        when(streamTemplate.transferToDeadLetter(any(), any(), any(), any(), anyInt(), any()))
                .thenReturn(RecordId.of("999-0"));

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        bootstrap.start();

        assertThat(failingService.latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(deadLetterLatch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(failingService.attemptCount.get()).isEqualTo(3);
        // 初始 1 次 + 重试 2 次 -> retryCount 精确等于 2
        assertThat(capturedDlm.get().getRetryCount()).isEqualTo(2);
        verify(streamTemplate, never()).acknowledge(eq("fail-stream"), eq("fail-group"), any(RecordId.class));
    }

    @Test
    @DisplayName("测试四维上下文透传严格遵循 Core MessageContextPropagator Fail-Closed 安全边界")
    @SuppressWarnings("unchecked")
    void testFourDimensionalContextPropagationFailClosed() throws Exception {
        MapPayloadService service = new MapPayloadService();
        ApplicationContext context = mockContextWithBean("mapPayloadService", service);
        when(streamTemplate.formatStreamKey("context-stream")).thenReturn("context-stream");

        Map<String, Object> map = new HashMap<>();
        map.put("traceId", "trace-ctx-123");
        map.put(RedisStreamTemplate.META_TENANT_ID, "tenant-abc");
        map.put(RedisStreamTemplate.META_IGNORE_TENANT, "true");
        map.put(RedisStreamTemplate.META_USER_CTX, "user-ateng");
        map.put("bizKey", "bizValue");

        MapRecord<String, Object, Object> record = MapRecord.create("context-stream", (Map) map).withId(RecordId.of("300-0"));

        AtomicInteger pollCount = new AtomicInteger(0);
        when(streamTemplate.read(any(), any(), any())).thenAnswer(inv ->
                pollCount.getAndIncrement() == 0 ? List.of(record) : Collections.emptyList());

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        bootstrap.start();

        assertThat(service.latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(service.capturedTraceId).isEqualTo("trace-ctx-123");
        assertThat(service.capturedTenantId).isEqualTo("tenant-abc");
        // 安全修复核心断言：默认 Fail-Closed 拦截入站 ignoreTenant=true
        assertThat(service.capturedIgnoreTenant).isFalse();
        assertThat(service.capturedUser).isEqualTo("user-ateng");

        Map<String, String> receivedMap = service.receivedMaps.get(0);
        assertThat(receivedMap.get("bizKey")).isEqualTo("bizValue");
        assertThat(receivedMap).doesNotContainKey(RedisStreamTemplate.META_TENANT_ID);
        assertThat(receivedMap).doesNotContainKey(RedisStreamTemplate.META_IGNORE_TENANT);
        assertThat(receivedMap).doesNotContainKey(RedisStreamTemplate.META_USER_CTX);
    }

    @Test
    @DisplayName("测试 PEL 巡检识别达到 maxDeliveryCount 的毒丸消息并熔断直转死信")
    @SuppressWarnings("unchecked")
    void testPelPoisonPillCircuitBreaker() throws Exception {
        AtomicInteger listenerInvocations = new AtomicInteger(0);
        CountDownLatch dlqLatch = new CountDownLatch(1);

        class PoisonGuardService {
            @RedisStreamListener(stream = "pel-stream", group = "pel-group", concurrency = 1)
            public void handle(Map<String, Object> payload) {
                listenerInvocations.incrementAndGet();
            }
        }

        ApplicationContext context = mockContextWithBean("poisonGuardService", new PoisonGuardService());
        when(streamTemplate.formatStreamKey("pel-stream")).thenReturn("pel-stream");
        when(streamTemplate.read(any(), any(), any())).thenReturn(Collections.emptyList());

        MapRecord<String, Object, Object> poisonRec = MapRecord.create("pel-stream", Map.<Object, Object>of("k", "poison"))
                .withId(RecordId.of("500-0"));
        AtomicInteger claimCalls = new AtomicInteger(0);
        when(streamTemplate.inspectAndClaimPendingMessages(eq("pel-stream"), eq("pel-group"), any(), any(), anyInt(), eq(5)))
                .thenAnswer(inv -> claimCalls.getAndIncrement() == 0
                        ? new RedisStreamTemplate.PendingClaimResult(Collections.emptyList(), List.of(poisonRec), Map.of("500-0", 5L))
                        : RedisStreamTemplate.PendingClaimResult.EMPTY);
        doAnswer(inv -> {
            dlqLatch.countDown();
            return RecordId.of("900-0");
        }).when(streamTemplate).transferToDeadLetter(eq("pel-stream"), eq("pel-group"), any(), eq(poisonRec), eq(5), any());

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        bootstrap.start();

        assertThat(dlqLatch.await(3, TimeUnit.SECONDS)).isTrue();
        // 毒丸消息被直接熔断送入死信流，绝不反复冲击业务监听方法
        assertThat(listenerInvocations.get()).isZero();
    }

    @Test
    @DisplayName("测试 SmartLifecycle 契约、可重启性与 StreamFailureHandler 兼容")
    void testLifecycleAndFailureHandlerCompat() {
        assertThat(bootstrap.isAutoStartup()).isTrue();
        assertThat(bootstrap.getPhase()).isEqualTo(Integer.MAX_VALUE - 1000);
        assertThat(bootstrap.isRunning()).isFalse();
        bootstrap.start();
        assertThat(bootstrap.isRunning()).isTrue();
        bootstrap.stop();
        assertThat(bootstrap.isRunning()).isFalse();
        bootstrap.start();
        assertThat(bootstrap.isRunning()).isTrue();

        AtomicReference<StreamDeadLetterMessage> legacyReceived = new AtomicReference<>();
        StreamFailureHandler legacyLambda = legacyReceived::set;
        StreamDeadLetterMessage dlm = StreamDeadLetterMessage.builder().stream("s").group("g").recordId("1-0").build();
        legacyLambda.onFailed(dlm, new RuntimeException("err"));
        assertThat(legacyReceived.get()).isSameAs(dlm);

        new LoggingStreamFailureHandler().onFailed(dlm, new RuntimeException("err"));
    }
}
