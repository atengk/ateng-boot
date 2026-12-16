package io.github.atengk.boot.ai.prompt;

import io.github.atengk.boot.ai.exception.AiException;
import io.github.atengk.boot.ai.exception.AiResultCode;
import io.github.atengk.boot.ai.properties.AtengAiPromptProperties;
import io.github.atengk.boot.core.context.TenantContextHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 动态提示词版本路由与资产托管注册表门面
 * <p>
 * 支持按全局或指定作用域 {@code scope}（如租户隔离）、精确 {@code version} 或发布标签 {@code label}（如 {@code prod} / {@code canary}）
 * 检索与渲染提示词（作用域优先、全局基线兜底），同时严格保持单参方法纯全局查表的向后兼容语义。
 * 线程安全（基于 {@link ReentrantLock} 防虚拟线程 Pinning），支持运行期热刷新、定向失效与跨节点集群同步广播。
 * </p>
 *
 * @author Ateng
 * @since 2026-11-22
 */
public class PromptRegistry {

    private static final Logger log = LoggerFactory.getLogger(PromptRegistry.class);

    public static final String DEFAULT_PROD_LABEL = "prod";

    private final AtengAiPromptProperties properties;
    private final List<PromptProvider> providers;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<ScopeKey, CodeBucket> buckets = new LinkedHashMap<>();
    private final List<PromptInvalidationListener> invalidationListeners = new CopyOnWriteArrayList<>();
    private volatile ApplicationEventPublisher eventPublisher;
    private volatile PromptInvalidationBroadcaster broadcaster;
    private volatile long lastMissingRefreshEpochMs;

    public PromptRegistry() {
        this(new AtengAiPromptProperties(), Collections.emptyList(), false);
    }

    public PromptRegistry(AtengAiPromptProperties properties, List<PromptProvider> providers) {
        this(properties, providers, true);
    }

    public PromptRegistry(AtengAiPromptProperties properties, List<PromptProvider> providers, boolean loadOnInit) {
        this.properties = properties != null ? properties : new AtengAiPromptProperties();
        this.providers = providers != null ? List.copyOf(providers) : Collections.emptyList();
        if (loadOnInit && this.properties.isEnabled()) {
            refreshAll();
        }
    }

    /**
     * 注册提示词缓存失效与热刷新本地监听器
     *
     * @param listener 监听器实例
     */
    public void addInvalidationListener(PromptInvalidationListener listener) {
        if (listener != null) {
            invalidationListeners.add(listener);
        }
    }

    /**
     * 注册多个提示词失效监听器
     *
     * @param listeners 监听器集合
     */
    public void addInvalidationListeners(Collection<PromptInvalidationListener> listeners) {
        if (listeners != null) {
            for (PromptInvalidationListener listener : listeners) {
                addInvalidationListener(listener);
            }
        }
    }

