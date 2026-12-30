package io.github.atengk.boot.core.context;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * 异步线程池上下文传播装饰器
 * 抓取当前调用线程的核心四维上下文快照（MDC 链路追踪、User 身份与 RunAs 标识、Tenant 租户标识、IgnoreTenant 忽略标志）
 * 及通过 {@link AsyncContextSnapshotProvider} 注册的扩展上下文维度，
 * 在异步工作线程中按正序精准还原，并在任务执行结束后按严格 LIFO 逆序恢复原始工作线程现场，杜绝线程池污染与跨租户数据越权
 *
 * @author Ateng
 * @since 2026-10-15
 */
public final class AsyncContext {

    private static final Logger log = LoggerFactory.getLogger(AsyncContext.class);

    private static final CopyOnWriteArrayList<AsyncContextSnapshotProvider> PROVIDERS = new CopyOnWriteArrayList<>();

    static {
        // 单项隔离加载 SPI 扩展提供者，避免单个坏 SPI 连坐阻断后续合法扩展
        loadSpiProviders(AsyncContext.class.getClassLoader());
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null && tccl != AsyncContext.class.getClassLoader()) {
            loadSpiProviders(tccl);
        }
    }

    private AsyncContext() {
    }

    private static void loadSpiProviders(ClassLoader classLoader) {
        try {
            ServiceLoader<AsyncContextSnapshotProvider> loader =
                    ServiceLoader.load(AsyncContextSnapshotProvider.class, classLoader);
            Iterator<AsyncContextSnapshotProvider> iterator = loader.iterator();
            while (true) {
                try {
                    if (!iterator.hasNext()) {
                        break;
                    }
                    AsyncContextSnapshotProvider provider = iterator.next();
                    registerSnapshotProvider(provider);
                } catch (Throwable ex) {
                    if (isFatalJvmError(ex)) {
                        throw (Error) ex;
                    }
                    log.warn("ateng-boot: 加载单个 AsyncContextSnapshotProvider SPI 失败，已跳过继续加载其余扩展: {}",
                            ex.getMessage());
                }
            }
        } catch (Throwable ex) {
            if (isFatalJvmError(ex)) {
                throw (Error) ex;
            }
            log.warn("ateng-boot: 扫描 AsyncContextSnapshotProvider SPI 列表异常: {}", ex.getMessage());
        }
    }

    /**
     * 注册自定义异步上下文快照提供者（原子防重：同一实例或内置 Locale 提供者同类不重复注册）
     *
     * @param provider 上下文快照提供者
     */
    public static void registerSnapshotProvider(AsyncContextSnapshotProvider provider) {
        registerSnapshotProviderIfAbsent(provider);
    }

    /**
     * 原子防重注册自定义异步上下文快照提供者并返回本次是否实际完成新注册
     *
     * @param provider 上下文快照提供者
     * @return 若本次成功新增注册返回 true；若入参为 null 或已存在则返回 false
     */
    public static boolean registerSnapshotProviderIfAbsent(AsyncContextSnapshotProvider provider) {
        if (provider == null) {
            return false;
        }
        // 避免 SPI 与 Spring Bean 同时注册同一个无状态内置提供者导致重复执行两遍
        if (provider instanceof LocaleAsyncContextSnapshotProvider) {
            for (AsyncContextSnapshotProvider existing : PROVIDERS) {
                if (existing.getClass() == provider.getClass()) {
                    return false;
                }
            }
        }
        return PROVIDERS.addIfAbsent(provider);
    }

    /**
     * 注销已注册的异步上下文快照提供者
     *
     * @param provider 上下文快照提供者
     */
    public static void unregisterSnapshotProvider(AsyncContextSnapshotProvider provider) {
        if (provider != null) {
            PROVIDERS.remove(provider);
        }
    }

    /**
     * 获取当前已注册的全部扩展上下文快照提供者只读视图
     *
     * @return 不可变提供者列表
     */
    public static List<AsyncContextSnapshotProvider> getSnapshotProviders() {
        return Collections.unmodifiableList(new ArrayList<>(PROVIDERS));
    }

    /**
     * 捕获调用方线程全维度上下文完整快照
     *
     * @return 完整的上下文快照
     */
    public static ContextSnapshot capture() {
        return ContextSnapshot.capture();
    }

    /**
     * 纯净克隆工作线程执行前的上下文现场
     *
     * @return 工作线程执行前的原始现场
     */
    public static ContextSnapshot capturePrevious() {
        return ContextSnapshot.capturePrevious();
    }

    /**
     * 将目标上下文快照应用到当前线程并返回确定性现场还原作用域句柄，配合 try-with-resources 使用，
     * 彻底替代手工 {@code capturePrevious() + try/finally restore()} 样板代码
     *
     * @param snapshot 待应用的上下文快照（null 时仅保持当前线程并在关闭时还原进入前现场）
     * @return 作用域清理句柄
     */
    public static ContextScope openScope(ContextSnapshot snapshot) {
        ContextSnapshot previous = ContextSnapshot.capturePrevious();
        if (snapshot != null) {
            try {
                snapshot.apply();
            } catch (Throwable ex) {
                previous.restore();
                throw ex;
            }
        }
        return previous::restore;
    }

    /**
     * 异步上下文作用域句柄（实现 {@link AutoCloseable} 且免除受检异常声明）
     */
    @FunctionalInterface
    public interface ContextScope extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * 已包装上下文快照的 Runnable 标记接口（防御重复包装与双重上下文开销）
     */
    @FunctionalInterface
    public interface WrappedRunnable extends Runnable {
    }

    /**
     * 已包装上下文快照的 Callable 标记接口（防御重复包装与双重上下文开销）
     *
     * @param <V> 任务返回值泛型
     */
    @FunctionalInterface
    public interface WrappedCallable<V> extends Callable<V> {
    }

    /**
     * 已包装上下文快照的 Supplier 标记接口（防御重复包装与双重上下文开销）
     *
     * @param <T> 任务返回值泛型
     */
    @FunctionalInterface
    public interface WrappedSupplier<T> extends Supplier<T> {
    }

    /**
     * 包装 Runnable 任务以实现核心四维与扩展上下文异步传播与 LIFO 逆序自恢复
     * 内置幂等防卫，若传入任务已包装则直接返回，杜绝与 TaskDecorator 复合调度时的双重捕获与恢复开销
     *
     * @param task 原始 Runnable 任务
     * @return 增强上下文传播能力的 Runnable 任务，若入参为 null 则返回 null
     */
    public static Runnable wrap(Runnable task) {
        if (task == null || task instanceof WrappedRunnable) {
            return task;
        }
        ContextSnapshot parent = ContextSnapshot.capture();
        return (WrappedRunnable) () -> {
            try (ContextScope ignored = openScope(parent)) {
                task.run();
            }
        };
    }

    /**
     * 包装 Callable 任务以实现核心四维与扩展上下文异步传播与 LIFO 逆序自恢复
     * 内置幂等防卫，若传入任务已包装则直接返回，杜绝重复捕获与恢复开销
     *
     * @param task 原始 Callable 任务
     * @param <V>  任务返回值泛型
     * @return 增强上下文传播能力的 Callable 任务，若入参为 null 则返回 null
     */
    public static <V> Callable<V> wrap(Callable<V> task) {
        if (task == null || task instanceof WrappedCallable) {
            return task;
        }
        ContextSnapshot parent = ContextSnapshot.capture();
        return (WrappedCallable<V>) () -> {
            try (ContextScope ignored = openScope(parent)) {
                return task.call();
            }
        };
    }

    /**
     * 包装 Supplier 任务以实现核心四维与扩展上下文异步传播与 LIFO 逆序自恢复
     * 专为 CompletableFuture.supplyAsync 等现代异步场景提供原生支持，避免与 Callable 产生 lambda 重载歧义，
     * 内置幂等防卫，若传入任务已包装则直接返回
     *
     * @param task 原始 Supplier 任务
     * @param <T>  任务返回值泛型
     * @return 增强上下文传播能力的 Supplier 任务，若入参为 null 则返回 null
     */
    public static <T> Supplier<T> wrapSupplier(Supplier<T> task) {
        if (task == null || task instanceof WrappedSupplier) {
            return task;
        }
        ContextSnapshot parent = ContextSnapshot.capture();
        return (WrappedSupplier<T>) () -> {
            try (ContextScope ignored = openScope(parent)) {
                return task.get();
            }
        };
    }

    private static boolean isFatalJvmError(Throwable ex) {
        return ex instanceof VirtualMachineError;
    }

    private record ExtensionEntry(AsyncContextSnapshotProvider provider, Object snapshot) {
    }

    /**
     * 全链路上下文快照不可变数据载体
     * 统一聚合核心四维上下文（MDC 链路、User 身份与 RunAs、Tenant 租户、IgnoreTenant 标志位）及有序扩展维度
     */
    public static final class ContextSnapshot {
        private final Map<String, String> mdc;
        private final UserContextHolder.UserSnapshot user;
        private final TenantContextHolder.TenantSnapshot tenant;
        private final List<ExtensionEntry> extensions;

        private ContextSnapshot(Map<String, String> mdc,
                                UserContextHolder.UserSnapshot user,
                                TenantContextHolder.TenantSnapshot tenant,
                                List<ExtensionEntry> extensions) {
            this.mdc = (mdc == null || mdc.isEmpty())
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new HashMap<>(mdc));
            this.user = user;
            this.tenant = tenant;
            this.extensions = extensions != null ? extensions : Collections.emptyList();
        }

        /**
         * 捕获调用方线程全维度上下文完整快照
         *
         * @return 完整的上下文快照
         */
        public static ContextSnapshot capture() {
            List<ExtensionEntry> exts = captureExtensions(false);
            return new ContextSnapshot(
                    MDC.getCopyOfContextMap(),
                    UserContextHolder.capture(),
                    TenantContextHolder.capture(),
                    exts
            );
        }

        /**
         * 纯净克隆工作线程执行前的上下文现场
         *
         * @return 工作线程执行前的原始现场
         */
        public static ContextSnapshot capturePrevious() {
            List<ExtensionEntry> exts = captureExtensions(true);
            return new ContextSnapshot(
                    MDC.getCopyOfContextMap(),
                    UserContextHolder.capturePrevious(),
                    TenantContextHolder.capturePrevious(),
                    exts
            );
        }

        private static List<ExtensionEntry> captureExtensions(boolean previous) {
            if (PROVIDERS.isEmpty()) {
                return Collections.emptyList();
            }
            List<ExtensionEntry> list = new ArrayList<>(PROVIDERS.size());
            for (AsyncContextSnapshotProvider provider : PROVIDERS) {
                Object snap = null;
                try {
                    snap = previous ? provider.capturePrevious() : provider.capture();
                } catch (Throwable ex) {
                    if (isFatalJvmError(ex)) {
                        throw (Error) ex;
                    }
                    log.warn("ateng-boot: 上下文扩展提供者 [{}] 捕获快照失败，已降级为 null 占位以保障还原清理: {}",
                            provider.getClass().getName(), ex.getMessage());
                }
                // 无论捕获是否抛错均保留占位，确保 restore 阶段可确定性清理工作线程残留状态
                list.add(new ExtensionEntry(provider, snap));
            }
            return Collections.unmodifiableList(list);
        }

        /**
         * 将当前快照应用于当前线程并返回自动还原原现场的作用域句柄
         *
         * @return AutoCloseable 作用域清理句柄
         */
        public ContextScope openScope() {
            return AsyncContext.openScope(this);
        }

        /**
         * 按正序将快照中的上下文状态注入当前线程（MDC -> User -> Tenant -> Extensions）
         */
        public void apply() {
            try {
                applyMdc();
            } finally {
                try {
                    UserContextHolder.restore(this.user);
                } finally {
                    try {
                        TenantContextHolder.restore(this.tenant);
                    } finally {
                        applyExtensions();
                    }
                }
            }
        }

        /**
         * 按严格 LIFO 逆序还原工作线程执行前的原始现场（Extensions 逆序 -> Tenant -> User -> MDC）
         * 确保扩展清理阶段仍可访问原 traceId 与租户上下文，且单点异常绝不阻断后续核心维度清理
         */
        public void restore() {
            try {
                restoreExtensionsReverse();
            } finally {
                try {
                    TenantContextHolder.restore(this.tenant);
                } finally {
                    try {
                        UserContextHolder.restore(this.user);
                    } finally {
                        applyMdc();
                    }
                }
            }
        }

        private void applyMdc() {
            if (!this.mdc.isEmpty()) {
                MDC.setContextMap(new HashMap<>(this.mdc));
            } else {
                MDC.clear();
            }
        }

        private void applyExtensions() {
            for (ExtensionEntry entry : this.extensions) {
                try {
                    entry.provider().apply(entry.snapshot());
                } catch (Throwable ex) {
                    if (isFatalJvmError(ex)) {
                        throw (Error) ex;
                    }
                    log.warn("ateng-boot: 上下文扩展提供者 [{}] 应用快照失败，已隔离: {}",
                            entry.provider().getClass().getName(), ex.getMessage());
                }
            }
        }

        private void restoreExtensionsReverse() {
            for (int i = this.extensions.size() - 1; i >= 0; i--) {
                ExtensionEntry entry = this.extensions.get(i);
                try {
                    entry.provider().restore(entry.snapshot());
                } catch (Throwable ex) {
                    if (isFatalJvmError(ex)) {
                        throw (Error) ex;
                    }
                    log.warn("ateng-boot: 上下文扩展提供者 [{}] 还原现场失败，已隔离: {}",
                            entry.provider().getClass().getName(), ex.getMessage());
                }
            }
        }

        /**
         * 获取指定提供者的快照对象
         *
         * @param provider 提供者对象
         * @return 快照对象
         */
        public Object getExtension(AsyncContextSnapshotProvider provider) {
            if (provider == null) {
                return null;
            }
            for (ExtensionEntry entry : this.extensions) {
                if (entry.provider() == provider) {
                    return entry.snapshot();
                }
            }
            return null;
        }
    }
}
