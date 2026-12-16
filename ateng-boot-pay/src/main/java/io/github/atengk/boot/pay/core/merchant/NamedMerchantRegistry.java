package io.github.atengk.boot.pay.core.merchant;

import io.github.atengk.boot.pay.config.properties.AlipayAppProperties;
import io.github.atengk.boot.pay.config.properties.PayProperties;
import io.github.atengk.boot.pay.config.properties.PayRegistryProperties;
import io.github.atengk.boot.pay.config.properties.WechatMerchantProperties;
import io.github.atengk.boot.pay.core.context.PayContextHolder;
import io.github.atengk.boot.pay.enums.PayChannel;
import io.github.atengk.boot.pay.enums.PayResultCode;
import io.github.atengk.boot.pay.exception.PayException;
import io.github.atengk.boot.pay.spi.PayMerchantConfigProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 命名多商户与多应用注册表
 * <p>
 * 负责管理默认商户与命名多商户/多应用配置，原生支持直连商户与服务商/ISV 特约子商户模式，
 * 提供三级级联解析策略（方法参数 -> 线程上下文 {@link PayContextHolder} -> 可选默认兜底）、
 * {@link PayMerchantConfigProvider} 按需懒加载（含 Single-Flight 防击穿、有界 LRU + TTL 动态缓存与可选负缓存）、
 * 运行期动静隔离热驱逐及多模板/证书/公钥缓存联动清理。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-23
 */
public class NamedMerchantRegistry {

    private static final Logger log = LoggerFactory.getLogger(NamedMerchantRegistry.class);
    public static final String DEFAULT_KEY = "default";

    private final PayProperties payProperties;
    private final PayRegistryProperties registryProperties;
    private final List<PayMerchantConfigProvider> configProviders;
    private final Clock clock;

    /**
     * 静态与手动注册微信商户映射表：标识符/商户号 -> WechatMerchantProperties
     */
    private final ConcurrentHashMap<String, WechatMerchantProperties> wechatMerchantMap = new ConcurrentHashMap<>();

    /**
     * 静态与手动注册支付宝应用映射表：标识符/AppId -> AlipayAppProperties
     */
    private final ConcurrentHashMap<String, AlipayAppProperties> alipayAppMap = new ConcurrentHashMap<>();

    /**
     * 动态懒加载缓存与独立负缓存（动静物理隔离，防止失效键驱逐活跃商户并防止 evictAll 误清 YAML 静态配置）
     */
    private final PayBoundedLruMap<String, CachedEntry<WechatMerchantProperties>> dynamicWechatCache;
    private final PayBoundedLruMap<String, Long> negativeWechatCache;
    private final PayBoundedLruMap<String, CachedEntry<AlipayAppProperties>> dynamicAlipayCache;
    private final PayBoundedLruMap<String, Long> negativeAlipayCache;

    /**
     * Single-Flight 分键并发控制锁表（按渠道+逻辑键隔离，自动引用计数回收防泄漏）
     */
    private final ConcurrentHashMap<String, RefCountedLock> loadingLocks = new ConcurrentHashMap<>();

    /**
     * 下游模板/证书/公钥驱逐联动监听器列表
     */
    private final List<Consumer<MerchantEvictEvent>> evictListeners = new CopyOnWriteArrayList<>();

    private volatile WechatMerchantProperties defaultWechatMerchant;
    private volatile String defaultWechatKey = DEFAULT_KEY;
    private volatile AlipayAppProperties defaultAlipayApp;
    private volatile String defaultAlipayKey = DEFAULT_KEY;

    public NamedMerchantRegistry(PayProperties payProperties) {
        this(payProperties, Collections.emptyList(), Clock.systemDefaultZone());
    }

    public NamedMerchantRegistry(PayProperties payProperties, PayMerchantConfigProvider configProvider) {
        this(payProperties,
                configProvider != null ? List.of(configProvider) : Collections.emptyList(),
                Clock.systemDefaultZone());
    }

    public NamedMerchantRegistry(PayProperties payProperties, List<PayMerchantConfigProvider> configProviders) {
        this(payProperties, configProviders, Clock.systemDefaultZone());
    }

