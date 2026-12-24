package io.github.atengk.boot.wechat.mp.registry;

import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 微信小程序多应用命名注册表
 * 负责静态配置加载（启动期强制校验 {@code appId} 唯一性）、运行期对称注册注销以及三段式防串号路由：
 * <ul>
 *     <li>显式传入非空 {@code appKey}：无论 {@code fallbackToDefault} 取值如何均严格精确匹配，绝不静默回退默认应用；</li>
 *     <li>单参默认应用重载（{@link #resolveDefault()}）：直接路由至 {@code defaultAppKey}，不受 {@code fallbackToDefault} 阻断；</li>
 *     <li>双参方法传入空 {@code appKey}：仅当 {@code fallbackToDefault=true} 时允许兜底至 {@code defaultAppKey}。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-12-24
 */
public class WechatMpConfigRegistry {

    private final WechatMpProperties properties;
    private final ConcurrentHashMap<String, WechatMpAppConfig> staticConfigs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> appIdToKey = new ConcurrentHashMap<>();
    private final ReentrantLock mutationLock = new ReentrantLock();

    public WechatMpConfigRegistry(WechatMpProperties properties) {
        if (properties == null) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID, "WechatMpProperties 不能为空");
        }
        this.properties = properties;
        initStaticApps(properties.getApps());
    }

    private void initStaticApps(Map<String, WechatMpProperties.AppProperties> apps) {
        if (apps == null || apps.isEmpty()) {
            return;
        }
        for (Map.Entry<String, WechatMpProperties.AppProperties> entry : apps.entrySet()) {
            String appKey = entry.getKey();
            WechatMpProperties.AppProperties appProps = entry.getValue();
            if (appProps == null) {
                throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                        "静态小程序应用 [" + appKey + "] 配置不能为空");
            }
            WechatMpAppConfig config = new WechatMpAppConfig(
                    appKey,
                    appProps.getAppId(),
                    appProps.getAppSecret(),
                    appProps.isEnabled()
            );
            register(config);
        }
    }

    /**
     * 运行期注册或覆写指定小程序应用配置（强校验 {@code appId} 唯一性防串号）
     *
     * @param config 不可变应用配置
     */
    public void register(WechatMpAppConfig config) {
        if (config == null) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "注册的小程序应用配置不能为空");
        }
        mutationLock.lock();
        try {
            String existingOwner = appIdToKey.get(config.getAppId());
            if (existingOwner != null && !existingOwner.equals(config.getAppKey())) {
                throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                        "微信小程序 AppId [" + config.getAppId() + "] 已被应用 [" + existingOwner + "] 占用，禁止重复映射至 [" + config.getAppKey() + "]");
            }
            WechatMpAppConfig previous = staticConfigs.put(config.getAppKey(), config);
            if (previous != null && !previous.getAppId().equals(config.getAppId())) {
                appIdToKey.remove(previous.getAppId(), config.getAppKey());
            }
            appIdToKey.put(config.getAppId(), config.getAppKey());
        } finally {
            unlockDefensively();
        }
    }

    /**
     * 运行期注销指定小程序应用配置并同步清理双向索引
     *
     * @param appKey 逻辑应用路由键
     * @return 被移除的旧配置；不存在时返回 null
     */
    public WechatMpAppConfig unregister(String appKey) {
        if (appKey == null || appKey.isBlank()) {
            return null;
        }
        mutationLock.lock();
        try {
            WechatMpAppConfig removed = staticConfigs.remove(appKey);
            if (removed != null) {
                appIdToKey.remove(removed.getAppId(), appKey);
            }
            return removed;
        } finally {
            unlockDefensively();
        }
    }

    /**
     * 按逻辑应用路由键探测应用配置
     *
     * @param appKey 逻辑应用路由键
     * @return 命中的应用配置（含停用态）
     */
    public Optional<WechatMpAppConfig> findByKey(String appKey) {
        if (appKey == null || appKey.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(staticConfigs.get(appKey));
    }

    /**
     * 按微信平台 AppId 反向探测应用配置
     *
     * @param appId 微信平台 AppId
     * @return 命中的应用配置（含停用态）
     */
    public Optional<WechatMpAppConfig> findByAppId(String appId) {
        if (appId == null || appId.isBlank()) {
            return Optional.empty();
        }
        String appKey = appIdToKey.get(appId);
        if (appKey == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(staticConfigs.get(appKey));
    }

    /**
     * 按微信平台 AppId 解析可用应用配置
     *
     * @param appId 微信平台 AppId
     * @return 可用应用配置
     */
    public WechatMpAppConfig resolveByAppId(String appId) {
        if (appId == null || appId.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "微信小程序 appId 不能为空");
        }
        WechatMpAppConfig config = findByAppId(appId)
                .orElseThrow(() -> new WechatMpException(WechatMpResultCode.APP_NOT_FOUND,
                        "未找到 AppId [" + appId + "] 对应的微信小程序应用配置"));
        ensureEnabled(config);
        return config;
    }

    /**
     * 判断指定逻辑应用键是否已注册（含停用态）
     *
     * @param appKey 逻辑应用路由键
     * @return 已注册返回 true
     */
    public boolean hasApp(String appKey) {
        return findByKey(appKey).isPresent();
    }

    /**
     * 获取当前全部静态注册配置的只读快照
     *
     * @return 不可变配置映射
     */
    public Map<String, WechatMpAppConfig> getAllStaticConfigs() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(staticConfigs));
    }

    /**
     * 解析默认小程序应用配置（供单参便捷重载使用，直接路由至 {@code defaultAppKey}，不受 {@code fallbackToDefault} 阻断）
     *
     * @return 可用的默认应用配置
     */
    public WechatMpAppConfig resolveDefault() {
        String defaultAppKey = properties.getDefaultAppKey();
        if (defaultAppKey == null || defaultAppKey.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.APP_NOT_FOUND,
                    "未配置默认微信小程序应用键 ateng.boot.wechat.mp.default-app-key");
        }
        WechatMpAppConfig config = findByKey(defaultAppKey)
                .orElseThrow(() -> new WechatMpException(WechatMpResultCode.APP_NOT_FOUND,
                        "未找到默认微信小程序应用配置: [" + defaultAppKey + "]", defaultAppKey, null, null));
        ensureEnabled(config);
        return config;
    }

    /**
     * 按双参调用语义解析必需的可用应用配置：
     * 显式非空 {@code appKey} 永远精确查找、绝不回退默认；空 {@code appKey} 仅在 {@code fallbackToDefault=true} 时回退默认
     *
     * @param appKey 调用方传入的逻辑应用路由键（可为空）
     * @return 可用的应用配置
     */
    public WechatMpAppConfig resolveRequired(String appKey) {
        if (appKey != null && !appKey.isBlank()) {
            WechatMpAppConfig config = findByKey(appKey)
                    .orElseThrow(() -> new WechatMpException(WechatMpResultCode.APP_NOT_FOUND,
                            "未找到指定微信小程序应用配置: [" + appKey + "]", appKey, null, null));
            ensureEnabled(config);
            return config;
        }
        if (properties.isFallbackToDefault()) {
            return resolveDefault();
        }
        throw new WechatMpException(WechatMpResultCode.APP_NOT_FOUND,
                "未指定 appKey 且 fallback-to-default 已关闭，禁止隐式回退默认应用");
    }

    private void ensureEnabled(WechatMpAppConfig config) {
        if (!config.isEnabled()) {
            throw new WechatMpException(WechatMpResultCode.APP_DISABLED,
                    "微信小程序应用已停用: [" + config.getAppKey() + "]", config.getAppKey(), null, null);
        }
    }

    private void unlockDefensively() {
        if (mutationLock.isHeldByCurrentThread()) {
            mutationLock.unlock();
        }
    }
}
