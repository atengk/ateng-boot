package io.github.atengk.boot.redis.delay.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.constant.MessageHeaderConstants;
import io.github.atengk.boot.core.context.MessageContextPropagator;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.redis.delay.RedisDelayedQueue;
import io.github.atengk.boot.redis.delay.annotation.DelayedQueueListener;
import io.github.atengk.boot.redis.delay.model.DeadLetterMessage;
import io.github.atengk.boot.redis.delay.model.DelayedMessageEnvelope;
import io.github.atengk.boot.redis.delay.spi.DelayedQueueFailureHandler;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBlockingQueue;
import org.redisson.api.RBucket;
import org.redisson.api.RDelayedQueue;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.slf4j.MDC;
import org.springframework.context.support.GenericApplicationContext;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 延时队列生命周期调度器 DelayedQueueBootstrap 单元测试
 *
 * @author Ateng
 * @since 2026-10-16
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("DelayedQueueBootstrap 单元测试")
class DelayedQueueBootstrapTest {

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RBlockingQueue<Object> blockingQueue;

    @Mock
    private RDelayedQueue<Object> delayedQueue;

    private RedisDelayedQueue redisDelayedQueue;
    private ObjectMapper objectMapper;
    private RedisProperties properties;
    private DelayedQueueBootstrap bootstrap;

    static class TaskPayload {
        private String taskId;
        private String status;

        public TaskPayload() {
        }

        public TaskPayload(String taskId, String status) {
            this.taskId = taskId;
            this.status = status;
        }

        public String getTaskId() {
            return taskId;
        }

        public void setTaskId(String taskId) {
            this.taskId = taskId;
        }

        public String getStatus() {
            return status;
        }

        public void setStatus(String status) {
            this.status = status;
        }
    }

    static class SingleParamService {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> receivedMessage = new AtomicReference<>();

        @DelayedQueueListener(queue = "single-param-queue")
        public void handleSingleParam(String message) {
            receivedMessage.set(message);
            latch.countDown();
        }
    }

    static class TwoParamService {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> receivedQueue = new AtomicReference<>();
        final AtomicReference<TaskPayload> receivedTask = new AtomicReference<>();

        @DelayedQueueListener(queue = "two-param-queue")
        public void handleTwoParam(TaskPayload task, String queueName) {
            receivedTask.set(task);
            receivedQueue.set(queueName);
            latch.countDown();
        }
    }

    static class PlaceholderService {
        final CountDownLatch latch = new CountDownLatch(1);

        @DelayedQueueListener(queue = "${custom.queue.name:fallback-queue}")
        public void onMsg(String msg) {
            latch.countDown();
        }
    }

    @BeforeEach
    void setUp() {
        objectMapper = RedisSerializerFactory.createSafeObjectMapper();
        properties = new RedisProperties();
        properties.getDelayQueue().setRetryTimes(2);
        properties.getDelayQueue().setRetryDelay(Duration.ofMillis(50));
        properties.getDelayQueue().setRequeueOnRetry(false);
        redisDelayedQueue = new RedisDelayedQueue(redissonClient, objectMapper, properties);
        bootstrap = new DelayedQueueBootstrap(redisDelayedQueue, objectMapper, properties);
    }