    public NamedMerchantRegistry(PayProperties payProperties,
                                 List<PayMerchantConfigProvider> configProviders,
                                 Clock clock) {
        this.payProperties = Objects.requireNonNull(payProperties, "PayProperties 不能为空");
        this.registryProperties = payProperties.getRegistry() != null
                ? payProperties.getRegistry()
                : new PayRegistryProperties();
        this.configProviders = configProviders != null
                ? configProviders.stream().filter(Objects::nonNull).toList()
                : Collections.emptyList();
        this.clock = clock != null ? clock : Clock.systemDefaultZone();

        int maxSize = this.registryProperties.getDynamicCacheMaxSize() > 0
                ? this.registryProperties.getDynamicCacheMaxSize()
                : 1024;
        this.dynamicWechatCache = new PayBoundedLruMap<>(maxSize);
        this.negativeWechatCache = new PayBoundedLruMap<>(maxSize);
        this.dynamicAlipayCache = new PayBoundedLruMap<>(maxSize);
        this.negativeAlipayCache = new PayBoundedLruMap<>(maxSize);
        initFromProperties();
    }

    /**
     * 从配置属性初始化多商户映射
     */
    private void initFromProperties() {
        // 1. 初始化微信商户
        if (payProperties.getWechat() != null) {
            String configuredDefault = normalizeKey(payProperties.getWechat().getDefaultMerchant());
            String defaultKey = configuredDefault != null ? configuredDefault : DEFAULT_KEY;
            this.defaultWechatKey = defaultKey;
            Map<String, WechatMerchantProperties> namedMerchants = payProperties.getWechat().getMerchants();
            if (namedMerchants != null && !namedMerchants.isEmpty()) {
                namedMerchants.forEach((key, merchant) -> {
                    String normalizedKey = normalizeKey(key);
                    if (normalizedKey != null && merchant != null) {
                        wechatMerchantMap.put(normalizedKey, merchant);
                        String mchId = normalizeKey(merchant.getMchId());
                        if (mchId != null) {
                            wechatMerchantMap.put(mchId, merchant);
                        }
                    }
                });
                this.defaultWechatMerchant = wechatMerchantMap.get(defaultKey);
                if (this.defaultWechatMerchant == null && isFallbackToDefault()) {
                    this.defaultWechatMerchant = namedMerchants.values().iterator().next();
                }
            }
        }

        // 2. 初始化支付宝应用
        if (payProperties.getAlipay() != null) {
            String configuredDefault = normalizeKey(payProperties.getAlipay().getDefaultApp());
            String defaultKey = configuredDefault != null ? configuredDefault : DEFAULT_KEY;
            this.defaultAlipayKey = defaultKey;
            Map<String, AlipayAppProperties> namedApps = payProperties.getAlipay().getApps();
            if (namedApps != null && !namedApps.isEmpty()) {
                namedApps.forEach((key, app) -> {
                    String normalizedKey = normalizeKey(key);
                    if (normalizedKey != null && app != null) {
                        alipayAppMap.put(normalizedKey, app);
                        String appId = normalizeKey(app.getAppId());
                        if (appId != null) {
                            alipayAppMap.put(appId, app);
                        }
                    }
                });
                this.defaultAlipayApp = alipayAppMap.get(defaultKey);
                if (this.defaultAlipayApp == null && isFallbackToDefault()) {
                    this.defaultAlipayApp = namedApps.values().iterator().next();
                }
            }
        }

        log.info("Initialized NamedMerchantRegistry with {} WeChat merchants and {} Alipay apps (fallbackToDefault={})",
                wechatMerchantMap.size(), alipayAppMap.size(), isFallbackToDefault());
    }

    /**
     * 是否允许未命中时回退到全局默认商户/应用
     *
     * @return true 允许回退默认商户，false 严格 Fail-Closed
     */
    public boolean isFallbackToDefault() {
        return registryProperties.isFallbackToDefault();
    }

