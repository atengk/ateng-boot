package io.github.atengk.boot.notification;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.notification.channel.NotificationChannel;
import io.github.atengk.boot.notification.channel.NotificationChannelEvictBroadcaster;
import io.github.atengk.boot.notification.channel.NotificationChannelEvictListener;
import io.github.atengk.boot.notification.channel.NotificationChannelRegistry;
import io.github.atengk.boot.notification.channel.RedisNotificationChannelEvictBroadcaster;
import io.github.atengk.boot.notification.event.NotificationChannelEvictEvent;
import io.github.atengk.boot.notification.model.Platform;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 基于 Redis Pub/Sub 的跨节点渠道驱逐广播器与监听防回环单元测试
 *
 * @author Ateng
 * @since 2026-12-10
 */
@DisplayName("RedisNotificationChannelEvictBroadcaster 集群驱逐广播测试")
class RedisNotificationChannelEvictBroadcasterTest {

    @Test
    @DisplayName("验证发布单渠道与全量驱逐广播载荷携带唯一 nodeId 并正确过滤本节点自发回环")
    void testPublishAndLoopPrevention() throws Exception {
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        List<ApplicationEvent> published = new ArrayList<>();
        ApplicationEventPublisher publisher = event -> {
            if (event instanceof ApplicationEvent appEvent) {
                published.add(appEvent);
            }
        };

        RedisNotificationChannelEvictBroadcaster broadcaster = new RedisNotificationChannelEvictBroadcaster(
                redisTemplate, publisher, "test:notif:evict");

        broadcaster.publishEvict("tenant-bot-1");
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(redisTemplate).convertAndSend(eq("test:notif:evict"), jsonCaptor.capture());

        JsonNode sentNode = JsonUtil.getObjectMapper().readTree(jsonCaptor.getValue());
        assertEquals(broadcaster.getNodeId(), sentNode.get("nodeId").asText());
        assertEquals("tenant-bot-1", sentNode.get("channelName").asText());

        // 1. 收到同 nodeId 自发广播回环：必须静默丢弃
        broadcaster.onMessage(new DefaultMessage(
                "test:notif:evict".getBytes(StandardCharsets.UTF_8),
                jsonCaptor.getValue().getBytes(StandardCharsets.UTF_8)), null);
        assertTrue(published.isEmpty());

        // 2. 收到远端节点单渠道驱逐消息：发布 fromCluster=true, clearAll=false 事件
        String remoteSingle = "{\"nodeId\":\"remote-pod-2\",\"channelName\":\"tenant-bot-1\"}";
        broadcaster.onMessage(new DefaultMessage(
                "test:notif:evict".getBytes(StandardCharsets.UTF_8),
                remoteSingle.getBytes(StandardCharsets.UTF_8)), null);
        assertThat(published).hasSize(1);
        NotificationChannelEvictEvent singleEvict = (NotificationChannelEvictEvent) published.get(0);
        assertTrue(singleEvict.isFromCluster());
        assertFalse(singleEvict.isClearAll());
        assertEquals("tenant-bot-1", singleEvict.getChannelName());

        // 3. 收到远端节点全量驱逐消息：发布 fromCluster=true, clearAll=true 事件
        String remoteAll = "{\"nodeId\":\"remote-pod-2\",\"channelName\":null}";
        broadcaster.onMessage(new DefaultMessage(
                "test:notif:evict".getBytes(StandardCharsets.UTF_8),
                remoteAll.getBytes(StandardCharsets.UTF_8)), null);
        assertThat(published).hasSize(2);
        NotificationChannelEvictEvent allEvict = (NotificationChannelEvictEvent) published.get(1);
        assertTrue(allEvict.isFromCluster());
        assertTrue(allEvict.isClearAll());
        assertNull(allEvict.getChannelName());
    }

    @Test
    @DisplayName("验证 NotificationChannelEvictListener 区分本节点主动驱逐与集群远端驱逐且防二次广播风暴")
    void testListenerPropagationAndAntiStorm() {
        NotificationChannelRegistry registry = new NotificationChannelRegistry("default");
        registry.addProvider(name -> NotificationChannel.builder()
                .name(name)
                .platform(Platform.GENERIC)
                .webhook("https://api.example.com/" + name)
                .build());
        NotificationChannelEvictBroadcaster mockBroadcaster = mock(NotificationChannelEvictBroadcaster.class);
        NotificationChannelEvictListener listener = new NotificationChannelEvictListener(registry, mockBroadcaster);

        registry.setEventPublisher(event -> {
            if (event instanceof NotificationChannelEvictEvent evictEvent) {
                listener.onChannelEvict(evictEvent);
            }
        });

        // 1. 加载动态渠道后本节点主动 evictDynamic：本地清理并广播至集群
        registry.get("dyn-a");
        assertTrue(registry.has("dyn-a"));
        registry.evictDynamic("dyn-a");
        assertFalse(registry.has("dyn-a"));
        verify(mockBroadcaster, times(1)).publishEvict("dyn-a");

        // 2. 收到远端集群广播 (fromCluster=true)：仅本地清理动态缓存，绝不再触发广播
        registry.get("dyn-b");
        assertTrue(registry.has("dyn-b"));
        listener.onChannelEvict(new NotificationChannelEvictEvent(this, "dyn-b", true));
        assertFalse(registry.has("dyn-b"));
        verify(mockBroadcaster, never()).publishEvict("dyn-b");

        // 3. 静态注册/注销仅本地事件，绝不触发跨节点广播
        registry.register(NotificationChannel.builder()
                .name("static-ch")
                .platform(Platform.WECOM)
                .webhook("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=k1")
                .build());
        registry.unregister("static-ch");
        verify(mockBroadcaster, never()).publishEvict("static-ch");

        // 4. Redis 广播异常时宽容容错，不影响本地业务
        StringRedisTemplate brokenRedis = mock(StringRedisTemplate.class);
        doThrow(new RuntimeException("redis down")).when(brokenRedis).convertAndSend(anyString(), anyString());
        RedisNotificationChannelEvictBroadcaster resilient =
                new RedisNotificationChannelEvictBroadcaster(brokenRedis, null, null);
        assertDoesNotThrow(() -> resilient.publishEvict("dyn-c"));
    }
}
