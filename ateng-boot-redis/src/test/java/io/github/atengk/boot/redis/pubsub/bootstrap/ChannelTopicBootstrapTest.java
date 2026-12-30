package io.github.atengk.boot.redis.pubsub.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.pubsub.RedisMessagePublisher;
import io.github.atengk.boot.redis.pubsub.annotation.ChannelTopicListener;
import io.github.atengk.boot.redis.pubsub.spi.PubSubFailureHandler;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.Topic;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 声明式 Pub/Sub 广播订阅调度器 ChannelTopicBootstrap 单元测试
 *
 * @author Ateng
 * @since 2026-10-19
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ChannelTopicBootstrap 声明式 Pub/Sub 订阅调度器单元测试")
class ChannelTopicBootstrapTest {

    @Mock
    private RedisMessageListenerContainer listenerContainer;

    private ObjectMapper objectMapper;
    private ChannelTopicBootstrap bootstrap;

    static class BroadcastEvent {
        private String eventId;
        private String eventType;
        private String message;

        public BroadcastEvent() {
        }

        public BroadcastEvent(String eventId, String eventType, String message) {
            this.eventId = eventId;
            this.eventType = eventType;
            this.message = message;
        }

        public String getEventId() {
            return eventId;
        }

        public void setEventId(String eventId) {
            this.eventId = eventId;
        }

        public String getEventType() {
            return eventType;
        }

