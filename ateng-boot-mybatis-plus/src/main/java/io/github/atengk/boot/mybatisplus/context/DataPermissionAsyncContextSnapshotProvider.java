package io.github.atengk.boot.mybatisplus.context;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;

import java.util.concurrent.atomic.AtomicReference;

/**
 * 细粒度数据权限上下文异步全链路快照提供者
 * <p>
 * 在异步任务调度前捕获当前线程的忽略权限与超管身份重入深度快照，于工作线程安全应用并在 finally 块精确还原前序现场，
 * 避免跨线程或 @Async 执行带 @DataScope 查询时权限状态丢失与池化线程残留污染。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class DataPermissionAsyncContextSnapshotProvider implements AsyncContextSnapshotProvider {

    /**
     * 捕获首个由 {@link java.util.ServiceLoader} SPI 创建的标准无状态实例，供 Spring 自动装配 Bean 复用防重复注册
     */
    private static final AtomicReference<DataPermissionAsyncContextSnapshotProvider> SHARED_SPI_INSTANCE =
            new AtomicReference<>();

    public DataPermissionAsyncContextSnapshotProvider() {
        if (getClass() == DataPermissionAsyncContextSnapshotProvider.class) {
            SHARED_SPI_INSTANCE.compareAndSet(null, this);
        }
    }

    /**
     * 获取与 {@link java.util.ServiceLoader} SPI 共享的单一无状态实例
     * <p>
     * 供 Spring 自动装配注册同名 Bean 时复用已通过 SPI 加载的全局实例，
     * 既确保容器内暴露可覆盖的标准 Bean，又避免 {@code AsyncSnapshotProviderRegistrar} 重复注册导致双倍执行或在容器销毁时误注销 SPI 实例。
     * </p>
     *
     * @return 全局共享的数据权限异步快照提供者实例
     */
    public static DataPermissionAsyncContextSnapshotProvider sharedInstance() {
        // 触发 AsyncContext 静态块执行 ServiceLoader SPI 加载（传入 null 为幂等无副作用探测）
        AsyncContext.registerSnapshotProvider(null);
        DataPermissionAsyncContextSnapshotProvider existing = SHARED_SPI_INSTANCE.get();
        return existing != null ? existing : new DataPermissionAsyncContextSnapshotProvider();
    }

    @Override
    public Object capture() {
        return DataPermissionContextHolder.capture();
    }

    @Override
    public Object capturePrevious() {
        return DataPermissionContextHolder.capturePrevious();
    }

    @Override
    public void apply(Object snapshot) {
        DataPermissionContextHolder.restore(
                snapshot instanceof DataPermissionContextHolder.DataPermissionSnapshot dataPermissionSnapshot
                        ? dataPermissionSnapshot
                        : null
        );
    }

    @Override
    public void restore(Object previous) {
        DataPermissionContextHolder.restore(
                previous instanceof DataPermissionContextHolder.DataPermissionSnapshot dataPermissionSnapshot
                        ? dataPermissionSnapshot
                        : null
        );
    }
}
