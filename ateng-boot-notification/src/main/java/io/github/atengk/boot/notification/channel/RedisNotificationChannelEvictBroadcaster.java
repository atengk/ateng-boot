package io.github.atengk.boot.notification.channel;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.notification.event.NotificationChannelEvictEvent;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;

/**
 * 基于 Redis Pub/Sub 的跨节点通知渠道动态缓存热驱逐集群广播器
 * <p>
 * 发布消息附带实例唯一 {@code nodeId} 防回环过滤；收到远端节点驱逐指令时发布带 {@code fromCluster=true}
 * 标记的本地 {@link NotificationChannelEvictEvent}，同步淘汰动态缓存与定制 {@code RestClient} 并杜绝二次广播风暴。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-10
 */
@Slf4j
public class RedisNotificationChannelEvictBroadcaster implements NotificationChannelEvictBroadcaster, MessageListener {

    public static final String DEFAULT_TOPIC = "ateng:notification:channel:evict";

    @Getter
    private final String nodeId = IdUtil.fastSimpleUUID();
    private final StringRedisTemplate redisTemplate;
    private final ApplicationEventPublisher eventPublisher;
    @Getter
    private final String topic;

    public RedisNotificationChannelEvictBroadcaster(StringRedisTemplate redisTemplate,
                                                    ApplicationEventPublisher eventPublisher,
                                                    String topic) {
        this.redisTemplate = redisTemplate;
        this.eventPublisher = eventPublisher;
        this.topic = StringUtils.hasText(topic) ? topic.trim() : DEFAULT_TOPIC;
    }

    @Override
    public void publishEvict(String channelName) {
        if (redisTemplate == null) {
            return;
        }
        try {
            String normalized = StringUtils.hasText(channelName) ? channelName.trim() : null;
            EvictPayload payload = new EvictPayload(nodeId, normalized);
            redisTemplate.convertAndSend(topic, JsonUtil.toJsonString(payload));
        } catch (Exception ex) {
            log.warn("[RedisNotificationChannelEvictBroadcaster] 广播渠道驱逐消息失败 -> topic: {}, error: {}",
                    topic, ex.getMessage());
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        if (message == null || message.getBody() == null || eventPublisher == null) {
            return;
        }
        try {
            String rawJson = new String(message.getBody(), StandardCharsets.UTF_8);
            EvictPayload payload = JsonUtil.parseObject(rawJson, EvictPayload.class);
            if (payload == null) {
                return;
            }
            if (payload.nodeId() != null && nodeId.equals(payload.nodeId())) {
                // 忽略本节点自发广播回环，防重复自删
                return;
            }
            if (StringUtils.hasText(payload.channelName())) {
                eventPublisher.publishEvent(new NotificationChannelEvictEvent(
                        this, payload.channelName().trim(), true));
            } else {
                eventPublisher.publishEvent(new NotificationChannelEvictEvent(this, true));
            }
        } catch (Exception ex) {
            log.warn("[RedisNotificationChannelEvictBroadcaster] 处理远端渠道驱逐广播消息异常: {}", ex.getMessage());
        }
    }

    private record EvictPayload(String nodeId, String channelName) {
    }
}
