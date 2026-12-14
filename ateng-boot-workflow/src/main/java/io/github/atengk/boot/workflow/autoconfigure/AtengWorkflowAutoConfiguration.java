package io.github.atengk.boot.workflow.autoconfigure;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.github.atengk.boot.workflow.core.DefaultWorkflowConditionEvaluator;
import io.github.atengk.boot.workflow.enums.WorkflowStorageMode;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.metrics.WorkflowMetrics;
import io.github.atengk.boot.workflow.metrics.WorkflowMetricsRecorder;
import io.github.atengk.boot.workflow.persistence.mapper.WfCcRecordMapper;
import io.github.atengk.boot.workflow.persistence.mapper.WfExecutionTokenMapper;
import io.github.atengk.boot.workflow.persistence.mapper.WfInstanceMapper;
import io.github.atengk.boot.workflow.persistence.mapper.WfProcessDefMapper;
import io.github.atengk.boot.workflow.persistence.mapper.WfProcessDefVersionMapper;
import io.github.atengk.boot.workflow.persistence.mapper.WfTaskHistoryMapper;
import io.github.atengk.boot.workflow.persistence.mapper.WfTaskMapper;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusCcRecordRepository;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusExecutionTokenRepository;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusProcessDefinitionRepository;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusProcessInstanceRepository;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusTaskHistoryRepository;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusWorkflowTaskRepository;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.repository.memory.InMemoryCcRecordRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryExecutionTokenRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessInstanceRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryTaskHistoryRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowStore;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowTaskRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowEventPublisher;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowOperatorProvider;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowTenantProvider;
import io.github.atengk.boot.workflow.spi.LocalWorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.RedisWorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.SpringWorkflowTransactionExecutor;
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
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;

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
        AtengWorkflowAutoConfiguration.RedisLockConfiguration.class,
        AtengWorkflowAutoConfiguration.LocalLockConfiguration.class,
        AtengWorkflowAutoConfiguration.MybatisPlusRepositoryConfiguration.class,
        AtengWorkflowAutoConfiguration.InMemoryRepositoryConfiguration.class,
        AtengWorkflowAutoConfiguration.SpringTransactionConfiguration.class,
        AtengWorkflowAutoConfiguration.InMemoryTransactionConfiguration.class,
        AtengWorkflowAutoConfiguration.MetricsConfiguration.class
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
     * Redis 分布式短锁条件装配（优先于本地分段锁）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(StringRedisTemplate.class)
    @ConditionalOnBean(StringRedisTemplate.class)
    static class RedisLockConfiguration {

        @Bean
        @ConditionalOnMissingBean(WorkflowLockProvider.class)
        public WorkflowLockProvider redisWorkflowLockProvider(StringRedisTemplate redisTemplate,
                                                              WorkflowProperties properties) {
            return new RedisWorkflowLockProvider(redisTemplate, properties.getLock().getKeyPrefix());
        }
    }

    /**
     * 本地分段 ReentrantLock 短锁平滑降级兜底配置
     */
    @Configuration(proxyBeanMethods = false)
    static class LocalLockConfiguration {

        @Bean
        @ConditionalOnMissingBean(WorkflowLockProvider.class)
        public WorkflowLockProvider localWorkflowLockProvider() {
            return new LocalWorkflowLockProvider();
        }
    }

    /**
     * MyBatis-Plus 7 表持久化仓储条件装配（优先级高于有界内存参考仓储，低于宿主自定义仓储 Bean）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({SqlSessionFactory.class, BaseMapper.class, MapperFactoryBean.class})
    @Conditional(MybatisPlusStorageCondition.class)
    @ConditionalOnBean(SqlSessionFactory.class)
    static class MybatisPlusRepositoryConfiguration {

        @Bean
        MybatisPlusPersistenceMarker workflowMybatisPlusPersistenceMarker() {
            return new MybatisPlusPersistenceMarker();
        }

        @Bean
        @ConditionalOnMissingBean(WfProcessDefMapper.class)
        public MapperFactoryBean<WfProcessDefMapper> wfProcessDefMapper(SqlSessionFactory sqlSessionFactory) {
            return createMapperFactory(WfProcessDefMapper.class, sqlSessionFactory);
        }

        @Bean
        @ConditionalOnMissingBean(WfProcessDefVersionMapper.class)
        public MapperFactoryBean<WfProcessDefVersionMapper> wfProcessDefVersionMapper(SqlSessionFactory sqlSessionFactory) {
            return createMapperFactory(WfProcessDefVersionMapper.class, sqlSessionFactory);
        }

        @Bean
        @ConditionalOnMissingBean(WfInstanceMapper.class)
        public MapperFactoryBean<WfInstanceMapper> wfInstanceMapper(SqlSessionFactory sqlSessionFactory) {
            return createMapperFactory(WfInstanceMapper.class, sqlSessionFactory);
        }

        @Bean
        @ConditionalOnMissingBean(WfExecutionTokenMapper.class)
        public MapperFactoryBean<WfExecutionTokenMapper> wfExecutionTokenMapper(SqlSessionFactory sqlSessionFactory) {
            return createMapperFactory(WfExecutionTokenMapper.class, sqlSessionFactory);
        }

        @Bean
        @ConditionalOnMissingBean(WfTaskMapper.class)
        public MapperFactoryBean<WfTaskMapper> wfTaskMapper(SqlSessionFactory sqlSessionFactory) {
            return createMapperFactory(WfTaskMapper.class, sqlSessionFactory);
        }

        @Bean
        @ConditionalOnMissingBean(WfTaskHistoryMapper.class)
        public MapperFactoryBean<WfTaskHistoryMapper> wfTaskHistoryMapper(SqlSessionFactory sqlSessionFactory) {
            return createMapperFactory(WfTaskHistoryMapper.class, sqlSessionFactory);
        }

        @Bean
        @ConditionalOnMissingBean(WfCcRecordMapper.class)
        public MapperFactoryBean<WfCcRecordMapper> wfCcRecordMapper(SqlSessionFactory sqlSessionFactory) {
            return createMapperFactory(WfCcRecordMapper.class, sqlSessionFactory);
        }

        @Bean
        @ConditionalOnMissingBean(ProcessDefinitionRepository.class)
        public ProcessDefinitionRepository mybatisPlusProcessDefinitionRepository(WfProcessDefMapper mapper) {
            return new MybatisPlusProcessDefinitionRepository(mapper);
        }

        @Bean
        @ConditionalOnMissingBean(ProcessDefinitionVersionRepository.class)
        public ProcessDefinitionVersionRepository mybatisPlusProcessDefinitionVersionRepository(WfProcessDefVersionMapper mapper) {
            return new MybatisPlusProcessDefinitionVersionRepository(mapper);
        }

        @Bean
        @ConditionalOnMissingBean(ProcessInstanceRepository.class)
        public ProcessInstanceRepository mybatisPlusProcessInstanceRepository(WfInstanceMapper mapper) {
            return new MybatisPlusProcessInstanceRepository(mapper);
        }

        @Bean
        @ConditionalOnMissingBean(ExecutionTokenRepository.class)
        public ExecutionTokenRepository mybatisPlusExecutionTokenRepository(WfExecutionTokenMapper mapper) {
            return new MybatisPlusExecutionTokenRepository(mapper);
        }

        @Bean
        @ConditionalOnMissingBean(WorkflowTaskRepository.class)
        public WorkflowTaskRepository mybatisPlusWorkflowTaskRepository(WfTaskMapper mapper) {
            return new MybatisPlusWorkflowTaskRepository(mapper);
        }

        @Bean
        @ConditionalOnMissingBean(TaskHistoryRepository.class)
        public TaskHistoryRepository mybatisPlusTaskHistoryRepository(WfTaskHistoryMapper mapper) {
            return new MybatisPlusTaskHistoryRepository(mapper);
        }

        @Bean
        @ConditionalOnMissingBean(CcRecordRepository.class)
        public CcRecordRepository mybatisPlusCcRecordRepository(WfCcRecordMapper mapper) {
            return new MybatisPlusCcRecordRepository(mapper);
        }

        private static <T> MapperFactoryBean<T> createMapperFactory(Class<T> mapperInterface,
                                                                    SqlSessionFactory sqlSessionFactory) {
            MapperFactoryBean<T> factory = new MapperFactoryBean<>(mapperInterface);
            factory.setSqlSessionFactory(sqlSessionFactory);
            return factory;
        }
    }

    /**
     * MyBatis-Plus 持久层激活标记 Bean（用于协同关闭有界内存参考仓储兜底）
     */
    static final class MybatisPlusPersistenceMarker {
    }

    /**
     * Spring 物理事务边界执行器条件装配（存在 PlatformTransactionManager 时自动启用）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(PlatformTransactionManager.class)
    @ConditionalOnBean(PlatformTransactionManager.class)
    static class SpringTransactionConfiguration {

        @Bean
        @ConditionalOnMissingBean(WorkflowTransactionExecutor.class)
        public WorkflowTransactionExecutor springWorkflowTransactionExecutor(PlatformTransactionManager transactionManager) {
            return new SpringWorkflowTransactionExecutor(transactionManager);
        }
    }

    /**
     * 内存参考仓储原子快照回滚事务执行器兜底配置
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnBean(InMemoryWorkflowStore.class)
    static class InMemoryTransactionConfiguration {

        @Bean
        @ConditionalOnMissingBean(WorkflowTransactionExecutor.class)
        public WorkflowTransactionExecutor inMemoryWorkflowTransactionExecutor(InMemoryWorkflowStore store) {
            return new InMemoryWorkflowTransactionExecutor(store);
        }
    }

    /**
     * Micrometer 低基数指标条件装配（类路径与容器同时存在 MeterRegistry 且开关开启时启用）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    @ConditionalOnProperty(prefix = "ateng.boot.workflow.metrics", name = "enabled", havingValue = "true", matchIfMissing = true)
    @ConditionalOnBean(MeterRegistry.class)
    static class MetricsConfiguration {

        @Bean
        @ConditionalOnMissingBean(WorkflowMetricsRecorder.class)
        public WorkflowMetricsRecorder workflowMetricsRecorder(MeterRegistry meterRegistry) {
            return new WorkflowMetrics(meterRegistry);
        }
    }

    /**
     * 内存参考仓储兜底条件装配（仅当 MyBatis-Plus 持久仓储未激活且 storageMode 允许内存回退时装配）
     */
    @Configuration(proxyBeanMethods = false)
    @Conditional(InMemoryFallbackCondition.class)
    @ConditionalOnMissingBean(MybatisPlusPersistenceMarker.class)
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
     * 判定当前仓储模式是否允许装配 MyBatis-Plus 7 表持久仓储
     */
    static final class MybatisPlusStorageCondition extends SpringBootCondition {

        @Override
        public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String rawMode = context.getEnvironment().getProperty("ateng.boot.workflow.storage-mode", "AUTO");
            WorkflowStorageMode mode = WorkflowStorageMode.fromCode(rawMode.trim().toUpperCase());
            if (mode == WorkflowStorageMode.IN_MEMORY || mode == WorkflowStorageMode.CUSTOM_ONLY) {
                return ConditionOutcome.noMatch("storage-mode=" + rawMode + " 禁用 MyBatis-Plus 持久仓储装配");
            }
            return ConditionOutcome.match("storage-mode=" + rawMode + " 允许装配 MyBatis-Plus 持久仓储");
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
