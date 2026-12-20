package io.github.atengk.boot.workflow.repository.memory;

import io.github.atengk.boot.workflow.spi.WorkflowTransactionExecutor;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * 内存参考仓储专用单实例快照原子回滚事务执行器
 * <p>
 * 在无外部数据库 {@code PlatformTransactionManager} 时，为自动节点抛异常或校验失败场景提供
 * 内存态单实例级原子回滚，确保不遗留半截任务、令牌或实例脏数据。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class InMemoryWorkflowTransactionExecutor implements WorkflowTransactionExecutor {

    private final InMemoryWorkflowStore store;

    /**
     * 构造内存快照事务执行器
     *
     * @param store 有界内存参考存储容器
     */
    public InMemoryWorkflowTransactionExecutor(InMemoryWorkflowStore store) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
    }

    @Override
    public <T> T execute(String tenantId, Long instanceId, Supplier<T> action) {
        Objects.requireNonNull(action, "action 不能为空");
        if (instanceId == null) {
            return action.get();
        }
        InMemoryWorkflowStore.InstanceSnapshot snapshot = store.captureInstance(instanceId);
        try {
            return action.get();
        } catch (Throwable ex) {
            store.restoreInstance(instanceId, snapshot);
            throw ex;
        }
    }
}
