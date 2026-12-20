package io.github.atengk.boot.workflow.spi;

import java.util.function.Supplier;

/**
 * 工作流状态跃迁原子事务边界执行器 SPI
 * <p>
 * 负责将单次流程实例流转动作（含多表状态更新、审计流水与抄送写入）包裹于统一事务边界内，
 * 与外层 {@link WorkflowLockProvider} 协同确保严格遵守“加锁 -&gt; 开事务 -&gt; 提交 -&gt; 解锁与提交后事件”时序。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface WorkflowTransactionExecutor {

    /**
     * 在事务边界内执行指定流程状态变更闭包
     *
     * @param tenantId   租户标识
     * @param instanceId 关联流程实例 ID
     * @param action     待执行的状态变更业务逻辑
     * @param <T>        返回值类型
     * @return 业务逻辑执行结果
     */
    <T> T execute(String tenantId, Long instanceId, Supplier<T> action);

    /**
     * 返回无事务包装的直通执行器（供自定义纯内存测试或外部自控事务场景兜底）
     *
     * @return 直通执行器
     */
    static WorkflowTransactionExecutor direct() {
        return new WorkflowTransactionExecutor() {
            @Override
            public <T> T execute(String tenantId, Long instanceId, Supplier<T> action) {
                return action.get();
            }
        };
    }
}
