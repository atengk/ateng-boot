package io.github.atengk.boot.i18n.broadcaster;

import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.i18n.core.DynamicMessageSource;
import io.github.atengk.boot.i18n.event.I18nMessageRefreshEvent;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 基于 Redis Pub/Sub 的动态国际化跨节点失效集群广播器
 * <p>
 * 广播消息携带本实例唯一 {@code instanceId} 以过滤自身回环；收到远端节点广播时仅清理本节点 L1 缓存
 * 并发布标记 {@code fromCluster=true} 的 {@link I18nMessageRefreshEvent}（联动刷新枚举字典等本地订阅者，杜绝二次广播风暴）。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Slf4j
public class RedisI18nInvalidationBroadcaster implements I18nInvalidationBroadcaster, MessageListener {

    public static final String DEFAULT_TOPIC = "ateng:i18n:cache:invalidate";

    @Getter
    private final String instanceId = IdUtil.fastSimpleUUID();

    private final StringRedisTemplate redisTemplate;
    private final DynamicMessageSource dynamicMessageSource;
    private final ApplicationEventPublisher eventPublisher;

    @Getter
    private final String topic;

    public RedisI18nInvalidationBroadcaster(StringRedisTemplate redisTemplate,
                                            DynamicMessageSource dynamicMessageSource,
                                            ApplicationEventPublisher eventPublisher,
                                            String topic) {
        this.redisTemplate = redisTemplate;
        this.dynamicMessageSource = dynamicMessageSource;
        this.eventPublisher = eventPublisher;
        this.topic = StringUtils.hasText(topic) ? topic.trim() : DEFAULT_TOPIC;
    }

    @Override
    public void broadcast(String scope, Locale locale) {
        String normalizedScope = StringUtils.hasText(scope) ? scope.trim() : null;
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new I18nMessageRefreshEvent(this, normalizedScope, locale, false));
        }
        if (redisTemplate == null) {
            return;
        }
        try {
            String localeTag = locale != null ? DynamicMessageSource.toLocaleTag(locale) : null;
            InvalidationPayload payload = new InvalidationPayload(instanceId, normalizedScope, localeTag);
            redisTemplate.convertAndSend(topic, JsonUtil.toJsonString(payload));
        } catch (Exception ex) {
            log.warn("[RedisI18nInvalidationBroadcaster] 广播失效消息失败 -> topic={}, error={}", topic, ex.getMessage());
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        if (message == null || message.getBody() == null) {
            return;
        }
        try {
            String rawJson = new String(message.getBody(), StandardCharsets.UTF_8);
            InvalidationPayload payload = JsonUtil.parseObject(rawJson, InvalidationPayload.class);
            if (payload == null) {
                return;
            }
            if (payload.instanceId() != null && instanceId.equals(payload.instanceId())) {
                // 过滤本节点自发广播回环，避免重复清理或触发二次事件
                return;
            }
            Locale targetLocale = parseLocaleTag(payload.localeTag());
            if (dynamicMessageSource != null) {
                dynamicMessageSource.invalidateLocal(payload.scope(), targetLocale);
            }
            if (eventPublisher != null) {
                eventPublisher.publishEvent(new I18nMessageRefreshEvent(this, payload.scope(), targetLocale, true));
            }
        } catch (Exception ex) {
            log.warn("[RedisI18nInvalidationBroadcaster] 处理远端失效广播消息异常: {}", ex.getMessage());
        }
    }

    private Locale parseLocaleTag(String localeTag) {
        if (!StringUtils.hasText(localeTag)) {
            return null;
        }
        if ("root".equalsIgnoreCase(localeTag.trim())) {
            return Locale.ROOT;
        }
        return Locale.forLanguageTag(localeTag.trim());
    }

    private record InvalidationPayload(String instanceId, String scope, String localeTag) {
    }
}
