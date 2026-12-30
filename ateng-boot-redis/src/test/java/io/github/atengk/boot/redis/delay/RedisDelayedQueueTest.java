package io.github.atengk.boot.redis.delay;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.redis.delay.model.DeadLetterMessage;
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
import org.redisson.api.RList;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 编程式延时队列 RedisDelayedQueue 单元测试
 *
 * @author Ateng
 * @since 2026-10-16
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RedisDelayedQueue 单元测试")
class RedisDelayedQueueTest {

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RBlockingQueue<Object> blockingQueue;

    @Mock
    private RDelayedQueue<Object> delayedQueue;

    private ObjectMapper objectMapper;
    private RedisDelayedQueue redisDelayedQueue;

    static class OrderMessage {
        private String orderNo;
        private Double amount;

        public OrderMessage() {
        }

        public OrderMessage(String orderNo, Double amount) {
            this.orderNo = orderNo;
            this.amount = amount;
        }

        public String getOrderNo() {
            return orderNo;
        }

        public void setOrderNo(String orderNo) {
            this.orderNo = orderNo;
        }

        public Double getAmount() {
            return amount;
        }

        public void setAmount(Double amount) {
            this.amount = amount;
        }
    }

    @BeforeEach
    void setUp() {
        objectMapper = RedisSerializerFactory.createSafeObjectMapper();
        redisDelayedQueue = new RedisDelayedQueue(redissonClient, objectMapper);
        RedisDelayedQueueUtil.init(redisDelayedQueue);
    }

    @AfterEach
    void tearDown() {
        RedisDelayedQueueUtil.reset();
    }

