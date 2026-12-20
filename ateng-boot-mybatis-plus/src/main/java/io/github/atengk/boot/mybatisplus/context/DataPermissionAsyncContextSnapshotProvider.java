package io.github.atengk.boot.mybatisplus.context;

import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;

/**
 * 细粒度数据权限上下文异步全链路快照提供者
 * 在异步任务调度前捕获当前线程的忽略权限与超管身份重入深度快照，于工作线程安全应用并在 finally 块精确还原前序现场，
 * 避免跨线程或 @Async 执行带 @DataScope 查询时权限状态丢失与池化线程残留污染
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class DataPermissionAsyncContextSnapshotProvider implements AsyncContextSnapshotProvider {

    // 保留对象引用判等：防止 Spring 容器销毁注销 Bean 时将 ServiceLoader 加载的全局 SPI 实例误删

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