    /**
     * 注册下游驱逐联动监听器（由模板/自动装配在构造期注册）
     *
     * @param listener 驱逐事件监听器
     */
    public void addEvictListener(Consumer<MerchantEvictEvent> listener) {
        if (listener != null) {
            evictListeners.add(listener);
        }
    }

    /**
     * 动态注册或更新微信商户配置
     *
     * @param key        商户配置键或商户号
     * @param properties 商户配置属性
     */
    public void registerWechatMerchant(String key, WechatMerchantProperties properties) {
        String normalizedKey = normalizeKey(key);
        if (normalizedKey == null || properties == null) {
            return;
        }
        WechatMerchantProperties previousStatic = wechatMerchantMap.put(normalizedKey, properties);
        CachedEntry<WechatMerchantProperties> previousDynamic = dynamicWechatCache.remove(normalizedKey);
        negativeWechatCache.remove(normalizedKey);
        if (DEFAULT_KEY.equalsIgnoreCase(normalizedKey)
                || (isFallbackToDefault() && defaultWechatMerchant == null)) {
            this.defaultWechatMerchant = properties;
            if (DEFAULT_KEY.equalsIgnoreCase(normalizedKey)) {
                this.defaultWechatKey = normalizedKey;
            }
        }
        WechatMerchantProperties snapshot = previousStatic != null
                ? previousStatic
                : (previousDynamic != null ? previousDynamic.value() : null);
        if (snapshot != null) {
            notifyEvictListeners(new MerchantEvictEvent(PayChannel.WECHAT_PAY, normalizedKey, snapshot, null, false));
        }
    }

    /**
     * 动态注册或更新支付宝应用配置
     *
     * @param key        应用配置键或 AppId
     * @param properties 应用配置属性
     */
    public void registerAlipayApp(String key, AlipayAppProperties properties) {
        String normalizedKey = normalizeKey(key);
        if (normalizedKey == null || properties == null) {
            return;
        }
        AlipayAppProperties previousStatic = alipayAppMap.put(normalizedKey, properties);
        CachedEntry<AlipayAppProperties> previousDynamic = dynamicAlipayCache.remove(normalizedKey);
        negativeAlipayCache.remove(normalizedKey);
        if (DEFAULT_KEY.equalsIgnoreCase(normalizedKey)
                || (isFallbackToDefault() && defaultAlipayApp == null)) {
            this.defaultAlipayApp = properties;
            if (DEFAULT_KEY.equalsIgnoreCase(normalizedKey)) {
                this.defaultAlipayKey = normalizedKey;
            }
        }
        AlipayAppProperties snapshot = previousStatic != null
                ? previousStatic
                : (previousDynamic != null ? previousDynamic.value() : null);
        if (snapshot != null) {
            notifyEvictListeners(new MerchantEvictEvent(PayChannel.ALIPAY, normalizedKey, null, snapshot, false));
        }
    }

    /**
     * 动态注销指定微信商户配置（同时清理静态注册、动态缓存与负缓存并联动驱逐下游缓存）
     *
     * @param key 商户配置键或商户号
     * @return 被注销的微信商户配置（优先返回静态配置，否则返回动态缓存快照；未找到返回 null）
     */
    public WechatMerchantProperties unregisterWechatMerchant(String key) {
        String normalizedKey = normalizeKey(key);
        if (normalizedKey == null) {
            return null;
        }
        WechatMerchantProperties removedStatic = wechatMerchantMap.remove(normalizedKey);
        if (removedStatic != null) {
            String aliasMchId = normalizeKey(removedStatic.getMchId());
            if (aliasMchId != null && !aliasMchId.equals(normalizedKey)) {
                wechatMerchantMap.remove(aliasMchId, removedStatic);
            }
        }
        CachedEntry<WechatMerchantProperties> removedDynamic = dynamicWechatCache.remove(normalizedKey);
        negativeWechatCache.remove(normalizedKey);
        if (removedStatic != null && removedStatic == this.defaultWechatMerchant) {
            this.defaultWechatMerchant = null;
        }
        WechatMerchantProperties snapshot = removedStatic != null
                ? removedStatic
                : (removedDynamic != null ? removedDynamic.value() : null);
        notifyEvictListeners(new MerchantEvictEvent(PayChannel.WECHAT_PAY, normalizedKey, snapshot, null, false));
        return snapshot;
    }