    /**
     * 挂载 Spring 事件发布器以广播 {@link PromptRefreshedEvent}
     *
     * @param eventPublisher Spring ApplicationEventPublisher
     */
    public void setApplicationEventPublisher(ApplicationEventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    /**
     * 挂载跨节点提示词缓存失效广播器
     *
     * @param broadcaster PromptInvalidationBroadcaster 实例
     */
    public void setBroadcaster(PromptInvalidationBroadcaster broadcaster) {
        this.broadcaster = broadcaster;
    }

    /**
     * 编程式动态注册或更新一条提示词定义
     * <p>
     * 相同 {@code (scope, code, version)} 将覆盖更新；若定义携带非空 {@code label}，该标签将原子迁移至新版本。
     * </p>
     *
     * @param definition 提示词定义
     */
    public void register(PromptDefinition definition) {
        Objects.requireNonNull(definition, "PromptDefinition 不能为空");
        ScopeKey key = new ScopeKey(definition.getScope(), definition.getCode());
        lock.lock();
        try {
            CodeBucket bucket = buckets.computeIfAbsent(key, k -> new CodeBucket());
            bucket.put(definition, false);
            bucket.lastLoadedEpochMs = System.currentTimeMillis();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 根据编码解析全局基线生效提示词定义（优先级：prod 标签 -> latest 标签 -> 最新注册版本）
     *
     * @param code 提示词编码
     * @return 生效的 PromptDefinition
     */
    public PromptDefinition get(String code) {
        return find(code).orElseThrow(() -> new AiException(AiResultCode.AI_CONFIG_ERROR,
                "未找到指定的提示词定义: code=" + code));
    }

    /**
     * 根据编码与精确版本号或发布标签检索全局基线提示词定义
     *
     * @param code           提示词编码
     * @param versionOrLabel 版本号或发布标签（如 "1.0.0"、"prod"、"canary"）
     * @return 匹配的 PromptDefinition
     */
    public PromptDefinition get(String code, String versionOrLabel) {
        return find(code, versionOrLabel).orElseThrow(() -> new AiException(AiResultCode.AI_CONFIG_ERROR,
                "未找到指定的提示词定义: code=" + code + ", versionOrLabel=" + versionOrLabel));
    }

    /**
     * 按作用域（租户）优先、全局基线兜底检索生效提示词定义
     *
     * @param scope          作用域或租户标识（null 表示仅查全局）
     * @param code           提示词编码
     * @param versionOrLabel 版本号或发布标签（可选，null 表示解析默认生效版）
     * @return 匹配的 PromptDefinition
     */
    public PromptDefinition getScoped(String scope, String code, String versionOrLabel) {
        return findScoped(scope, code, versionOrLabel).orElseThrow(() -> new AiException(AiResultCode.AI_CONFIG_ERROR,
                "未找到指定的提示词定义: scope=" + scope + ", code=" + code + ", versionOrLabel=" + versionOrLabel));
    }

    /**
     * 按作用域（租户）优先、全局基线兜底检索默认生效提示词定义
     *
     * @param scope 作用域或租户标识
     * @param code  提示词编码
     * @return 匹配的 PromptDefinition
     */
    public PromptDefinition getScoped(String scope, String code) {
        return getScoped(scope, code, null);
    }

    /**
     * 按当前上下文租户（{@link TenantContextHolder}）优先、全局基线兜底获取提示词定义
     *
     * @param code 提示词编码
     * @return 匹配的 PromptDefinition
     */
    public PromptDefinition getForCurrentTenant(String code) {
        return getScoped(resolveCurrentTenantScope(), code, null);
    }

    /**
     * 按当前上下文租户优先、全局基线兜底获取指定版本或标签提示词定义
     *
     * @param code           提示词编码
     * @param versionOrLabel 版本号或发布标签
     * @return 匹配的 PromptDefinition
     */
    public PromptDefinition getForCurrentTenant(String code, String versionOrLabel) {
        return getScoped(resolveCurrentTenantScope(), code, versionOrLabel);
    }

    /**
     * 安全查找全局基线生效提示词定义（严格保持单参纯查全局语义，不存在返回 Optional.empty）
     *
     * @param code 提示词编码
     * @return Optional<PromptDefinition>
     */
    public Optional<PromptDefinition> find(String code) {
        return findScoped(null, code, null);
    }

    /**
     * 安全查找全局基线指定版本或标签的提示词定义
     *
     * @param code           提示词编码
     * @param versionOrLabel 版本号或标签
     * @return Optional<PromptDefinition>
     */
    public Optional<PromptDefinition> find(String code, String versionOrLabel) {
        return findScoped(null, code, versionOrLabel);
    }

    /**
     * 按当前上下文租户（{@link TenantContextHolder}）优先、全局基线兜底安全查找提示词定义
     *
     * @param code 提示词编码
     * @return Optional<PromptDefinition>
     */
    public Optional<PromptDefinition> findForCurrentTenant(String code) {
        return findScoped(resolveCurrentTenantScope(), code, null);
    }

    /**
     * 按当前上下文租户优先、全局基线兜底安全查找指定版本或标签提示词定义
     *
     * @param code           提示词编码
     * @param versionOrLabel 版本号或标签
     * @return Optional<PromptDefinition>
     */
    public Optional<PromptDefinition> findForCurrentTenant(String code, String versionOrLabel) {
        return findScoped(resolveCurrentTenantScope(), code, versionOrLabel);
    }

    /**
     * 按作用域优先、全局基线兜底安全查找提示词定义
     *
     * @param scope          作用域或租户标识（null 表示仅查全局）
     * @param code           提示词编码
     * @param versionOrLabel 可选版本号或发布标签
     * @return Optional<PromptDefinition>
     */
    public Optional<PromptDefinition> findScoped(String scope, String code, String versionOrLabel) {
        if (!StringUtils.hasText(code)) {
            return Optional.empty();
        }
        String normalizedScope = normalizeScope(scope);
        String cleanCode = code.trim();
        String target = StringUtils.hasText(versionOrLabel) ? versionOrLabel.trim() : null;

        if (normalizedScope != null) {
            refreshIfTtlExpired(normalizedScope, cleanCode);
        }
        refreshIfTtlExpired(null, cleanCode);

        lock.lock();
        try {
            if (normalizedScope != null) {
                CodeBucket scopedBucket = buckets.get(new ScopeKey(normalizedScope, cleanCode));
                if (scopedBucket != null) {
                    Optional<PromptDefinition> hit = target != null
                            ? scopedBucket.resolveByVersionOrLabel(target)
                            : scopedBucket.resolveDefault();
                    if (hit.isPresent()) {
                        return hit;
                    }
                }
            }
            CodeBucket globalBucket = buckets.get(new ScopeKey(null, cleanCode));
            if (globalBucket == null) {
                return Optional.empty();
            }
            return target != null
                    ? globalBucket.resolveByVersionOrLabel(target)
                    : globalBucket.resolveDefault();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 使用全局基线默认生效版本按宽松模式渲染提示词
     *
     * @param code      提示词编码
     * @param variables 变量映射
     * @return 渲染文本
     */
    public String render(String code, Map<String, ?> variables) {
        PromptDefinition def = get(code);
        return def.toTemplate().render(variables);
    }

    /**
     * 使用全局基线指定版本或标签按宽松模式渲染提示词
     *
     * @param code           提示词编码
     * @param versionOrLabel 版本号或标签
     * @param variables      变量映射
     * @return 渲染文本
     */
    public String render(String code, String versionOrLabel, Map<String, ?> variables) {
        PromptDefinition def = get(code, versionOrLabel);
        return def.toTemplate().render(variables);
    }

    /**
     * 按作用域优先、全局基线兜底以宽松模式渲染提示词
     *
     * @param scope          作用域或租户标识
     * @param code           提示词编码
     * @param versionOrLabel 可选版本号或发布标签
     * @param variables      变量映射
     * @return 渲染文本
     */
    public String renderScoped(String scope, String code, String versionOrLabel, Map<String, ?> variables) {
        PromptDefinition def = getScoped(scope, code, versionOrLabel);
        return def.toTemplate().render(variables);
    }

    /**
     * 按当前上下文租户优先、全局基线兜底以宽松模式渲染提示词
     *
     * @param code      提示词编码
     * @param variables 变量映射
     * @return 渲染文本
     */
    public String renderForCurrentTenant(String code, Map<String, ?> variables) {
        PromptDefinition def = getForCurrentTenant(code);
        return def.toTemplate().render(variables);
    }

    /**
     * 使用全局基线默认生效版本按严格校验模式渲染提示词（缺失任何占位变量或 requiredVariables 即刻抛出 AI_INVALID_PAYLOAD）
     *
     * @param code      提示词编码
     * @param variables 变量映射
     * @return 渲染文本
     */
    public String renderStrict(String code, Map<String, ?> variables) {
        PromptDefinition def = get(code);
        return renderDefinitionStrict(def, variables);
    }

    /**
     * 使用全局基线指定版本或标签按严格校验模式渲染提示词
     *
     * @param code           提示词编码
     * @param versionOrLabel 版本号或标签
     * @param variables      变量映射
     * @return 渲染文本
     */
    public String renderStrict(String code, String versionOrLabel, Map<String, ?> variables) {
        PromptDefinition def = get(code, versionOrLabel);
        return renderDefinitionStrict(def, variables);
    }

    /**
     * 按作用域优先、全局基线兜底以严格校验模式渲染提示词
     *
     * @param scope          作用域或租户标识
     * @param code           提示词编码
     * @param versionOrLabel 可选版本号或发布标签
     * @param variables      变量映射
     * @return 渲染文本
     */
    public String renderStrictScoped(String scope, String code, String versionOrLabel, Map<String, ?> variables) {
        PromptDefinition def = getScoped(scope, code, versionOrLabel);
        return renderDefinitionStrict(def, variables);
    }

    /**
     * 按当前上下文租户优先、全局基线兜底以严格校验模式渲染提示词
     *
     * @param code      提示词编码
     * @param variables 变量映射
     * @return 渲染文本
     */
    public String renderStrictForCurrentTenant(String code, Map<String, ?> variables) {
        PromptDefinition def = getForCurrentTenant(code);
        return renderDefinitionStrict(def, variables);
    }

    /**
     * 定向热刷新指定编码的提示词定义（回源拉取所有 PromptProvider 并覆盖来自提供者的版本）
     *
     * @param code 提示词编码
     */
    public void refresh(String code) {
        if (!StringUtils.hasText(code) || providers.isEmpty()) {
            return;
        }
        String cleanCode = code.trim();
        List<PromptDefinition> loaded = new ArrayList<>();
        for (PromptProvider provider : providers) {
            List<PromptDefinition> items = provider.loadByCode(cleanCode);
            if (items != null) {
                loaded.addAll(items);
            }
        }
        Map<ScopeKey, List<PromptDefinition>> grouped = new LinkedHashMap<>();
        for (PromptDefinition def : loaded) {
            if (def != null) {
                grouped.computeIfAbsent(new ScopeKey(def.getScope(), def.getCode()), k -> new ArrayList<>()).add(def);
            }
        }

        long now = System.currentTimeMillis();
        lock.lock();
        try {
            Iterator<Map.Entry<ScopeKey, CodeBucket>> it = buckets.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<ScopeKey, CodeBucket> entry = it.next();
                if (cleanCode.equals(entry.getKey().code())) {
                    entry.getValue().removeProviderDefinitions();
                    if (entry.getValue().isEmpty() && !grouped.containsKey(entry.getKey())) {
                        it.remove();
                    }
                }
            }
            for (Map.Entry<ScopeKey, List<PromptDefinition>> entry : grouped.entrySet()) {
                CodeBucket bucket = buckets.computeIfAbsent(entry.getKey(), k -> new CodeBucket());
                for (PromptDefinition def : entry.getValue()) {
                    bucket.put(def, true);
                }
                bucket.lastLoadedEpochMs = now;
            }
            if (grouped.isEmpty()) {
                CodeBucket bucket = buckets.computeIfAbsent(new ScopeKey(null, cleanCode), k -> new CodeBucket());
                bucket.lastLoadedEpochMs = now;
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
        notifyRefresh(null, cleanCode, true, false, PromptRefreshedEvent.Action.REFRESH);
        log.debug("[AI-PROMPT] 定向刷新提示词定义完成 [code={}, count={}]", cleanCode, loaded.size());
    }

    /**
     * 定向热刷新指定作用域与编码的提示词定义
     *
     * @param scope 作用域或租户标识（null 表示全局）
     * @param code  提示词编码
     */
    public void refresh(String scope, String code) {
        if (!StringUtils.hasText(code) || providers.isEmpty()) {
            return;
        }
        String normalizedScope = normalizeScope(scope);
        String cleanCode = code.trim();
        refreshScopedInternal(normalizedScope, cleanCode);
        notifyRefresh(normalizedScope, cleanCode, false, false, PromptRefreshedEvent.Action.REFRESH);
    }

    /**
     * 全量热刷新所有外部 PromptProvider 提供的提示词定义
     */
    public void refreshAll() {
        if (providers.isEmpty()) {
            return;
        }
        refreshAllInternal();
        notifyRefresh(null, null, true, false, PromptRefreshedEvent.Action.REFRESH);
    }

    /**
     * 定向失效指定全局编码缓存并触发本地监听与跨节点集群广播
     *
     * @param code 提示词编码
     */
    public void invalidate(String code) {
        invalidate(null, code);
    }

    /**
     * 定向失效指定作用域与编码的缓存并触发本地监听与跨节点集群广播
     *
     * @param scope 作用域或租户标识（null 表示全局）
     * @param code  提示词编码
     */
    public void invalidate(String scope, String code) {
        if (!StringUtils.hasText(code)) {
            return;
        }
        String normalizedScope = normalizeScope(scope);
        String cleanCode = code.trim();
        ScopeKey targetKey = new ScopeKey(normalizedScope, cleanCode);

        lock.lock();
        try {
            buckets.remove(targetKey);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }

        notifyRefresh(normalizedScope, cleanCode, false, false, PromptRefreshedEvent.Action.INVALIDATE);
        publishClusterBroadcast(normalizedScope, cleanCode, false);
        log.info("[AI-PROMPT] 已定向失效提示词缓存 [scope={}, code={}]", normalizedScope, cleanCode);
    }

    /**
     * 清空全量提示词缓存并触发跨节点集群广播
     */
    public void invalidateAll() {
        lock.lock();
        try {
            buckets.clear();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
        notifyRefresh(null, null, true, false, PromptRefreshedEvent.Action.INVALIDATE);
        publishClusterBroadcast(null, null, true);
        log.info("[AI-PROMPT] 已全量失效本地提示词缓存并广播集群同步");
    }

    /**
     * 接收并应用来自远端节点的集群失效广播（仅处理本地状态与事件回调，不再二次广播防风暴）
     *
     * @param scope     作用域或租户标识
     * @param code      提示词编码
     * @param allScopes 是否覆盖全部作用域
     */
    public void applyClusterInvalidation(String scope, String code, boolean allScopes) {
        String normalizedScope = normalizeScope(scope);
        String cleanCode = StringUtils.hasText(code) ? code.trim() : null;

        if (!providers.isEmpty()) {
            if (cleanCode == null || allScopes) {
                refreshAllInternal();
            } else {
                refreshScopedInternal(normalizedScope, cleanCode);
            }
        } else {
            lock.lock();
            try {
                if (cleanCode == null || allScopes) {
                    buckets.clear();
                } else {
                    buckets.remove(new ScopeKey(normalizedScope, cleanCode));
                }
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }

        notifyRefresh(normalizedScope, cleanCode, allScopes, true, PromptRefreshedEvent.Action.INVALIDATE);
        log.info("[AI-PROMPT] 已应用远端集群提示词同步指令 [scope={}, code={}, allScopes={}]",
                normalizedScope, cleanCode, allScopes);
    }

    /**
     * 获取当前注册表中所有提示词版本定义只读快照（未加载时保底返回空集合）
     *
     * @return 只读定义列表
     */
    public List<PromptDefinition> listDefinitions() {
        lock.lock();
        try {
            if (buckets.isEmpty()) {
                return Collections.emptyList();
            }
            List<PromptDefinition> result = new ArrayList<>();
            for (CodeBucket bucket : buckets.values()) {
                result.addAll(bucket.all());
            }
            return Collections.unmodifiableList(result);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void refreshScopedInternal(String normalizedScope, String cleanCode) {
        List<PromptDefinition> loaded = new ArrayList<>();
        for (PromptProvider provider : providers) {
            List<PromptDefinition> items = provider.loadByCode(normalizedScope, cleanCode);
            if (items != null) {
                loaded.addAll(items);
            }
        }
        ScopeKey key = new ScopeKey(normalizedScope, cleanCode);
        long now = System.currentTimeMillis();
        lock.lock();
        try {
            if (loaded.isEmpty()) {
                CodeBucket existing = buckets.get(key);
                if (existing != null) {
                    existing.removeProviderDefinitions();
                    if (existing.isEmpty()) {
                        buckets.remove(key);
                    } else {
                        existing.lastLoadedEpochMs = now;
                    }
                }
            } else {
                CodeBucket bucket = buckets.computeIfAbsent(key, k -> new CodeBucket());
                bucket.replaceProviderDefinitions(loaded);
                bucket.lastLoadedEpochMs = now;
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private void refreshAllInternal() {
        List<PromptDefinition> allLoaded = new ArrayList<>();
        for (PromptProvider provider : providers) {
            List<PromptDefinition> items = provider.loadAll();
            if (items != null) {
                allLoaded.addAll(items);
            }
        }

        Map<ScopeKey, List<PromptDefinition>> grouped = new LinkedHashMap<>();
        for (PromptDefinition def : allLoaded) {
            if (def != null) {
                grouped.computeIfAbsent(new ScopeKey(def.getScope(), def.getCode()), k -> new ArrayList<>()).add(def);
            }
        }

        long now = System.currentTimeMillis();
        lock.lock();
        try {
            Iterator<Map.Entry<ScopeKey, CodeBucket>> it = buckets.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<ScopeKey, CodeBucket> entry = it.next();
                entry.getValue().removeProviderDefinitions();
                if (entry.getValue().isEmpty() && !grouped.containsKey(entry.getKey())) {
                    it.remove();
                }
            }
            for (Map.Entry<ScopeKey, List<PromptDefinition>> entry : grouped.entrySet()) {
                CodeBucket bucket = buckets.computeIfAbsent(entry.getKey(), k -> new CodeBucket());
                for (PromptDefinition def : entry.getValue()) {
                    bucket.put(def, true);
                }
                bucket.lastLoadedEpochMs = now;
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
        log.info("[AI-PROMPT] 完成提示词全量加载/刷新，共加载外部定义 {} 条", allLoaded.size());
    }

    private void notifyRefresh(
            String scope,
            String code,
            boolean allScopes,
            boolean fromCluster,
            PromptRefreshedEvent.Action action) {
        PromptRefreshedEvent event = new PromptRefreshedEvent(this, scope, code, allScopes, fromCluster, action);
        for (PromptInvalidationListener listener : invalidationListeners) {
            try {
                listener.onInvalidated(event);
            } catch (Throwable t) {
                log.warn("[AI-PROMPT] PromptInvalidationListener 执行异常: {}", t.getMessage());
            }
        }
        ApplicationEventPublisher publisher = this.eventPublisher;
        if (publisher != null) {
            try {
                publisher.publishEvent(event);
            } catch (Throwable t) {
                log.warn("[AI-PROMPT] 发布 PromptRefreshedEvent 异常: {}", t.getMessage());
            }
        }
    }

    private void publishClusterBroadcast(String scope, String code, boolean allScopes) {
        PromptInvalidationBroadcaster currentBroadcaster = this.broadcaster;
        if (currentBroadcaster != null) {
            try {
                currentBroadcaster.publishInvalidation(scope, code, allScopes);
            } catch (Throwable t) {
                log.warn("[AI-PROMPT] 广播提示词集群失效异常: {}", t.getMessage());
            }
        }
    }

    private String renderDefinitionStrict(PromptDefinition def, Map<String, ?> variables) {
        return def.toTemplate().renderStrict(variables, def.getRequiredVariables());
    }

    private void refreshIfTtlExpired(String normalizedScope, String code) {
        Duration ttl = properties.getCacheTtl();
        if (ttl == null || ttl.isNegative() || ttl.isZero() || providers.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        long ttlMs = ttl.toMillis();
        boolean expired;
        ScopeKey key = new ScopeKey(normalizedScope, code);
        lock.lock();
        try {
            CodeBucket bucket = buckets.get(key);
            if (bucket == null) {
                expired = (now - lastMissingRefreshEpochMs) >= ttlMs;
                if (expired) {
                    lastMissingRefreshEpochMs = now;
                }
            } else {
                expired = (now - bucket.lastLoadedEpochMs) >= ttlMs;
            }
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
        if (expired) {
            refreshScopedInternal(normalizedScope, code);
        }
    }

    private static String normalizeScope(String scope) {
        return StringUtils.hasText(scope) ? scope.trim() : null;
    }

    private static String resolveCurrentTenantScope() {
        if (TenantContextHolder.isIgnoreTenant()) {
            return null;
        }
        String tenantId = TenantContextHolder.getTenantId();
        return StringUtils.hasText(tenantId) ? tenantId.trim() : null;
    }

    private record ScopeKey(String scope, String code) {
    }

    /**
     * 单个提示词作用域与编码的多版本/多标签管理桶（仅在 Registry ReentrantLock 内访问）
     */
    private static final class CodeBucket {

        private final Map<String, PromptDefinition> versions = new LinkedHashMap<>();
        private final Set<String> providerVersions = new HashSet<>();
        private final Map<String, String> labelToVersion = new LinkedHashMap<>();
        private PromptDefinition latest;
        private long lastLoadedEpochMs;

        void put(PromptDefinition definition, boolean fromProvider) {
            String ver = definition.getVersion();
            PromptDefinition existing = versions.get(ver);
            if (existing != null && StringUtils.hasText(existing.getLabel())) {
                String oldLabel = existing.getLabel().toLowerCase(Locale.ROOT);
                if (ver.equals(labelToVersion.get(oldLabel))) {
                    labelToVersion.remove(oldLabel);
                }
            }
            versions.put(ver, definition);
            if (fromProvider) {
                providerVersions.add(ver);
            } else {
                providerVersions.remove(ver);
            }
            if (StringUtils.hasText(definition.getLabel())) {
                labelToVersion.put(definition.getLabel().toLowerCase(Locale.ROOT), ver);
            }
            latest = definition;
        }

        void removeProviderDefinitions() {
            if (providerVersions.isEmpty()) {
                return;
            }
            for (String ver : new ArrayList<>(providerVersions)) {
                PromptDefinition removed = versions.remove(ver);
                if (removed != null && StringUtils.hasText(removed.getLabel())) {
                    String lbl = removed.getLabel().toLowerCase(Locale.ROOT);
                    if (ver.equals(labelToVersion.get(lbl))) {
                        labelToVersion.remove(lbl);
                    }
                }
            }
            providerVersions.clear();
            recomputeLatest();
        }

        void replaceProviderDefinitions(List<PromptDefinition> loaded) {
            removeProviderDefinitions();
            for (PromptDefinition def : loaded) {
                put(def, true);
            }
        }

        Optional<PromptDefinition> resolveDefault() {
            String prodVer = labelToVersion.get(DEFAULT_PROD_LABEL);
            if (prodVer != null && versions.containsKey(prodVer)) {
                return Optional.of(versions.get(prodVer));
            }
            String latestLabelVer = labelToVersion.get("latest");
            if (latestLabelVer != null && versions.containsKey(latestLabelVer)) {
                return Optional.of(versions.get(latestLabelVer));
            }
            return Optional.ofNullable(latest);
        }

        Optional<PromptDefinition> resolveByVersionOrLabel(String target) {
            if (versions.containsKey(target)) {
                return Optional.of(versions.get(target));
            }
            String byLabelVer = labelToVersion.get(target.toLowerCase(Locale.ROOT));
            if (byLabelVer != null && versions.containsKey(byLabelVer)) {
                return Optional.of(versions.get(byLabelVer));
            }
            return Optional.empty();
        }

        Collection<PromptDefinition> all() {
            return versions.values();
        }

        boolean isEmpty() {
            return versions.isEmpty();
        }

        private void recomputeLatest() {
            PromptDefinition last = null;
            for (PromptDefinition def : versions.values()) {
                last = def;
            }
            latest = last;
        }
    }
}
