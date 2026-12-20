package io.github.atengk.boot.workflow.spi;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * 基于 Spring {@link PlatformTransactionManager} 的声明式/编程式事务边界执行器实现
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class SpringWorkflowTransactionExecutor implements WorkflowTransactionExecutor {

    private final TransactionTemplate transactionTemplate;

    /**
     * 构造 Spring 事务执行器（传播行为默认 REQUIRED）
     *
     * @param transactionManager Spring 事务管理器
     */
    public SpringWorkflowTransactionExecutor(PlatformTransactionManager transactionManager) {
        Objects.requireNonNull(transactionManager, "transactionManager 不能为空");
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
    }

    @Override
    public <T> T execute(String tenantId, Long instanceId, Supplier<T> action) {
        Objects.requireNonNull(action, "action 不能为空");
        return transactionTemplate.execute(status -> action.get());
    }
}
