package io.github.atengk.boot.web.dict;

import io.github.atengk.boot.core.annotation.EnumAlias;
import io.github.atengk.boot.core.concurrent.ConcurrentLruCache;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.model.OptionItem;
import io.github.atengk.boot.core.util.EnumUtil;
import io.github.atengk.boot.core.util.StringUtil;
import io.github.atengk.boot.web.enums.EnumNamingStrategy;
import io.github.atengk.boot.web.properties.EnumDictionaryProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.BeanClassLoaderAware;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.MessageSource;
import org.springframework.context.MessageSourceAware;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.ResourceLoaderAware;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.util.ClassUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 枚举字典启动期扫描注册中心
 * <p>
 * 负责扫描指定包路径下实现 {@link IBaseEnum} 的枚举，执行别名冲突与保留路径防卫，构建原子不可变快照
 * 并依托 Core 原生 {@link ConcurrentLruCache} 实现零 Carrier Pinning、抗 {@code Accept-Language} 缓存投毒、
 * 带版本号原子一致性的多语言选项缓存，对外派发 {@link OptionItem#copy()} 防御副本杜绝调用方污染共享缓存。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-28
 */
public class EnumDictionaryRegistry implements InitializingBean, BeanClassLoaderAware, ResourceLoaderAware, MessageSourceAware, ApplicationListener<ApplicationEvent> {

    private static final Logger log = LoggerFactory.getLogger(EnumDictionaryRegistry.class);
    private static final int MAX_LOCALIZED_CACHE_SIZE = 64;
    private static final String RESERVED_BATCH_ALIAS = "batch";

    private final EnumDictionaryProperties properties;
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicLong versionGenerator = new AtomicLong(0L);
    private ClassLoader classLoader;
    private ResourceLoader resourceLoader;
    private volatile MessageSource messageSource;

    /**
     * 原子不可变字典注册快照（保证 dictMap / aliasToClassMap / version 三者永远一致）
     */
    private volatile RegistrySnapshot snapshot = RegistrySnapshot.EMPTY;

    private final Set<Class<?>> manualEnumClasses = new LinkedHashSet<>();

    /**
     * 多语言选项模型 LRU 本地化缓存（按 Locale 隔离，Single-Flight 锁外计算无 Pinning，自动 LRU 淘汰防投毒）
     */
    private final ConcurrentLruCache<Locale, VersionedLocalizedDict> localizedDictCache =
            new ConcurrentLruCache<>(MAX_LOCALIZED_CACHE_SIZE);

    public EnumDictionaryRegistry(EnumDictionaryProperties properties) {
        this(properties, null);
    }

    public EnumDictionaryRegistry(EnumDictionaryProperties properties, MessageSource messageSource) {
        this.properties = properties != null ? properties : new EnumDictionaryProperties();
        this.messageSource = messageSource;
    }

    @Override
    public void setBeanClassLoader(ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    @Override
    public void setResourceLoader(ResourceLoader resourceLoader) {
        this.resourceLoader = resourceLoader;
    }

    @Override
    public void setMessageSource(MessageSource messageSource) {
        if (this.messageSource == null && messageSource != null) {
            this.messageSource = messageSource;
            this.localizedDictCache.clear();
        }
    }

    @Override
    public void afterPropertiesSet() {
        scanAndRegister();
    }

    /**
     * 清空全部语种的枚举字典本地化缓存
     */
    public void clearLocalizedCache() {
        this.localizedDictCache.clear();
    }

    /**
     * 按指定语种清空枚举字典本地化缓存（当 locale 为 null 时清空全部语种缓存）
     *
     * @param locale 待失效的目标语种；为 null 时执行全量清理
     */
    public void clearLocalizedCache(Locale locale) {
        if (locale == null) {
            this.localizedDictCache.clear();
            return;
        }
        this.localizedDictCache.remove(locale);
    }

    /**
     * 监听 Spring 应用事件并在接收到枚举字典刷新或外部多语言词条刷新事件时自动失效受影响语种缓存
     *
     * @param event Spring 应用事件
     */
    @Override
    public void onApplicationEvent(ApplicationEvent event) {
        if (event == null) {
            return;
        }
        if (event instanceof EnumDictionaryRefreshEvent refreshEvent) {
            clearLocalizedCache(refreshEvent.getLocale());
            return;
        }
        Object payload;
        if (event instanceof PayloadApplicationEvent<?> payloadEvent) {
            payload = payloadEvent.getPayload();
            if (payload instanceof EnumDictionaryRefreshEvent refreshEvent) {
                clearLocalizedCache(refreshEvent.getLocale());
                return;
            }
        } else {
            // 快路径跳过标准 Spring 框架内部事件，避免无意义反射探测
            String eventClassName = event.getClass().getName();
            if (eventClassName.startsWith("org.springframework.")) {
                return;
            }
            payload = event;
        }
        if (isDecoupledI18nRefreshEvent(payload)) {
            clearLocalizedCache(extractOptionalLocale(payload));
        }
    }

    private boolean isDecoupledI18nRefreshEvent(Object eventOrPayload) {
        if (eventOrPayload == null) {
            return false;
        }
        String simpleName = eventOrPayload.getClass().getSimpleName();
        return simpleName.endsWith("MessageRefreshEvent")
                || simpleName.endsWith("MessagesRefreshedEvent")
                || simpleName.endsWith("I18nRefreshEvent")
                || simpleName.endsWith("LocaleRefreshEvent");
    }

    private Locale extractOptionalLocale(Object eventOrPayload) {
        try {
            var method = eventOrPayload.getClass().getMethod("getLocale");
            Object value = method.invoke(eventOrPayload);
            return (value instanceof Locale locale) ? locale : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * 执行包路径扫描与注册
     */
    public void scanAndRegister() {
        lock.lock();
        try {
            List<String> scanPackages = properties.getScanPackages();
            if ((scanPackages == null || scanPackages.isEmpty()) && manualEnumClasses.isEmpty()) {
                log.info("ateng-boot: 未配置枚举扫描包路径 [ateng.boot.web.enum.scan-packages]，枚举字典注册表保持为空");
                this.snapshot = new RegistrySnapshot(Collections.emptyMap(), Collections.emptyMap(), versionGenerator.incrementAndGet());
                this.localizedDictCache.clear();
                return;
            }

            ClassLoader targetClassLoader = this.classLoader != null ? this.classLoader : ClassUtils.getDefaultClassLoader();
            ClassPathScanningCandidateComponentProvider scanner = createScanner();

            Map<String, Class<?>> tempAliasMap = new LinkedHashMap<>();
            Map<String, List<OptionItem<Object>>> tempDictMap = new LinkedHashMap<>();
            EnumNamingStrategy strategy = properties.getNamingStrategy() != null
                    ? properties.getNamingStrategy()
                    : EnumNamingStrategy.LOWER_CAMEL_CASE;

            if (scanPackages != null) {
                for (String scanPackage : scanPackages) {
                    if (!StringUtil.hasText(scanPackage)) {
                        continue;
                    }
                    String trimmedPackage = scanPackage.trim();
                    for (var candidate : scanner.findCandidateComponents(trimmedPackage)) {
                        if (candidate instanceof AnnotatedBeanDefinition annotatedBeanDefinition) {
                            AnnotationMetadata metadata = annotatedBeanDefinition.getMetadata();
                            try {
                                Class<?> clazz = ClassUtils.forName(metadata.getClassName(), targetClassLoader);
                                registerEnum(clazz, strategy, tempAliasMap, tempDictMap);
                            } catch (ClassNotFoundException | LinkageError e) {
                                log.error("ateng-boot: 加载待注册枚举类失败: {}", metadata.getClassName(), e);
                            }
                        }
                    }
                }
            }
            for (Class<?> manualClass : manualEnumClasses) {
                registerEnum(manualClass, strategy, tempAliasMap, tempDictMap);
            }

            RegistrySnapshot nextSnapshot = new RegistrySnapshot(
                    Collections.unmodifiableMap(tempDictMap),
                    Collections.unmodifiableMap(tempAliasMap),
                    versionGenerator.incrementAndGet()
            );
            this.snapshot = nextSnapshot;
            this.localizedDictCache.clear();
            log.info("ateng-boot: 成功完成枚举字典扫描与预编译，共注册 {} 个枚举字典: {}",
                    nextSnapshot.dictMap().size(), nextSnapshot.dictMap().keySet());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    /**
     * 手动注册单个枚举类（支持编程动态扩展与单元测试；冲突时事务性回滚不污染手动注册集）
     *
     * @param clazz 待注册的枚举类
     */
    public void register(Class<?> clazz) {
        if (clazz == null) {
            return;
        }
        lock.lock();
        try {
            EnumNamingStrategy strategy = properties.getNamingStrategy() != null
                    ? properties.getNamingStrategy()
                    : EnumNamingStrategy.LOWER_CAMEL_CASE;
            RegistrySnapshot current = this.snapshot;
            Map<String, Class<?>> tempAliasMap = new LinkedHashMap<>(current.aliasToClassMap());
            Map<String, List<OptionItem<Object>>> tempDictMap = new LinkedHashMap<>(current.dictMap());
            // 先校验并注册，成功后再写入 manualEnumClasses，避免别名冲突异常污染历史集合
            boolean registered = registerEnum(clazz, strategy, tempAliasMap, tempDictMap);
            if (!registered) {
                return;
            }
            manualEnumClasses.add(clazz);
            this.snapshot = new RegistrySnapshot(
                    Collections.unmodifiableMap(tempDictMap),
                    Collections.unmodifiableMap(tempAliasMap),
                    versionGenerator.incrementAndGet()
            );
            this.localizedDictCache.clear();
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private boolean registerEnum(Class<?> clazz, EnumNamingStrategy strategy,
                                 Map<String, Class<?>> aliasMap, Map<String, List<OptionItem<Object>>> dict) {
        if (clazz == null || !clazz.isEnum() || !IBaseEnum.class.isAssignableFrom(clazz)) {
            return false;
        }

        String alias = resolveAlias(clazz, strategy);
        if (RESERVED_BATCH_ALIAS.equalsIgnoreCase(alias)) {
            throw new IllegalStateException(String.format(
                    "ateng-boot: 枚举类 [%s] 解析出的别名 [%s] 与批量接口保留路径 '/batch' 冲突，请通过 @EnumAlias 显式指定其他别名！",
                    clazz.getName(), alias
            ));
        }

        // 冲突防卫：启动期 Fail-Fast
        Class<?> existing = aliasMap.get(alias);
        if (existing != null && !existing.equals(clazz)) {
            throw new IllegalStateException(String.format(
                    "ateng-boot: 检测到枚举字典别名碰撞冲突！别名 [%s] 同时被 [%s] 与 [%s] 使用，请通过 @EnumAlias 显式指定唯一别名以解决冲突！",
                    alias, existing.getName(), clazz.getName()
            ));
        }

        aliasMap.put(alias, clazz);
        List<OptionItem<Object>> options = EnumUtil.toOptionsUntyped(clazz);
        dict.put(alias, options);
        return true;
    }

    private String resolveAlias(Class<?> clazz, EnumNamingStrategy strategy) {
        EnumAlias aliasAnn = clazz.getAnnotation(EnumAlias.class);
        if (aliasAnn != null && StringUtil.hasText(aliasAnn.value())) {
            return aliasAnn.value().trim();
        }
        return strategy.resolve(clazz);
    }

    private ClassPathScanningCandidateComponentProvider createScanner() {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition beanDefinition) {
                AnnotationMetadata metadata = beanDefinition.getMetadata();
                return metadata.isIndependent();
            }
        };
        if (this.resourceLoader != null) {
            scanner.setResourceLoader(this.resourceLoader);
        }
        scanner.addIncludeFilter(new AssignableTypeFilter(IBaseEnum.class));
        return scanner;
    }

    /**
     * 根据别名获取单个枚举字典选项列表（自动感知当前请求上下文多语言，返回防御性副本）
     *
     * @param name 枚举别名
     * @return 选项列表副本，未找到返回 null
     */
    public List<OptionItem<Object>> getOptions(String name) {
        return getOptions(name, null);
    }

    /**
     * 根据别名与指定区域设置获取单个枚举字典选项列表（返回防御性副本）
     *
     * @param name   枚举别名
     * @param locale 区域设置
     * @return 选项列表副本，未找到返回 null
     */
    public List<OptionItem<Object>> getOptions(String name, Locale locale) {
        if (name == null) {
            return null;
        }
        List<OptionItem<Object>> cached = getOrComputeLocalizedDict(locale).get(name);
        return copyOptions(cached);
    }

    /**
     * 批量获取指定别名集合的枚举字典映射（自动感知当前请求上下文多语言，返回防御性副本）
     *
     * @param names 枚举别名列表
     * @return 匹配的字典映射（过滤未找到的名称）
     */
    public Map<String, List<OptionItem<Object>>> getBatchOptions(Collection<String> names) {
        return getBatchOptions(names, null);
    }

    /**
     * 批量获取指定别名集合与区域设置的枚举字典映射（返回防御性副本）
     *
     * @param names  枚举别名列表
     * @param locale 区域设置
     * @return 匹配的字典映射（过滤未找到的名称）
     */
    public Map<String, List<OptionItem<Object>>> getBatchOptions(Collection<String> names, Locale locale) {
        if (names == null || names.isEmpty()) {
            return Collections.emptyMap();
        }
        return filterBatch(getOrComputeLocalizedDict(locale), names);
    }

    /**
     * 获取全量已开放的枚举字典映射（自动感知当前请求上下文多语言，返回防御性副本）
     *
     * @return 全量不可变字典映射
     */
    public Map<String, List<OptionItem<Object>>> getAllOptions() {
        return getAllOptions(null);
    }

    /**
     * 获取全量已开放的指定区域设置枚举字典映射（返回防御性副本）
     *
     * @param locale 区域设置
     * @return 全量不可变字典映射
     */
    public Map<String, List<OptionItem<Object>>> getAllOptions(Locale locale) {
        Map<String, List<OptionItem<Object>>> source = getOrComputeLocalizedDict(locale);
        if (source.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, List<OptionItem<Object>>> copied = new LinkedHashMap<>(source.size());
        for (Map.Entry<String, List<OptionItem<Object>>> entry : source.entrySet()) {
            copied.put(entry.getKey(), copyOptions(entry.getValue()));
        }
        return Collections.unmodifiableMap(copied);
    }

    private Map<String, List<OptionItem<Object>>> getOrComputeLocalizedDict(Locale locale) {
        RegistrySnapshot current = this.snapshot;
        MessageSource ms = this.messageSource;
        if (ms == null || current.dictMap().isEmpty()) {
            return current.dictMap();
        }
        Locale targetLocale = locale != null ? locale : resolveCurrentLocale();
        VersionedLocalizedDict cached = localizedDictCache.get(targetLocale);
        if (cached != null && cached.version() == current.version()) {
            return cached.dict();
        }
        // 使用 ConcurrentLruCache 单飞计算（锁外执行 MessageSource，避免虚拟线程 Carrier Pinning）
        VersionedLocalizedDict computed = localizedDictCache.computeIfAbsent(
                targetLocale,
                key -> new VersionedLocalizedDict(current.version(), buildLocalizedDict(current, ms, key))
        );
        if (computed != null && computed.version() == current.version()) {
            return computed.dict();
        }
        // 发生并发注册版本号推进时，针对最新快照重算并在版本一致时更新 LRU 槽位
        Map<String, List<OptionItem<Object>>> fresh = buildLocalizedDict(current, ms, targetLocale);
        if (this.snapshot.version() == current.version()) {
            localizedDictCache.put(targetLocale, new VersionedLocalizedDict(current.version(), fresh));
        }
        return fresh;
    }

    private Map<String, List<OptionItem<Object>>> filterBatch(Map<String, List<OptionItem<Object>>> source, Collection<String> names) {
        Map<String, List<OptionItem<Object>>> result = new LinkedHashMap<>(names.size());
        for (String name : names) {
            if (name != null) {
                List<OptionItem<Object>> options = source.get(name);
                if (options != null) {
                    result.put(name, copyOptions(options));
                }
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static List<OptionItem<Object>> copyOptions(List<OptionItem<Object>> options) {
        if (options == null) {
            return null;
        }
        if (options.isEmpty()) {
            return Collections.emptyList();
        }
        List<OptionItem<Object>> copies = new ArrayList<>(options.size());
        for (OptionItem<Object> item : options) {
            copies.add(item != null ? item.copy() : null);
        }
        return Collections.unmodifiableList(copies);
    }

    private Map<String, List<OptionItem<Object>>> buildLocalizedDict(RegistrySnapshot current,
                                                                     MessageSource ms,
                                                                     Locale locale) {
        if (current.dictMap().isEmpty() || ms == null) {
            return current.dictMap();
        }

        Map<String, List<OptionItem<Object>>> result = new LinkedHashMap<>(current.aliasToClassMap().size());
        for (Map.Entry<String, Class<?>> entry : current.aliasToClassMap().entrySet()) {
            String alias = entry.getKey();
            Class<?> clazz = entry.getValue();
            Object[] constants = clazz.getEnumConstants();
            if (constants == null || constants.length == 0) {
                result.put(alias, Collections.emptyList());
                continue;
            }

            List<OptionItem<Object>> options = new ArrayList<>(constants.length);
            for (Object constant : constants) {
                if (constant instanceof IBaseEnum<?> baseEnum) {
                    String defaultLabel = baseEnum.getLabel();
                    String enumName = ((Enum<?>) constant).name();
                    String label = resolveLocalizedLabel(ms, alias, clazz.getSimpleName(), enumName, defaultLabel, locale);
                    options.add(OptionItem.of(baseEnum.getCode(), label, baseEnum.getDisabled(), baseEnum.getExtra()));
                }
            }
            result.put(alias, Collections.unmodifiableList(options));
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * 按别名优先策略解析枚举国际化文案：
     * 1. {@code enum.<alias>.<CONSTANT>}（支持多模块同名枚举通过 @EnumAlias 区分词条）；
     * 2. 回退 {@code enum.<SimpleName>.<CONSTANT>}（向后兼容既有词条规范）；
     * 3. 兜底返回枚举默认 {@code label}。
     */
    private static String resolveLocalizedLabel(MessageSource ms,
                                                String alias,
                                                String simpleName,
                                                String enumName,
                                                String defaultLabel,
                                                Locale locale) {
        String aliasKey = "enum." + alias + "." + enumName;
        String simpleKey = "enum." + simpleName + "." + enumName;
        try {
            if (!aliasKey.equals(simpleKey)) {
                String aliasTranslated = ms.getMessage(aliasKey, null, null, locale);
                if (aliasTranslated != null) {
                    return aliasTranslated;
                }
            }
            String simpleTranslated = ms.getMessage(simpleKey, null, defaultLabel, locale);
            return simpleTranslated != null ? simpleTranslated : defaultLabel;
        } catch (Exception ignored) {
            return defaultLabel;
        }
    }

    private Locale resolveCurrentLocale() {
        try {
            Locale locale = LocaleContextHolder.getLocale();
            return locale != null ? locale : Locale.getDefault();
        } catch (Exception ignored) {
            return Locale.getDefault();
        }
    }

    /**
     * 判断是否包含指定别名的枚举字典
     *
     * @param name 枚举别名
     * @return 是否包含
     */
    public boolean contains(String name) {
        return name != null && snapshot.dictMap().containsKey(name);
    }

    /**
     * 根据别名获取对应枚举 Class
     *
     * @param name 枚举别名
     * @return 枚举 Class，未找到返回 null
     */
    public Class<?> getEnumClass(String name) {
        return name != null ? snapshot.aliasToClassMap().get(name) : null;
    }

    /**
     * 获取所有已注册的字典别名集合
     *
     * @return 别名 Set
     */
    public Set<String> getAliases() {
        return snapshot.dictMap().keySet();
    }

    private record RegistrySnapshot(
            Map<String, List<OptionItem<Object>>> dictMap,
            Map<String, Class<?>> aliasToClassMap,
            long version
    ) {
        private static final RegistrySnapshot EMPTY =
                new RegistrySnapshot(Collections.emptyMap(), Collections.emptyMap(), 0L);
    }

    private record VersionedLocalizedDict(
            long version,
            Map<String, List<OptionItem<Object>>> dict
    ) {
    }
}
