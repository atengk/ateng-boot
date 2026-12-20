package io.github.atengk.boot.workflow.autoconfigure;

import io.github.atengk.boot.workflow.spi.SpringWorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.spi.WorkflowTransactionExecutor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Spring 物理事务边界执行器条件装配配置类（存在 PlatformTransactionManager 时自动启用）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.transaction.PlatformTransactionManager")
@ConditionalOnBean(type = "org.springframework.transaction.PlatformTransactionManager")
class WorkflowSpringTransactionConfiguration {

    /**
     * 注册基于 Spring 事务管理器的工作流物理事务执行器
     *
     * @param transactionManager Spring 平台事务管理器
     * @return Spring 事务执行器
     */
    @Bean
    @ConditionalOnMissingBean(WorkflowTransactionExecutor.class)
    public WorkflowTransactionExecutor springWorkflowTransactionExecutor(PlatformTransactionManager transactionManager) {
        return new SpringWorkflowTransactionExecutor(transactionManager);
    }
}
