package io.github.atengk.boot.redis.pubsub;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.TransactionUtil;
import io.github.atengk.boot.redis.metrics.RedisMetricsRecorder;
import io.github.atengk.boot.redis.properties.RedisProperties;
import io.github.atengk.boot.redis.serializer.RedisSerializerFactory;
import io.github.atengk.boot.redis.util.RedisConsumptionContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.Topic;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * 企业级 Redis Pub/Sub 主题消息发布与动态监听门面客户端
 * <p>
 * 基于 Spring Data Redis 原生生态封装，支持可配置的全局 {@code key-prefix} 隔离（与两级缓存对齐，
 * 并提供 {@code publishRaw}/{@code subscribeRaw} 逃生舱）、{@code String} 收发引号对称解包、
 * 事务提交后发布（{@link #publishAfterCommit}）、节点自回环防重信封（{@link #publishWithEnvelope}）、
 * 可关闭的动态订阅句柄（{@link SubscriptionHandle}）以及防 {@code null} 误删全频道监听的安全退订。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
@Slf4j
public class RedisMessagePublisher {

    /**
     * 自回环识别信封哨兵字段名
     */
    public static final String ENVELOPE_MARKER_FIELD = "__atengPubSubEnv";

    /**
     * 自回环识别信封来源实例字段名
     */
    public static final String ENVELOPE_ORIGIN_FIELD = "originInstanceId";

    /**
     * 自回环识别信封业务载荷字段名
     */
    public static final String ENVELOPE_PAYLOAD_FIELD = "payload";

    private final RedisTemplate<String, Object> redisTemplate;
    private final ObjectProvider<RedisMessageListenerContainer> containerProvider;
    private volatile RedisMessageListenerContainer listenerContainer;
    private final RedisProperties redisProperties;
    private final ObjectMapper objectMapper;
    private final RedisMetricsRecorder metricsRecorder;
    private final String instanceId;

    public RedisMessagePublisher(RedisTemplate<String, Object> redisTemplate,
                                 RedisMessageListenerContainer listenerContainer) {
        this(redisTemplate, listenerContainer, null, RedisSerializerFactory.sharedSafeObjectMapper(),
                RedisMetricsRecorder.NOOP, IdUtil.fastSimpleUUID());
    }

    public RedisMessagePublisher(RedisTemplate<String, Object> redisTemplate,
                                 RedisMessageListenerContainer listenerContainer,
                                 RedisProperties redisProperties,
                                 ObjectMapper objectMapper,
                                 RedisMetricsRecorder metricsRecorder) {
        this(redisTemplate, listenerContainer, redisProperties, objectMapper, metricsRecorder, IdUtil.fastSimpleUUID());
    }

    public RedisMessagePublisher(RedisTemplate<String, Object> redisTemplate,
                                 RedisMessageListenerContainer listenerContainer,
                                 RedisProperties redisProperties,
                                 ObjectMapper objectMapper,
                                 RedisMetricsRecorder metricsRecorder,
                                 String instanceId) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.containerProvider = null;
        this.listenerContainer = listenerContainer;
        this.redisProperties = redisProperties;
        this.objectMapper = objectMapper != null ? objectMapper : RedisSerializerFactory.sharedSafeObjectMapper();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
        this.instanceId = StringUtils.hasText(instanceId) ? instanceId.trim() : IdUtil.fastSimpleUUID();
    }

    /**
     * 延迟解析 {@link RedisMessageListenerContainer} 的构造器，确保仅使用发布能力时不提前触发 {@code @Lazy} 容器初始化
     */
    public RedisMessagePublisher(RedisTemplate<String, Object> redisTemplate,
                                 ObjectProvider<RedisMessageListenerContainer> containerProvider,
                                 RedisProperties redisProperties,
                                 ObjectMapper objectMapper,
                                 RedisMetricsRecorder metricsRecorder,
                                 String instanceId) {
        this.redisTemplate = Objects.requireNonNull(redisTemplate, "redisTemplate must not be null");
        this.containerProvider = containerProvider;
        this.listenerContainer = null;
        this.redisProperties = redisProperties;
        this.objectMapper = objectMapper != null ? objectMapper : RedisSerializerFactory.sharedSafeObjectMapper();
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : RedisMetricsRecorder.NOOP;
        this.instanceId = StringUtils.hasText(instanceId) ? instanceId.trim() : IdUtil.fastSimpleUUID();
    }

    // ==================== 1. 消息发布 ====================

    /**
     * 向指定频道广播发布消息（自动遵循 {@code pub-sub.apply-key-prefix} 规则）
     *
     * @param channel 频道主题名称
     * @param message 消息体对象（自动执行序列化）
     * @return 收到该消息的客户端数量
     */
    public Long publish(String channel, Object message) {
        Assert.hasText(channel, "channel must not be blank");
        Assert.notNull(message, "message must not be null");
        if (isDefaultIgnoreSelfEnabled()) {
            return publishWithEnvelope(channel, message);
        }
        String effectiveChannel = resolveChannel(channel, false);
        return doPublish(effectiveChannel, message);
    }

    /**
     * 向指定 Topic 广播发布消息
     *
     * @param topic   频道主题
     * @param message 消息体对象
     * @return 收到该消息的客户端数量
     */
    public Long publish(Topic topic, Object message) {
        Assert.notNull(topic, "topic must not be null");
        Assert.notNull(message, "message must not be null");
        return publish(topic.getTopic(), message);
    }

    /**
     * 向原始裸频道直接发布消息（跳过全局 {@code key-prefix} 与回环信封封装，适用于跨异构系统互通）
     *
     * @param rawChannel 原始频道名
     * @param message    消息体对象
     * @return 收到该消息的客户端数量
     */
    public Long publishRaw(String rawChannel, Object message) {
        Assert.hasText(rawChannel, "rawChannel must not be blank");
        Assert.notNull(message, "message must not be null");
        return doPublish(rawChannel, message);
    }

    /**
     * 携带本实例唯一标识信封向指定频道发布消息（配合 {@code @ChannelTopicListener(ignoreSelf = true)} 实现跨节点忽略自身回环）
     *
     * @param channel 频道名称
     * @param message 业务载荷
     * @return 收到该消息的客户端数量
     */
    public Long publishWithEnvelope(String channel, Object message) {
        Assert.hasText(channel, "channel must not be blank");
        Assert.notNull(message, "message must not be null");
        String effectiveChannel = resolveChannel(channel, false);
        Map<String, Object> envelope = new LinkedHashMap<>(4);
        envelope.put(ENVELOPE_MARKER_FIELD, Boolean.TRUE);
        envelope.put(ENVELOPE_ORIGIN_FIELD, instanceId);
        envelope.put(ENVELOPE_PAYLOAD_FIELD, message);
        return doPublish(effectiveChannel, envelope);
    }

    /**
     * 在数据库物理事务成功提交后向指定频道广播发布消息（无活跃事务时平滑降级为立即发布）
     *
     * @param channel 频道名称
     * @param message 消息体对象
     */
    public void publishAfterCommit(String channel, Object message) {
        Assert.hasText(channel, "channel must not be blank");
        Assert.notNull(message, "message must not be null");
        TransactionUtil.executeAfterCommit(() -> publish(channel, message));
    }

    /**
     * 在数据库物理事务成功提交后向指定 Topic 广播发布消息（无活跃事务时平滑降级为立即发布）
     *
     * @param topic   广播主题
     * @param message 消息体对象
     */
    public void publishAfterCommit(Topic topic, Object message) {
        Assert.notNull(topic, "topic must not be null");
        Assert.notNull(message, "message must not be null");
        TransactionUtil.executeAfterCommit(() -> publish(topic, message));
    }

    private Long doPublish(String effectiveChannel, Object payload) {
        try {
            log.debug("向 Redis 频道 [{}] 发布广播消息", effectiveChannel);
            Long receivers = redisTemplate.convertAndSend(effectiveChannel, payload);
            metricsRecorder.recordPubSub("publish");
            return receivers;
        } catch (Exception ex) {
            metricsRecorder.recordPubSub("error");
            throw new BusinessException(CommonResultCode.INTERNAL_SERVER_ERROR,
                    "发布 Redis Pub/Sub 广播消息失败: channel=" + effectiveChannel, ex);
        }
    }

    // ==================== 2. 动态订阅与句柄管理 ====================

    /**
     * 动态注册频道监听器（遵循全局 {@code pub-sub.apply-key-prefix} 规则）
     */
    public void subscribe(String channel, MessageListener listener) {
        subscribeManaged(channel, listener);
    }

    /**
     * 动态注册 Topic 主题监听器
     */
    public void subscribe(Topic topic, MessageListener listener) {
        subscribeManaged(topic, listener);
    }

    /**
     * 动态注册频道监听器（便捷函数式 Consumer 回调，自动对 JSON 字符串对称去引号并隔离上下文）
     */
    public void subscribe(String channel, Consumer<String> messageConsumer) {
        subscribeManaged(channel, messageConsumer);
    }

    /**
     * 动态注册频道监听器（便捷函数式 BiConsumer 回调，接收频道与去引号后的文本消息）
     */
    public void subscribeChannel(String channel, BiConsumer<String, String> consumer) {
        subscribeChannelManaged(channel, consumer);
    }

    /**
     * 动态注册频道监听器并返回可关闭的 {@link SubscriptionHandle} 退订句柄
     */
    public SubscriptionHandle subscribeManaged(String channel, MessageListener listener) {
        Assert.hasText(channel, "channel must not be blank");
        Assert.notNull(listener, "listener must not be null");
        return registerManaged(new ChannelTopic(resolveChannel(channel, false)), listener);
    }

    /**
     * 动态注册原始裸频道监听器（跳过全局 {@code key-prefix}），返回可关闭句柄
     */
    public SubscriptionHandle subscribeRaw(String rawChannel, MessageListener listener) {
        Assert.hasText(rawChannel, "rawChannel must not be blank");
        Assert.notNull(listener, "listener must not be null");
        return registerManaged(new ChannelTopic(rawChannel), listener);
    }

    /**
     * 动态注册 Topic 主题监听器并返回可关闭句柄
     */
    public SubscriptionHandle subscribeManaged(Topic topic, MessageListener listener) {
        Assert.notNull(topic, "topic must not be null");
        Assert.notNull(listener, "listener must not be null");
        return registerManaged(resolveTopic(topic, false), listener);
    }

    /**
     * 动态注册文本消息 Consumer 回调并返回可关闭句柄（自动对 JSON 字符串去引号、隔离异常与上下文）
     */
    public SubscriptionHandle subscribeManaged(String channel, Consumer<String> messageConsumer) {
        Assert.hasText(channel, "channel must not be blank");
        Assert.notNull(messageConsumer, "messageConsumer must not be null");
        MessageListener listener = (message, pattern) -> {
            RedisConsumptionContext.clearAll();
            try {
                String body = decodeStringPayload(message != null ? message.getBody() : null);
                messageConsumer.accept(body);
                metricsRecorder.recordPubSub("receive");
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError) {
                    throw (Error) ex;
                }
                metricsRecorder.recordPubSub("error");
                log.error("Redis Pub/Sub 动态 Consumer 回调异常: channel={}, error={}", channel, ex.getMessage(), ex);
            } finally {
                RedisConsumptionContext.clearAll();
            }
        };
        return subscribeManaged(channel, listener);
    }

    /**
     * 动态注册强类型 POJO 消费回调并返回可关闭句柄
     *
     * @param channel     频道名称
     * @param payloadType 目标载荷类型
     * @param consumer    强类型消费回调
     * @param <T>         载荷泛型
     * @return 可关闭订阅句柄
     */
    public <T> SubscriptionHandle subscribeManaged(String channel, Class<T> payloadType, Consumer<T> consumer) {
        Assert.hasText(channel, "channel must not be blank");
        Assert.notNull(payloadType, "payloadType must not be null");
        Assert.notNull(consumer, "consumer must not be null");
        MessageListener listener = (message, pattern) -> {
            RedisConsumptionContext.clearAll();
            try {
                T payload = decodeTypedPayload(message != null ? message.getBody() : null, payloadType);
                consumer.accept(payload);
                metricsRecorder.recordPubSub("receive");
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError) {
                    throw (Error) ex;
                }
                metricsRecorder.recordPubSub("error");
                log.error("Redis Pub/Sub 动态强类型回调异常: channel={}, targetType={}, error={}",
                        channel, payloadType.getName(), ex.getMessage(), ex);
            } finally {
                RedisConsumptionContext.clearAll();
            }
        };
        return subscribeManaged(channel, listener);
    }

    /**
     * 动态注册双参 (channel, message) 回调并返回可关闭句柄
     */
    public SubscriptionHandle subscribeChannelManaged(String channel, BiConsumer<String, String> consumer) {
        Assert.hasText(channel, "channel must not be blank");
        Assert.notNull(consumer, "consumer must not be null");
        MessageListener listener = (message, pattern) -> {
            RedisConsumptionContext.clearAll();
            try {
                String ch = (message != null && message.getChannel() != null)
                        ? new String(message.getChannel(), StandardCharsets.UTF_8) : channel;
                String body = decodeStringPayload(message != null ? message.getBody() : null);
                consumer.accept(ch, body);
                metricsRecorder.recordPubSub("receive");
            } catch (Throwable ex) {
                if (ex instanceof VirtualMachineError) {
                    throw (Error) ex;
                }
                metricsRecorder.recordPubSub("error");
                log.error("Redis Pub/Sub 动态 BiConsumer 回调异常: channel={}, error={}", channel, ex.getMessage(), ex);
            } finally {
                RedisConsumptionContext.clearAll();
            }
        };
        return subscribeManaged(channel, listener);
    }

    /**
     * 动态注销指定频道的监听器（强制禁止 {@code listener == null}，防止误删同频道全部监听器）
     */
    public void unsubscribe(String channel, MessageListener listener) {
        Assert.hasText(channel, "channel must not be blank");
        Assert.notNull(listener, "listener must not be null");
        unsubscribe(new ChannelTopic(resolveChannel(channel, false)), listener);
    }

    /**
     * 动态注销指定 Topic（精确频道或通配模式）的监听器（强制校验 {@code listener != null}）
     */
    public void unsubscribe(Topic topic, MessageListener listener) {
        Assert.notNull(topic, "topic must not be null");
        Assert.notNull(listener, "listener must not be null");
        RedisMessageListenerContainer container = resolveContainerIfInitialized();
        if (container != null) {
            Topic effectiveTopic = resolveTopic(topic, false);
            container.removeMessageListener(listener, effectiveTopic);
            log.info("已取消订阅 Redis 广播主题 [{}]", effectiveTopic.getTopic());
        }
    }

    /**
     * 获取底层 {@link RedisMessageListenerContainer} 容器实例（按需延迟解析）
     */
    public RedisMessageListenerContainer getListenerContainer() {
        return obtainListenerContainer();
    }

    /**
     * 获取当前实例的广播标识（供自回环检测与日志诊断使用）
     */
    public String getInstanceId() {
        return instanceId;
    }

    /**
     * 解析实际频道名（受 {@code pub-sub.apply-key-prefix} 控制）
     */
    public String resolveChannel(String channel, boolean raw) {
        Assert.hasText(channel, "channel must not be blank");
        if (raw || !isApplyKeyPrefixEnabled()) {
            return channel;
        }
        return redisProperties.buildKey(channel);
    }

    private Topic resolveTopic(Topic topic, boolean raw) {
        if (raw || !isApplyKeyPrefixEnabled()) {
            return topic;
        }
        String resolved = redisProperties.buildKey(topic.getTopic());
        if (resolved.equals(topic.getTopic())) {
            return topic;
        }
        if (topic instanceof PatternTopic) {
            return new PatternTopic(resolved);
        }
        return new ChannelTopic(resolved);
    }

    private SubscriptionHandle registerManaged(Topic effectiveTopic, MessageListener listener) {
        RedisMessageListenerContainer container = requireContainer();
        container.addMessageListener(listener, effectiveTopic);
        log.info("已动态订阅 Redis 广播主题 [{}]", effectiveTopic.getTopic());
        return new SubscriptionHandle(effectiveTopic, listener, () -> {
            container.removeMessageListener(listener, effectiveTopic);
            log.info("已通过 SubscriptionHandle 取消订阅 Redis 广播主题 [{}]", effectiveTopic.getTopic());
        });
    }

    /**
     * 将 Redis Pub/Sub 原始字节安全解包为对称 String（自动去除 Jackson 写入的首尾引号与可选信封）
     */
    public String decodeStringPayload(byte[] body) {
        if (body == null || body.length == 0) {
            return "";
        }
        String raw = new String(body, StandardCharsets.UTF_8);
        String trimmed = raw.trim();
        // 1. 兼容信封包装
        if (trimmed.startsWith("{") && trimmed.contains(ENVELOPE_MARKER_FIELD)) {
            try {
                Map<?, ?> map = objectMapper.readValue(trimmed, Map.class);
                if (Boolean.TRUE.equals(map.get(ENVELOPE_MARKER_FIELD))) {
                    Object inner = map.get(ENVELOPE_PAYLOAD_FIELD);
                    if (inner == null) {
                        return "";
                    }
                    return (inner instanceof String s) ? s : objectMapper.writeValueAsString(inner);
                }
            } catch (Exception ignored) {
                // 非信封 JSON，原样返回
            }
        }
        // 2. 修复 RedisTemplate JSON 序列化 String 时包裹首尾双引号的不对称问题
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            try {
                return objectMapper.readValue(trimmed, String.class);
            } catch (Exception ignored) {
                return raw;
            }
        }
        return raw;
    }

    @SuppressWarnings("unchecked")
    private <T> T decodeTypedPayload(byte[] body, Class<T> payloadType) throws Exception {
        if (body == null || body.length == 0) {
            return String.class.equals(payloadType) ? (T) "" : null;
        }
        if (String.class.equals(payloadType)) {
            return (T) decodeStringPayload(body);
        }
        if (byte[].class.equals(payloadType)) {
            return (T) body;
        }
        String raw = new String(body, StandardCharsets.UTF_8).trim();
        if (raw.startsWith("{") && raw.contains(ENVELOPE_MARKER_FIELD)) {
            Map<?, ?> map = objectMapper.readValue(raw, Map.class);
            if (Boolean.TRUE.equals(map.get(ENVELOPE_MARKER_FIELD))) {
                Object inner = map.get(ENVELOPE_PAYLOAD_FIELD);
                return inner == null ? null : objectMapper.convertValue(inner, payloadType);
            }
        }
        return objectMapper.readValue(body, payloadType);
    }

    private boolean isApplyKeyPrefixEnabled() {
        return redisProperties != null
                && redisProperties.getPubSub() != null
                && redisProperties.getPubSub().isApplyKeyPrefix()
                && StringUtils.hasText(redisProperties.getKeyPrefix());
    }

    private boolean isDefaultIgnoreSelfEnabled() {
        return redisProperties != null
                && redisProperties.getPubSub() != null
                && redisProperties.getPubSub().isIgnoreSelf();
    }

    private RedisMessageListenerContainer resolveContainerIfInitialized() {
        return this.listenerContainer;
    }

    private RedisMessageListenerContainer obtainListenerContainer() {
        RedisMessageListenerContainer current = this.listenerContainer;
        if (current != null) {
            return current;
        }
        if (this.containerProvider != null) {
            try {
                current = this.containerProvider.getIfAvailable();
                if (current != null) {
                    this.listenerContainer = current;
                }
            } catch (Exception ex) {
                log.warn("延迟解析 RedisMessageListenerContainer 失败: {}", ex.getMessage());
            }
        }
        return current;
    }

    private RedisMessageListenerContainer requireContainer() {
        RedisMessageListenerContainer container = obtainListenerContainer();
        if (container == null) {
            throw new IllegalStateException("RedisMessageListenerContainer 未注入，无法动态添加订阅监听器");
        }
        return container;
    }
}
