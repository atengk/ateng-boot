package io.github.atengk.boot.workflow.autoconfigure;

import io.github.atengk.boot.flyway.spi.FlywayModuleRegistration;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 工作流 Flyway 模块化双库建表迁移注册按需装配配置类
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "io.github.atengk.boot.flyway.spi.FlywayModuleRegistration")
@ConditionalOnProperty(prefix = "ateng.boot.workflow.flyway", name = "enabled", havingValue = "true", matchIfMissing = true)
class WorkflowFlywayRegistrationConfiguration {

    /**
     * 注册独立隔离于 {@code classpath:db/migration} 之外的工作流双库迁移模块
     *
     * @param properties 工作流配置属性
     * @return Flyway 模块迁移注册 Bean
     */
    @Bean
    @ConditionalOnMissingBean(name = "workflowFlywayModuleRegistration")
    public FlywayModuleRegistration workflowFlywayModuleRegistration(WorkflowProperties properties) {
        WorkflowProperties.FlywayProperties flyway = properties.getFlyway();
        return FlywayModuleRegistration.builder(flyway.getModuleName())
                .locations("classpath:db/ateng-workflow/{vendor}")
                .table(flyway.getHistoryTable())
                .placeholder("wf_table_prefix", properties.getTablePrefix())
                .build();
    }
}
