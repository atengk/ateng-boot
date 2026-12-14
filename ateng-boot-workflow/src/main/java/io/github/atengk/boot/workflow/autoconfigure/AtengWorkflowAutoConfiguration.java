package io.github.atengk.boot.workflow.autoconfigure;

import io.github.atengk.boot.workflow.core.DefaultWorkflowConditionEvaluator;
import io.github.atengk.boot.workflow.enums.WorkflowStorageMode;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.metrics.WorkflowMetricsRecorder;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowStore;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowEventPublisher;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowOperatorProvider;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowTenantProvider;
import io.github.atengk.boot.workflow.spi.LocalWorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.WorkflowAssigneeResolver;
import io.github.atengk.boot.workflow.spi.WorkflowConditionEvaluator;
import io.github.atengk.boot.workflow.spi.WorkflowEventPublisher;
import io.github.atengk.boot.workflow.spi.WorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.WorkflowOperatorProvider;
import io.github.atengk.boot.workflow.spi.WorkflowServiceTaskHandler;
import io.github.atengk.boot.workflow.spi.WorkflowTenantProvider;
import io.github.atengk.boot.workflow.spi.WorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.spi.repository.CcRecordRepository;
import io.github.atengk.boot.workflow.spi.repository.ExecutionTokenRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessInstanceRepository;
import io.github.atengk.boot.workflow.spi.repository.TaskHistoryRepository;
import io.github.atengk.boot.workflow.spi.repository.WorkflowTaskRepository;
import io.github.atengk.boot.workflow.template.WorkflowTemplate;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.time.Clock;

