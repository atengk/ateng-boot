package io.github.atengk.boot.redis.pubsub;

import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 主题消息发布与动态监听门面 RedisMessagePublisher 单元测试
 *
 * @author Ateng
 * @since 2026-10-16
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RedisMessagePublisher 单元测试")
class RedisMessagePublisherTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private RedisMessageListenerContainer listenerContainer;

    private RedisMessagePublisher publisher;

    static class NoticeDto {
        public String id;
        public String title;
    }

    @BeforeEach
    void setUp() {
        publisher = new RedisMessagePublisher(redisTemplate, listenerContainer);
    }

    @Test
    @DisplayName("测试按频道名称与 Topic 发布广播消息及 publishAfterCommit")
    void testPublishAndAfterCommit() {
        when(redisTemplate.convertAndSend("sys:notice", "Hello Redis")).thenReturn(3L);
        assertThat(publisher.publish("sys:notice", "Hello Redis")).isEqualTo(3L);
        verify(redisTemplate).convertAndSend("sys:notice", "Hello Redis");

        ChannelTopic topic = new ChannelTopic("cache:refresh");
        when(redisTemplate.convertAndSend("cache:refresh", "user:1001")).thenReturn(1L);
        assertThat(publisher.publish(topic, "user:1001")).isEqualTo(1L);

        // 无活跃事务时 publishAfterCommit 平滑降级立即发布
        publisher.publishAfterCommit("sys:notice", "Hello Redis");
        verify(redisTemplate, times(2)).convertAndSend("sys:notice", "Hello Redis");
    }

    @Test
    @DisplayName("测试全局 key-prefix 自动对齐、publishRaw/subscribeRaw 豁免与 publishWithEnvelope")
    void testKeyPrefixAlignmentAndEnvelope() {
        RedisProperties props = new RedisProperties();
        props.setKeyPrefix("prod");
        props.getPubSub().setApplyKeyPrefix(true);
        RedisMessagePublisher prefixed = new RedisMessagePublisher(
                redisTemplate, listenerContainer, props,
                RedisSerializerFactory.sharedSafeObjectMapper(), RedisMetricsRecorder.NOOP, "node-A");

        when(redisTemplate.convertAndSend(eq("prod:sys:notice"), eq("hi"))).thenReturn(2L);
        assertThat(prefixed.publish("sys:notice", "hi")).isEqualTo(2L);

        when(redisTemplate.convertAndSend(eq("raw:channel"), eq("raw-msg"))).thenReturn(1L);
        assertThat(prefixed.publishRaw("raw:channel", "raw-msg")).isEqualTo(1L);

        org.mockito.Mockito.clearInvocations(redisTemplate);
        prefixed.publishWithEnvelope("sys:notice", "payload-1");
        ArgumentCaptor<Object> envCaptor = ArgumentCaptor.forClass(Object.class);
        verify(redisTemplate).convertAndSend(eq("prod:sys:notice"), envCaptor.capture());
        assertThat(envCaptor.getValue()).isInstanceOf(Map.class);
        Map<?, ?> env = (Map<?, ?>) envCaptor.getValue();
        assertThat(env.get(RedisMessagePublisher.ENVELOPE_MARKER_FIELD)).isEqualTo(Boolean.TRUE);
        assertThat(env.get(RedisMessagePublisher.ENVELOPE_ORIGIN_FIELD)).isEqualTo("node-A");
        assertThat(env.get(RedisMessagePublisher.ENVELOPE_PAYLOAD_FIELD)).isEqualTo("payload-1");
    }

    @Test
    @DisplayName("测试入参校验与 unsubscribe(channel, null) 严禁误杀全频道监听")
    void testValidationAndNullListenerGuard() {
        assertThatThrownBy(() -> publisher.publish("", "data")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> publisher.publish("channel", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> publisher.unsubscribe("sys:broadcast", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("listener must not be null");
        assertThatThrownBy(() -> publisher.unsubscribe(new PatternTopic("sys:*"), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("测试动态订阅、SubscriptionHandle 幂等退订与 Topic 退订")
    void testSubscribeManagedAndUnsubscribeTopic() {
        MessageListener listener = (message, pattern) -> {};
        SubscriptionHandle handle = publisher.subscribeManaged("sys:broadcast", listener);
        assertThat(handle.isActive()).isTrue();
        verify(listenerContainer).addMessageListener(eq(listener), eq(new ChannelTopic("sys:broadcast")));

        handle.close();
        handle.close(); // 幂等
        assertThat(handle.isActive()).isFalse();
        verify(listenerContainer, times(1)).removeMessageListener(eq(listener), eq(new ChannelTopic("sys:broadcast")));

        PatternTopic pt = new PatternTopic("sys:*");
        publisher.subscribe(pt, listener);
        publisher.unsubscribe(pt, listener);
        verify(listenerContainer).removeMessageListener(eq(listener), eq(pt));
    }

    @Test
    @DisplayName("测试 String 收发引号对称解码与强类型 POJO 动态订阅")
    void testStringUnquotingSymmetryAndTypedSubscription() {
        AtomicReference<String> receivedBody = new AtomicReference<>();
        ArgumentCaptor<MessageListener> captor = ArgumentCaptor.forClass(MessageListener.class);
        publisher.subscribe("cache:invalidate", receivedBody::set);
        verify(listenerContainer).addMessageListener(captor.capture(), any(ChannelTopic.class));

        // 1. 模拟 Jackson JSON 序列化的带引号字符串 "\"ORDER-10086\""
        Message quotedMsg = new DefaultMessage(
                "cache:invalidate".getBytes(StandardCharsets.UTF_8),
                "\"ORDER-10086\"".getBytes(StandardCharsets.UTF_8)
        );
        captor.getValue().onMessage(quotedMsg, null);
        assertThat(receivedBody.get()).isEqualTo("ORDER-10086");

        // 2. 兼容纯裸文本字符串 "RAW-PLAIN"
        Message rawMsg = new DefaultMessage(
                "cache:invalidate".getBytes(StandardCharsets.UTF_8),
                "RAW-PLAIN".getBytes(StandardCharsets.UTF_8)
        );
        captor.getValue().onMessage(rawMsg, null);
        assertThat(receivedBody.get()).isEqualTo("RAW-PLAIN");

        // 3. 强类型 POJO 订阅
        AtomicReference<NoticeDto> receivedDto = new AtomicReference<>();
        SubscriptionHandle typedHandle = publisher.subscribeManaged("notice:typed", NoticeDto.class, receivedDto::set);
        Message jsonMsg = new DefaultMessage(
                "notice:typed".getBytes(StandardCharsets.UTF_8),
                "{\"id\":\"N1\",\"title\":\"升级公告\"}".getBytes(StandardCharsets.UTF_8)
        );
        typedHandle.getListener().onMessage(jsonMsg, null);
        assertThat(receivedDto.get()).isNotNull();
        assertThat(receivedDto.get().id).isEqualTo("N1");
        assertThat(receivedDto.get().title).isEqualTo("升级公告");
    }

    @Test
    @DisplayName("测试无容器时动态订阅抛出状态异常")
    void testSubscribeWithoutContainer() {
        RedisMessagePublisher publisherWithoutContainer = new RedisMessagePublisher(redisTemplate, (RedisMessageListenerContainer) null);
        assertThat(publisherWithoutContainer.getListenerContainer()).isNull();

        assertThatThrownBy(() -> publisherWithoutContainer.subscribe("test", (msg) -> {}))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RedisMessageListenerContainer 未注入");
    }

    @Test
    @DisplayName("测试延迟 ObjectProvider 构造器在纯发布路径绝不提前初始化监听容器，仅订阅时按需解析")
    void testLazyContainerProviderNotResolvedOnPublish() {
        @SuppressWarnings("unchecked")
        ObjectProvider<RedisMessageListenerContainer> provider = org.mockito.Mockito.mock(ObjectProvider.class);
        RedisMessagePublisher lazyPublisher = new RedisMessagePublisher(
                redisTemplate, provider, new RedisProperties(),
                RedisSerializerFactory.sharedSafeObjectMapper(), RedisMetricsRecorder.NOOP, "lazy-node");

        when(redisTemplate.convertAndSend("sys:lazy", "ping")).thenReturn(1L);
        assertThat(lazyPublisher.publish("sys:lazy", "ping")).isEqualTo(1L);
        // 纯发布与未曾订阅时的退订均不得触发 @Lazy 容器实例化
        lazyPublisher.unsubscribe("sys:lazy", (msg, pat) -> {});
        org.mockito.Mockito.verifyNoInteractions(provider);

        // 首次动态订阅时按需延迟解析并缓存容器实例
        when(provider.getIfAvailable()).thenReturn(listenerContainer);
        SubscriptionHandle handle = lazyPublisher.subscribeManaged("sys:lazy", (msg, pat) -> {});
        verify(provider, times(1)).getIfAvailable();
        verify(listenerContainer).addMessageListener(any(MessageListener.class), eq(new ChannelTopic("sys:lazy")));
        handle.close();
        verify(listenerContainer).removeMessageListener(any(MessageListener.class), eq(new ChannelTopic("sys:lazy")));
    }
}