    /**
     * 动态注销指定支付宝应用配置（同时清理静态注册、动态缓存与负缓存并联动驱逐下游缓存）
     *
     * @param key 应用配置键或 AppId
     * @return 被注销的支付宝应用配置（优先返回静态配置，否则返回动态缓存快照；未找到返回 null）
     */
    public AlipayAppProperties unregisterAlipayApp(String key) {
        String normalizedKey = normalizeKey(key);
        if (normalizedKey == null) {
            return null;
        }
        AlipayAppProperties removedStatic = alipayAppMap.remove(normalizedKey);
        if (removedStatic != null) {
            String aliasAppId = normalizeKey(removedStatic.getAppId());
            if (aliasAppId != null && !aliasAppId.equals(normalizedKey)) {
                alipayAppMap.remove(aliasAppId, removedStatic);
            }
        }
        CachedEntry<AlipayAppProperties> removedDynamic = dynamicAlipayCache.remove(normalizedKey);
        negativeAlipayCache.remove(normalizedKey);
        if (removedStatic != null && removedStatic == this.defaultAlipayApp) {
            this.defaultAlipayApp = null;
        }
        AlipayAppProperties snapshot = removedStatic != null
                ? removedStatic
                : (removedDynamic != null ? removedDynamic.value() : null);
        notifyEvictListeners(new MerchantEvictEvent(PayChannel.ALIPAY, normalizedKey, null, snapshot, false));
        return snapshot;
    }

    /**
     * 按规范逻辑键热驱逐微信与支付宝动态缓存及负缓存（保留 YAML 静态配置并联动清理模板/证书/公钥缓存）
     *
     * @param key 商户或应用逻辑键
     */
    public void evict(String key) {
        evictWechatMerchant(key);
        evictAlipayApp(key);
    }

    /**
     * 按规范逻辑键热驱逐微信动态缓存及负缓存（保留静态配置并联动清理微信模板/自动证书/公钥缓存）
     *
     * @param key 微信商户逻辑键
     */
    public void evictWechatMerchant(String key) {
        String normalizedKey = normalizeKey(key);
        if (normalizedKey == null) {
            return;
        }
        CachedEntry<WechatMerchantProperties> removedDynamic = dynamicWechatCache.remove(normalizedKey);
        negativeWechatCache.remove(normalizedKey);
        WechatMerchantProperties snapshot = removedDynamic != null
                ? removedDynamic.value()
                : wechatMerchantMap.get(normalizedKey);
        notifyEvictListeners(new MerchantEvictEvent(PayChannel.WECHAT_PAY, normalizedKey, snapshot, null, false));
    }

    /**
     * 按规范逻辑键热驱逐支付宝动态缓存及负缓存（保留静态配置并联动清理支付宝模板/公钥缓存）
     *
     * @param key 支付宝应用逻辑键
     */
    public void evictAlipayApp(String key) {
        String normalizedKey = normalizeKey(key);
        if (normalizedKey == null) {
            return;
        }
        CachedEntry<AlipayAppProperties> removedDynamic = dynamicAlipayCache.remove(normalizedKey);
        negativeAlipayCache.remove(normalizedKey);
        AlipayAppProperties snapshot = removedDynamic != null
                ? removedDynamic.value()
                : alipayAppMap.get(normalizedKey);
        notifyEvictListeners(new MerchantEvictEvent(PayChannel.ALIPAY, normalizedKey, null, snapshot, false));
    }

    /**
     * 全量清空所有动态缓存与负缓存（保留 YAML 静态配置并联动清理全量下游客户端/证书/公钥缓存）
     */
    public void evictAll() {
        dynamicWechatCache.clear();
        negativeWechatCache.clear();
        dynamicAlipayCache.clear();
        negativeAlipayCache.clear();
        notifyEvictListeners(new MerchantEvictEvent(null, null, null, null, true));
    }

