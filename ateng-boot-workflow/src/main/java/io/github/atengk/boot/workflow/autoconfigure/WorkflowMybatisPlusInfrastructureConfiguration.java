package io.github.atengk.boot.workflow.autoconfigure;

import io.github.atengk.boot.workflow.persistence.WorkflowTableNameHandler;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 工作流 O(1) 动态表前缀处理器按需装配配置类
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = {
        "com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor",
        "com.baomidou.mybatisplus.extension.plugins.handler.TableNameHandler"
})
class WorkflowMybatisPlusInfrastructureConfiguration {

    /**
     * 注册工作流 7 张逻辑表 O(1) 动态前缀映射处理器
     *
     * @param properties 工作流配置属性
     * @return 动态表名处理器 Bean
     */
    @Bean
    @ConditionalOnMissingBean(WorkflowTableNameHandler.class)
    public WorkflowTableNameHandler workflowTableNameHandler(WorkflowProperties properties) {
        return new WorkflowTableNameHandler(properties.getTablePrefix());
    }
}