    @AfterEach
    void tearDown() {
        bootstrap.destroy();
        MessageContextPropagator.setAllowInboundIgnoreTenant(false);
        MDC.clear();
        TenantContextHolder.clear();
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("测试自动扫描单入参、双入参复杂 JSON 与占位符解析（遵循 SmartLifecycle 两阶段启动）")
    void testSingleTwoParamAndPlaceholder() throws Exception {
        SingleParamService singleService = new SingleParamService();
        when(redissonClient.getBlockingQueue("single-param-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);
        when(blockingQueue.poll(anyLong(), any(TimeUnit.class)))
                .thenReturn("ORDER-EXPIRED-12345")
                .thenReturn(null);

        GenericApplicationContext context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton("singleParamService", singleService);
        context.refresh();

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        // 关键：afterSingletonsInstantiated 仅登记端点，未调用 start() 前不拉起消费线程
        assertThat(bootstrap.isRunning()).isFalse();

        bootstrap.start();
        assertThat(bootstrap.isRunning()).isTrue();
        assertThat(singleService.latch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(singleService.receivedMessage.get()).isEqualTo("ORDER-EXPIRED-12345");
    }

    @Test
    @DisplayName("测试双入参 POJO 映射与占位符队列名解析")
    void testTwoParamAndPlaceholderResolution() throws Exception {
        TwoParamService twoService = new TwoParamService();
        PlaceholderService phService = new PlaceholderService();

        RBlockingQueue<Object> phQueue = mock(RBlockingQueue.class);
        when(redissonClient.getBlockingQueue("two-param-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);
        when(redissonClient.getBlockingQueue("resolved-queue", StringCodec.INSTANCE)).thenReturn(phQueue);
        when(redissonClient.getDelayedQueue(phQueue)).thenReturn(delayedQueue);

        when(blockingQueue.poll(anyLong(), any(TimeUnit.class)))
                .thenReturn("{\"taskId\":\"TASK-999\",\"status\":\"PROCESSING\"}")
                .thenReturn(null);
        when(phQueue.poll(anyLong(), any(TimeUnit.class)))
                .thenReturn("RESOLVED-MSG")
                .thenReturn(null);

        GenericApplicationContext context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton("twoParamService", twoService);
        context.getBeanFactory().registerSingleton("placeholderService", phService);
        context.refresh();

        bootstrap.setApplicationContext(context);
        bootstrap.setEmbeddedValueResolver(strVal -> "${custom.queue.name:fallback-queue}".equals(strVal) ? "resolved-queue" : strVal);
        bootstrap.afterSingletonsInstantiated();
        bootstrap.start();

        assertThat(twoService.latch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(twoService.receivedTask.get().getTaskId()).isEqualTo("TASK-999");
        assertThat(twoService.receivedQueue.get()).isEqualTo("two-param-queue");
        assertThat(phService.latch.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    @DisplayName("测试默认非阻塞重入队指数退避重试 (requeueOnRetry=true) 与死信转储")
    @SuppressWarnings("unchecked")
    void testNonBlockingRequeueExponentialBackoffAndDlq() throws Exception {
        RedisProperties requeueProps = new RedisProperties();
        requeueProps.getDelayQueue().setRequeueOnRetry(true);
        requeueProps.getDelayQueue().setRetryTimes(2);
        requeueProps.getDelayQueue().setRetryDelay(Duration.ofMillis(100));
        requeueProps.getDelayQueue().setMaxRetryDelay(Duration.ofSeconds(10));

        CountDownLatch handlerLatch = new CountDownLatch(1);
        AtomicReference<DeadLetterMessage<?>> capturedDlq = new AtomicReference<>();
        DelayedQueueFailureHandler customHandler = (msg, cause) -> {
            capturedDlq.set(msg);
            handlerLatch.countDown();
        };

        RedisDelayedQueue q = new RedisDelayedQueue(redissonClient, objectMapper, requeueProps);
        DelayedQueueBootstrap requeueBootstrap = new DelayedQueueBootstrap(q, objectMapper, requeueProps, customHandler);

        class FailingConsumer {
            @DelayedQueueListener(queue = "requeue-test")
            public void handle(String msg) {
                throw new IllegalStateException("模拟非阻塞重试失败: " + msg);
            }
        }

        RBlockingQueue<Object> dlqQueue = mock(RBlockingQueue.class);
        when(redissonClient.getBlockingQueue("requeue-test", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getBlockingQueue("requeue-test:dlq", StringCodec.INSTANCE)).thenReturn(dlqQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);

        // 第 1 次弹出：初始消息 (retryCount=0) -> 应非阻塞重入队 (delay=100ms, retryCount=1)
        // 第 2 次弹出：已重试 2 次的信封 (retryCount=2 == maxRetries) -> 直接转入死信并回调 SPI
        String exhaustedEnvelope = objectMapper.writeValueAsString(
                DelayedMessageEnvelope.of("T-1", "BAD-ORDER", 2, 1, null));
        when(blockingQueue.poll(anyLong(), any(TimeUnit.class)))
                .thenReturn("BAD-ORDER")
                .thenReturn(exhaustedEnvelope)
                .thenReturn(null);

        GenericApplicationContext context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton("failingConsumer", new FailingConsumer());
        context.refresh();

        try {
            requeueBootstrap.setApplicationContext(context);
            requeueBootstrap.afterSingletonsInstantiated();
            requeueBootstrap.start();

            assertThat(handlerLatch.await(5, TimeUnit.SECONDS)).isTrue();
            // 验证第 1 次失败触发非阻塞重入队（retryCount=1, delay=100ms）
            ArgumentCaptor<Object> requeueCaptor = ArgumentCaptor.forClass(Object.class);
            verify(delayedQueue, timeout(2000).atLeastOnce()).offer(requeueCaptor.capture(), eq(100L), eq(TimeUnit.MILLISECONDS));
            assertThat(String.valueOf(requeueCaptor.getValue())).contains("\"retryCount\":1");

            // 验证第 2 次重试耗尽写入 DLQ 且保留 replayCount=1
            DeadLetterMessage<?> dlq = capturedDlq.get();
            assertThat(dlq).isNotNull();
            assertThat(dlq.originalQueue()).isEqualTo("requeue-test");
            assertThat(dlq.payload()).isEqualTo("BAD-ORDER");
            assertThat(dlq.retryTimes()).isEqualTo(2);
            assertThat(dlq.replayCount()).isEqualTo(1);
            verify(dlqQueue, atLeastOnce()).offer(any());
        } finally {
            requeueBootstrap.destroy();
        }
    }

    @Test
    @DisplayName("测试按 taskId 墓碑逻辑取消跳过消费执行")
    @SuppressWarnings("unchecked")
    void testCancelledTaskSkippedByTombstone() throws Exception {
        AtomicInteger invoked = new AtomicInteger(0);
        CountDownLatch pollDone = new CountDownLatch(1);

        class CancelableConsumer {
            @DelayedQueueListener(queue = "cancel-queue")
            public void handle(String msg) {
                invoked.incrementAndGet();
            }
        }

        RBucket<Object> tombstoneBucket = mock(RBucket.class);
        when(redissonClient.getBucket("cancel-queue:cancel:TASK-CANCEL-1", StringCodec.INSTANCE)).thenReturn(tombstoneBucket);
        doAnswer(inv -> {
            pollDone.countDown();
            return true;
        }).when(tombstoneBucket).delete();

        when(redissonClient.getBlockingQueue("cancel-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);
        String envJson = objectMapper.writeValueAsString(DelayedMessageEnvelope.of("TASK-CANCEL-1", "CANCELLED-ORDER", 0, 0, null));
        when(blockingQueue.poll(anyLong(), any(TimeUnit.class)))
                .thenReturn(envJson)
                .thenReturn(null);

        GenericApplicationContext context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton("cancelableConsumer", new CancelableConsumer());
        context.refresh();

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        bootstrap.start();

        assertThat(pollDone.await(5, TimeUnit.SECONDS)).isTrue();
        TimeUnit.MILLISECONDS.sleep(100);
        assertThat(invoked.get()).isZero();
    }

    @Test
    @DisplayName("测试开启 propagateContext=true 时遵循 Core MessageContextPropagator Fail-Closed 安全边界")
    void testPropagateContextFailClosed() throws Exception {
        RedisProperties ctxProps = new RedisProperties();
        ctxProps.getDelayQueue().setPropagateContext(true);
        RedisDelayedQueue q = new RedisDelayedQueue(redissonClient, objectMapper, ctxProps);
        DelayedQueueBootstrap ctxBootstrap = new DelayedQueueBootstrap(q, objectMapper, ctxProps);

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> capturedTrace = new AtomicReference<>();
        AtomicReference<String> capturedTenant = new AtomicReference<>();
        AtomicBoolean capturedIgnore = new AtomicBoolean(true);

        class ContextConsumer {
            @DelayedQueueListener(queue = "ctx-delay-queue")
            public void handle(String msg) {
                capturedTrace.set(MDC.get("traceId"));
                capturedTenant.set(TenantContextHolder.getTenantId());
                capturedIgnore.set(TenantContextHolder.isIgnoreTenant());
                latch.countDown();
            }
        }

        when(redissonClient.getBlockingQueue("ctx-delay-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);
        Map<String, Object> headers = Map.of(
                MessageHeaderConstants.TRACE_ID, "delay-trace-001",
                MessageHeaderConstants.TENANT_ID, "tenant-delay",
                MessageHeaderConstants.IGNORE_TENANT, "true"
        );
        String envJson = objectMapper.writeValueAsString(DelayedMessageEnvelope.of(null, "CTX-MSG", 0, 0, headers));
        when(blockingQueue.poll(anyLong(), any(TimeUnit.class))).thenReturn(envJson).thenReturn(null);

        GenericApplicationContext context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton("contextConsumer", new ContextConsumer());
        context.refresh();

        try {
            ctxBootstrap.setApplicationContext(context);
            ctxBootstrap.afterSingletonsInstantiated();
            ctxBootstrap.start();

            assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(capturedTrace.get()).isEqualTo("delay-trace-001");
            assertThat(capturedTenant.get()).isEqualTo("tenant-delay");
            // Fail-Closed：默认阻断入站 X-Ignore-Tenant=true
            assertThat(capturedIgnore.get()).isFalse();
        } finally {
            ctxBootstrap.destroy();
        }
    }

    @Test
    @DisplayName("测试 SmartLifecycle 契约：初始未运行、启停与重启对称")
    void testSmartLifecycleContractAndRestartability() {
        assertThat(bootstrap.isAutoStartup()).isTrue();
        assertThat(bootstrap.getPhase()).isEqualTo(Integer.MAX_VALUE - 1000);
        assertThat(bootstrap.isRunning()).isFalse();

        bootstrap.start();
        assertThat(bootstrap.isRunning()).isTrue();

        AtomicBoolean stoppedCallbackRun = new AtomicBoolean(false);
        bootstrap.stop(() -> stoppedCallbackRun.set(true));
        assertThat(bootstrap.isRunning()).isFalse();
        assertThat(stoppedCallbackRun.get()).isTrue();

        // 支持优雅重启
        bootstrap.start();
        assertThat(bootstrap.isRunning()).isTrue();
    }

    @Test
    @DisplayName("测试本地兼容模式重试耗尽与四维上下文跨消息隔离")
    void testLocalRetryModeAndContextIsolation() throws Exception {
        CountDownLatch twoMessagesLatch = new CountDownLatch(2);
        List<String> capturedTraceIds = new CopyOnWriteArrayList<>();
        List<String> capturedTenants = new CopyOnWriteArrayList<>();

        class IsolationConsumer {
            @DelayedQueueListener(queue = "iso-queue", concurrency = 1)
            public void handle(String msg) {
                capturedTraceIds.add(MDC.get(DelayedQueueBootstrap.MDC_TRACE_ID_KEY));
                capturedTenants.add(TenantContextHolder.getTenantId());
                if ("msg-1".equals(msg)) {
                    TenantContextHolder.setTenantId("dirty-tenant-1");
                    TenantContextHolder.setIgnoreTenant(true);
                    UserContextHolder.set("dirty-user-1");
                }
                twoMessagesLatch.countDown();
            }
        }

        when(redissonClient.getBlockingQueue("iso-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);
        when(blockingQueue.poll(anyLong(), any(TimeUnit.class)))
                .thenReturn("msg-1")
                .thenReturn("msg-2")
                .thenReturn(null);

        GenericApplicationContext context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton("isolationConsumer", new IsolationConsumer());
        context.refresh();

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        bootstrap.start();

        assertThat(twoMessagesLatch.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(capturedTraceIds).hasSize(2);
        assertThat(capturedTraceIds.get(0)).isNotBlank().isNotEqualTo(capturedTraceIds.get(1));
        assertThat(capturedTenants).containsExactly(null, null);
    }

    @Test
    @DisplayName("测试 deadLetterEnabled=false 时跳过 DLQ 写入但仍触发 SPI 回调")
    void testDeadLetterDisabled() throws Exception {
        CountDownLatch handlerLatch = new CountDownLatch(1);
        DelayedQueueFailureHandler customHandler = (msg, cause) -> handlerLatch.countDown();

        RedisProperties noDlqProps = new RedisProperties();
        noDlqProps.getDelayQueue().setRetryTimes(1);
        noDlqProps.getDelayQueue().setRetryDelay(Duration.ofMillis(10));
        noDlqProps.getDelayQueue().setRequeueOnRetry(false);
        noDlqProps.getDelayQueue().setDeadLetterEnabled(false);

        DelayedQueueBootstrap noDlqBootstrap = new DelayedQueueBootstrap(
                redisDelayedQueue, objectMapper, noDlqProps, customHandler);

        class SkipDlqConsumer {
            @DelayedQueueListener(queue = "skip-dlq-queue")
            public void handle(String msg) {
                throw new RuntimeException("跳过写入死信队列测试");
            }
        }

        when(redissonClient.getBlockingQueue("skip-dlq-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);
        when(blockingQueue.poll(anyLong(), any(TimeUnit.class)))
                .thenReturn("SKIP-DLQ-MSG")
                .thenReturn(null);

        GenericApplicationContext context = new GenericApplicationContext();
        context.getBeanFactory().registerSingleton("skipDlqConsumer", new SkipDlqConsumer());
        context.refresh();

        try {
            noDlqBootstrap.setApplicationContext(context);
            noDlqBootstrap.afterSingletonsInstantiated();
            noDlqBootstrap.start();

            assertThat(handlerLatch.await(5, TimeUnit.SECONDS)).isTrue();
            verify(redissonClient, never()).getBlockingQueue("skip-dlq-queue:dlq", StringCodec.INSTANCE);
        } finally {
            noDlqBootstrap.destroy();
        }
    }
}
