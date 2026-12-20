package io.github.atengk.boot.ai.registry;

import dev.langchain4j.model.chat.ChatLanguageModel;
import dev.langchain4j.model.chat.StreamingChatLanguageModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import io.github.atengk.boot.ai.context.AiContextHolder;
import io.github.atengk.boot.ai.exception.AiException;
import io.github.atengk.boot.ai.exception.AiResultCode;
import io.github.atengk.boot.ai.factory.OpenAiModelFactory;
import io.github.atengk.boot.ai.properties.AiModelConfig;
import io.github.atengk.boot.ai.streaming.ActiveStreamRegistry;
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
 * AI 大模型与流式引擎多命名统一注册中心
 * <p>
 * 支持静态模型注册、基于 {@link AiModelProvider} SPI 的按需懒加载与细粒度并发防穿透、
 * 可选动态模型 LRU/TTL 有界淘汰（豁免 {@code default} 及静态基础模型），以及在覆盖、注销、
 * 驱逐与容器销毁时对称回收底层 {@code OkHttpClient} 线程池与连接池资源。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-03
 */
public class AiModelRegistry implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(AiModelRegistry.class);

    /**
     * 默认模型路由键
     */
    public static final String DEFAULT_MODEL_NAME = "default";

    private final Map<String, ChatLanguageModel> chatModels = new ConcurrentHashMap<>();
    private final Map<String, StreamingChatLanguageModel> streamingChatModels = new ConcurrentHashMap<>();
    private final Map<String, EntryMeta> metadata = new LinkedHashMap<>(16, 0.75f, true);
    private final ConcurrentHashMap<String, ReentrantLock> keyLocks = new ConcurrentHashMap<>();
    private final ReentrantLock stateLock = new ReentrantLock();

    private final int maxSize;
    private final Duration ttl;
    private final List<AiModelProvider> providers;
    private final List<ChatModelListener> listeners;
    private final ActiveStreamRegistry activeStreamRegistry;
    private final Consumer<Object> closeCallback;
    private final Clock clock;

    public AiModelRegistry() {
        this(0, null, Collections.emptyList(), Collections.emptyList(), null, OpenAiModelFactory::closeModel, Clock.systemUTC());
    }

    public AiModelRegistry(int maxSize, Duration ttl) {
        this(maxSize, ttl, Collections.emptyList(), Collections.emptyList(), null, OpenAiModelFactory::closeModel, Clock.systemUTC());
    }

    public AiModelRegistry(
            int maxSize,
            Duration ttl,
            List<AiModelProvider> providers,
            List<ChatModelListener> listeners,
            ActiveStreamRegistry activeStreamRegistry) {
        this(maxSize, ttl, providers, listeners, activeStreamRegistry, OpenAiModelFactory::closeModel, Clock.systemUTC());
    }

    public AiModelRegistry(
            int maxSize,
            Duration ttl,
            List<AiModelProvider> providers,
            List<ChatModelListener> listeners,
            ActiveStreamRegistry activeStreamRegistry,
            Consumer<Object> closeCallback,
            Clock clock) {
        this.maxSize = Math.max(0, maxSize);
        this.ttl = (ttl != null && !ttl.isNegative() && !ttl.isZero()) ? ttl : null;
        this.providers = providers != null ? List.copyOf(providers) : Collections.emptyList();
        this.listeners = listeners != null ? List.copyOf(listeners) : Collections.emptyList();
        this.activeStreamRegistry = activeStreamRegistry;
        this.closeCallback = closeCallback != null ? closeCallback : OpenAiModelFactory::closeModel;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * 注册动态同步聊天模型与流式聊天模型
     *
     * @param name               模型标识名称
     * @param chatModel          同步聊天模型
     * @param streamingChatModel 流式聊天模型
     */
    public void register(String name, ChatLanguageModel chatModel, StreamingChatLanguageModel streamingChatModel) {
        registerInternal(name, chatModel, streamingChatModel, false, true);
    }

    /**
     * 注册静态受保护的同步与流式模型（豁免 LRU 与 TTL 淘汰）
     *
     * @param name               模型标识名称
     * @param chatModel          同步聊天模型
     * @param streamingChatModel 流式聊天模型
     */
    public void registerStatic(String name, ChatLanguageModel chatModel, StreamingChatLanguageModel streamingChatModel) {
        registerInternal(name, chatModel, streamingChatModel, true, true);
    }

    /**
     * 单独注册同步聊天模型
     *
     * @param name      模型标识名称
     * @param chatModel 同步聊天模型
     */
    public void register(String name, ChatLanguageModel chatModel) {
        register(name, chatModel, null);
    }

    /**
     * 单独注册同步聊天模型（默认覆盖时回收旧实例）
     *
     * @param name      模型标识名称
     * @param chatModel 同步聊天模型
     */
    public void registerChatModel(String name, ChatLanguageModel chatModel) {
        registerChatModel(name, chatModel, true);
    }

    /**
     * 单独注册同步聊天模型，支持控制覆盖时是否关闭旧实例（例如包装 Failover 代理时需保留底层实例）
     *
     * @param name          模型标识名称
     * @param chatModel     同步聊天模型
     * @param closeReplaced 是否在覆盖时关闭旧模型实例
     */
    public void registerChatModel(String name, ChatLanguageModel chatModel, boolean closeReplaced) {
        if (!StringUtils.hasText(name)) {
            throw new AiException(AiResultCode.AI_CONFIG_ERROR, "注册模型名称不能为空");
        }
        if (chatModel == null) {
            return;
        }
        registerInternal(name, chatModel, null, false, closeReplaced);
    }

    /**
     * 单独注册流式聊天模型（默认覆盖时回收旧实例）
     *
     * @param name               模型标识名称
     * @param streamingChatModel 流式聊天模型
     */
    public void registerStreamingChatModel(String name, StreamingChatLanguageModel streamingChatModel) {
        registerStreamingChatModel(name, streamingChatModel, true);
    }

    /**
     * 单独注册流式聊天模型，支持控制覆盖时是否关闭旧实例
     *
     * @param name               模型标识名称
     * @param streamingChatModel 流式聊天模型
     * @param closeReplaced      是否在覆盖时关闭旧模型实例
     */
    public void registerStreamingChatModel(String name, StreamingChatLanguageModel streamingChatModel, boolean closeReplaced) {
        if (!StringUtils.hasText(name)) {
            throw new AiException(AiResultCode.AI_CONFIG_ERROR, "注册模型名称不能为空");
        }
        if (streamingChatModel == null) {
            return;
        }
        registerInternal(name, null, streamingChatModel, false, closeReplaced);
    }

    /**
     * 注册主默认模型及可选别名（默认及别名均豁免 LRU/TTL 淘汰）
     *
     * @param chatModel          同步聊天模型
     * @param streamingChatModel 流式聊天模型
     * @param alias              模型自定义别名 (如 gpt-4o 或 deepseek-chat)
     */
    public void registerDefault(ChatLanguageModel chatModel, StreamingChatLanguageModel streamingChatModel, String alias) {
        registerStatic(DEFAULT_MODEL_NAME, chatModel, streamingChatModel);
        if (StringUtils.hasText(alias) && !DEFAULT_MODEL_NAME.equalsIgnoreCase(alias.trim())) {
            registerStatic(alias.trim(), chatModel, streamingChatModel);
        }
    }

    /**
     * 获取当前上下文活跃的同步聊天模型；若上下文未指定则返回默认模型
     *
     * @return ChatLanguageModel 实例
     */
    public ChatLanguageModel getChatModel() {
        String current = AiContextHolder.getModelName();
        if (StringUtils.hasText(current)) {
            return getChatModel(current);
        }
        return getChatModel(DEFAULT_MODEL_NAME);
    }

    /**
     * 根据名称查找同步聊天模型（缓存未命中或已过期时自动通过 {@link AiModelProvider} 懒加载）
     *
     * @param name 模型标识名称
     * @return ChatLanguageModel 实例
     * @throws AiException 若未找到对应模型实例
     */
    public ChatLanguageModel getChatModel(String name) {
        if (!StringUtils.hasText(name)) {
            throw new AiException(AiResultCode.AI_MODEL_NOT_FOUND, "查找模型名称不能为空");
        }
        String cleanName = name.trim();
        ChatLanguageModel model = lookupChatModel(cleanName);
        if (model != null) {
            return model;
        }
        if (!providers.isEmpty()) {
            model = loadAndCacheLazily(cleanName, true);
            if (model != null) {
                return model;
            }
        }
        throw new AiException(AiResultCode.AI_MODEL_NOT_FOUND,
                "未找到名称为 [" + name + "] 的大模型实例，当前已注册: " + chatModels.keySet());
    }

    /**
     * 获取当前上下文活跃的流式聊天模型；若上下文未指定则返回默认流式模型
     *
     * @return StreamingChatLanguageModel 实例
     */
    public StreamingChatLanguageModel getStreamingChatModel() {
        String current = AiContextHolder.getModelName();
        if (StringUtils.hasText(current)) {
            return getStreamingChatModel(current);
        }
        return getStreamingChatModel(DEFAULT_MODEL_NAME);
    }

    /**
     * 根据名称查找流式聊天模型（缓存未命中或已过期时自动通过 {@link AiModelProvider} 懒加载）
     *
     * @param name 模型标识名称
     * @return StreamingChatLanguageModel 实例
     * @throws AiException 若未找到对应流式模型实例
     */
    public StreamingChatLanguageModel getStreamingChatModel(String name) {
        if (!StringUtils.hasText(name)) {
            throw new AiException(AiResultCode.AI_MODEL_NOT_FOUND, "查找模型名称不能为空");
        }
        String cleanName = name.trim();
        StreamingChatLanguageModel model = lookupStreamingChatModel(cleanName);
        if (model != null) {
            return model;
        }
        if (!providers.isEmpty()) {
            model = loadAndCacheStreamingLazily(cleanName);
            if (model != null) {
                return model;
            }
        }
        throw new AiException(AiResultCode.AI_MODEL_NOT_FOUND,
                "未找到名称为 [" + name + "] 的流式大模型实例，当前已注册: " + streamingChatModels.keySet());
    }

    /**
     * 判断是否存在指定名称的同步聊天模型（不触发懒加载，会先清理已过期条目）
     *
     * @param name 模型名称
     * @return 存在返回 true，否则返回 false
     */
    public boolean hasChatModel(String name) {
        if (!StringUtils.hasText(name)) {
            return false;
        }
        return lookupChatModel(name.trim()) != null;
    }

    /**
     * 判断是否存在指定名称的流式聊天模型（不触发懒加载，会先清理已过期条目）
     *
     * @param name 模型名称
     * @return 存在返回 true，否则返回 false
     */
    public boolean hasStreamingChatModel(String name) {
        if (!StringUtils.hasText(name)) {
            return false;
        }
        return lookupStreamingChatModel(name.trim()) != null;
    }

    /**
     * 判断注册表中是否包含任何已就绪的模型
     *
     * @return 若存在模型返回 true，否则返回 false
     */
    public boolean hasModels() {
        return !chatModels.isEmpty() || !streamingChatModels.isEmpty();
    }

    /**
     * 获取所有已注册的同步聊天模型名称集合
     *
     * @return 只读模型名称集合
     */
    public Set<String> getChatModelNames() {
        evictExpired();
        return Collections.unmodifiableSet(new LinkedHashSet<>(chatModels.keySet()));
    }

    /**
     * 获取所有已注册的模型名称集合
     *
     * @return 只读模型名称集合
     */
    public Set<String> getModelNames() {
        evictExpired();
        Set<String> names = new LinkedHashSet<>(chatModels.keySet());
        names.addAll(streamingChatModels.keySet());
        return Collections.unmodifiableSet(names);
    }

    /**
     * 主动清理所有已过期的动态模型并回收底层客户端资源
     *
     * @return 本次清理的动态模型标识数量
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
                ChatLanguageModel oldChat = chatModels.remove(expired);
                StreamingChatLanguageModel oldStream = streamingChatModels.remove(expired);
                collectIfUnreferenced(oldChat, toClose);
                collectIfUnreferenced(oldStream, toClose);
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
     * 移除指定名称的模型并回收底层客户端资源
     *
     * @param name 模型名称
     */
    public void remove(String name) {
        unregister(name);
    }

    /**
     * 注销指定名称的模型并回收底层客户端资源
     *
     * @param name 模型名称
     */
    public void unregister(String name) {
        if (!StringUtils.hasText(name)) {
            return;
        }
        String cleanName = name.trim();
        List<Object> toClose = new ArrayList<>(2);
        stateLock.lock();
        try {
            metadata.remove(cleanName);
            ChatLanguageModel oldChat = chatModels.remove(cleanName);
            StreamingChatLanguageModel oldStream = streamingChatModels.remove(cleanName);
            collectIfUnreferenced(oldChat, toClose);
            collectIfUnreferenced(oldStream, toClose);
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
        closeQuietly(toClose);
    }

    /**
     * 清空注册表中的所有模型并回收所有底层客户端资源
     */
    public void clear() {
        Set<Object> distinctInstances = Collections.newSetFromMap(new IdentityHashMap<>());
        stateLock.lock();
        try {
            for (ChatLanguageModel m : chatModels.values()) {
                if (m != null) {
                    distinctInstances.add(m);
                }
            }
            for (StreamingChatLanguageModel m : streamingChatModels.values()) {
                if (m != null) {
                    distinctInstances.add(m);
                }
            }
            chatModels.clear();
            streamingChatModels.clear();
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

    private void registerInternal(
            String name,
            ChatLanguageModel chatModel,
            StreamingChatLanguageModel streamingChatModel,
            boolean pinned,
            boolean closeReplaced) {
        if (!StringUtils.hasText(name)) {
            throw new AiException(AiResultCode.AI_CONFIG_ERROR, "注册模型名称不能为空");
        }
        String cleanName = name.trim();
        long now = clock.millis();
        List<Object> toClose = new ArrayList<>(4);

        stateLock.lock();
        try {
            if (chatModel != null) {
                ChatLanguageModel previous = chatModels.put(cleanName, chatModel);
                if (closeReplaced && previous != null && previous != chatModel) {
                    collectIfUnreferenced(previous, toClose);
                }
            }
            if (streamingChatModel != null) {
                StreamingChatLanguageModel previous = streamingChatModels.put(cleanName, streamingChatModel);
                if (closeReplaced && previous != null && previous != streamingChatModel) {
                    collectIfUnreferenced(previous, toClose);
                }
            }
            if (chatModel != null || streamingChatModel != null) {
                EntryMeta existing = metadata.get(cleanName);
                boolean effectivePinned = pinned || (existing != null && existing.pinned);
                metadata.put(cleanName, new EntryMeta(now, effectivePinned));
                evictOverflowLocked(cleanName, toClose);
            }
        } finally {
            if (stateLock.isHeldByCurrentThread()) {
                stateLock.unlock();
            }
        }
        closeQuietly(toClose);
    }

    private ChatLanguageModel lookupChatModel(String cleanName) {
        List<Object> toClose = new ArrayList<>(2);
        long now = clock.millis();
        ChatLanguageModel result = null;
        stateLock.lock();
        try {
            ChatLanguageModel candidate = chatModels.get(cleanName);
            if (candidate != null) {
                EntryMeta meta = metadata.get(cleanName);
                if (isExpired(meta, now)) {
                    metadata.remove(cleanName);
                    ChatLanguageModel oldChat = chatModels.remove(cleanName);
                    StreamingChatLanguageModel oldStream = streamingChatModels.remove(cleanName);
                    collectIfUnreferenced(oldChat, toClose);
                    collectIfUnreferenced(oldStream, toClose);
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

    private StreamingChatLanguageModel lookupStreamingChatModel(String cleanName) {
        List<Object> toClose = new ArrayList<>(2);
        long now = clock.millis();
        StreamingChatLanguageModel result = null;
        stateLock.lock();
        try {
            StreamingChatLanguageModel candidate = streamingChatModels.get(cleanName);
            if (candidate != null) {
                EntryMeta meta = metadata.get(cleanName);
                if (isExpired(meta, now)) {
                    metadata.remove(cleanName);
                    ChatLanguageModel oldChat = chatModels.remove(cleanName);
                    StreamingChatLanguageModel oldStream = streamingChatModels.remove(cleanName);
                    collectIfUnreferenced(oldChat, toClose);
                    collectIfUnreferenced(oldStream, toClose);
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

    private ChatLanguageModel loadAndCacheLazily(String cleanName, boolean requireChat) {
        ReentrantLock keyLock = keyLocks.computeIfAbsent(cleanName, k -> new ReentrantLock());
        keyLock.lock();
        try {
            ChatLanguageModel existing = lookupChatModel(cleanName);
            if (existing != null) {
                return existing;
            }
            loadFromProviders(cleanName);
            return lookupChatModel(cleanName);
        } finally {
            if (keyLock.isHeldByCurrentThread()) {
                keyLock.unlock();
            }
        }
    }

    private StreamingChatLanguageModel loadAndCacheStreamingLazily(String cleanName) {
        ReentrantLock keyLock = keyLocks.computeIfAbsent(cleanName, k -> new ReentrantLock());
        keyLock.lock();
        try {
            StreamingChatLanguageModel existing = lookupStreamingChatModel(cleanName);
            if (existing != null) {
                return existing;
            }
            loadFromProviders(cleanName);
            return lookupStreamingChatModel(cleanName);
        } finally {
            if (keyLock.isHeldByCurrentThread()) {
                keyLock.unlock();
            }
        }
    }

    private void loadFromProviders(String cleanName) {
        for (AiModelProvider provider : providers) {
            if (provider == null) {
                continue;
            }
            AiModelConfig config = provider.loadConfig(cleanName);
            if (config != null && config.isConfigured()) {
                ChatLanguageModel chatModel = OpenAiModelFactory.createChatModel(config, listeners);
                StreamingChatLanguageModel streamingModel = OpenAiModelFactory.createStreamingChatModel(config, listeners, activeStreamRegistry);
                registerInternal(cleanName, chatModel, streamingModel, false, true);
                return;
            }
            ChatLanguageModel chatModel = provider.loadChatModel(cleanName);
            StreamingChatLanguageModel streamingModel = provider.loadStreamingChatModel(cleanName);
            if (chatModel != null || streamingModel != null) {
                registerInternal(cleanName, chatModel, streamingModel, false, true);
                return;
            }
        }
    }

    private boolean isExpired(EntryMeta meta, long nowMs) {
        return ttl != null && meta != null && !meta.pinned && (nowMs - meta.lastAccessMs) >= ttl.toMillis();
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
            ChatLanguageModel oldChat = chatModels.remove(key);
            StreamingChatLanguageModel oldStream = streamingChatModels.remove(key);
            collectIfUnreferenced(oldChat, toClose);
            collectIfUnreferenced(oldStream, toClose);
            dynamicCount--;
        }
    }

    private void collectIfUnreferenced(Object instance, List<Object> toClose) {
        if (instance == null) {
            return;
        }
        for (ChatLanguageModel existing : chatModels.values()) {
            if (existing == instance) {
                return;
            }
        }
        for (StreamingChatLanguageModel existing : streamingChatModels.values()) {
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
                log.warn("回收模型客户端资源异常: {}", t.getMessage());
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
