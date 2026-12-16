package io.github.atengk.boot.ai.prompt;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;

/**
 * 基于 Redis Pub/Sub 的跨节点提示词缓存失效与热刷新广播器
 * <p>
 * 附带实例唯一 {@code nodeId} 防回环过滤，收到远端节点广播后调用 {@link PromptRegistry#applyClusterInvalidation}
 * 刷新本地缓存并触发带 {@code fromCluster=true} 标识的 {@link PromptRefreshedEvent}。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class RedisPromptInvalidationBroadcaster implements PromptInvalidationBroadcaster, MessageListener {

    private static final Logger log = LoggerFactory.getLogger(RedisPromptInvalidationBroadcaster.class);

    public static final String DEFAULT_TOPIC = "ateng:ai:prompt:invalidate";

    private final String nodeId = IdUtil.fastSimpleUUID();
    private final StringRedisTemplate redisTemplate;
    private final PromptRegistry promptRegistry;
    private final String topic;

    public RedisPromptInvalidationBroadcaster(
            StringRedisTemplate redisTemplate,
            PromptRegistry promptRegistry,
            String topic) {
        this.redisTemplate = redisTemplate;
        this.promptRegistry = promptRegistry;
        this.topic = StringUtils.hasText(topic) ? topic.trim() : DEFAULT_TOPIC;
    }

    public String getNodeId() {
        return nodeId;
    }

    public String getTopic() {
        return topic;
    }

    @Override
    public void publishInvalidation(String scope, String code, boolean allScopes) {
        if (redisTemplate == null) {
            return;
        }
        try {
            String normalizedScope = StringUtils.hasText(scope) ? scope.trim() : null;
            String normalizedCode = StringUtils.hasText(code) ? code.trim() : null;
            InvalidationPayload payload = new InvalidationPayload(nodeId, normalizedScope, normalizedCode, allScopes);
            redisTemplate.convertAndSend(topic, JsonUtil.toJsonString(payload));
        } catch (Exception ex) {
            log.warn("[RedisPromptInvalidationBroadcaster] 广播提示词失效消息失败 [topic={}]: {}", topic, ex.getMessage());
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        if (message == null || message.getBody() == null || promptRegistry == null) {
            return;
        }
        try {
            String rawJson = new String(message.getBody(), StandardCharsets.UTF_8);
            InvalidationPayload payload = JsonUtil.parseObject(rawJson, InvalidationPayload.class);
            if (payload == null) {
                return;
            }
            if (payload.nodeId() != null && nodeId.equals(payload.nodeId())) {
                return;
            }
            promptRegistry.applyClusterInvalidation(payload.scope(), payload.code(), payload.allScopes());
        } catch (Exception ex) {
            log.warn("[RedisPromptInvalidationBroadcaster] 处理远端提示词失效广播消息异常: {}", ex.getMessage());
        }
    }

    private record InvalidationPayload(String nodeId, String scope, String code, boolean allScopes) {
    }
}
