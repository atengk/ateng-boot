package io.github.atengk.boot.wechat.mp.token;

import java.time.Duration;

/**
 * 微信小程序访问令牌底层存储与分布式刷新锁 SPI
 * 专注纯令牌键值存取、强刷冷却窗口键与互斥锁原语，与上游 HTTP 拉取逻辑解耦
 *
 * @author Ateng
 * @since 2026-12-24
 */
public interface WechatMpAccessTokenStore {

    /**
     * 读取指定 AppId 当前未过期的访问令牌
     *
     * @param appId 微信平台 AppId
     * @return 未过期令牌；不存在或已过期返回 null
     */
    String get(String appId);

    /**
     * 写入指定 AppId 的访问令牌与存活时长
     *
     * @param appId       微信平台 AppId
     * @param accessToken 访问令牌
     * @param ttl         缓存有效时长（非正值时不缓存）
     */
    void put(String appId, String accessToken, Duration ttl);

    /**
     * 主动驱逐指定 AppId 的访问令牌
     *
     * @param appId 微信平台 AppId
     */
    void evict(String appId);

    /**
     * 尝试获取指定 AppId 的刷新互斥锁
     *
     * @param appId       微信平台 AppId
     * @param lockTimeout 锁自动过期时间
     * @return 获取成功返回唯一锁令牌；竞争失败返回 null
     */
    default String tryLock(String appId, Duration lockTimeout) {
        return null;
    }

    /**
     * 按锁属主令牌原子释放指定 AppId 的刷新互斥锁
     *
     * @param appId     微信平台 AppId
     * @param lockToken {@link #tryLock(String, Duration)} 返回的唯一锁令牌
     */
    default void unlock(String appId, String lockToken) {
    }

    /**
     * 尝试占领指定 AppId 的 {@code force_refresh=true} 强刷冷却窗口
     *
     * @param appId    微信平台 AppId
     * @param cooldown 冷却时长（非正值视为不限制）
     * @return true 表示成功获得强刷资格；false 表示仍处于冷却窗口内
     */
    default boolean tryAcquireForceRefreshCooldown(String appId, Duration cooldown) {
        return true;
    }

    /**
     * 当前存储是否为跨进程分布式实现
     *
     * @return true 表示分布式共享存储
     */
    default boolean isDistributed() {
        return false;
    }
}