        public void setEventType(String eventType) {
            this.eventType = eventType;
        }

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }
    }

    static class SinglePojoService {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<BroadcastEvent> receivedEvent = new AtomicReference<>();
        final AtomicReference<String> capturedTraceId = new AtomicReference<>();

        @ChannelTopicListener(topics = "topic:event:single")
        public void onEvent(BroadcastEvent event) {
            receivedEvent.set(event);
            capturedTraceId.set(MDC.get("traceId"));
            latch.countDown();
        }
    }

    static class SingleStringService {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> receivedContent = new AtomicReference<>();

        @ChannelTopicListener(topics = "topic:string:single")
        public void onStringMessage(String content) {
            receivedContent.set(content);
            latch.countDown();
        }
    }

    static class ThreeParamPatternService {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<BroadcastEvent> receivedEvent = new AtomicReference<>();
        final AtomicReference<String> receivedChannel = new AtomicReference<>();
        final AtomicReference<String> receivedPattern = new AtomicReference<>();

        @ChannelTopicListener(patterns = "topic:event:*")
        public void onPatternEvent(BroadcastEvent event, String channel, String pattern) {
            receivedEvent.set(event);
            receivedChannel.set(channel);
            receivedPattern.set(pattern);
            latch.countDown();
        }
    }

    static class InvalidParamCountService {
        @ChannelTopicListener(topics = "invalid:topic")
        public void onInvalid(String p1, String p2, String p3, String p4) {
        }
    }

    static class InvalidChannelParamTypeService {
        @ChannelTopicListener(topics = "invalid:type")
        public void onInvalid(String payload, Integer notStringChannel) {
        }
    }

    @BeforeEach
    void setUp() {
        objectMapper = RedisSerializerFactory.createSafeObjectMapper();
        bootstrap = new ChannelTopicBootstrap(listenerContainer, objectMapper);
    }

    @AfterEach
    void tearDown() {
        if (bootstrap != null) {
            bootstrap.destroy();
        }
        MDC.clear();
        TenantContextHolder.clear();
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("测试单参数 POJO 反序列化、MDC traceId 隔离与 SmartLifecycle 两阶段启动")
    void testSinglePojoDeserializationAndMdcTraceId() throws Exception {
        SinglePojoService service = new SinglePojoService();
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("singlePojoService", SinglePojoService.class, () -> service);
        context.refresh();

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        assertThat(bootstrap.isRunning()).isFalse();

        bootstrap.start();
        assertThat(bootstrap.isRunning()).isTrue();

        ArgumentCaptor<MessageListener> listenerCaptor = ArgumentCaptor.forClass(MessageListener.class);
        verify(listenerContainer, atLeastOnce()).addMessageListener(listenerCaptor.capture(), any(Collection.class));

        BroadcastEvent event = new BroadcastEvent("EVT-1001", "ORDER_CREATED", "订单支付成功广播");
        byte[] body = objectMapper.writeValueAsBytes(event);
        listenerCaptor.getValue().onMessage(new DefaultMessage("topic:event:single".getBytes(StandardCharsets.UTF_8), body), null);

        assertThat(service.latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(service.receivedEvent.get().getEventId()).isEqualTo("EVT-1001");
        assertThat(service.capturedTraceId.get()).isNotBlank();
        assertThat(MDC.get("traceId")).isNull();
    }

    @Test
    @DisplayName("测试 String 监听自动去除 Jackson 双引号实现收发对称")
    void testStringUnquotingSymmetry() throws Exception {
        SingleStringService service = new SingleStringService();
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("singleStringService", SingleStringService.class, () -> service);
        context.refresh();

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        bootstrap.start();

        ArgumentCaptor<MessageListener> listenerCaptor = ArgumentCaptor.forClass(MessageListener.class);
        verify(listenerContainer, atLeastOnce()).addMessageListener(listenerCaptor.capture(), any(Collection.class));

        // 模拟真实 RedisTemplate JSON 序列化后的带引号字符串 "\"Hello Redis PubSub\""
        byte[] quotedBody = "\"Hello Redis PubSub\"".getBytes(StandardCharsets.UTF_8);
        listenerCaptor.getValue().onMessage(
                new DefaultMessage("topic:string:single".getBytes(StandardCharsets.UTF_8), quotedBody), null);

        assertThat(service.latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(service.receivedContent.get()).isEqualTo("Hello Redis PubSub");
    }

    @Test
    @DisplayName("测试全局 key-prefix 自动应用与 rawTopic=true 豁免，以及 ignoreSelf 自回环过滤")
    @SuppressWarnings("unchecked")
    void testKeyPrefixRawTopicAndIgnoreSelf() throws Exception {
        RedisProperties props = new RedisProperties();
        props.setKeyPrefix("prod");
        props.getPubSub().setApplyKeyPrefix(true);

        ChannelTopicBootstrap prefixedBootstrap = new ChannelTopicBootstrap(
                listenerContainer, objectMapper, props, null, RedisMetricsRecorder.NOOP, "node-self");

        CountDownLatch remoteLatch = new CountDownLatch(1);
        AtomicInteger callCount = new AtomicInteger(0);
        AtomicReference<String> receivedPayload = new AtomicReference<>();

        class PrefixedAndIgnoreSelfService {
            @ChannelTopicListener(topics = "sys:refresh", ignoreSelf = true)
            public void onPrefixed(String payload) {
                callCount.incrementAndGet();
                receivedPayload.set(payload);
                remoteLatch.countDown();
            }

            @ChannelTopicListener(topics = "external:raw", rawTopic = true)
            public void onRaw(String payload) {
            }
        }

        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("svc", PrefixedAndIgnoreSelfService.class, PrefixedAndIgnoreSelfService::new);
        context.refresh();

        try {
            prefixedBootstrap.setApplicationContext(context);
            prefixedBootstrap.afterSingletonsInstantiated();
            prefixedBootstrap.start();

            ArgumentCaptor<MessageListener> listenerCaptor = ArgumentCaptor.forClass(MessageListener.class);
            ArgumentCaptor<Collection<Topic>> topicsCaptor = ArgumentCaptor.forClass(Collection.class);
            verify(listenerContainer, atLeastOnce()).addMessageListener(listenerCaptor.capture(), topicsCaptor.capture());

            List<Collection<Topic>> allTopics = topicsCaptor.getAllValues();
            assertThat(allTopics.stream().flatMap(Collection::stream).map(Topic::getTopic))
                    .contains("prod:sys:refresh", "external:raw");

            // 定位 prod:sys:refresh 对应的监听器
            MessageListener refreshListener = null;
            for (int i = 0; i < allTopics.size(); i++) {
                if (allTopics.get(i).stream().anyMatch(t -> "prod:sys:refresh".equals(t.getTopic()))) {
                    refreshListener = listenerCaptor.getAllValues().get(i);
                    break;
                }
            }
            assertThat(refreshListener).isNotNull();

            // 1. 本节点回环信封应被忽略
            byte[] selfEnv = objectMapper.writeValueAsBytes(Map.of(
                    RedisMessagePublisher.ENVELOPE_MARKER_FIELD, true,
                    RedisMessagePublisher.ENVELOPE_ORIGIN_FIELD, "node-self",
                    RedisMessagePublisher.ENVELOPE_PAYLOAD_FIELD, "SELF_MSG"
            ));
            refreshListener.onMessage(new DefaultMessage("prod:sys:refresh".getBytes(StandardCharsets.UTF_8), selfEnv), null);

            // 2. 远端节点信封应正常解包消费
            byte[] remoteEnv = objectMapper.writeValueAsBytes(Map.of(
                    RedisMessagePublisher.ENVELOPE_MARKER_FIELD, true,
                    RedisMessagePublisher.ENVELOPE_ORIGIN_FIELD, "node-other",
                    RedisMessagePublisher.ENVELOPE_PAYLOAD_FIELD, "REMOTE_MSG"
            ));
            refreshListener.onMessage(new DefaultMessage("prod:sys:refresh".getBytes(StandardCharsets.UTF_8), remoteEnv), null);

            assertThat(remoteLatch.await(3, TimeUnit.SECONDS)).isTrue();
            TimeUnit.MILLISECONDS.sleep(100);
            assertThat(callCount.get()).isEqualTo(1);
            assertThat(receivedPayload.get()).isEqualTo("REMOTE_MSG");
        } finally {
            prefixedBootstrap.destroy();
        }
    }

    @Test
    @DisplayName("测试 PubSubFailureHandler SPI 回调与无监听时 destroy 不唤醒 @Lazy 容器")
    @SuppressWarnings("unchecked")
    void testFailureHandlerAndLazyDestroyGuard() throws Exception {
        CountDownLatch failLatch = new CountDownLatch(1);
        AtomicReference<Throwable> capturedCause = new AtomicReference<>();
        PubSubFailureHandler handler = (ch, pat, body, cause) -> {
            capturedCause.set(cause);
            failLatch.countDown();
        };

        ChannelTopicBootstrap customBootstrap = new ChannelTopicBootstrap(
                listenerContainer, objectMapper, null, handler, RedisMetricsRecorder.NOOP, "node-1");

        class FailingListener {
            @ChannelTopicListener(topics = "fail:topic")
            public void onFail(String msg) {
                throw new IllegalStateException("广播处理失败");
            }
        }

        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("failingListener", FailingListener.class, FailingListener::new);
        context.refresh();

        try {
            customBootstrap.setApplicationContext(context);
            customBootstrap.afterSingletonsInstantiated();
            customBootstrap.start();

            ArgumentCaptor<MessageListener> captor = ArgumentCaptor.forClass(MessageListener.class);
            verify(listenerContainer).addMessageListener(captor.capture(), any(Collection.class));
            captor.getValue().onMessage(new DefaultMessage("fail:topic".getBytes(StandardCharsets.UTF_8), "boom".getBytes(StandardCharsets.UTF_8)), null);

            assertThat(failLatch.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(capturedCause.get()).isInstanceOf(IllegalStateException.class).hasMessage("广播处理失败");
        } finally {
            customBootstrap.destroy();
        }

        // 无监听场景 destroy 绝不触发 ObjectProvider 反向激活 @Lazy 容器
        ObjectProvider<RedisMessageListenerContainer> lazyProvider = mock(ObjectProvider.class);
        ChannelTopicBootstrap emptyBootstrap = new ChannelTopicBootstrap(lazyProvider, objectMapper, null);
        emptyBootstrap.start();
        emptyBootstrap.destroy();
        verify(lazyProvider, never()).getIfUnique(any());
        verify(lazyProvider, never()).getIfAvailable();
        verify(lazyProvider, never()).getObject();
    }

    @Test
    @DisplayName("测试通配模式三参消费、签名校验 Fail-Fast 与 SmartLifecycle 启停重启")
    @SuppressWarnings("unchecked")
    void testThreeParamPatternValidationAndLifecycle() throws Exception {
        ThreeParamPatternService service = new ThreeParamPatternService();
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("threeParamService", ThreeParamPatternService.class, () -> service);
        context.refresh();

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        bootstrap.start();

        ArgumentCaptor<MessageListener> listenerCaptor = ArgumentCaptor.forClass(MessageListener.class);
        ArgumentCaptor<Collection<Topic>> topicsCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(listenerContainer, atLeastOnce()).addMessageListener(listenerCaptor.capture(), topicsCaptor.capture());
        assertThat(topicsCaptor.getValue()).anyMatch(t -> t instanceof PatternTopic && t.getTopic().equals("topic:event:*"));

        BroadcastEvent event = new BroadcastEvent("EVT-3003", "STOCK_WARNING", "库存警戒广播");
        listenerCaptor.getValue().onMessage(
                new DefaultMessage("topic:event:stock".getBytes(StandardCharsets.UTF_8), objectMapper.writeValueAsBytes(event)),
                "topic:event:*".getBytes(StandardCharsets.UTF_8));
        assertThat(service.latch.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(service.receivedPattern.get()).isEqualTo("topic:event:*");

        // 校验超过 3 个参数与第 2 参非 String Fail-Fast
        GenericApplicationContext badCtx1 = new GenericApplicationContext();
        badCtx1.registerBean("bad1", InvalidParamCountService.class, InvalidParamCountService::new);
        badCtx1.refresh();
        ChannelTopicBootstrap b1 = new ChannelTopicBootstrap(listenerContainer, objectMapper);
        b1.setApplicationContext(badCtx1);
        assertThatThrownBy(b1::afterSingletonsInstantiated).isInstanceOf(IllegalArgumentException.class);

        GenericApplicationContext badCtx2 = new GenericApplicationContext();
        badCtx2.registerBean("bad2", InvalidChannelParamTypeService.class, InvalidChannelParamTypeService::new);
        badCtx2.refresh();
        ChannelTopicBootstrap b2 = new ChannelTopicBootstrap(listenerContainer, objectMapper);
        b2.setApplicationContext(badCtx2);
        assertThatThrownBy(b2::afterSingletonsInstantiated).isInstanceOf(IllegalArgumentException.class);

        // 停后可重启
        AtomicBoolean callbackRan = new AtomicBoolean(false);
        bootstrap.stop(() -> callbackRan.set(true));
        assertThat(bootstrap.isRunning()).isFalse();
        assertThat(callbackRan.get()).isTrue();
        bootstrap.start();
        assertThat(bootstrap.isRunning()).isTrue();
    }

    @Test
    @DisplayName("测试广播消费异常后 finally 完整清理四维上下文")
    void testFourDimensionalContextIsolationAcrossBroadcasts() throws Exception {
        CountDownLatch firstLatch = new CountDownLatch(1);
        CountDownLatch secondLatch = new CountDownLatch(1);
        List<String> traceIds = new CopyOnWriteArrayList<>();
        AtomicReference<String> secondTenant = new AtomicReference<>("UNSET");

        class IsoService {
            @ChannelTopicListener(topic = "topic:context:iso", concurrency = 1)
            public void onMessage(String payload) {
                traceIds.add(MDC.get("traceId"));
                if ("msg-1-fail".equals(payload)) {
                    TenantContextHolder.setTenantId("dirty-tenant");
                    try {
                        throw new IllegalStateException("fail");
                    } finally {
                        firstLatch.countDown();
                    }
                }
                secondTenant.set(TenantContextHolder.getTenantId());
                secondLatch.countDown();
            }
        }

        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean("iso", IsoService.class, IsoService::new);
        context.refresh();

        bootstrap.setApplicationContext(context);
        bootstrap.afterSingletonsInstantiated();
        bootstrap.start();

        ArgumentCaptor<MessageListener> captor = ArgumentCaptor.forClass(MessageListener.class);
        verify(listenerContainer, atLeastOnce()).addMessageListener(captor.capture(), any(Collection.class));
        byte[] ch = "topic:context:iso".getBytes(StandardCharsets.UTF_8);

        captor.getValue().onMessage(new DefaultMessage(ch, "msg-1-fail".getBytes(StandardCharsets.UTF_8)), null);
        assertThat(firstLatch.await(3, TimeUnit.SECONDS)).isTrue();

        captor.getValue().onMessage(new DefaultMessage(ch, "msg-2-ok".getBytes(StandardCharsets.UTF_8)), null);
        assertThat(secondLatch.await(3, TimeUnit.SECONDS)).isTrue();

        assertThat(traceIds).hasSize(2);
        assertThat(traceIds.get(0)).isNotEqualTo(traceIds.get(1));
        assertThat(secondTenant.get()).isNull();
    }
}