    @Test
    @DisplayName("测试 offer 入队使用 StringCodec 纯净无 @class 编码")
    void testOfferWithCleanJsonStringCodec() {
        when(redissonClient.getBlockingQueue("order-cancel-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);

        redisDelayedQueue.offer("order-cancel-queue", "ORD-1001", 30L, TimeUnit.MINUTES);
        verify(delayedQueue).offer("ORD-1001", 30L, TimeUnit.MINUTES);

        OrderMessage pojo = new OrderMessage("ORD-1002", 99.5);
        redisDelayedQueue.offer("order-cancel-queue", pojo, Duration.ofSeconds(15));
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(delayedQueue).offer(captor.capture(), eq(15000L), eq(TimeUnit.MILLISECONDS));
        String wireJson = String.valueOf(captor.getValue());
        assertThat(wireJson).contains("\"orderNo\":\"ORD-1002\"").doesNotContain("@class");
    }

    @Test
    @DisplayName("测试 offer 参数校验防御与负 Duration 拦截")
    void testOfferValidation() {
        assertThatThrownBy(() -> redisDelayedQueue.offer("", "msg", 10, TimeUnit.SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisDelayedQueue.offer("queue", null, 10, TimeUnit.SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisDelayedQueue.offer("queue", "msg", -1, TimeUnit.SECONDS))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisDelayedQueue.offer("queue", "msg", 10, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> redisDelayedQueue.offer("queue", "msg", Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("测试带 taskId 投递、O(1) 逻辑取消墓碑与 offerAfterCommit")
    @SuppressWarnings("unchecked")
    void testOfferWithTaskIdCancelTombstoneAndAfterCommit() {
        when(redissonClient.getBlockingQueue("task-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);

        RBucket<Object> cancelBucket = mock(RBucket.class);
        when(redissonClient.getBucket("task-queue:cancel:TASK-001", StringCodec.INSTANCE)).thenReturn(cancelBucket);
        when(cancelBucket.isExists()).thenReturn(true);
        when(cancelBucket.delete()).thenReturn(true);

        redisDelayedQueue.offer("task-queue", "TASK-001", new OrderMessage("ORD-1", 10.0), Duration.ofMinutes(5));
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(delayedQueue).offer(captor.capture(), eq(300_000L), eq(TimeUnit.MILLISECONDS));
        assertThat(String.valueOf(captor.getValue()))
                .contains("\"__atengDelayEnv\":true")
                .contains("\"taskId\":\"TASK-001\"")
                .doesNotContain("@class");

        assertThat(redisDelayedQueue.cancelByTaskId("task-queue", "TASK-001")).isTrue();
        verify(cancelBucket).set(eq("1"), eq(Duration.ofDays(7)));
        assertThat(redisDelayedQueue.isTaskCancelled("task-queue", "TASK-001")).isTrue();
        assertThat(redisDelayedQueue.consumeCancelTombstone("task-queue", "TASK-001")).isTrue();

        // 无活跃事务时 offerAfterCommit 平滑降级立即投递
        redisDelayedQueue.offerAfterCommit("task-queue", "DIRECT-MSG", Duration.ofSeconds(1));
        verify(delayedQueue).offer("DIRECT-MSG", 1000L, TimeUnit.MILLISECONDS);
    }

    @Test
    @DisplayName("测试非阻塞 poll、阻塞 poll、take、peek 及纯净 JSON 往返转换")
    void testPollTakeAndPeek() throws Exception {
        when(redissonClient.getBlockingQueue("order-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(blockingQueue.poll()).thenReturn("MSG-001", "{\"orderNo\":\"ORD-8888\",\"amount\":99.9}");

        assertThat((String) redisDelayedQueue.poll("order-queue")).isEqualTo("MSG-001");

        OrderMessage order = redisDelayedQueue.poll("order-queue", OrderMessage.class);
        assertThat(order).isNotNull();
        assertThat(order.getOrderNo()).isEqualTo("ORD-8888");
        assertThat(order.getAmount()).isEqualTo(99.9);

        when(blockingQueue.poll(5L, TimeUnit.SECONDS)).thenReturn("READY-MSG");
        assertThat(redisDelayedQueue.poll("order-queue", 5L, TimeUnit.SECONDS, String.class)).isEqualTo("READY-MSG");

        when(blockingQueue.take()).thenReturn("TAKEN-MSG");
        when(blockingQueue.peek()).thenReturn("PEEK-MSG");
        assertThat(redisDelayedQueue.take("order-queue", String.class)).isEqualTo("TAKEN-MSG");
        assertThat(redisDelayedQueue.peek("order-queue", String.class)).isEqualTo("PEEK-MSG");
    }

    @Test
    @DisplayName("测试队列长度、清空、移除与带 keyPrefix 时的 destroy 精准释放防泄漏")
    void testSizeClearRemoveAndPrefixedDestroy() {
        RedisProperties props = new RedisProperties();
        props.setKeyPrefix("prod");
        RedisDelayedQueue prefixedQueue = new RedisDelayedQueue(redissonClient, objectMapper, props);

        when(redissonClient.getBlockingQueue("prod:test-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);
        when(blockingQueue.size()).thenReturn(5);
        when(delayedQueue.size()).thenReturn(10);

        assertThat(prefixedQueue.size("test-queue")).isEqualTo(5);
        assertThat(prefixedQueue.delayedSize("test-queue")).isEqualTo(10);

        prefixedQueue.clear("test-queue");
        verify(blockingQueue).clear();
        verify(delayedQueue).clear();

        when(delayedQueue.remove("msg-1")).thenReturn(true);
        assertThat(prefixedQueue.remove("test-queue", "msg-1")).isTrue();

        // 关键修复验证：带 keyPrefix 时 destroy("test-queue") 必须命中 prod:test-queue 并释放句柄
        prefixedQueue.destroy("test-queue");
        verify(delayedQueue, times(1)).destroy();

        prefixedQueue.getDelayedQueue("test-queue");
        prefixedQueue.destroyAll();
        verify(delayedQueue, times(2)).destroy();
    }

    @Test
    @DisplayName("测试死信队列零 @class 写入、dlqMaxSize 裁剪、1-RTT LRANGE 检视与遗留 @class 兼容反序列化")
    @SuppressWarnings("unchecked")
    void testDeadLetterOperationsAndMaxSizeTrim() throws Exception {
        RedisProperties props = new RedisProperties();
        props.getDelayQueue().setDlqMaxSize(2);
        RedisDelayedQueue queue = new RedisDelayedQueue(redissonClient, objectMapper, props);

        RBlockingQueue<Object> dlqBlockingQueue = mock(RBlockingQueue.class);
        RList<Object> dlqList = mock(RList.class);
        when(redissonClient.getBlockingQueue("order-queue:dlq", StringCodec.INSTANCE)).thenReturn(dlqBlockingQueue);
        when(redissonClient.getList("order-queue:dlq", StringCodec.INSTANCE)).thenReturn(dlqList);
        when(dlqList.size()).thenReturn(3);

        DeadLetterMessage<OrderMessage> msg = new DeadLetterMessage<>(
                "order-queue", new OrderMessage("ORD-999", 199.0), 3,
                "扣款失败", "java.lang.IllegalStateException", LocalDateTime.now()
        );

        queue.sendToDeadLetterQueue("order-queue", msg);
        ArgumentCaptor<Object> wireCaptor = ArgumentCaptor.forClass(Object.class);
        verify(dlqBlockingQueue).offer(wireCaptor.capture());
        String wireJson = String.valueOf(wireCaptor.getValue());
        assertThat(wireJson).doesNotContain("@class").contains("ORD-999");
        // 超出 dlqMaxSize=2 自动裁剪最旧死信
        verify(dlqList).trim(1, -1);

        // 兼容读取含历史遗留 @class 的 JSON
        String legacyJson = "{\"@class\":\"io.github.atengk.boot.redis.delay.model.DeadLetterMessage\","
                + "\"originalQueue\":\"order-queue\",\"payload\":{\"orderNo\":\"ORD-LEGACY\",\"amount\":88.0},"
                + "\"retryTimes\":3,\"errorMessage\":\"legacy err\",\"exceptionClass\":\"Ex\","
                + "\"failedTime\":\"2026-12-26 10:00:00\",\"replayCount\":1}";
        when(dlqList.range(0, 4)).thenReturn(List.of(wireJson, legacyJson));

        List<DeadLetterMessage<OrderMessage>> peeked = queue.peekDeadLetters("order-queue", 5, OrderMessage.class);
        assertThat(peeked).hasSize(2);
        assertThat(peeked.get(0).payload().getOrderNo()).isEqualTo("ORD-999");
        assertThat(peeked.get(1).payload().getOrderNo()).isEqualTo("ORD-LEGACY");
        assertThat(peeked.get(1).replayCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("测试受控重放死信、防雪崩上限与投递异常时补偿归队防丢失")
    @SuppressWarnings("unchecked")
    void testReplayDeadLetterGuardAndCompensationOnError() throws Exception {
        RedisProperties props = new RedisProperties();
        props.getDelayQueue().setMaxReplayAttempts(2);
        RedisDelayedQueue queueWithProps = new RedisDelayedQueue(redissonClient, objectMapper, props);

        RBlockingQueue<Object> dlqBlockingQueue = mock(RBlockingQueue.class);
        when(redissonClient.getBlockingQueue("replay-queue:dlq", StringCodec.INSTANCE)).thenReturn(dlqBlockingQueue);
        when(redissonClient.getBlockingQueue("replay-queue", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(redissonClient.getDelayedQueue(blockingQueue)).thenReturn(delayedQueue);

        DeadLetterMessage<String> firstDead = new DeadLetterMessage<>(
                "replay-queue", "task-payload", 3, "err", "Ex", LocalDateTime.now(), 0
        );
        String firstJson = objectMapper.writeValueAsString(firstDead);
        when(dlqBlockingQueue.poll()).thenReturn(firstJson);

        boolean replayed = queueWithProps.replayDeadLetter("replay-queue", Duration.ofSeconds(5));
        assertThat(replayed).isTrue();
        verify(delayedQueue).offer(
                org.mockito.ArgumentMatchers.argThat(arg -> String.valueOf(arg).contains("\"replayCount\":1")),
                eq(5000L), eq(TimeUnit.MILLISECONDS));

        // 达到重放上限拒绝并补偿归队
        DeadLetterMessage<String> exhaustedDead = new DeadLetterMessage<>(
                "replay-queue", "task-payload", 3, "err", "Ex", LocalDateTime.now(), 2
        );
        String exhaustedJson = objectMapper.writeValueAsString(exhaustedDead);
        when(dlqBlockingQueue.poll()).thenReturn(exhaustedJson);
        assertThat(queueWithProps.replayDeadLetter("replay-queue", Duration.ZERO)).isFalse();
        verify(dlqBlockingQueue, times(1)).offer(any());

        // 投递原队列失败时补偿写回死信队列防丢失
        when(dlqBlockingQueue.poll()).thenReturn(firstJson);
        doThrow(new RuntimeException("Redis down")).when(delayedQueue).offer(any(), anyLong(), any());
        assertThatThrownBy(() -> queueWithProps.replayDeadLetter("replay-queue", Duration.ZERO))
                .isInstanceOf(BusinessException.class);
        verify(dlqBlockingQueue, times(2)).offer(any());
    }

    @Test
    @DisplayName("测试 RedisDelayedQueueUtil 静态门面委托与 reset 复位")
    void testRedisDelayedQueueUtilStaticDelegationAndReset() {
        when(redissonClient.getBlockingQueue("static-queue:dlq", StringCodec.INSTANCE)).thenReturn(blockingQueue);
        when(blockingQueue.size()).thenReturn(5);

        assertThat(RedisDelayedQueueUtil.deadLetterSize("static-queue")).isEqualTo(5);
        assertThat(RedisDelayedQueueUtil.getDeadLetterSize("static-queue")).isEqualTo(5);

        RedisDelayedQueueUtil.reset();
        assertThatThrownBy(() -> RedisDelayedQueueUtil.deadLetterSize("static-queue"))
                .isInstanceOf(IllegalStateException.class);
    }
}
