package io.github.atengk.boot.notification.channel;

import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.notification.event.NotificationChannelEvictEvent;
import io.github.atengk.boot.notification.exception.NotificationException;
import io.github.atengk.boot.notification.exception.NotificationResultCode;
import io.github.atengk.boot.notification.properties.NotificationRegistryProperties;
import io.github.atengk.boot.notification.support.NotificationBoundedLruMap;
import io.github.atengk.boot.notification.util.NotificationDesensitizeUtil;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 协同通知多命名渠道动静隔离注册中心与动态缓存容器
 * <p>
 * 静态注册渠道（{@link #register} / {@link #getAll} / {@link #size}）与 {@link NotificationChannelProvider}
 * 动态加载缓存物理隔离：动态缓存基于 {@link NotificationBoundedLruMap}（{@code ReentrantLock}）实现有界 LRU 与
 * TTL 惰性过期淘汰，杜绝多租户高频切换导致内存泄漏及健康探针泄露；并提供本地与集群广播联动的动态驱逐能力。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-23
 */
@Slf4j
public class NotificationChannelRegistry {

    public static final String DEFAULT_CHANNEL_KEY = "default";

    private final ConcurrentMap<String, NotificationChannel> channels = new ConcurrentHashMap<>();
    private final List<NotificationChannelProvider> channelProviders = new CopyOnWriteArrayList<>();
    private final List<NotificationChannelResolver> channelResolvers = new CopyOnWriteArrayList<>();

    @Getter
    private final NotificationRegistryProperties registryProperties;
    private final Clock clock;
    private final NotificationBoundedLruMap<String, CachedDynamicChannel> dynamicCache;

    @Setter
    private ApplicationEventPublisher eventPublisher;

    /**
     * 默认渠道标识名称
     */
    @Getter
    @Setter
    private String defaultChannelName;

    public NotificationChannelRegistry() {
        this(null, null, Clock.systemDefaultZone());
    }

    public NotificationChannelRegistry(String defaultChannelName) {
        this(defaultChannelName, null, Clock.systemDefaultZone());
    }

    public NotificationChannelRegistry(String defaultChannelName, NotificationRegistryProperties registryProperties) {
        this(defaultChannelName, registryProperties, Clock.systemDefaultZone());
    }

    public NotificationChannelRegistry(String defaultChannelName,
                                       NotificationRegistryProperties registryProperties,
                                       Clock clock) {
        this.defaultChannelName = defaultChannelName;
        this.registryProperties = registryProperties != null ? registryProperties : new NotificationRegistryProperties();
        this.clock = clock != null ? clock : Clock.systemDefaultZone();
        int maxSize = this.registryProperties.getDynamicCacheMaxSize() > 0
                ? this.registryProperties.getDynamicCacheMaxSize()
                : NotificationBoundedLruMap.DEFAULT_MAX_ENTRIES;
        this.dynamicCache = new NotificationBoundedLruMap<>(maxSize);
    }

    /**
     * 注册静态渠道配置（同名覆盖更新时触发本地驱逐事件通知驱动清理定制客户端缓存）
     *
     * @param channel 渠道配置对象
     */
    public void register(NotificationChannel channel) {
        BusinessAssert.notNull(channel, "待注册的渠道配置不能为 null");
        String name = channel.getName();
        NotificationChannel previous = channels.put(name, channel);
        CachedDynamicChannel previousDynamic = dynamicCache.remove(name);
        NotificationChannel evicted = previous != null
                ? previous
                : (previousDynamic != null ? previousDynamic.channel() : null);
        if (evicted != null && eventPublisher != null) {
            eventPublisher.publishEvent(new NotificationChannelEvictEvent(
                    this, name, evicted, false, false, false));
        }
        if (log.isDebugEnabled()) {
            log.debug("Registered static notification channel: name={}, platform={}, webhook={}",
                    name, channel.getPlatform(), NotificationDesensitizeUtil.maskWebhook(channel.getWebhook()));
        }
    }

    /**
     * 驱逐注销指定静态渠道配置（同步清理同名动态缓存残留）
     *
     * @param channelName 待注销的渠道标识名称
     * @return 被移除的静态渠道配置对象；若原本不存在静态池则返回 null
     */
    public NotificationChannel unregister(String channelName) {
        if (channelName == null || channelName.isBlank()) {
            return null;
        }
        String trimmed = channelName.trim();
        NotificationChannel removed = channels.remove(trimmed);
        CachedDynamicChannel removedDynamic = dynamicCache.remove(trimmed);
        NotificationChannel evicted = removed != null
                ? removed
                : (removedDynamic != null ? removedDynamic.channel() : null);
        if (evicted != null) {
            if (log.isDebugEnabled()) {
                log.debug("Unregistered notification channel: name={}", trimmed);
            }
            if (eventPublisher != null) {
                eventPublisher.publishEvent(new NotificationChannelEvictEvent(
                        this, trimmed, evicted, false, false, false));
            }
        }
        return removed;
    }

    /**
     * 获取指定渠道配置
     * 优先命中静态配置渠道；若未显式传入渠道名称或传入 "default"，依次通过动态解析器 SPI 与默认渠道推导；
     * 未命中静态池时检索有界 LRU+TTL 动态缓存，过期或未命中则通过 {@link NotificationChannelProvider} 懒加载并写入动态缓存
     *
     * @param channelName 渠道标识名称（可为 null 或 "default"）
     * @return 匹配的渠道运行时配置
     * @throws NotificationException 若渠道不存在或未配置
     */
    public NotificationChannel get(String channelName) {
        String targetName = channelName != null ? channelName.trim() : null;

        // 1. 若入参为空或为 "default"，先通过解析器 SPI 动态推导，否则回退默认渠道
        if (targetName == null || targetName.isEmpty() || DEFAULT_CHANNEL_KEY.equalsIgnoreCase(targetName)) {
            targetName = resolveDynamicChannel();
            if (targetName == null || targetName.isEmpty() || DEFAULT_CHANNEL_KEY.equalsIgnoreCase(targetName)) {
                targetName = this.defaultChannelName;
            }
        }

        if (targetName == null || targetName.isBlank()) {
            throw new NotificationException(NotificationResultCode.NOTIFICATION_CHANNEL_NOT_FOUND,
                    "未配置默认通知渠道且未显式指定目标渠道");
        }

        // 2. 优先检索静态配置渠道池（永不因 LRU/TTL 失效）
        NotificationChannel staticChannel = channels.get(targetName);
        if (staticChannel != null) {
            return staticChannel;
        }

        // 3. 检索有界 LRU + TTL 动态缓存
        if (registryProperties.isDynamicCacheEnabled()) {
            NotificationChannel cached = getLiveDynamic(targetName);
            if (cached != null) {
                return cached;
            }
        }

        // 4. 动态缓存未命中或已过期时，通过 NotificationChannelProvider SPI 懒加载（不写入静态池，不做负缓存）
        for (NotificationChannelProvider provider : channelProviders) {
            try {
                NotificationChannel loaded = provider.loadChannel(targetName);
                if (loaded != null) {
                    if (registryProperties.isDynamicCacheEnabled()) {
                        long ttlMillis = resolveTtlMillis();
                        long storeTime = clock.millis();
                        dynamicCache.put(targetName, new CachedDynamicChannel(loaded, storeTime),
                                entry -> isEntryExpired(entry, storeTime, ttlMillis));
                    }
                    return loaded;
                }
            } catch (Exception ex) {
                log.warn("Failed to load notification channel [{}] from provider [{}]: {}",
                        targetName, provider.getClass().getName(), ex.getMessage(), ex);
            }
        }

        throw new NotificationException(NotificationResultCode.NOTIFICATION_CHANNEL_NOT_FOUND,
                "未找到名为 [" + targetName + "] 的通知渠道配置");
    }

    /**
     * 检查当前缓存容器是否持有指定渠道（涵盖静态渠道池与未过期的动态渠道缓存）
     *
     * @param channelName 渠道名称
     * @return true 若存在于静态池或未过期的动态缓存中
     */
    public boolean has(String channelName) {
        if (channelName == null || channelName.isBlank()) {
            return false;
        }
        String trimmed = channelName.trim();
        if (channels.containsKey(trimmed)) {
            return true;
        }
        if (!registryProperties.isDynamicCacheEnabled()) {
            return false;
        }
        return getLiveDynamic(trimmed) != null;
    }

    /**
     * 获取所有静态已注册渠道的不可变只读视图（严格隔离动态缓存，供健康探针等只读运维巡检使用）
     *
     * @return 静态渠道配置不可变映射表
     */
    public Map<String, NotificationChannel> getAll() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(channels));
    }

    /**
     * 精准驱逐指定动态渠道缓存，并发布带集群广播标识的驱逐事件联动清理驱动定制客户端及远端节点缓存
     *
     * @param channelName 待驱逐渠道名称
     * @return 被移除的动态渠道实例，若未缓存返回 null
     */
    public NotificationChannel evictDynamic(String channelName) {
        if (channelName == null || channelName.isBlank()) {
            return null;
        }
        String trimmed = channelName.trim();
        CachedDynamicChannel removedEntry = dynamicCache.remove(trimmed);
        NotificationChannel removed = removedEntry != null ? removedEntry.channel() : null;
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new NotificationChannelEvictEvent(
                    this, trimmed, removed, false, false, true));
        }
        return removed;
    }

    /**
     * 全量清空所有动态渠道缓存，并发布带集群广播标识的全量驱逐事件同步远端节点
     */
    public void evictAllDynamic() {
        dynamicCache.clear();
        if (eventPublisher != null) {
            eventPublisher.publishEvent(new NotificationChannelEvictEvent(
                    this, null, null, true, false, true));
        }
    }

    /**
     * 仅清理本节点动态缓存中指定渠道（用于响应远端集群广播，避免二次广播风暴）
     *
     * @param channelName 待驱逐渠道名称
     * @return 被移除的动态渠道实例，若不存在返回 null
     */
    public NotificationChannel evictLocalDynamic(String channelName) {
        if (channelName == null || channelName.isBlank()) {
            return null;
        }
        CachedDynamicChannel removed = dynamicCache.remove(channelName.trim());
        return removed != null ? removed.channel() : null;
    }

    /**
     * 仅清空本节点全量动态缓存（用于响应远端集群广播，避免二次广播风暴）
     */
    public void evictAllLocalDynamic() {
        dynamicCache.clear();
    }

    /**
     * 清空当前所有静态与动态渠道配置，并按静态渠道逐条发布本地驱逐事件清理下游缓存
     */
    public void clear() {
        dynamicCache.clear();
        if (channels.isEmpty()) {
            return;
        }
        for (String name : new ArrayList<>(channels.keySet())) {
            NotificationChannel removed = channels.remove(name);
            if (removed != null && eventPublisher != null) {
                eventPublisher.publishEvent(new NotificationChannelEvictEvent(
                        this, name, removed, false, false, false));
            }
        }
    }

    /**
     * 当前已注册的静态渠道数量（不包含动态缓存条目）
     *
     * @return 静态渠道总数
     */
    public int size() {
        return channels.size();
    }

    /**
     * 获取当前未过期的动态渠道缓存条目数
     *
     * @return 活跃动态缓存条目数
     */
    public int dynamicSize() {
        if (!registryProperties.isDynamicCacheEnabled()) {
            return 0;
        }
        long ttlMillis = resolveTtlMillis();
        long now = clock.millis();
        return dynamicCache.withLock(view -> {
            if (ttlMillis > 0L) {
                view.purgeExpired(entry -> isEntryExpired(entry, now, ttlMillis));
            }
            return view.size();
        });
    }

    /**
     * 添加外部渠道动态供给器
     *
     * @param provider 渠道供给器 SPI
     */
    public void addProvider(NotificationChannelProvider provider) {
        if (provider != null) {
            channelProviders.add(provider);
        }
    }

    /**
     * 移除指定的外部渠道动态供给器
     *
     * @param provider 渠道供给器 SPI
     */
    public void removeProvider(NotificationChannelProvider provider) {
        if (provider != null) {
            channelProviders.remove(provider);
        }
    }

    /**
     * 添加动态渠道路由解析器
     *
     * @param resolver 路由解析器 SPI
     */
    public void addResolver(NotificationChannelResolver resolver) {
        if (resolver != null) {
            channelResolvers.add(resolver);
        }
    }

    /**
     * 移除指定的动态渠道路由解析器
     *
     * @param resolver 路由解析器 SPI
     */
    public void removeResolver(NotificationChannelResolver resolver) {
        if (resolver != null) {
            channelResolvers.remove(resolver);
        }
    }

    /**
     * 执行动态渠道路由解析（遍历所有挂载的 NotificationChannelResolver SPI）
     *
     * @return 解析到的有效渠道名称，若无解析器匹配则返回 null
     */
    public String resolveDynamicChannel() {
        for (NotificationChannelResolver resolver : channelResolvers) {
            try {
                String resolved = resolver.resolveChannel();
                if (resolved != null && !resolved.isBlank()) {
                    return resolved.trim();
                }
            } catch (Exception ex) {
                log.warn("Failed to resolve channel from resolver [{}]: {}",
                        resolver.getClass().getName(), ex.getMessage(), ex);
            }
        }
        return null;
    }

    private NotificationChannel getLiveDynamic(String targetName) {
        long ttlMillis = resolveTtlMillis();
        long now = clock.millis();
        ExpiredChannelHolder expiredHolder = new ExpiredChannelHolder();
        NotificationChannel hit = dynamicCache.withLock(view -> {
            CachedDynamicChannel entry = view.get(targetName);
            if (entry == null) {
                return null;
            }
            if (isEntryExpired(entry, now, ttlMillis)) {
                view.remove(targetName);
                expiredHolder.evicted = entry.channel();
                return null;
            }
            return entry.channel();
        });
        if (expiredHolder.evicted != null && eventPublisher != null) {
            eventPublisher.publishEvent(new NotificationChannelEvictEvent(
                    this, targetName, expiredHolder.evicted, false, false, false));
        }
        return hit;
    }

    private long resolveTtlMillis() {
        Duration ttl = registryProperties.getDynamicCacheTtl();
        return (ttl != null && !ttl.isNegative() && !ttl.isZero()) ? ttl.toMillis() : 0L;
    }

    private boolean isEntryExpired(CachedDynamicChannel entry, long nowMillis, long ttlMillis) {
        return entry == null || (ttlMillis > 0L && (nowMillis - entry.loadedAtMillis()) >= ttlMillis);
    }

    private record CachedDynamicChannel(NotificationChannel channel, long loadedAtMillis) {
    }

    private static final class ExpiredChannelHolder {
        private NotificationChannel evicted;
    }
}
