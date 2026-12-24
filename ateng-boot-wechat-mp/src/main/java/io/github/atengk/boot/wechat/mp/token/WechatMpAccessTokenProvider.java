package io.github.atengk.boot.wechat.mp.token;

import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;

/**
 * 微信小程序访问令牌高阶供给 SPI
 * 负责令牌获取、CAS 代际比对强刷与失效清理；企业对接统一微信中控服务时可直接覆盖此 Bean
 *
 * @author Ateng
 * @since 2026-12-24
 */
public interface WechatMpAccessTokenProvider {

    /**
     * 获取指定小程序应用的有效访问令牌
     *
     * @param config 目标应用配置
     * @return 有效 access_token
     */
    String getAccessToken(WechatMpAppConfig config);

    /**
     * 强制刷新指定小程序应用的访问令牌（受强刷冷却防线保护）
     *
     * @param config 目标应用配置
     * @return 最新 access_token
     */
    String forceRefreshAccessToken(WechatMpAppConfig config);

    /**
     * CAS 代际比对刷新：仅当缓存中的令牌仍等于 {@code failedToken}（或为空）时才真正触发强刷，
     * 若已被其他并发线程刷新为新令牌则直接复用，彻底防止并发失效风暴
     *
     * @param config      目标应用配置
     * @param failedToken 本次触发 40001/40014/42001 的旧令牌
     * @return 新令牌或已更新的当前有效令牌
     */
    String refreshIfMatches(WechatMpAppConfig config, String failedToken);

    /**
     * 主动失效指定 AppId 的缓存访问令牌
     *
     * @param appId 微信平台 AppId
     */
    void invalidate(String appId);
}