    /**
     * 获取指定配置键对应的微信商户配置（静态命中优先，未命中时触发 {@link PayMerchantConfigProvider} 懒加载）
     *
     * @param key 商户键或商户号
     * @return 商户配置属性，若未配置返回 null
     */
    public WechatMerchantProperties getWechatMerchant(String key) {
        String normalizedKey = normalizeKey(key);
        if (normalizedKey == null) {
            return null;
        }
        return findOrLoadWechatMerchant(normalizedKey);
    }

    /**
     * 获取指定配置键对应的支付宝应用配置（静态命中优先，未命中时触发 {@link PayMerchantConfigProvider} 懒加载）
     *
     * @param key 应用键或 AppId
     * @return 应用配置属性，若未配置返回 null
     */
    public AlipayAppProperties getAlipayApp(String key) {
        String normalizedKey = normalizeKey(key);
        if (normalizedKey == null) {
            return null;
        }
        return findOrLoadAlipayApp(normalizedKey);
    }

    /**
     * 三级级联解析当前生效的微信商户配置
     * <ol>
     *     <li>方法参数显式传入的 explicitMerchantIdOrKey（最高优先级）；</li>
     *     <li>线程级上下文 {@link PayContextHolder#getMerchantId()}（包含租户级级联回退）；</li>
     *     <li>默认微信商户配置（仅当 {@code fallbackToDefault=true} 时生效）。</li>
     * </ol>
     *
     * @param explicitMerchantIdOrKey 显式商户标识（可为 null/空串）
     * @return 解析出的可用商户配置
     * @throws PayException 当所有级联均未匹配到任何有效商户时抛出
     */
    public WechatMerchantProperties resolveWechatMerchant(String explicitMerchantIdOrKey) {
        return resolveWechatMerchantDetail(explicitMerchantIdOrKey).properties();
    }

    /**
     * 三级级联解析当前生效的微信商户配置及其规范缓存路由键
     *
     * @param explicitMerchantIdOrKey 显式商户标识（可为 null/空串）
     * @return 包含规范路由键与商户配置的结果快照
     * @throws PayException 当所有级联均未匹配到任何有效商户时抛出
     */
    public ResolvedMerchant<WechatMerchantProperties> resolveWechatMerchantDetail(String explicitMerchantIdOrKey) {
        // 1. 显式参数优先
        String explicitKey = normalizeKey(explicitMerchantIdOrKey);
        if (explicitKey != null) {
            WechatMerchantProperties merchant = findOrLoadWechatMerchant(explicitKey);
            if (merchant != null) {
                return new ResolvedMerchant<>(explicitKey, merchant);
            }
            if (isFallbackToDefault()
                    && defaultWechatMerchant != null
                    && explicitKey.equals(normalizeKey(defaultWechatMerchant.getMchId()))) {
                return new ResolvedMerchant<>(explicitKey, defaultWechatMerchant);
            }
            throw new PayException(PayResultCode.PAY_MERCHANT_NOT_CONFIGURED,
                    "未配置指定微信商户: [" + explicitKey + "]");
        }

        // 2. 线程上下文或租户上下文匹配
        String contextKey = normalizeKey(PayContextHolder.getMerchantId());
        if (contextKey != null) {
            WechatMerchantProperties merchant = findOrLoadWechatMerchant(contextKey);
            if (merchant != null) {
                return new ResolvedMerchant<>(contextKey, merchant);
            }
            if (!isFallbackToDefault()) {
                throw new PayException(PayResultCode.PAY_MERCHANT_NOT_CONFIGURED,
                        "上下文指定微信商户未配置或已停用，禁止回退默认商户: [" + contextKey + "]");
            }
        }

        // 3. 兜底回退到默认微信商户（仅 fallbackToDefault=true 时允许）
        if (isFallbackToDefault() && defaultWechatMerchant != null) {
            String fallbackKey = defaultWechatKey != null
                    ? defaultWechatKey
                    : normalizeKey(defaultWechatMerchant.getMchId());
            return new ResolvedMerchant<>(fallbackKey != null ? fallbackKey : DEFAULT_KEY, defaultWechatMerchant);
        }

        throw new PayException(PayResultCode.PAY_MERCHANT_NOT_CONFIGURED,
                isFallbackToDefault()
                        ? "未找到有效微信商户配置，请检查 ateng.boot.pay.wechat.merchants 或上下文设置"
                        : "未指定微信商户或上下文未命中，已开启防串户阻断默认商户回退");
    }

