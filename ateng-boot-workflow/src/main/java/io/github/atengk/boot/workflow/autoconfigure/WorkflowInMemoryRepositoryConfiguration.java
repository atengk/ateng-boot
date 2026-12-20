package io.github.atengk.boot.workflow.autoconfigure;

import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.repository.memory.InMemoryCcRecordRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryExecutionTokenRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessInstanceRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryTaskHistoryRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowStore;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowTaskRepository;
import io.github.atengk.boot.workflow.spi.repository.CcRecordRepository;
import io.github.atengk.boot.workflow.spi.repository.ExecutionTokenRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessInstanceRepository;
import io.github.atengk.boot.workflow.spi.repository.TaskHistoryRepository;
import io.github.atengk.boot.workflow.spi.repository.WorkflowTaskRepository;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ConfigurationCondition;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.util.List;

/**
 * 有界内存参考仓储兜底条件装配配置类（仅当 MyBatis-Plus 持久仓储未激活且 storageMode 允许内存回退时装配）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
@Conditional({
        AtengWorkflowAutoConfiguration.InMemoryFallbackCondition.class,
        WorkflowInMemoryRepositoryConfiguration.MissingAnyWorkflowRepositoryCondition.class
})
@ConditionalOnMissingBean(AtengWorkflowAutoConfiguration.MybatisPlusPersistenceMarker.class)
class WorkflowInMemoryRepositoryConfiguration {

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

    /**
     * 仅当 7 个工作流仓储 SPI 存在任一未由宿主或持久层实现时，才装配内存存储兜底 Bean
     */
    static final class MissingAnyWorkflowRepositoryCondition extends SpringBootCondition implements ConfigurationCondition {

        private static final List<Class<?>> REPOSITORY_TYPES = List.of(
                ProcessDefinitionRepository.class,
                ProcessDefinitionVersionRepository.class,
                ProcessInstanceRepository.class,
                ExecutionTokenRepository.class,
                WorkflowTaskRepository.class,
                TaskHistoryRepository.class,
                CcRecordRepository.class
        );

        @Override
        public ConfigurationPhase getConfigurationPhase() {
            return ConfigurationPhase.REGISTER_BEAN;
        }

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            ListableBeanFactory beanFactory = context.getBeanFactory();
            if (beanFactory == null) {
                return ConditionOutcome.match("缺少 ListableBeanFactory，默认允许装配内存兜底");
            }
            for (Class<?> repoType : REPOSITORY_TYPES) {
                String[] names = BeanFactoryUtils.beanNamesForTypeIncludingAncestors(beanFactory, repoType, true, false);
                if (names.length == 0) {
                    return ConditionOutcome.match("检测到缺失仓储 SPI [" + repoType.getSimpleName() + "]，允许装配有界内存参考仓储");
                }
            }
            return ConditionOutcome.noMatch("容器已注册全套 7 个工作流仓储 SPI Bean，跳过有界内存参考仓储装配");
        }
    }
}
