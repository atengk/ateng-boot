package io.github.atengk.boot.wechat.mp.event;

import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * 微信小程序应用配置热驱逐或注销时发布的零凭据 Spring 领域事件
 * 严禁包含 {@code appSecret} 或任何访问令牌；携带 {@code fromCluster} 标记区分本机触发与远端集群广播
 *
 * @author Ateng
 * @since 2026-12-24
 */
@Getter
public class WechatMpConfigEvictedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * 被驱逐的逻辑应用路由键（全量清理或仅按 AppId 未知 Key 时可为 null）
     */
    private final String appKey;

    /**
     * 被驱逐的微信平台 AppId（全量清理或未知 AppId 时可为 null）
     */
    private final String appId;

    /**
     * 是否为全量动态配置清空操作
     */
    private final boolean clearAll;

    /**
     * 是否同步联动失效了对应 AppId 的访问令牌
     */
    private final boolean accessTokenEvicted;

    /**
     * 是否源自远端集群节点广播（true 时订阅者绝不应二次外发广播）
     */
    private final boolean fromCluster;

    public WechatMpConfigEvictedEvent(Object source,
                                      String appKey,
                                      String appId,
                                      boolean clearAll,
                                      boolean accessTokenEvicted,
                                      boolean fromCluster) {
        super(source);
        this.appKey = appKey;
        this.appId = appId;
        this.clearAll = clearAll;
        this.accessTokenEvicted = accessTokenEvicted;
        this.fromCluster = fromCluster;
    }

    @Override
    public String toString() {
        return "WechatMpConfigEvictedEvent{"
                + "appKey='" + appKey + '\''
                + ", appId='" + appId + '\''
                + ", clearAll=" + clearAll
                + ", accessTokenEvicted=" + accessTokenEvicted
                + ", fromCluster=" + fromCluster
                + '}';
    }
}