    /**
     * 三级级联解析当前生效的支付宝应用配置
     * <ol>
     *     <li>方法参数显式传入的 explicitAppIdOrKey（最高优先级）；</li>
     *     <li>线程级上下文 {@link PayContextHolder#getAppId()}（包含租户级级联回退）；</li>
     *     <li>默认支付宝应用配置（仅当 {@code fallbackToDefault=true} 时生效）。</li>
     * </ol>
     *
     * @param explicitAppIdOrKey 显式应用标识（可为 null/空串）
     * @return 解析出的可用应用配置
     * @throws PayException 当所有级联均未匹配到任何有效应用时抛出
     */
    public AlipayAppProperties resolveAlipayApp(String explicitAppIdOrKey) {
        return resolveAlipayAppDetail(explicitAppIdOrKey).properties();
    }

    /**
     * 三级级联解析当前生效的支付宝应用配置及其规范缓存路由键
     *
     * @param explicitAppIdOrKey 显式应用标识（可为 null/空串）
     * @return 包含规范路由键与应用配置的结果快照
     * @throws PayException 当所有级联均未匹配到任何有效应用时抛出
     */
    public ResolvedMerchant<AlipayAppProperties> resolveAlipayAppDetail(String explicitAppIdOrKey) {
        // 1. 显式参数优先
        String explicitKey = normalizeKey(explicitAppIdOrKey);
        if (explicitKey != null) {
            AlipayAppProperties app = findOrLoadAlipayApp(explicitKey);
            if (app != null) {
                return new ResolvedMerchant<>(explicitKey, app);
            }
            if (isFallbackToDefault()
                    && defaultAlipayApp != null
                    && explicitKey.equals(normalizeKey(defaultAlipayApp.getAppId()))) {
                return new ResolvedMerchant<>(explicitKey, defaultAlipayApp);
            }
            throw new PayException(PayResultCode.PAY_MERCHANT_NOT_CONFIGURED,
                    "未配置指定支付宝应用: [" + explicitKey + "]");
        }

        // 2. 线程上下文或租户上下文匹配
        String contextKey = normalizeKey(PayContextHolder.getAppId());
        if (contextKey != null) {
            AlipayAppProperties app = findOrLoadAlipayApp(contextKey);
            if (app != null) {
                return new ResolvedMerchant<>(contextKey, app);
            }
            if (!isFallbackToDefault()) {
                throw new PayException(PayResultCode.PAY_MERCHANT_NOT_CONFIGURED,
                        "上下文指定支付宝应用未配置或已停用，禁止回退默认应用: [" + contextKey + "]");
            }
        }

        // 3. 兜底回退到默认支付宝应用（仅 fallbackToDefault=true 时允许）
        if (isFallbackToDefault() && defaultAlipayApp != null) {
            String fallbackKey = defaultAlipayKey != null
                    ? defaultAlipayKey
                    : normalizeKey(defaultAlipayApp.getAppId());
            return new ResolvedMerchant<>(fallbackKey != null ? fallbackKey : DEFAULT_KEY, defaultAlipayApp);
        }

        throw new PayException(PayResultCode.PAY_MERCHANT_NOT_CONFIGURED,
                isFallbackToDefault()
                        ? "未找到有效支付宝应用配置，请检查 ateng.boot.pay.alipay.apps 或上下文设置"
                        : "未指定支付宝应用或上下文未命中，已开启防串户阻断默认应用回退");
    }

    /**
     * 是否存在指定微信商户配置（包含静态注册与可懒加载动态配置）
     */
    public boolean hasWechatMerchant(String key) {
        return getWechatMerchant(key) != null;
    }

    /**
     * 是否存在指定支付宝应用配置（包含静态注册与可懒加载动态配置）
     */
    public boolean hasAlipayApp(String key) {
        return getAlipayApp(key) != null;
    }