/**
 * 轻量持久化审批工作流引擎自动装配配置类（支持 自定义 > MyBatis-Plus 7 表 > 内存兜底 三级仓储优先级）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@AutoConfiguration(afterName = {
        "io.github.atengk.boot.core.autoconfigure.AtengCoreAutoConfiguration",
        "io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration",
        "io.github.atengk.boot.workflow.autoconfigure.AtengWorkflowInfrastructureAutoConfiguration",
        "io.github.atengk.boot.mybatisplus.autoconfigure.AtengMybatisPlusAutoConfiguration",
        "com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration",
        "io.github.atengk.boot.flyway.autoconfigure.AtengFlywayAutoConfiguration",
        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration",
        "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration",
        "org.springframework.boot.autoconfigure.transaction.TransactionAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.MetricsAutoConfiguration",
        "org.springframework.boot.actuate.autoconfigure.metrics.CompositeMeterRegistryAutoConfiguration"
})
@ConditionalOnProperty(prefix = "ateng.boot.workflow", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(WorkflowProperties.class)
@Import({
        WorkflowRedisLockConfiguration.class,
        WorkflowMybatisPlusRepositoryConfiguration.class,
        WorkflowInMemoryRepositoryConfiguration.class,
        WorkflowSpringTransactionConfiguration.class,
        WorkflowMetricsConfiguration.class
})
@RequiredArgsConstructor
public class AtengWorkflowAutoConfiguration implements InitializingBean {

    private final WorkflowProperties properties;

    @Override
    public void afterPropertiesSet() {
        properties.validate();
    }

    @Bean
    @ConditionalOnMissingBean(WorkflowTenantProvider.class)
    public WorkflowTenantProvider workflowTenantProvider() {
        return new DefaultWorkflowTenantProvider();
    }

    @Bean
    @ConditionalOnMissingBean(WorkflowOperatorProvider.class)
    public WorkflowOperatorProvider workflowOperatorProvider() {
        return new DefaultWorkflowOperatorProvider();
    }

    @Bean
    @ConditionalOnMissingBean(WorkflowConditionEvaluator.class)
    public WorkflowConditionEvaluator workflowConditionEvaluator() {
        return new DefaultWorkflowConditionEvaluator(properties);
    }

    @Bean
    @ConditionalOnMissingBean(WorkflowEventPublisher.class)
    public WorkflowEventPublisher workflowEventPublisher(ObjectProvider<ApplicationEventPublisher> publisherProvider) {
        return new DefaultWorkflowEventPublisher(publisherProvider.getIfAvailable());
    }

    /**
     * 本地分段 ReentrantLock 短锁平滑降级兜底配置
     *
     * @return 本地并发协调短锁提供者
     */
    @Bean
    @ConditionalOnMissingBean(WorkflowLockProvider.class)
    public WorkflowLockProvider localWorkflowLockProvider() {
        return new LocalWorkflowLockProvider();
    }

    /**
     * 内存参考仓储原子快照回滚事务执行器兜底配置
     *
     * @param store 内存参考存储
     * @return 内存事务执行器
     */
    @Bean
    @ConditionalOnBean(InMemoryWorkflowStore.class)
    @ConditionalOnMissingBean(WorkflowTransactionExecutor.class)
    public WorkflowTransactionExecutor inMemoryWorkflowTransactionExecutor(InMemoryWorkflowStore store) {
        return new InMemoryWorkflowTransactionExecutor(store);
    }

    @Bean
    @ConditionalOnMissingBean(WorkflowTemplate.class)
    public WorkflowTemplate workflowTemplate(ObjectProvider<ProcessDefinitionRepository> defRepoProvider,
                                             ObjectProvider<ProcessDefinitionVersionRepository> verRepoProvider,
                                             ObjectProvider<ProcessInstanceRepository> instRepoProvider,
                                             ObjectProvider<ExecutionTokenRepository> tokenRepoProvider,
                                             ObjectProvider<WorkflowTaskRepository> taskRepoProvider,
                                             ObjectProvider<TaskHistoryRepository> histRepoProvider,
                                             ObjectProvider<CcRecordRepository> ccRepoProvider,
                                             WorkflowTenantProvider tenantProvider,
                                             WorkflowOperatorProvider operatorProvider,
                                             ObjectProvider<WorkflowAssigneeResolver> assigneeResolvers,
                                             WorkflowConditionEvaluator conditionEvaluator,
                                             ObjectProvider<WorkflowServiceTaskHandler> serviceTaskHandlers,
                                             WorkflowEventPublisher eventPublisher,
                                             WorkflowLockProvider lockProvider,
                                             ObjectProvider<WorkflowTransactionExecutor> transactionExecutorProvider,
                                             ObjectProvider<WorkflowMetricsRecorder> metricsRecorderProvider,
                                             ObjectProvider<Clock> clockProvider) {
        ProcessDefinitionRepository defRepo = requireRepo(defRepoProvider, "ProcessDefinitionRepository");
        ProcessDefinitionVersionRepository verRepo = requireRepo(verRepoProvider, "ProcessDefinitionVersionRepository");
        ProcessInstanceRepository instRepo = requireRepo(instRepoProvider, "ProcessInstanceRepository");
        ExecutionTokenRepository tokenRepo = requireRepo(tokenRepoProvider, "ExecutionTokenRepository");
        WorkflowTaskRepository taskRepo = requireRepo(taskRepoProvider, "WorkflowTaskRepository");
        TaskHistoryRepository histRepo = requireRepo(histRepoProvider, "TaskHistoryRepository");
        CcRecordRepository ccRepo = requireRepo(ccRepoProvider, "CcRecordRepository");

        return new WorkflowTemplate(
                properties,
                defRepo,
                verRepo,
                instRepo,
                tokenRepo,
                taskRepo,
                histRepo,
                ccRepo,
                tenantProvider,
                operatorProvider,
                assigneeResolvers.orderedStream().toList(),
                conditionEvaluator,
                serviceTaskHandlers.orderedStream().toList(),
                eventPublisher,
                lockProvider,
                transactionExecutorProvider.getIfAvailable(WorkflowTransactionExecutor::direct),
                metricsRecorderProvider.getIfAvailable(WorkflowMetricsRecorder::noop),
                clockProvider.getIfAvailable(Clock::systemDefaultZone)
        );
    }

    private <T> T requireRepo(ObjectProvider<T> provider, String name) {
        T repo = provider.getIfAvailable();
        if (repo == null) {
            throw new WorkflowException(WorkflowResultCode.STORAGE_UNAVAILABLE,
                    "当前工作流仓储模式 [" + properties.getStorageMode() + "] 下缺少可用仓储 Bean: " + name);
        }
        return repo;
    }

    /**
     * MyBatis-Plus 持久层激活标记 Bean（用于协同关闭有界内存参考仓储兜底）
     */
    static final class MybatisPlusPersistenceMarker {
    }

    private static WorkflowStorageMode resolveStorageMode(ConditionContext context) {
        return Binder.get(context.getEnvironment())
                .bind("ateng.boot.workflow.storage-mode", WorkflowStorageMode.class)
                .orElse(WorkflowStorageMode.AUTO);
    }

    /**
     * 判定当前仓储模式是否允许装配 MyBatis-Plus 7 表持久仓储
     */
    static final class MybatisPlusStorageCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            try {
                WorkflowStorageMode mode = resolveStorageMode(context);
                if (mode == WorkflowStorageMode.IN_MEMORY || mode == WorkflowStorageMode.CUSTOM_ONLY) {
                    return ConditionOutcome.noMatch("storage-mode=" + mode + " 禁用 MyBatis-Plus 持久仓储装配");
                }
                return ConditionOutcome.match("storage-mode=" + mode + " 允许装配 MyBatis-Plus 持久仓储");
            } catch (BindException ex) {
                return ConditionOutcome.noMatch("ateng.boot.workflow.storage-mode 配置绑定非法，拒绝装配 MyBatis-Plus 持久仓储");
            }
        }
    }

    /**
     * 判定当前仓储模式是否允许装配有界内存参考仓储
     */
    static final class InMemoryFallbackCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            try {
                WorkflowStorageMode mode = resolveStorageMode(context);
                if (mode == WorkflowStorageMode.MYBATIS_PLUS || mode == WorkflowStorageMode.CUSTOM_ONLY) {
                    return ConditionOutcome.noMatch("storage-mode=" + mode + " 禁用有界内存参考仓储兜底");
                }
                return ConditionOutcome.match("storage-mode=" + mode + " 允许装配有界内存参考仓储兜底");
            } catch (BindException ex) {
                return ConditionOutcome.noMatch("ateng.boot.workflow.storage-mode 配置绑定非法，拒绝兜底至内存仓储");
            }
        }
    }
}
