package io.github.atengk.boot.wechat.mp.registry;

/**
 * 微信小程序应用配置热驱逐事件广播抽象
 * 存在可选 Redis 时使用 Pub/Sub 同步集群节点本地缓存；无 Redis 时平滑退化为进程内本地事件
 *
 * @author Ateng
 * @since 2026-12-24
 */
public interface WechatMpConfigEvictBroadcaster {

    /**
     * 发布配置驱逐通知（先触发本地事件，再按实现决定是否向集群广播）
     *
     * @param appKey           被驱逐的逻辑应用路由键（全量清理可为 null）
     * @param appId            被驱逐的微信平台 AppId（可为 null）
     * @param clearAll         是否为全量动态缓存清理
     * @param evictAccessToken 本次本地驱逐是否同步失效了访问令牌
     */
    void publishEvict(String appKey, String appId, boolean clearAll, boolean evictAccessToken);
}