    /**
     * 获取只读静态微信商户映射表
     */
    public Map<String, WechatMerchantProperties> getWechatMerchantMap() {
        return Collections.unmodifiableMap(wechatMerchantMap);
    }

    /**
     * 获取只读静态支付宝应用映射表
     */
    public Map<String, AlipayAppProperties> getAlipayAppMap() {
        return Collections.unmodifiableMap(alipayAppMap);
    }

    /**
     * 获取当前动态缓存的微信商户条目数
     */
    public int dynamicWechatSize() {
        return dynamicWechatCache.size();
    }

    /**
     * 获取当前动态缓存的支付宝应用条目数
     */
    public int dynamicAlipaySize() {
        return dynamicAlipayCache.size();
    }

    public WechatMerchantProperties getDefaultWechatMerchant() {
        return defaultWechatMerchant;
    }

    public AlipayAppProperties getDefaultAlipayApp() {
        return defaultAlipayApp;
    }

    private WechatMerchantProperties findOrLoadWechatMerchant(String key) {
        return findOrLoad(
                PayChannel.WECHAT_PAY,
                key,
                wechatMerchantMap,
                dynamicWechatCache,
                negativeWechatCache,
                provider -> provider.loadWechatMerchant(key)
        );
    }

    private AlipayAppProperties findOrLoadAlipayApp(String key) {
        return findOrLoad(
                PayChannel.ALIPAY,
                key,
                alipayAppMap,
                dynamicAlipayCache,
                negativeAlipayCache,
                provider -> provider.loadAlipayApp(key)
        );
    }

    private <T> T findOrLoad(PayChannel channel,
                             String key,
                             ConcurrentHashMap<String, T> staticMap,
                             PayBoundedLruMap<String, CachedEntry<T>> dynamicCache,
                             PayBoundedLruMap<String, Long> negativeCache,
                             Function<PayMerchantConfigProvider, Optional<T>> loader) {
        // 1. 静态配置快路径
        T staticValue = staticMap.get(key);
        if (staticValue != null) {
            return staticValue;
        }
        if (configProviders.isEmpty()) {
            return null;
        }

        long positiveTtlMillis = toPositiveMillis(registryProperties.getDynamicCacheTtl());
        long negativeTtlMillis = toPositiveMillis(registryProperties.getNegativeCacheTtl());
        boolean cacheEnabled = registryProperties.isDynamicCacheEnabled();

        // 2. 动态缓存与负缓存无 Single-Flight 快路径检查
        if (cacheEnabled) {
            T cached = readPositiveCache(dynamicCache, key, clock.millis(), positiveTtlMillis);
            if (cached != null) {
                return cached;
            }
            if (negativeTtlMillis > 0 && isNegativelyCached(negativeCache, key, clock.millis(), negativeTtlMillis)) {
                return null;
            }
        }

        // 3. Single-Flight 按渠道+逻辑键加锁，杜绝并发缓存击穿
        String lockKey = channel.name() + ":" + key;
        RefCountedLock lockHolder = acquireLoadingLock(lockKey);
        lockHolder.lock.lock();
        try {
            // Double-Check 静态与动态/负缓存
            T recheckedStatic = staticMap.get(key);
            if (recheckedStatic != null) {
                return recheckedStatic;
            }
            if (cacheEnabled) {
                T recheckedDynamic = readPositiveCache(dynamicCache, key, clock.millis(), positiveTtlMillis);
                if (recheckedDynamic != null) {
                    return recheckedDynamic;
                }
                if (negativeTtlMillis > 0 && isNegativelyCached(negativeCache, key, clock.millis(), negativeTtlMillis)) {
                    return null;
                }
            }

            T loaded = invokeProviders(channel, key, loader);
            long storeTime = clock.millis();
            if (loaded != null) {
                if (cacheEnabled) {
                    dynamicCache.withLock(view -> {
                        view.put(key, new CachedEntry<>(loaded, storeTime),
                                entry -> isExpired(entry.loadedAtMillis(), storeTime, positiveTtlMillis));
                        return null;
                    });
                    negativeCache.remove(key);
                }
                return loaded;
            }

            if (cacheEnabled && negativeTtlMillis > 0) {
                negativeCache.withLock(view -> {
                    view.put(key, storeTime,
                            loadedAt -> isExpired(loadedAt, storeTime, negativeTtlMillis));
                    return null;
                });
            }
            return null;
        } finally {
            if (lockHolder.lock.isHeldByCurrentThread()) {
                lockHolder.lock.unlock();
            }
            releaseLoadingLock(lockKey, lockHolder);
        }
    }

