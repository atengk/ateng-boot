package io.github.atengk.boot.notification.event;

import io.github.atengk.boot.notification.channel.NotificationChannel;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * 协同通知渠道驱逐注销事件
 * 当运行时动态注销、热更新或跨节点集群广播驱逐渠道配置时触发，供下游动态缓存与驱动物理客户端缓存回收使用
 *
 * @author Ateng
 * @since 2026-10-23
 */
@Getter
public class NotificationChannelEvictEvent extends ApplicationEvent {

    private final String channelName;
    private final NotificationChannel evictedChannel;
    private final boolean clearAll;
    private final boolean fromCluster;
    private final boolean broadcastCluster;

    public NotificationChannelEvictEvent(Object source, String channelName, NotificationChannel evictedChannel) {
        this(source, channelName, evictedChannel, channelName == null || channelName.isBlank(), false, false);
    }

    public NotificationChannelEvictEvent(Object source, String channelName, boolean fromCluster) {
        this(source, channelName, null, channelName == null || channelName.isBlank(), fromCluster, !fromCluster);
    }

    public NotificationChannelEvictEvent(Object source, boolean fromCluster) {
        this(source, null, null, true, fromCluster, !fromCluster);
    }

    public NotificationChannelEvictEvent(Object source,
                                         String channelName,
                                         NotificationChannel evictedChannel,
                                         boolean clearAll,
                                         boolean fromCluster,
                                         boolean broadcastCluster) {
        super(source);
        this.channelName = channelName;
        this.evictedChannel = evictedChannel;
        this.clearAll = clearAll;
        this.fromCluster = fromCluster;
        this.broadcastCluster = broadcastCluster;
    }
}
