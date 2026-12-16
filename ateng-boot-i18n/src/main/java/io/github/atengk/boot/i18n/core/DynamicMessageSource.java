package io.github.atengk.boot.i18n.core;

import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.i18n.cache.I18nL2CacheStore;
import io.github.atengk.boot.i18n.exception.I18nResultCode;
import io.github.atengk.boot.i18n.properties.I18nProperties;
import io.github.atengk.boot.i18n.spi.I18nMessageLoader;
import io.github.atengk.boot.i18n.spi.I18nScopeResolver;
import io.github.atengk.boot.i18n.spi.NoOpI18nMessageLoader;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.HierarchicalMessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.AbstractMessageSource;
import org.springframework.util.StringUtils;

import java.text.MessageFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 动态多作用域分级消息源内核
 * <p>
 * 继承 {@link AbstractMessageSource}（实现 {@link HierarchicalMessageSource}），
 * 按 {@link I18nScopeResolver} 返回的作用域优先级顺序逐层探测独立的 {@code (scope, locale)} L1 有界本地缓存与外部加载器，
 * 全部动态作用域均未命中时平滑委托父级静态 {@code MessageSource}（如 {@code ResourceBundleMessageSource}）兜底；
 * 内置空集合哨兵防穿透与分段 {@link ReentrantLock} 单飞防击穿，确保高并发及虚拟线程环境下稳定运行。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Slf4j
public class DynamicMessageSource extends AbstractMessageSource {

    private static final int LOCK_STRIPE_COUNT = 64;
    private static final int MAX_EPOCH_TRACKED_KEYS = 256;

    private final I18nMessageLoader messageLoader;
    private final I18nScopeResolver scopeResolver;
    private final I18nProperties properties;
    private final I18nL2CacheStore l2CacheStore;
    private final String defaultScope;

    private final ConcurrentLruCache<CacheKey, BucketEntry> l1Cache;
    private final ReentrantLock[] stripeLocks;

    private final AtomicLong globalEpoch = new AtomicLong(0L);
    private final ConcurrentHashMap<String, AtomicLong> scopeEpochs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicLong> localeEpochs = new ConcurrentHashMap<>();

    public DynamicMessageSource(I18nMessageLoader messageLoader,
                                I18nScopeResolver scopeResolver,
                                I18nProperties properties) {
        this(messageLoader, scopeResolver, properties, null);
    }

    public DynamicMessageSource(I18nMessageLoader messageLoader,
                                I18nScopeResolver scopeResolver,
                                I18nProperties properties,
                                I18nL2CacheStore l2CacheStore) {
        this.properties = properties != null ? properties : new I18nProperties();
        this.defaultScope = normalizeScopeToken(this.properties.getDefaultScope()) != null
                ? normalizeScopeToken(this.properties.getDefaultScope())
                : I18nScopeResolver.DEFAULT_SCOPE;
        this.messageLoader = messageLoader != null ? messageLoader : new NoOpI18nMessageLoader();
        this.scopeResolver = scopeResolver != null ? scopeResolver : I18nScopeResolver.single(this.defaultScope);
        this.l2CacheStore = l2CacheStore;

        I18nProperties.CacheProperties cacheProps = this.properties.getCache();
        int maxEntries = (cacheProps != null && cacheProps.getL1MaxEntries() > 0) ? cacheProps.getL1MaxEntries() : 1024;
        Duration l1Ttl = (cacheProps != null && cacheProps.getL1Ttl() != null && !cacheProps.getL1Ttl().isNegative())
                ? cacheProps.getL1Ttl()
                : Duration.ofMinutes(10);
        this.l1Cache = new ConcurrentLruCache<>(maxEntries, l1Ttl);

        this.stripeLocks = new ReentrantLock[LOCK_STRIPE_COUNT];
        for (int i = 0; i < LOCK_STRIPE_COUNT; i++) {
            this.stripeLocks[i] = new ReentrantLock();
        }
        setAlwaysUseMessageFormat(this.properties.isAlwaysUseMessageFormat());
    }

    @Override
    protected String resolveCodeWithoutArguments(String code, Locale locale) {
        return resolveRawMessage(code, locale);
    }

    @Override
    protected MessageFormat resolveCode(String code, Locale locale) {
        String rawMessage = resolveRawMessage(code, locale);
        if (rawMessage == null) {
            return null;
        }
        return createMessageFormat(rawMessage, normalizeLocale(locale));
    }

