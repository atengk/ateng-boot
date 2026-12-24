package io.github.atengk.boot.wechat.mp.registry;

import io.github.atengk.boot.wechat.mp.exception.WechatMpException;
import io.github.atengk.boot.wechat.mp.exception.WechatMpResultCode;
import io.github.atengk.boot.wechat.mp.metrics.WechatMpMetricsRecorder;
import io.github.atengk.boot.wechat.mp.model.WechatMpAppConfig;
import io.github.atengk.boot.wechat.mp.properties.WechatMpProperties;
import io.github.atengk.boot.wechat.mp.spi.WechatMpConfigProvider;

import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * 微信小程序动静隔离多应用命名注册表
 * <ul>
 *     <li>解析优先级：动态 {@link WechatMpConfigProvider} 优先（内建纯 JDK 有界 LRU+TTL 正缓存、独立负缓存与分片 Single-Flight），未命中回退静态 YAML；</li>
 *     <li>动静物理隔离：{@link #evictAll()} 仅清理动态正负缓存与动态反向索引，完整保留静态配置；</li>
 *     <li>启动期强制校验静态 {@code appId} 唯一性，锁定三段式防串号路由（显式非空 {@code appKey} 永不静默回退）；</li>
 *     <li>驱逐联动：默认同步失效对应 {@code appId} 访问令牌、回调 SPI 通知钩子并触发零凭据事件/可选集群广播。</li>
 * </ul>
 *
 * @author Ateng
 * @since 2026-12-24
 */
public class WechatMpConfigRegistry {

    private static final int LOCK_STRIPE_COUNT = 64;

    private final WechatMpProperties properties;
    private final WechatMpConfigProvider configProvider;
    private final Clock clock;
    private final int dynamicCacheMaxSize;
    private final Duration dynamicCacheTtl;
    private final Duration negativeCacheTtl;

    private final ConcurrentHashMap<String, WechatMpAppConfig> staticConfigs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> staticAppIdToKey = new ConcurrentHashMap<>();
    private final ReentrantLock staticMutationLock = new ReentrantLock();

    private final ReentrantLock dynamicCacheLock = new ReentrantLock();
    private final Map<String, CacheEntry<WechatMpAppConfig>> dynamicKeyCache;
    private final Map<String, CacheEntry<String>> dynamicAppIdToKey;
    private final Map<String, Long> negativeKeyCache;
    private final Map<String, Long> negativeAppIdCache;
    private final ReentrantLock[] keyLoadStripes;
    private final ReentrantLock[] appIdLoadStripes;

    private volatile Consumer<String> accessTokenInvalidator;
    private volatile WechatMpConfigEvictBroadcaster evictBroadcaster;
    private volatile WechatMpMetricsRecorder metricsRecorder = WechatMpMetricsRecorder.noop();

    public WechatMpConfigRegistry(WechatMpProperties properties) {
        this(properties, null, Clock.systemUTC());
    }

    public WechatMpConfigRegistry(WechatMpProperties properties, WechatMpConfigProvider configProvider) {
        this(properties, configProvider, Clock.systemUTC());
    }

    public WechatMpConfigRegistry(WechatMpProperties properties,
                                  WechatMpConfigProvider configProvider,
                                  Clock clock) {
        if (properties == null) {
            throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID, "WechatMpProperties 不能为空");
        }
        this.properties = properties;
        this.configProvider = configProvider;
        this.clock = clock != null ? clock : Clock.systemUTC();

        WechatMpProperties.RegistryProperties regProps = properties.getRegistry() != null
                ? properties.getRegistry() : new WechatMpProperties.RegistryProperties();
        this.dynamicCacheMaxSize = Math.max(1, regProps.getDynamicCacheMaxSize());
        this.dynamicCacheTtl = nonNegativeOrDefault(regProps.getDynamicCacheTtl(), Duration.ofMinutes(5));
        this.negativeCacheTtl = nonNegativeOrDefault(regProps.getNegativeCacheTtl(), Duration.ofSeconds(30));

        this.dynamicKeyCache = createLruMap(this.dynamicCacheMaxSize);
        this.dynamicAppIdToKey = createLruMap(this.dynamicCacheMaxSize);
        this.negativeKeyCache = createLruMap(this.dynamicCacheMaxSize);
        this.negativeAppIdCache = createLruMap(this.dynamicCacheMaxSize);
        this.keyLoadStripes = createStripes();
        this.appIdLoadStripes = createStripes();

        initStaticApps(properties.getApps());
    }

    /**
     * 装配可选的访问令牌失效回调（解耦循环依赖）
     */
    public void setAccessTokenInvalidator(Consumer<String> accessTokenInvalidator) {
        this.accessTokenInvalidator = accessTokenInvalidator;
    }

    /**
     * 装配可选的配置驱逐事件广播器（本地或 Redis Pub/Sub 集群）
     */
    public void setEvictBroadcaster(WechatMpConfigEvictBroadcaster evictBroadcaster) {
        this.evictBroadcaster = evictBroadcaster;
    }

    /**
     * 装配可选的低基数指标记录器
     */
    public void setMetricsRecorder(WechatMpMetricsRecorder metricsRecorder) {
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : WechatMpMetricsRecorder.noop();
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
            register(new WechatMpAppConfig(
                    appKey,
                    appProps.getAppId(),
                    appProps.getAppSecret(),
                    appProps.isEnabled()
            ));
        }
    }

    /**
     * 运行期静态注册或覆写指定小程序应用配置（强校验 {@code appId} 唯一性防串号）
     */
    public void register(WechatMpAppConfig config) {
        if (config == null) {
            throw new WechatMpException(WechatMpResultCode.INVALID_PARAMETER, "注册的小程序应用配置不能为空");
        }
        staticMutationLock.lock();
        try {
            String existingOwner = staticAppIdToKey.get(config.getAppId());
            if (existingOwner != null && !existingOwner.equals(config.getAppKey())) {
                throw new WechatMpException(WechatMpResultCode.CONFIG_INVALID,
                        "微信小程序 AppId [" + config.getAppId() + "] 已被应用 [" + existingOwner + "] 占用，禁止重复映射至 [" + config.getAppKey() + "]");
            }
            WechatMpAppConfig previous = staticConfigs.put(config.getAppKey(), config);
            if (previous != null && !previous.getAppId().equals(config.getAppId())) {
                staticAppIdToKey.remove(previous.getAppId(), config.getAppKey());
            }
            staticAppIdToKey.put(config.getAppId(), config.getAppKey());
        } finally {
            unlockDefensively(staticMutationLock);
        }
    }

    /**
     * 运行期注销指定静态小程序应用配置并同步清理双向索引
     */
    public WechatMpAppConfig unregister(String appKey) {
        if (appKey == null || appKey.isBlank()) {
            return null;
        }
        staticMutationLock.lock();
        try {
            WechatMpAppConfig removed = staticConfigs.remove(appKey);
            if (removed != null) {
                staticAppIdToKey.remove(removed.getAppId(), appKey);
            }
            return removed;
        } finally {
            unlockDefensively(staticMutationLock);
        }
    }

    // ==================== 驱逐与集群同步 ====================

    /**
     * 按逻辑 AppKey 热驱逐动态配置缓存并默认联动失效对应 AppId 的访问令牌
     */
    public void evict(String appKey) {
        evict(appKey, true);
    }

    /**
     * 按逻辑 AppKey 热驱逐动态配置缓存（可选是否联动失效对应 AppId 的访问令牌）
     */
    public void evict(String appKey, boolean evictAccessToken) {
        if (appKey == null || appKey.isBlank()) {
            return;
        }
        String resolvedAppId = removeDynamicByKey(appKey);
        if (resolvedAppId == null) {
            WechatMpAppConfig staticCfg = staticConfigs.get(appKey);
            if (staticCfg != null) {
                resolvedAppId = staticCfg.getAppId();
            }
        }
        if (configProvider != null) {
            configProvider.evict(appKey);
        }
        boolean tokenEvicted = evictAccessToken && invalidateTokenSafely(resolvedAppId);
        metricsRecorder.recordConfigCache("evict", "dynamic");
        publishEvictEvent(appKey, resolvedAppId, false, tokenEvicted);
    }

    /**
     * 按微信平台 AppId 反向热驱逐动态配置缓存并默认联动失效访问令牌
     */
    public void evictByAppId(String appId) {
        evictByAppId(appId, true);
    }

    /**
     * 按微信平台 AppId 反向热驱逐动态配置缓存（可选是否联动失效访问令牌）
     */
    public void evictByAppId(String appId, boolean evictAccessToken) {
        if (appId == null || appId.isBlank()) {
            return;
        }
        String resolvedAppKey = removeDynamicByAppId(appId);
        if (resolvedAppKey == null) {
            resolvedAppKey = staticAppIdToKey.get(appId);
        }
        if (configProvider != null && resolvedAppKey != null) {
            configProvider.evict(resolvedAppKey);
        }
        boolean tokenEvicted = evictAccessToken && invalidateTokenSafely(appId);
        metricsRecorder.recordConfigCache("evict", "dynamic");
        publishEvictEvent(resolvedAppKey, appId, false, tokenEvicted);
    }

    /**
     * 全量清空动态正负缓存与动态反向索引（完整保留静态配置）
     */
    public void evictAll() {
        clearAllDynamicCaches();
        if (configProvider != null) {
            configProvider.evictAll();
        }
        metricsRecorder.recordConfigCache("evict", "dynamic");
        publishEvictEvent(null, null, true, false);
    }

    /**
     * 供远端 Redis Pub/Sub 集群广播调用：仅清理本节点动态缓存并回调 SPI 钩子，绝不二次外发广播
     */
    void evictLocalFromCluster(String appKey, String appId, boolean clearAll) {
        if (clearAll) {
            clearAllDynamicCaches();
            if (configProvider != null) {
                configProvider.evictAll();
            }
            metricsRecorder.recordConfigCache("evict", "dynamic");
            return;
        }
        String resolvedKey = appKey;
        if (appKey != null && !appKey.isBlank()) {
            removeDynamicByKey(appKey);
        }
        if (appId != null && !appId.isBlank()) {
            String fromAppId = removeDynamicByAppId(appId);
            if (resolvedKey == null || resolvedKey.isBlank()) {
                resolvedKey = fromAppId;
            }
        }
        if (configProvider != null && resolvedKey != null && !resolvedKey.isBlank()) {
            configProvider.evict(resolvedKey);
        }
        metricsRecorder.recordConfigCache("evict", "dynamic");
    }

    // ==================== 解析与路由 ====================

    /**
     * 按逻辑 AppKey 探测应用配置（动态 SPI 优先，未命中回退静态配置）
     */
    public Optional<WechatMpAppConfig> findByKey(String appKey) {
        return findByKeyWithSource(appKey).map(ResolvedConfig::config);
    }

    /**
     * 按逻辑 AppKey 探测应用配置及来源标记（static/dynamic）
     */
    public Optional<ResolvedConfig> findByKeyWithSource(String appKey) {
        if (appKey == null || appKey.isBlank()) {
            return Optional.empty();
        }
        if (configProvider != null) {
            Optional<WechatMpAppConfig> dynamic = loadDynamicByKey(appKey);
            if (dynamic.isPresent()) {
                return Optional.of(new ResolvedConfig(dynamic.get(), true));
            }
        }
        WechatMpAppConfig staticCfg = staticConfigs.get(appKey);
        if (staticCfg != null) {
            metricsRecorder.recordConfigCache("hit", "static");
            return Optional.of(new ResolvedConfig(staticCfg, false));
        }
        return Optional.empty();
    }

    /**
     * 按微信平台 AppId 反向探测应用配置（动态 SPI 优先，未命中回退静态配置）
     */
    public Optional<WechatMpAppConfig> findByAppId(String appId) {
        return findByAppIdWithSource(appId).map(ResolvedConfig::config);
    }

    /**
     * 按微信平台 AppId 反向探测应用配置及来源标记
     */
    public Optional<ResolvedConfig> findByAppIdWithSource(String appId) {
        if (appId == null || appId.isBlank()) {
            return Optional.empty();
        }
        if (configProvider != null) {
            Optional<WechatMpAppConfig> dynamic = loadDynamicByAppId(appId);
            if (dynamic.isPresent()) {
                return Optional.of(new ResolvedConfig(dynamic.get(), true));
            }
        }
        String appKey = staticAppIdToKey.get(appId);
        if (appKey != null) {
            WechatMpAppConfig staticCfg = staticConfigs.get(appKey);
            if (staticCfg != null) {
                metricsRecorder.recordConfigCache("hit", "static");
                return Optional.of(new ResolvedConfig(staticCfg, false));
            }
        }
        return Optional.empty();
    }

    /**
     * 按微信平台 AppId 解析可用应用配置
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
     * 判断指定逻辑应用键是否存在（含停用态，覆盖动态 SPI 与静态配置）
     */
    public boolean hasApp(String appKey) {
        return findByKey(appKey).isPresent();
    }

    /**
     * 获取当前静态注册配置条目数
     */
    public int staticSize() {
        return staticConfigs.size();
    }

    /**
     * 获取当前动态正缓存条目数
     */
    public int dynamicCacheSize() {
        dynamicCacheLock.lock();
        try {
            return dynamicKeyCache.size();
        } finally {
            unlockDefensively(dynamicCacheLock);
        }
    }

    /**
     * 获取当前全部静态注册配置的只读快照
     */
    public Map<String, WechatMpAppConfig> getAllStaticConfigs() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(staticConfigs));
    }

    /**
     * 解析默认小程序应用配置（供单参便捷重载使用，直接路由至 {@code defaultAppKey}，不受 {@code fallbackToDefault} 阻断）
     */
    public WechatMpAppConfig resolveDefault() {
        return resolveDefaultWithSource().config();
    }

    /**
     * 解析默认小程序应用配置及其来源标记
     */
    public ResolvedConfig resolveDefaultWithSource() {
        String defaultAppKey = properties.getDefaultAppKey();
        if (defaultAppKey == null || defaultAppKey.isBlank()) {
            throw new WechatMpException(WechatMpResultCode.APP_NOT_FOUND,
                    "未配置默认微信小程序应用键 ateng.boot.wechat.mp.default-app-key");
        }
        ResolvedConfig resolved = findByKeyWithSource(defaultAppKey)
                .orElseThrow(() -> new WechatMpException(WechatMpResultCode.APP_NOT_FOUND,
                        "未找到默认微信小程序应用配置: [" + defaultAppKey + "]", defaultAppKey, null, null));
        ensureEnabled(resolved.config());
        return resolved;
    }

    /**
     * 按双参调用语义解析必需的可用应用配置：
     * 显式非空 {@code appKey} 永远精确查找、绝不回退默认；空 {@code appKey} 仅在 {@code fallbackToDefault=true} 时回退默认
     */
    public WechatMpAppConfig resolveRequired(String appKey) {
        return resolveRequiredWithSource(appKey).config();
    }

    /**
     * 按双参调用语义解析必需的可用应用配置及其来源标记
     */
    public ResolvedConfig resolveRequiredWithSource(String appKey) {
        if (appKey != null && !appKey.isBlank()) {
            ResolvedConfig resolved = findByKeyWithSource(appKey)
                    .orElseThrow(() -> new WechatMpException(WechatMpResultCode.APP_NOT_FOUND,
                            "未找到指定微信小程序应用配置: [" + appKey + "]", appKey, null, null));
            ensureEnabled(resolved.config());
            return resolved;
        }
        if (properties.isFallbackToDefault()) {
            return resolveDefaultWithSource();
        }
        throw new WechatMpException(WechatMpResultCode.APP_NOT_FOUND,
                "未指定 appKey 且 fallback-to-default 已关闭，禁止隐式回退默认应用");
    }

    // ==================== 动态缓存与 Single-Flight 内部实现 ====================

    private Optional<WechatMpAppConfig> loadDynamicByKey(String appKey) {
        CacheLookup<WechatMpAppConfig> lookup = peekDynamicKey(appKey);
        if (lookup.negativeHit) {
            metricsRecorder.recordConfigCache("negative_hit", "dynamic");
            return Optional.empty();
        }
        if (lookup.value != null) {
            metricsRecorder.recordConfigCache("hit", "dynamic");
            return Optional.of(lookup.value);
        }

        ReentrantLock stripe = keyLoadStripes[Math.floorMod(appKey.hashCode(), LOCK_STRIPE_COUNT)];
        stripe.lock();
        try {
            CacheLookup<WechatMpAppConfig> retry = peekDynamicKey(appKey);
            if (retry.negativeHit) {
                metricsRecorder.recordConfigCache("negative_hit", "dynamic");
                return Optional.empty();
            }
            if (retry.value != null) {
                metricsRecorder.recordConfigCache("hit", "dynamic");
                return Optional.of(retry.value);
            }
            metricsRecorder.recordConfigCache("miss", "dynamic");
            Optional<WechatMpAppConfig> loaded = configProvider.findByKey(appKey);
            if (loaded != null && loaded.isPresent()) {
                cacheDynamicPositive(loaded.get());
                return loaded;
            }
            cacheNegativeKey(appKey);
            return Optional.empty();
        } finally {
            unlockDefensively(stripe);
        }
    }

    private Optional<WechatMpAppConfig> loadDynamicByAppId(String appId) {
        CacheLookup<WechatMpAppConfig> lookup = peekDynamicAppId(appId);
        if (lookup.negativeHit) {
            metricsRecorder.recordConfigCache("negative_hit", "dynamic");
            return Optional.empty();
        }
        if (lookup.value != null) {
            metricsRecorder.recordConfigCache("hit", "dynamic");
            return Optional.of(lookup.value);
        }

        ReentrantLock stripe = appIdLoadStripes[Math.floorMod(appId.hashCode(), LOCK_STRIPE_COUNT)];
        stripe.lock();
        try {
            CacheLookup<WechatMpAppConfig> retry = peekDynamicAppId(appId);
            if (retry.negativeHit) {
                metricsRecorder.recordConfigCache("negative_hit", "dynamic");
                return Optional.empty();
            }
            if (retry.value != null) {
                metricsRecorder.recordConfigCache("hit", "dynamic");
                return Optional.of(retry.value);
            }
            metricsRecorder.recordConfigCache("miss", "dynamic");
            Optional<WechatMpAppConfig> loaded = configProvider.findByAppId(appId);
            if (loaded != null && loaded.isPresent()) {
                cacheDynamicPositive(loaded.get());
                return loaded;
            }
            cacheNegativeAppId(appId);
            return Optional.empty();
        } finally {
            unlockDefensively(stripe);
        }
    }

    private CacheLookup<WechatMpAppConfig> peekDynamicKey(String appKey) {
        long now = clock.millis();
        dynamicCacheLock.lock();
        try {
            Long negExpire = negativeKeyCache.get(appKey);
            if (negExpire != null) {
                if (now < negExpire) {
                    return CacheLookup.negative();
                }
                negativeKeyCache.remove(appKey);
            }
            CacheEntry<WechatMpAppConfig> entry = dynamicKeyCache.get(appKey);
            if (entry != null) {
                if (now < entry.expireAtMillis) {
                    return CacheLookup.positive(entry.value);
                }
                dynamicKeyCache.remove(appKey);
                removeDynamicAppIdMappingIfMatches(entry.value.getAppId(), appKey);
            }
            return CacheLookup.miss();
        } finally {
            unlockDefensively(dynamicCacheLock);
        }
    }

    private CacheLookup<WechatMpAppConfig> peekDynamicAppId(String appId) {
        long now = clock.millis();
        dynamicCacheLock.lock();
        try {
            Long negExpire = negativeAppIdCache.get(appId);
            if (negExpire != null) {
                if (now < negExpire) {
                    return CacheLookup.negative();
                }
                negativeAppIdCache.remove(appId);
            }
            CacheEntry<String> keyEntry = dynamicAppIdToKey.get(appId);
            if (keyEntry != null) {
                if (now < keyEntry.expireAtMillis) {
                    CacheEntry<WechatMpAppConfig> cfgEntry = dynamicKeyCache.get(keyEntry.value);
                    if (cfgEntry != null && now < cfgEntry.expireAtMillis) {
                        return CacheLookup.positive(cfgEntry.value);
                    }
                    if (cfgEntry != null) {
                        dynamicKeyCache.remove(keyEntry.value);
                    }
                }
                dynamicAppIdToKey.remove(appId);
            }
            return CacheLookup.miss();
        } finally {
            unlockDefensively(dynamicCacheLock);
        }
    }

    private void cacheDynamicPositive(WechatMpAppConfig config) {
        long ttlMillis = dynamicCacheTtl.toMillis();
        if (ttlMillis <= 0L) {
            return;
        }
        long expireAt = clock.millis() + ttlMillis;
        dynamicCacheLock.lock();
        try {
            CacheEntry<WechatMpAppConfig> previous = dynamicKeyCache.put(
                    config.getAppKey(), new CacheEntry<>(config, expireAt));
            if (previous != null && !previous.value.getAppId().equals(config.getAppId())) {
                removeDynamicAppIdMappingIfMatches(previous.value.getAppId(), config.getAppKey());
            }
            dynamicAppIdToKey.put(config.getAppId(), new CacheEntry<>(config.getAppKey(), expireAt));
            negativeKeyCache.remove(config.getAppKey());
            negativeAppIdCache.remove(config.getAppId());
        } finally {
            unlockDefensively(dynamicCacheLock);
        }
    }

    private void cacheNegativeKey(String appKey) {
        long ttlMillis = negativeCacheTtl.toMillis();
        if (ttlMillis <= 0L) {
            return;
        }
        dynamicCacheLock.lock();
        try {
            negativeKeyCache.put(appKey, clock.millis() + ttlMillis);
        } finally {
            unlockDefensively(dynamicCacheLock);
        }
    }

    private void cacheNegativeAppId(String appId) {
        long ttlMillis = negativeCacheTtl.toMillis();
        if (ttlMillis <= 0L) {
            return;
        }
        dynamicCacheLock.lock();
        try {
            negativeAppIdCache.put(appId, clock.millis() + ttlMillis);
        } finally {
            unlockDefensively(dynamicCacheLock);
        }
    }

    private String removeDynamicByKey(String appKey) {
        dynamicCacheLock.lock();
        try {
            negativeKeyCache.remove(appKey);
            CacheEntry<WechatMpAppConfig> removed = dynamicKeyCache.remove(appKey);
            if (removed != null) {
                String appId = removed.value.getAppId();
                removeDynamicAppIdMappingIfMatches(appId, appKey);
                negativeAppIdCache.remove(appId);
                return appId;
            }
            return null;
        } finally {
            unlockDefensively(dynamicCacheLock);
        }
    }

    private String removeDynamicByAppId(String appId) {
        dynamicCacheLock.lock();
        try {
            negativeAppIdCache.remove(appId);
            CacheEntry<String> keyEntry = dynamicAppIdToKey.remove(appId);
            if (keyEntry != null) {
                String appKey = keyEntry.value;
                dynamicKeyCache.remove(appKey);
                negativeKeyCache.remove(appKey);
                return appKey;
            }
            return null;
        } finally {
            unlockDefensively(dynamicCacheLock);
        }
    }

    private void removeDynamicAppIdMappingIfMatches(String appId, String appKey) {
        CacheEntry<String> mapped = dynamicAppIdToKey.get(appId);
        if (mapped != null && appKey.equals(mapped.value)) {
            dynamicAppIdToKey.remove(appId);
        }
    }

    private void clearAllDynamicCaches() {
        dynamicCacheLock.lock();
        try {
            dynamicKeyCache.clear();
            dynamicAppIdToKey.clear();
            negativeKeyCache.clear();
            negativeAppIdCache.clear();
        } finally {
            unlockDefensively(dynamicCacheLock);
        }
    }

    private boolean invalidateTokenSafely(String appId) {
        Consumer<String> invalidator = this.accessTokenInvalidator;
        if (invalidator == null || appId == null || appId.isBlank()) {
            return false;
        }
        invalidator.accept(appId);
        return true;
    }

    private void publishEvictEvent(String appKey, String appId, boolean clearAll, boolean tokenEvicted) {
        WechatMpConfigEvictBroadcaster broadcaster = this.evictBroadcaster;
        if (broadcaster != null) {
            broadcaster.publishEvict(appKey, appId, clearAll, tokenEvicted);
        }
    }

    private void ensureEnabled(WechatMpAppConfig config) {
        if (!config.isEnabled()) {
            throw new WechatMpException(WechatMpResultCode.APP_DISABLED,
                    "微信小程序应用已停用: [" + config.getAppKey() + "]", config.getAppKey(), null, null);
        }
    }

    private static <K, V> Map<K, V> createLruMap(int maxCapacity) {
        return new LinkedHashMap<>(Math.min(16, maxCapacity), 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > maxCapacity;
            }
        };
    }

    private static ReentrantLock[] createStripes() {
        ReentrantLock[] stripes = new ReentrantLock[LOCK_STRIPE_COUNT];
        for (int i = 0; i < LOCK_STRIPE_COUNT; i++) {
            stripes[i] = new ReentrantLock();
        }
        return stripes;
    }

    private static Duration nonNegativeOrDefault(Duration value, Duration fallback) {
        return (value != null && !value.isNegative()) ? value : fallback;
    }

    private static void unlockDefensively(ReentrantLock lock) {
        if (lock.isHeldByCurrentThread()) {
            lock.unlock();
        }
    }

    /**
     * 解析结果与低基数来源标记（static / dynamic）
     */
    public record ResolvedConfig(WechatMpAppConfig config, boolean dynamic) {
        public String appSource() {
            return dynamic ? "dynamic" : "static";
        }
    }

    private record CacheEntry<T>(T value, long expireAtMillis) {
    }

    private record CacheLookup<T>(T value, boolean negativeHit) {
        private static <T> CacheLookup<T> positive(T value) {
            return new CacheLookup<>(value, false);
        }

        private static <T> CacheLookup<T> negative() {
            return new CacheLookup<>(null, true);
        }

        private static <T> CacheLookup<T> miss() {
            return new CacheLookup<>(null, false);
        }
    }
}
