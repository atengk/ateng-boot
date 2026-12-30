package io.github.atengk.boot.wechat.mp.registry;

import io.github.atengk.boot.wechat.mp.event.WechatMpConfigEvictedEvent;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 进程内本地微信小程序配置驱逐事件广播器（无 Redis 环境默认兜底实现）
 *
 * @author Ateng
 * @since 2026-12-24
 */
public class LocalWechatMpConfigEvictBroadcaster implements WechatMpConfigEvictBroadcaster {

    private final ApplicationEventPublisher eventPublisher;

    public LocalWechatMpConfigEvictBroadcaster(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    @Override
    public void publishEvict(String appKey, String appId, boolean clearAll, boolean evictAccessToken) {
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new WechatMpConfigEvictedEvent(
                    this, appKey, appId, clearAll, evictAccessToken, false));
        }
    }
}
