package io.github.atengk.boot.notification.channel;

/**
 * 跨节点通知渠道动态缓存热驱逐集群广播 SPI
 *
 * @author Ateng
 * @since 2026-12-10
 */
@FunctionalInterface
public interface NotificationChannelEvictBroadcaster {

    /**
     * 向集群其他节点广播通知渠道动态缓存驱逐信号
     *
     * @param channelName 待驱逐渠道名称，为 null 时表示全量清空动态缓存
     */
    void publishEvict(String channelName);
}
