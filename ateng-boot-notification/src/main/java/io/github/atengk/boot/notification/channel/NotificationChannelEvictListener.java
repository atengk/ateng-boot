package io.github.atengk.boot.notification.channel;

import io.github.atengk.boot.notification.event.NotificationChannelEvictEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * 通知渠道动态缓存驱逐领域事件监听器
 * <p>
 * 响应 {@link NotificationChannelEvictEvent}，同步清理本地 {@link NotificationChannelRegistry} 动态缓存；
 * 若启用集群广播桥接、事件源自本节点且属于动态缓存驱逐（{@code broadcastCluster=true}），则同步广播至 Redis Pub/Sub 频道。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-10
 */
@Slf4j
public class NotificationChannelEvictListener {

    private final NotificationChannelRegistry channelRegistry;
    private final NotificationChannelEvictBroadcaster clusterBroadcaster;

    public NotificationChannelEvictListener(NotificationChannelRegistry channelRegistry) {
        this(channelRegistry, null);
    }

    public NotificationChannelEvictListener(NotificationChannelRegistry channelRegistry,
                                            NotificationChannelEvictBroadcaster clusterBroadcaster) {
        this.channelRegistry = Objects.requireNonNull(channelRegistry, "channelRegistry must not be null");
        this.clusterBroadcaster = clusterBroadcaster;
    }

    /**
     * 监听并执行通知渠道动态缓存驱逐与集群同步广播
     *
     * @param event 渠道驱逐领域事件
     */
    @EventListener
    public void onChannelEvict(NotificationChannelEvictEvent event) {
        if (event == null) {
            return;
        }
        if (event.isFromCluster()) {
            if (event.isClearAll()) {
                log.info("[NotificationChannelEvictListener] 收到集群全量动态渠道驱逐事件，同步清空本地动态缓存");
                channelRegistry.evictAllLocalDynamic();
            } else {
                String channelName = event.getChannelName();
                log.info("[NotificationChannelEvictListener] 收到集群动态渠道 [{}] 驱逐事件，同步淘汰本地动态缓存", channelName);
                channelRegistry.evictLocalDynamic(channelName);
            }
            return;
        }

        if (event.isBroadcastCluster() && clusterBroadcaster != null) {
            clusterBroadcaster.publishEvict(event.isClearAll() ? null : event.getChannelName());
        }
    }
}
