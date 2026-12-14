package io.github.atengk.boot.workflow.autoconfigure;

import io.github.atengk.boot.workflow.core.DefaultWorkflowConditionEvaluator;
import io.github.atengk.boot.workflow.enums.WorkflowStorageMode;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.repository.memory.InMemoryCcRecordRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryExecutionTokenRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessInstanceRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryTaskHistoryRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowStore;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowTaskRepository;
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
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.time.Clock;

/**
 * 轻量持久化审批工作流引擎自动装配配置类
 *
 * @author Ateng
 * @since 2026-12-14
 */
@AutoConfiguration(afterName = {
        "io.github.atengk.boot.core.autoconfigure.AtengCoreAutoConfiguration",
        "io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration"
})
@ConditionalOnProperty(prefix = "ateng.boot.workflow", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(WorkflowProperties.class)
@Import(AtengWorkflowAutoConfiguration.InMemoryRepositoryConfiguration.class)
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

    @Bean
    @ConditionalOnMissingBean(WorkflowLockProvider.class)
    public WorkflowLockProvider workflowLockProvider() {
        return new LocalWorkflowLockProvider();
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
     * 内存参考仓储兜底条件装配（仅当 storageMode 允许内存回退且宿主未自定义仓储时装配）
     */
    @Configuration(proxyBeanMethods = false)
    @Conditional(InMemoryFallbackCondition.class)
    static class InMemoryRepositoryConfiguration {

        @Bean
        @ConditionalOnMissingBean(InMemoryWorkflowStore.class)
        public InMemoryWorkflowStore inMemoryWorkflowStore(WorkflowProperties properties) {
            return new InMemoryWorkflowStore(properties.getInMemoryMaxEntries());
        }

        @Bean
        @ConditionalOnMissingBean(ProcessDefinitionRepository.class)
        public ProcessDefinitionRepository inMemoryProcessDefinitionRepository(InMemoryWorkflowStore store) {
            return new InMemoryProcessDefinitionRepository(store);
        }

        @Bean
        @ConditionalOnMissingBean(ProcessDefinitionVersionRepository.class)
        public ProcessDefinitionVersionRepository inMemoryProcessDefinitionVersionRepository(InMemoryWorkflowStore store) {
            return new InMemoryProcessDefinitionVersionRepository(store);
        }

        @Bean
        @ConditionalOnMissingBean(ProcessInstanceRepository.class)
        public ProcessInstanceRepository inMemoryProcessInstanceRepository(InMemoryWorkflowStore store) {
            return new InMemoryProcessInstanceRepository(store);
        }

        @Bean
        @ConditionalOnMissingBean(ExecutionTokenRepository.class)
        public ExecutionTokenRepository inMemoryExecutionTokenRepository(InMemoryWorkflowStore store) {
            return new InMemoryExecutionTokenRepository(store);
        }

        @Bean
        @ConditionalOnMissingBean(WorkflowTaskRepository.class)
        public WorkflowTaskRepository inMemoryWorkflowTaskRepository(InMemoryWorkflowStore store) {
            return new InMemoryWorkflowTaskRepository(store);
        }

        @Bean
        @ConditionalOnMissingBean(TaskHistoryRepository.class)
        public TaskHistoryRepository inMemoryTaskHistoryRepository(InMemoryWorkflowStore store) {
            return new InMemoryTaskHistoryRepository(store);
        }

        @Bean
        @ConditionalOnMissingBean(CcRecordRepository.class)
        public CcRecordRepository inMemoryCcRecordRepository(InMemoryWorkflowStore store) {
            return new InMemoryCcRecordRepository(store);
        }
    }

    /**
     * 判定当前仓储模式是否允许装配有界内存参考仓储
     */
    static final class InMemoryFallbackCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String rawMode = context.getEnvironment().getProperty("ateng.boot.workflow.storage-mode", "AUTO");
            WorkflowStorageMode mode = WorkflowStorageMode.fromCode(rawMode.trim().toUpperCase());
            if (mode == WorkflowStorageMode.MYBATIS_PLUS || mode == WorkflowStorageMode.CUSTOM_ONLY) {
                return ConditionOutcome.noMatch("storage-mode=" + rawMode + " 禁用有界内存参考仓储兜底");
            }
            return ConditionOutcome.match("storage-mode=" + rawMode + " 允许装配有界内存参考仓储兜底");
        }
    }
}