    private <T> T readPositiveCache(PayBoundedLruMap<String, CachedEntry<T>> cache,
                                    String key,
                                    long nowMillis,
                                    long ttlMillis) {
        return cache.withLock(view -> {
            CachedEntry<T> entry = view.get(key);
            if (entry == null) {
                return null;
            }
            if (isExpired(entry.loadedAtMillis(), nowMillis, ttlMillis)) {
                view.remove(key);
                return null;
            }
            return entry.value();
        });
    }

    private boolean isNegativelyCached(PayBoundedLruMap<String, Long> negativeCache,
                                       String key,
                                       long nowMillis,
                                       long negativeTtlMillis) {
        return negativeCache.withLock(view -> {
            Long cachedAt = view.get(key);
            if (cachedAt == null) {
                return false;
            }
            if (isExpired(cachedAt, nowMillis, negativeTtlMillis)) {
                view.remove(key);
                return false;
            }
            return true;
        });
    }

    private <T> T invokeProviders(PayChannel channel,
                                  String key,
                                  Function<PayMerchantConfigProvider, Optional<T>> loader) {
        for (PayMerchantConfigProvider provider : configProviders) {
            try {
                Optional<T> result = loader.apply(provider);
                if (result != null && result.isPresent()) {
                    return result.get();
                }
            } catch (PayException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new PayException(PayResultCode.PAY_MERCHANT_NOT_CONFIGURED,
                        "动态加载 " + channel.name() + " 商户配置失败: [" + key + "]", e);
            }
        }
        return null;
    }

    private RefCountedLock acquireLoadingLock(String lockKey) {
        return loadingLocks.compute(lockKey, (k, existing) -> {
            RefCountedLock lock = existing != null ? existing : new RefCountedLock();
            lock.refs.incrementAndGet();
            return lock;
        });
    }

    private void releaseLoadingLock(String lockKey, RefCountedLock lockHolder) {
        if (lockHolder.refs.decrementAndGet() <= 0) {
            loadingLocks.computeIfPresent(lockKey, (k, current) ->
                    (current == lockHolder && current.refs.get() <= 0) ? null : current);
        }
    }

    private void notifyEvictListeners(MerchantEvictEvent event) {
        for (Consumer<MerchantEvictEvent> listener : evictListeners) {
            try {
                listener.accept(event);
            } catch (Exception ex) {
                log.warn("Failed to notify merchant evict listener for key [{}]: {}",
                        event.merchantKey(), ex.getMessage());
            }
        }
    }

    private static boolean isExpired(long loadedAtMillis, long nowMillis, long ttlMillis) {
        return ttlMillis > 0 && (nowMillis - loadedAtMillis) >= ttlMillis;
    }

    private static long toPositiveMillis(Duration duration) {
        if (duration == null || duration.isNegative() || duration.isZero()) {
            return 0L;
        }
        return duration.toMillis();
    }

    private static String normalizeKey(String key) {
        if (key == null) {
            return null;
        }
        String trimmed = key.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private record CachedEntry<T>(T value, long loadedAtMillis) {
    }

    private static final class RefCountedLock {
        private final ReentrantLock lock = new ReentrantLock();
        private final AtomicInteger refs = new AtomicInteger(0);
    }

    /**
     * 解析后的商户/应用配置与规范缓存路由键快照
     *
     * @param resolvedKey 规范路由键（用于模板客户端精准隔离缓存与按键驱逐）
     * @param properties  解析出的配置属性
     * @param <T>         配置属性类型
     */
    public record ResolvedMerchant<T>(String resolvedKey, T properties) {
    }
}
