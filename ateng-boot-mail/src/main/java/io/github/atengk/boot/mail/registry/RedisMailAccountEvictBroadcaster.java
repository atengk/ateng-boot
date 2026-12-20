package io.github.atengk.boot.mail.registry;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.mail.event.MailAccountEvictEvent;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;

/**
 * 基于 Redis Pub/Sub 的跨节点动态发信账号热驱逐集群广播器
 * <p>
 * 发布消息附带实例唯一 {@code nodeId} 防回环过滤；收到远端节点驱逐指令时发布带 {@code fromCluster=true}
 * 标记的本地 {@link MailAccountEvictEvent}，实现集群秒级刷新且杜绝广播风暴。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Slf4j
public class RedisMailAccountEvictBroadcaster implements MailAccountEvictBroadcaster, MessageListener {

    private static final String DEFAULT_TOPIC = "ateng:mail:account:evict";

    @Getter
    private final String nodeId = IdUtil.fastSimpleUUID();
    private final StringRedisTemplate redisTemplate;
    private final ApplicationEventPublisher eventPublisher;
    @Getter
    private final String topic;

    public RedisMailAccountEvictBroadcaster(StringRedisTemplate redisTemplate,
                                            ApplicationEventPublisher eventPublisher,
                                            String topic) {
        this.redisTemplate = redisTemplate;
        this.eventPublisher = eventPublisher;
        this.topic = StringUtils.hasText(topic) ? topic.trim() : DEFAULT_TOPIC;
    }

    /**
     * 向集群其他节点广播动态账号缓存驱逐消息
     *
     * @param accountName 待驱逐的账号名称，null 表示全量清空
     */
    @Override
    public void publishEvict(String accountName) {
        if (redisTemplate == null) {
            return;
        }
        try {
            String normalized = StringUtils.hasText(accountName) ? accountName.trim() : null;
            EvictPayload payload = new EvictPayload(nodeId, normalized);
            redisTemplate.convertAndSend(topic, JsonUtil.toJsonString(payload));
        } catch (Exception ex) {
            log.warn("[RedisMailAccountEvictBroadcaster] 广播账号驱逐消息失败 -> topic: {}, error: {}", topic, ex.getMessage());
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
            eventPublisher.publishEvent(new MailAccountEvictEvent(this, payload.accountName(), true));
        } catch (Exception ex) {
            log.warn("[RedisMailAccountEvictBroadcaster] 处理远端账号驱逐广播消息异常: {}", ex.getMessage());
        }
    }

    private record EvictPayload(String nodeId, String accountName) {
    }
}
