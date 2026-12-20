package io.github.atengk.boot.ai.registry;

import dev.langchain4j.model.embedding.EmbeddingModel;
import io.github.atengk.boot.ai.context.AiContextHolder;
import io.github.atengk.boot.ai.exception.AiException;
import io.github.atengk.boot.ai.exception.AiResultCode;
import io.github.atengk.boot.ai.factory.OpenAiModelFactory;
import io.github.atengk.boot.ai.properties.AiModelConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * AI 向量化模型多命名统一注册中心 (EmbeddingModelRegistry)
 * <p>
 * 纳管多个不同厂商、不同维度与不同区域的 {@link EmbeddingModel} 实例，
 * 支持按命名别名获取、基于 {@link EmbeddingModelProvider} 的按需懒加载与并发防穿透、
 * 可选动态实例 LRU/TTL 淘汰（豁免 {@code default} 及静态基础模型），以及对称注销与资源释放。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-05
 */
public class EmbeddingModelRegistry implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(EmbeddingModelRegistry.class);

    /**
     * 默认模型路由键
     */
    public static final String DEFAULT_MODEL_NAME = "default";

    private final Map<String, EmbeddingModel> models = new ConcurrentHashMap<>();
    private final Map<String, EntryMeta> metadata = new LinkedHashMap<>(16, 0.75f, true);
    private final ConcurrentHashMap<String, ReentrantLock> keyLocks = new ConcurrentHashMap<>();
    private final ReentrantLock stateLock = new ReentrantLock();

    private final int maxSize;
    private final Duration ttl;
    private final List<EmbeddingModelProvider> providers;
    private final Consumer<Object> closeCallback;
    private final Clock clock;

    public EmbeddingModelRegistry() {
        this(0, null, Collections.emptyList(), OpenAiModelFactory::closeModel, Clock.systemUTC());
    }

    public EmbeddingModelRegistry(int maxSize, Duration ttl) {
        this(maxSize, ttl, Collections.emptyList(), OpenAiModelFactory::closeModel, Clock.systemUTC());
    }

    public EmbeddingModelRegistry(int maxSize, Duration ttl, List<EmbeddingModelProvider> providers) {
        this(maxSize, ttl, providers, OpenAiModelFactory::closeModel, Clock.systemUTC());
    }

    public EmbeddingModelRegistry(
            int maxSize,
            Duration ttl,
            List<EmbeddingModelProvider> providers,
            Consumer<Object> closeCallback,
            Clock clock) {
        this.maxSize = Math.max(0, maxSize);
        this.ttl = (ttl != null && !ttl.isNegative() && !ttl.isZero()) ? ttl : null;
        this.providers = providers != null ? List.copyOf(providers) : Collections.emptyList();
        this.closeCallback = closeCallback != null ? closeCallback : OpenAiModelFactory::closeModel;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * 注册指定名称的动态 EmbeddingModel 向量化模型
     *
     * @param name  模型标识名称或别名
     * @param model 向量化模型实例
     */
    public void register(String name, EmbeddingModel model) {
        registerInternal(name, model, false);
    }

    /**
     * 注册受保护的静态 EmbeddingModel（豁免 LRU 与 TTL 淘汰）
     *
     * @param name  模型标识名称或别名
     * @param model 向量化模型实例
     */
    public void registerStatic(String name, EmbeddingModel model) {
        registerInternal(name, model, true);
    }

    /**
     * 注册主默认向量化模型及可选别名（默认及别名均豁免 LRU/TTL 淘汰）
     *
     * @param model 向量化模型实例
     * @param alias 模型自定义别名 (如 text-embedding-3-small)
     */
    public void registerDefault(EmbeddingModel model, String alias) {
        registerStatic(DEFAULT_MODEL_NAME, model);
        if (StringUtils.hasText(alias) && !DEFAULT_MODEL_NAME.equalsIgnoreCase(alias.trim())) {
            registerStatic(alias.trim(), model);
        }
    }

    /**
     * 获取指定名称的向量化模型（缓存未命中或过期时自动通过 {@link EmbeddingModelProvider} 懒加载）
     *
     * @param name 模型标识名称
     * @return EmbeddingModel 实例，若未注册且无提供者加载返回 null
     */
    public EmbeddingModel getModel(String name) {
        if (!StringUtils.hasText(name)) {
            return null;
        }
        String cleanName = name.trim();
        EmbeddingModel model = lookupModel(cleanName);
        if (model != null) {
            return model;
        }
        if (!providers.isEmpty()) {
            return loadAndCacheLazily(cleanName);
        }
        return null;
    }

    /**
     * 获取全局默认的向量化模型
     *
     * @return 默认 EmbeddingModel 实例
     */
    public EmbeddingModel getDefaultModel() {
        return models.get(DEFAULT_MODEL_NAME);
    }

    /**
     * 获取当前上下文活跃的向量化模型
     * 若当前线程通过 {@link AiContextHolder#setEmbeddingModelName(String)} 指定了活跃模型，优先返回该模型；
     * 否则平滑回退返回默认模型。
     *
     * @return 当前生效的 EmbeddingModel 实例
     */
    public EmbeddingModel getEffectiveModel() {
        String activeModel = AiContextHolder.getEmbeddingModelName();
        if (StringUtils.hasText(activeModel)) {
            EmbeddingModel model = getModel(activeModel);
            if (model != null) {
                return model;
            }
        }
        return getDefaultModel();
    }

    /**
     * 判断是否已注册指定名称的向量化模型（不触发懒加载，会先清理已过期条目）
     *
     * @param name 模型标识名称
     * @return true 若已注册，false 否则
     */
    public boolean hasModel(String name) {
        if (!StringUtils.hasText(name)) {
            return false;
        }
        return lookupModel(name.trim()) != null;
    }

    /**
     * 获取已注册的所有向量化模型名称只读集合
     *
     * @return 只读 Set 集合
     */
    public Set<String> listModels() {
        evictExpired();
        return Collections.unmodifiableSet(models.keySet());
    }

    /**
     * 主动清理已过期的动态向量模型并回收底层客户端资源
     *
     * @return 本次清理的动态模型数量
     */
    public int evictExpired() {
        if (ttl == null) {
            return 0;
        }
        List<Object> toClose = new ArrayList<>();
        int evicted = 0;
        long now = clock.millis();
        long ttlMs = ttl.toMillis();
        stateLock.lock();
        try {
            List<String> expiredNames = new ArrayList<>();
            for (Map.Entry<String, EntryMeta> entry : metadata.entrySet()) {
                EntryMeta meta = entry.getValue();
                if (!meta.pinned && (now - meta.lastAccessMs) >= ttlMs) {
                    expiredNames.add(entry.getKey());
                }
            }
            for (String expired : expiredNames) {
                metadata.remove(expired);
                EmbeddingModel oldModel = models.remove(expired);
                collectIfUnreferenced(oldModel, toClose);
                evicted++;
            }
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
        closeQuietly(toClose);
        return evicted;
    }

    /**
     * 注销指定名称的向量化模型并回收底层客户端资源 (对称注销)
     *
     * @param name 模型标识名称
     * @return 被注销的 EmbeddingModel 实例，若不存在返回 null
     */
    public EmbeddingModel unregister(String name) {
        if (!StringUtils.hasText(name)) {
            return null;
        }
        String cleanName = name.trim();
        EmbeddingModel removed;
        List<Object> toClose = new ArrayList<>(1);
        stateLock.lock();
        try {
            metadata.remove(cleanName);
            removed = models.remove(cleanName);
            collectIfUnreferenced(removed, toClose);
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
        closeQuietly(toClose);
        return removed;
    }

    /**
     * 移除指定名称的向量化模型 (别名映射，保障对称完备性)
     *
     * @param name 模型标识名称
     * @return 被移除的 EmbeddingModel 实例，若不存在返回 null
     */
    public EmbeddingModel remove(String name) {
        return unregister(name);
    }

    /**
     * 获取已注册模型数量
     *
     * @return 模型实例总数
     */
    public int size() {
        return models.size();
    }

    /**
     * 清空所有已注册的模型实例并回收底层客户端资源
     */
    public void clear() {
        Set<Object> distinctInstances = Collections.newSetFromMap(new IdentityHashMap<>());
        stateLock.lock();
        try {
            for (EmbeddingModel m : models.values()) {
                if (m != null) {
                    distinctInstances.add(m);
                }
            }
            models.clear();
            metadata.clear();
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
        closeQuietly(distinctInstances);
    }

    @Override
    public void destroy() {
        clear();
    }

    private void registerInternal(String name, EmbeddingModel model, boolean pinned) {
        if (!StringUtils.hasText(name)) {
            throw new AiException(AiResultCode.AI_CONFIG_ERROR, "注册 Embedding 模型名称不能为空");
        }
        if (model == null) {
            return;
        }
        String cleanName = name.trim();
        long now = clock.millis();
        List<Object> toClose = new ArrayList<>(2);
        stateLock.lock();
        try {
            EmbeddingModel previous = models.put(cleanName, model);
            if (previous != null && previous != model) {
                collectIfUnreferenced(previous, toClose);
            }
            EntryMeta existing = metadata.get(cleanName);
            boolean effectivePinned = pinned || (existing != null && existing.pinned);
            metadata.put(cleanName, new EntryMeta(now, effectivePinned));
            evictOverflowLocked(cleanName, toClose);
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
        closeQuietly(toClose);
    }

    private EmbeddingModel lookupModel(String cleanName) {
        List<Object> toClose = new ArrayList<>(1);
        long now = clock.millis();
        EmbeddingModel result = null;
        stateLock.lock();
        try {
            EmbeddingModel candidate = models.get(cleanName);
            if (candidate != null) {
                EntryMeta meta = metadata.get(cleanName);
                if (ttl != null && meta != null && !meta.pinned && (now - meta.lastAccessMs) >= ttl.toMillis()) {
                    metadata.remove(cleanName);
                    EmbeddingModel oldModel = models.remove(cleanName);
                    collectIfUnreferenced(oldModel, toClose);
                } else {
                    if (meta != null) {
                        meta.lastAccessMs = now;
                    }
                    result = candidate;
                }
            }
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
        closeQuietly(toClose);
        return result;
    }

    private EmbeddingModel loadAndCacheLazily(String cleanName) {
        ReentrantLock keyLock = keyLocks.computeIfAbsent(cleanName, k -> new ReentrantLock());
        keyLock.lock();
        try {
            EmbeddingModel existing = lookupModel(cleanName);
            if (existing != null) {
                return existing;
            }
            for (EmbeddingModelProvider provider : providers) {
                if (provider == null) {
                    continue;
                }
                AiModelConfig config = provider.loadConfig(cleanName);
                if (config != null && config.isConfigured()) {
                    EmbeddingModel loaded = OpenAiModelFactory.createEmbeddingModel(config, config.getDimensions());
                    registerInternal(cleanName, loaded, false);
                    return loaded;
                }
                EmbeddingModel loaded = provider.loadEmbeddingModel(cleanName);
                if (loaded != null) {
                    registerInternal(cleanName, loaded, false);
                    return loaded;
                }
            }
            return null;
        } finally {
            if (keyLock.isHeldByCurrentThread()) {
                keyLock.unlock();
            }
        }
    }

    private void evictOverflowLocked(String justAddedName, List<Object> toClose) {
        if (maxSize <= 0) {
            return;
        }
        int dynamicCount = 0;
        for (EntryMeta meta : metadata.values()) {
            if (!meta.pinned) {
                dynamicCount++;
            }
        }
        if (dynamicCount <= maxSize) {
            return;
        }
        Iterator<Map.Entry<String, EntryMeta>> it = metadata.entrySet().iterator();
        while (it.hasNext() && dynamicCount > maxSize) {
            Map.Entry<String, EntryMeta> entry = it.next();
            String key = entry.getKey();
            EntryMeta meta = entry.getValue();
            if (meta.pinned || key.equals(justAddedName)) {
                continue;
            }
            it.remove();
            EmbeddingModel oldModel = models.remove(key);
            collectIfUnreferenced(oldModel, toClose);
            dynamicCount--;
        }
    }

    private void collectIfUnreferenced(Object instance, List<Object> toClose) {
        if (instance == null) {
            return;
        }
        for (EmbeddingModel existing : models.values()) {
            if (existing == instance) {
                return;
            }
        }
        toClose.add(instance);
    }

    private void closeQuietly(Collection<Object> instances) {
        if (instances == null || instances.isEmpty()) {
            return;
        }
        for (Object instance : instances) {
            try {
                closeCallback.accept(instance);
            } catch (Throwable t) {
                log.warn("回收 Embedding 模型客户端资源异常: {}", t.getMessage());
            }
        }
    }

    private static final class EntryMeta {
        private long lastAccessMs;
        private final boolean pinned;

        private EntryMeta(long lastAccessMs, boolean pinned) {
            this.lastAccessMs = lastAccessMs;
            this.pinned = pinned;
        }
    }
}