    /**
     * 按当前生效的作用域回退链解析指定编码的原始动态词条（未命中返回 null 以触发父级静态兜底）
     *
     * @param code   消息编码
     * @param locale 目标语种
     * @return 动态词条文本；全作用域未命中时返回 null
     */
    public String resolveRawMessage(String code, Locale locale) {
        if (!StringUtils.hasText(code)) {
            return null;
        }
        Locale targetLocale = normalizeLocale(locale);
        List<String> scopes = resolveEffectiveScopes();
        for (String scope : scopes) {
            BucketEntry entry = getOrLoadBucket(scope, targetLocale);
            String value = entry.messages().get(code);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /**
     * 合并指定或当前生效作用域链的全部动态词条，高优先级作用域自动覆写低优先级作用域
     *
     * @param scopes 作用域列表（为 null 时由 {@link I18nScopeResolver} 自动解析）
     * @param locale 目标语种（为 null 时回退当前上下文或默认语种）
     * @return 不可变有效词条视图
     */
    public Map<String, String> getEffectiveMessages(List<String> scopes, Locale locale) {
        Locale targetLocale = normalizeLocale(locale);
        List<String> effectiveScopes = (scopes != null) ? sanitizeScopes(scopes) : resolveEffectiveScopes();
        Map<String, String> merged = new LinkedHashMap<>();
        for (int i = effectiveScopes.size() - 1; i >= 0; i--) {
            String scope = effectiveScopes.get(i);
            BucketEntry entry = getOrLoadBucket(scope, targetLocale);
            if (!entry.messages().isEmpty()) {
                merged.putAll(entry.messages());
            }
        }
        return Collections.unmodifiableMap(merged);
    }

    /**
     * 获取当前生效的清洗后作用域回退链（优先级由高到低，至少包含默认作用域）
     *
     * @return 不可变作用域序列
     */
    public List<String> resolveEffectiveScopes() {
        List<String> rawScopes;
        try {
            rawScopes = scopeResolver.resolveScopes();
        } catch (Exception ex) {
            log.warn("I18nScopeResolver 解析作用域异常，回退默认作用域 [{}]: {}", defaultScope, ex.getMessage());
            return List.of(defaultScope);
        }
        return sanitizeScopes(rawScopes);
    }

    /**
     * 清洗并归一化作用域序列，过滤空白与非法控制符、保序去重，空集时兜底默认作用域
     *
     * @param rawScopes 原始作用域集合
     * @return 安全的作用域列表
     */
    public List<String> sanitizeScopes(List<String> rawScopes) {
        if (rawScopes == null || rawScopes.isEmpty()) {
            return List.of(defaultScope);
        }
        Set<String> deduplicated = new LinkedHashSet<>(rawScopes.size());
        for (String raw : rawScopes) {
            String normalized = normalizeScopeToken(raw);
            if (normalized != null) {
                deduplicated.add(normalized);
            }
        }
        if (deduplicated.isEmpty()) {
            return List.of(defaultScope);
        }
        return List.copyOf(new ArrayList<>(deduplicated));
    }

    /**
     * 校验单个作用域标识是否合法（严格模式下不合法时抛出 {@link BusinessException}）
     *
     * @param scope 待校验作用域
     * @return 规范化后的作用域字符串
     */
    public String validateScope(String scope) {
        if (!StringUtils.hasText(scope)) {
            throw new BusinessException(I18nResultCode.INVALID_SCOPE, "国际化作用域标识不能为空");
        }
        String trimmed = scope.trim();
        if (containsIllegalScopeChar(trimmed)) {
            throw new BusinessException(I18nResultCode.INVALID_SCOPE, "国际化作用域标识包含非法字符: " + trimmed);
        }
        return trimmed;
    }

    /**
     * 失效指定作用域与语种的 L1 与可选 L2 缓存（任一参数为 null 时按对应维度级联清理）
     *
     * @param scope  作用域（null 表示匹配全部作用域）
     * @param locale 语种（null 表示匹配全部语种）
     */
    public void invalidate(String scope, Locale locale) {
        String normalizedScope = StringUtils.hasText(scope) ? normalizeScopeToken(scope) : null;
        if (normalizedScope == null && locale == null) {
            invalidateAll();
            return;
        }
        if (normalizedScope != null && locale != null) {
            String localeTag = toLocaleTag(locale);
            l1Cache.remove(new CacheKey(normalizedScope, localeTag));
            if (l2CacheStore != null) {
                l2CacheStore.evict(normalizedScope, localeTag);
            }
            return;
        }
        if (normalizedScope != null) {
            invalidateScope(normalizedScope);
            return;
        }
        invalidateLocale(locale);
    }

    /**
     * 仅清理本节点 L1 本地缓存而不操作 L2（供集群广播远端接收端避免重复删库）
     *
     * @param scope  作用域（null 表示匹配全部作用域）
     * @param locale 语种（null 表示匹配全部语种）
     */
    public void invalidateLocal(String scope, Locale locale) {
        String normalizedScope = StringUtils.hasText(scope) ? normalizeScopeToken(scope) : null;
        if (normalizedScope == null && locale == null) {
            invalidateLocalAll();
            return;
        }
        if (normalizedScope != null && locale != null) {
            l1Cache.remove(new CacheKey(normalizedScope, toLocaleTag(locale)));
            return;
        }
        if (normalizedScope != null) {
            invalidateLocalScope(normalizedScope);
            return;
        }
        invalidateLocalLocale(locale);
    }

    /**
     * 失效指定作用域下所有语种的 L1 与 L2 缓存
     *
     * @param scope 目标作用域
     */
    public void invalidateScope(String scope) {
        String normalizedScope = normalizeScopeToken(scope);
        if (normalizedScope == null) {
            return;
        }
        invalidateLocalScope(normalizedScope);
        if (l2CacheStore != null) {
            l2CacheStore.evictScope(normalizedScope);
        }
    }

    /**
     * 失效指定语种下所有作用域的 L1 与 L2 缓存
     *
     * @param locale 目标语种
     */
    public void invalidateLocale(Locale locale) {
        if (locale == null) {
            return;
        }
        invalidateLocalLocale(locale);
        if (l2CacheStore != null) {
            l2CacheStore.evictLocale(toLocaleTag(locale));
        }
    }

    /**
     * 清空全部 L1 与 L2 缓存
     */
    public void invalidateAll() {
        invalidateLocalAll();
        if (l2CacheStore != null) {
            l2CacheStore.evictAll();
        }
    }

    /**
     * 显式探测外部加载器版本标识，若与本地缓存版本不一致则自动清理受影响 L1 与 L2 缓存
     *
     * @param scope  目标作用域（为空时回退默认作用域）
     * @param locale 目标语种（为空时回退当前上下文或默认语种）
     * @return 若检测到版本变更并触发了缓存失效返回 true，否则返回 false
     */
    public boolean refreshIfChanged(String scope, Locale locale) {
        String effectiveScope = StringUtils.hasText(scope) ? normalizeScopeToken(scope) : defaultScope;
        if (effectiveScope == null) {
            effectiveScope = defaultScope;
        }
        Locale targetLocale = normalizeLocale(locale);
        String latestVersion = captureVersionSafely(effectiveScope, targetLocale);
        if (latestVersion == null) {
            return false;
        }
        String cachedVersion = getCachedVersion(effectiveScope, targetLocale);
        if (latestVersion.equals(cachedVersion)) {
            return false;
        }
        invalidate(effectiveScope, targetLocale);
        return true;
    }

    private void invalidateLocalScope(String normalizedScope) {
        if (scopeEpochs.size() >= MAX_EPOCH_TRACKED_KEYS && !scopeEpochs.containsKey(normalizedScope)) {
            invalidateLocalAll();
            return;
        }
        scopeEpochs.computeIfAbsent(normalizedScope, k -> new AtomicLong(0L)).incrementAndGet();
    }

    private void invalidateLocalLocale(Locale locale) {
        String localeTag = toLocaleTag(locale);
        if (localeEpochs.size() >= MAX_EPOCH_TRACKED_KEYS && !localeEpochs.containsKey(localeTag)) {
            invalidateLocalAll();
            return;
        }
        localeEpochs.computeIfAbsent(localeTag, k -> new AtomicLong(0L)).incrementAndGet();
    }

    private void invalidateLocalAll() {
        globalEpoch.incrementAndGet();
        l1Cache.clear();
        scopeEpochs.clear();
        localeEpochs.clear();
    }

    /**
     * 获取当前 L1 中已缓存的版本标识（仅在存在有效未失效缓存时返回，不触发外部加载）
     *
     * @param scope  作用域
     * @param locale 语种
     * @return 已缓存版本；未命中或已失效返回 null
     */
    public String getCachedVersion(String scope, Locale locale) {
        String normalizedScope = normalizeScopeToken(scope);
        if (normalizedScope == null || locale == null) {
            return null;
        }
        CacheKey key = new CacheKey(normalizedScope, toLocaleTag(locale));
        BucketEntry entry = l1Cache.get(key);
        return isEpochFresh(entry, key) ? entry.version() : null;
    }

    /**
     * 将 Locale 规范化为稳定的 BCP-47 标签字符串
     *
     * @param locale 目标语种
     * @return 规范化标签（root 表示根语种）
     */
    public static String toLocaleTag(Locale locale) {
        if (locale == null || Locale.ROOT.equals(locale) || !StringUtils.hasText(locale.getLanguage())) {
            return "root";
        }
        return locale.toLanguageTag();
    }

    private BucketEntry getOrLoadBucket(String scope, Locale locale) {
        String localeTag = toLocaleTag(locale);
        CacheKey key = new CacheKey(scope, localeTag);

        BucketEntry cached = l1Cache.get(key);
        if (isEpochFresh(cached, key)) {
            return cached;
        }

        ReentrantLock lock = stripeLocks[(key.hashCode() & Integer.MAX_VALUE) % LOCK_STRIPE_COUNT];
        lock.lock();
        try {
            BucketEntry doubleChecked = l1Cache.get(key);
            if (isEpochFresh(doubleChecked, key)) {
                return doubleChecked;
            }
            if (l2CacheStore != null) {
                I18nL2CacheStore.L2LookupResult l2Result = l2CacheStore.get(scope, localeTag);
                if (l2Result != null && l2Result.hit()) {
                    Map<String, String> l2Messages = copyNonNullMessages(l2Result.messages());
                    BucketEntry fromL2 = new BucketEntry(
                            l2Messages,
                            null,
                            globalEpoch.get(),
                            currentScopeEpoch(scope),
                            currentLocaleEpoch(localeTag)
                    );
                    l1Cache.put(key, fromL2);
                    return fromL2;
                }
            }
            LoadOutcome outcome = loadFromSourceSafely(scope, locale);
            BucketEntry fresh = new BucketEntry(
                    outcome.messages(),
                    outcome.version(),
                    globalEpoch.get(),
                    currentScopeEpoch(scope),
                    currentLocaleEpoch(localeTag)
            );
            // 仅当加载成功时写入 L1/L2（含空集合哨兵），避免瞬时故障污染缓存
            if (outcome.cacheable()) {
                l1Cache.put(key, fresh);
                if (l2CacheStore != null) {
                    l2CacheStore.put(scope, localeTag, outcome.messages());
                }
            }
            return fresh;
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private LoadOutcome loadFromSourceSafely(String scope, Locale locale) {
        try {
            Map<String, String> loaded = messageLoader.loadMessages(scope, locale);
            Map<String, String> safeMap = copyNonNullMessages(loaded);
            String version = captureVersionSafely(scope, locale);
            return new LoadOutcome(safeMap, version, true);
        } catch (Exception ex) {
            log.warn("加载动态国际化词条失败 -> scope={}, locale={}, reason={}", scope, locale, ex.getMessage());
            return new LoadOutcome(Collections.emptyMap(), null, false);
        }
    }

    private String captureVersionSafely(String scope, Locale locale) {
        try {
            String version = messageLoader.getVersion(scope, locale);
            return StringUtils.hasText(version) ? version.trim() : null;
        } catch (Exception ex) {
            log.debug("获取动态国际化词库版本失败 -> scope={}, locale={}, reason={}", scope, locale, ex.getMessage());
            return null;
        }
    }

    private Map<String, String> copyNonNullMessages(Map<String, String> source) {
        if (source == null || source.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, String> copy = new LinkedHashMap<>(source.size());
        for (Map.Entry<String, String> entry : source.entrySet()) {
            if (entry.getKey() != null && entry.getValue() != null) {
                copy.put(entry.getKey(), entry.getValue());
            }
        }
        return copy.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(copy);
    }

    private boolean isEpochFresh(BucketEntry entry, CacheKey key) {
        if (entry == null) {
            return false;
        }
        return entry.globalEpoch() == globalEpoch.get()
                && entry.scopeEpoch() == currentScopeEpoch(key.scope())
                && entry.localeEpoch() == currentLocaleEpoch(key.localeTag());
    }

    private long currentScopeEpoch(String scope) {
        AtomicLong epoch = scopeEpochs.get(scope);
        return epoch != null ? epoch.get() : 0L;
    }

    private long currentLocaleEpoch(String localeTag) {
        AtomicLong epoch = localeEpochs.get(localeTag);
        return epoch != null ? epoch.get() : 0L;
    }

    private Locale normalizeLocale(Locale locale) {
        if (locale != null) {
            return locale;
        }
        try {
            Locale contextLocale = LocaleContextHolder.getLocale();
            if (contextLocale != null) {
                return contextLocale;
            }
        } catch (Throwable ignored) {
        }
        return properties.getDefaultLocale() != null ? properties.getDefaultLocale() : Locale.SIMPLIFIED_CHINESE;
    }

    private static String normalizeScopeToken(String scope) {
        if (!StringUtils.hasText(scope)) {
            return null;
        }
        String trimmed = scope.trim();
        if (containsIllegalScopeChar(trimmed)) {
            return null;
        }
        return trimmed;
    }

    private static boolean containsIllegalScopeChar(String scope) {
        for (int i = 0; i < scope.length(); i++) {
            char c = scope.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c) || c == '*' || c == '?') {
                return true;
            }
        }
        return false;
    }

    private record CacheKey(String scope, String localeTag) {
    }

    private record BucketEntry(Map<String, String> messages,
                               String version,
                               long globalEpoch,
                               long scopeEpoch,
                               long localeEpoch) {
    }

    private record LoadOutcome(Map<String, String> messages, String version, boolean cacheable) {
    }
}
