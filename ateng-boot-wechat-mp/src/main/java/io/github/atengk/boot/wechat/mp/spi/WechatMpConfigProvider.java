package io.github.atengk.boot.wechat.mp.spi;

import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;

import java.util.Optional;

/**
 * 面向多租户数据库或外部配置中心的微信小程序动态应用配置供给 SPI
 * 注册表按“动态 SPI 优先、未命中回退静态 YAML”解析；实现方可按需覆写反向查询与失效回调钩子
 *
 * @author Ateng
 * @since 2026-12-24
 */
public interface WechatMpConfigProvider {

    /**
     * 按逻辑应用路由键（AppKey）懒加载小程序应用配置
     *
     * @param appKey 逻辑应用路由键
     * @return 命中的应用配置；未找到返回 {@link Optional#empty()}
     */
    Optional<WechatMpAppConfig> findByKey(String appKey);

    /**
     * 按微信平台 AppId 反向懒加载小程序应用配置（可选实现）
     *
     * @param appId 微信平台 AppId
     * @return 命中的应用配置；未找到或未实现返回 {@link Optional#empty()}
     */
    default Optional<WechatMpAppConfig> findByAppId(String appId) {
        return Optional.empty();
    }

    /**
     * 单个应用配置驱逐时的可选通知钩子
     *
     * @param appKey 被驱逐的逻辑应用路由键
     */
    default void evict(String appKey) {
    }

    /**
     * 全量清空动态配置缓存时的可选通知钩子
     */
    default void evictAll() {
    }
}
