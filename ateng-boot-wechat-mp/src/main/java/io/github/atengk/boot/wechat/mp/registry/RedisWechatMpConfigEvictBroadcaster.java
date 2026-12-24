package io.github.atengk.boot.wechat.mp.registry;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.wechat.mp.event.WechatMpConfigEvictedEvent;
import io.github.atengk.boot.wechat.mp.support.WechatMpSanitizer;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;

/**
 * 基于 Redis Pub/Sub 的微信小程序配置热驱逐跨节点集群广播器
 * 广播载荷携带实例唯一 {@code nodeId} 过滤自回环；收到远端指令时仅清理本节点动态缓存
 * 并发布标记 {@code fromCluster=true} 的 {@link WechatMpConfigEvictedEvent}，彻底杜绝二次广播风暴
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Slf4j
public class RedisWechatMpConfigEvictBroadcaster implements WechatMpConfigEvictBroadcaster, MessageListener {

    public static final String DEFAULT_TOPIC = "ateng:wechat:mp:config:evict";

    @Getter
    private final String nodeId = IdUtil.fastSimpleUUID();

    private final StringRedisTemplate redisTemplate;
    private final WechatMpConfigRegistry configRegistry;
    private final ApplicationEventPublisher eventPublisher;

    @Getter
    private final String topic;

    public RedisWechatMpConfigEvictBroadcaster(StringRedisTemplate redisTemplate,
                                               WechatMpConfigRegistry configRegistry,
                                               ApplicationEventPublisher eventPublisher,
                                               String topic) {
        this.redisTemplate = redisTemplate;
        this.configRegistry = configRegistry;
        this.eventPublisher = eventPublisher;
        this.topic = StringUtils.hasText(topic) ? topic.trim() : DEFAULT_TOPIC;
    }

    @Override
    public void publishEvict(String appKey, String appId, boolean clearAll, boolean evictAccessToken) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new WechatMpConfigEvictedEvent(
                    this, appKey, appId, clearAll, evictAccessToken, false));
        }
        if (redisTemplate == null) {
            return;
        }
        try {
            EvictPayload payload = new EvictPayload(nodeId, appKey, appId, clearAll, evictAccessToken);
            redisTemplate.convertAndSend(topic, JsonUtil.toJsonString(payload));
        } catch (Exception ex) {
            log.warn("微信配置热驱逐 Redis 广播发送失败: topic={}, error={}",
                    topic, WechatMpSanitizer.sanitizeMessage(ex.getMessage()));
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        if (message == null || message.getBody() == null) {
            return;
        }
        try {
            String rawJson = new String(message.getBody(), StandardCharsets.UTF_8);
            EvictPayload payload = JsonUtil.parseObject(rawJson, EvictPayload.class);
            if (payload == null) {
                return;
            }
            if (payload.nodeId() != null && nodeId.equals(payload.nodeId())) {
                // 忽略本节点自发广播回环
                return;
            }
            if (configRegistry != null) {
                configRegistry.evictLocalFromCluster(payload.appKey(), payload.appId(), payload.clearAll());
            }
            if (eventPublisher != null) {
                eventPublisher.publishEvent(new WechatMpConfigEvictedEvent(
                        this,
                        payload.appKey(),
                        payload.appId(),
                        payload.clearAll(),
                        payload.evictAccessToken(),
                        true
                ));
            }
        } catch (Exception ex) {
            log.warn("处理远端微信配置热驱逐广播异常: {}", WechatMpSanitizer.sanitizeMessage(ex.getMessage()));
        }
    }

    private record EvictPayload(String nodeId,
                                String appKey,
                                String appId,
                                boolean clearAll,
                                boolean evictAccessToken) {
    }
}
