package io.github.atengk.boot.workflow.autoconfigure;

import io.github.atengk.boot.core.spi.TenantIgnoreTableProvider;
import io.github.atengk.boot.workflow.persistence.WorkflowTenantIgnoreTableProvider;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/**
 * 工作流持久层前置基础设施自动装配类（表前缀路由、免租户豁免清单与 Flyway 模块迁移注册）
 * <p>
 * 刻意在 {@code AtengMybatisPlusAutoConfiguration} 与 {@code AtengFlywayAutoConfiguration} 之前装配，
 * 为下游提供零耦合元信息与扩展点而无任何数据源反向依赖，彻底杜绝启动循环依赖。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@AutoConfiguration(beforeName = {
        "io.github.atengk.boot.mybatisplus.autoconfigure.AtengMybatisPlusAutoConfiguration",
        "io.github.atengk.boot.flyway.autoconfigure.AtengFlywayAutoConfiguration",
        "com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration"
})
@ConditionalOnProperty(prefix = "ateng.boot.workflow", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(WorkflowProperties.class)
@Import({
        WorkflowMybatisPlusInfrastructureConfiguration.class,
        WorkflowFlywayRegistrationConfiguration.class
})
@RequiredArgsConstructor
public class AtengWorkflowInfrastructureAutoConfiguration implements InitializingBean {

    private final WorkflowProperties properties;

    @Override
    public void afterPropertiesSet() {
        properties.validate();
    }

    /**
     * 注册工作流 7 张逻辑表及前缀物理表的免全局行级多租户过滤白名单
     *
     * @return 免租户过滤表名提供者 Bean
     */
    @Bean
    @ConditionalOnMissingBean(WorkflowTenantIgnoreTableProvider.class)
    public TenantIgnoreTableProvider workflowTenantIgnoreTableProvider() {
        return new WorkflowTenantIgnoreTableProvider(properties.getTablePrefix());
    }
}
