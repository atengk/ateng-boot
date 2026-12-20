package io.github.atengk.boot.workflow;

import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.flyway.spi.FlywayModuleRegistration;
import io.github.atengk.boot.workflow.autoconfigure.AtengWorkflowAutoConfiguration;
import io.github.atengk.boot.workflow.autoconfigure.AtengWorkflowInfrastructureAutoConfiguration;
import io.github.atengk.boot.workflow.metrics.WorkflowMetrics;
import io.github.atengk.boot.workflow.metrics.WorkflowMetricsRecorder;
import io.github.atengk.boot.workflow.model.domain.ProcessDefinition;
import io.github.atengk.boot.workflow.model.request.ProcessDefinitionQuery;
import io.github.atengk.boot.workflow.persistence.WorkflowTableNameHandler;
import io.github.atengk.boot.workflow.persistence.WorkflowTableNames;
import io.github.atengk.boot.workflow.persistence.WorkflowTenantIgnoreTableProvider;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusProcessDefinitionRepository;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusProcessInstanceRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowStore;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.spi.LocalWorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.RedisWorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.SpringWorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.spi.WorkflowAssigneeResolver;
import io.github.atengk.boot.workflow.spi.WorkflowLockHandle;
import io.github.atengk.boot.workflow.spi.WorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.WorkflowOperatorProvider;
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
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import javax.sql.DataSource;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 工作流防御性自动装配上下文测试（覆盖两段式基础设施、三级仓储优先级与可选组件降级）
 *
 * @author Ateng
 * @since 2026-12-14
 */
class AtengWorkflowAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AtengWorkflowInfrastructureAutoConfiguration.class,
                    AtengWorkflowAutoConfiguration.class
            ));

    @Test
    void shouldAutoConfigureWithInMemoryFallbackByDefault() {
        contextRunner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(WorkflowTemplate.class);
            assertThat(context).hasSingleBean(InMemoryWorkflowStore.class);
            assertThat(context.getBean(ProcessDefinitionRepository.class)).isInstanceOf(InMemoryProcessDefinitionRepository.class);
            assertThat(context).hasSingleBean(WorkflowTenantProvider.class);
            assertThat(context).hasSingleBean(WorkflowOperatorProvider.class);
            assertThat(context.getBean(WorkflowLockProvider.class)).isInstanceOf(LocalWorkflowLockProvider.class);
            assertThat(context.getBean(WorkflowTransactionExecutor.class)).isInstanceOf(InMemoryWorkflowTransactionExecutor.class);
            assertThat(context).doesNotHaveBean(WorkflowMetricsRecorder.class);

            WorkflowTenantIgnoreTableProvider ignoreProvider = context.getBean(WorkflowTenantIgnoreTableProvider.class);
            assertThat(ignoreProvider.getIgnoreTables()).containsAll(WorkflowTableNames.LOGICAL_TABLES);
            WorkflowTableNameHandler tableHandler = context.getBean(WorkflowTableNameHandler.class);
            assertThat(tableHandler.dynamicTableName(null, "wf_task")).isEqualTo("wf_task");
            assertThat(tableHandler.dynamicTableName(null, "biz_order")).isEqualTo("biz_order");

            FlywayModuleRegistration registration = context.getBean("workflowFlywayModuleRegistration", FlywayModuleRegistration.class);
            assertThat(registration.getName()).isEqualTo("workflow");
            assertThat(registration.getTable()).isEqualTo("flyway_schema_history_workflow");
            assertThat(registration.getLocations()).containsExactly("classpath:db/ateng-workflow/{vendor}");
            assertThat(registration.getMigrationConfig().getPlaceholders()).containsEntry("wf_table_prefix", "wf_");
        });
    }

    @Test
    void shouldAutoConfigureInfrastructureCustomPrefixAndBackOffFlywayWhenDisabled() {
        contextRunner
                .withPropertyValues(
                        "ateng.boot.workflow.table-prefix=oa_",
                        "ateng.boot.workflow.flyway.enabled=false"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean("workflowFlywayModuleRegistration");
                    WorkflowTenantIgnoreTableProvider ignoreProvider = context.getBean(WorkflowTenantIgnoreTableProvider.class);
                    assertThat(ignoreProvider.getIgnoreTables())
                            .hasSize(14)
                            .contains("wf_process_def", "oa_process_def", "wf_cc_record", "oa_cc_record");
                    WorkflowTableNameHandler handler = context.getBean(WorkflowTableNameHandler.class);
                    assertThat(handler.dynamicTableName(null, "`wf_task`")).isEqualTo("`oa_task`");
                    assertThat(handler.dynamicTableName(null, "biz_user")).isEqualTo("biz_user");
                });
    }

    @Test
    void shouldRespectThreeTierRepositoryPriorityCustomOverMybatisPlusOverInMemory() {
        // 1. 存在 SqlSessionFactory 时自动升级为 MyBatis-Plus 7 表仓储且不启动内存参考仓储
        contextRunner
                .withBean(SqlSessionFactory.class, AtengWorkflowAutoConfigurationTest::mockSqlSessionFactory)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(InMemoryWorkflowStore.class);
                    assertThat(context.getBean(ProcessDefinitionRepository.class))
                            .isInstanceOf(MybatisPlusProcessDefinitionRepository.class);
                    assertThat(context.getBean(ProcessInstanceRepository.class))
                            .isInstanceOf(MybatisPlusProcessInstanceRepository.class);
                });

        // 2. 自定义仓储 Bean 拥有最高优先级，覆盖 MyBatis-Plus 仓储而其余 6 个仍保持 MyBatis-Plus
        ProcessDefinitionRepository customDefRepo = new ProcessDefinitionRepository() {
            @Override
            public ProcessDefinition save(ProcessDefinition definition) {
                return definition;
            }

            @Override
            public ProcessDefinition findById(String tenantId, Long id) {
                return null;
            }

            @Override
            public ProcessDefinition findByProcessKey(String tenantId, String processKey) {
                return null;
            }

            @Override
            public boolean updateWithVersion(ProcessDefinition definition, Integer expectedVersion) {
                return false;
            }

            @Override
            public boolean softDeleteWithVersion(String tenantId, Long id, Integer expectedVersion, String operatorId) {
                return false;
            }

            @Override
            public PageResult<ProcessDefinition> findPage(String tenantId, ProcessDefinitionQuery query) {
                return PageResult.empty();
            }
        };
        contextRunner
                .withBean(SqlSessionFactory.class, AtengWorkflowAutoConfigurationTest::mockSqlSessionFactory)
                .withBean("customProcessDefinitionRepository", ProcessDefinitionRepository.class, () -> customDefRepo)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(ProcessDefinitionRepository.class)).isSameAs(customDefRepo);
                    assertThat(context.getBean(ProcessInstanceRepository.class))
                            .isInstanceOf(MybatisPlusProcessInstanceRepository.class);
                    assertThat(context).doesNotHaveBean(InMemoryWorkflowStore.class);
                });

        // 3. 显式 storage-mode=IN_MEMORY 时即使存在 SqlSessionFactory 亦退回内存仓储
        contextRunner
                .withBean(SqlSessionFactory.class, AtengWorkflowAutoConfigurationTest::mockSqlSessionFactory)
                .withPropertyValues("ateng.boot.workflow.storage-mode=IN_MEMORY")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(InMemoryWorkflowStore.class);
                    assertThat(context.getBean(ProcessDefinitionRepository.class))
                            .isInstanceOf(InMemoryProcessDefinitionRepository.class);
                });
    }

    @Test
    void shouldAutoConfigureRedisLockSpringTxAndMicrometerWhenPresent() {
        StringRedisTemplate mockRedis = Mockito.mock(StringRedisTemplate.class);
        PlatformTransactionManager txManager = new AbstractPlatformTransactionManager() {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        };

        contextRunner
                .withBean(StringRedisTemplate.class, () -> mockRedis)
                .withBean(PlatformTransactionManager.class, () -> txManager)
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(WorkflowLockProvider.class)).isInstanceOf(RedisWorkflowLockProvider.class);
                    assertThat(context.getBean(WorkflowTransactionExecutor.class)).isInstanceOf(SpringWorkflowTransactionExecutor.class);
                    assertThat(context.getBean(WorkflowMetricsRecorder.class)).isInstanceOf(WorkflowMetrics.class);
                });

        contextRunner
                .withPropertyValues("ateng.boot.workflow.metrics.enabled=false")
                .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(WorkflowMetricsRecorder.class);
                });
    }

    @Test
    void shouldBackOffWhenDisabled() {
        contextRunner.withPropertyValues("ateng.boot.workflow.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(WorkflowTemplate.class);
                    assertThat(context).doesNotHaveBean(InMemoryWorkflowStore.class);
                    assertThat(context).doesNotHaveBean(WorkflowTenantIgnoreTableProvider.class);
                    assertThat(context).doesNotHaveBean("workflowFlywayModuleRegistration");
                });
    }

    @Test
    void shouldFailFastWhenStorageModeDisallowsInMemoryWithoutPersistence() {
        contextRunner.withPropertyValues("ateng.boot.workflow.storage-mode=CUSTOM_ONLY")
                .run(context -> assertThat(context).hasFailed());
        contextRunner.withPropertyValues("ateng.boot.workflow.storage-mode=custom-only")
                .run(context -> assertThat(context).hasFailed());
        contextRunner.withPropertyValues("ateng.boot.workflow.storage-mode=mybatis-plus")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldSkipInMemoryStoreWhenAllSevenCustomRepositoriesAreProvidedInAutoMode() {
        ProcessDefinitionRepository defRepo = Mockito.mock(ProcessDefinitionRepository.class);
        ProcessDefinitionVersionRepository verRepo = Mockito.mock(ProcessDefinitionVersionRepository.class);
        ProcessInstanceRepository instRepo = Mockito.mock(ProcessInstanceRepository.class);
        ExecutionTokenRepository tokenRepo = Mockito.mock(ExecutionTokenRepository.class);
        WorkflowTaskRepository taskRepo = Mockito.mock(WorkflowTaskRepository.class);
        TaskHistoryRepository histRepo = Mockito.mock(TaskHistoryRepository.class);
        CcRecordRepository ccRepo = Mockito.mock(CcRecordRepository.class);

        contextRunner
                .withBean(ProcessDefinitionRepository.class, () -> defRepo)
                .withBean(ProcessDefinitionVersionRepository.class, () -> verRepo)
                .withBean(ProcessInstanceRepository.class, () -> instRepo)
                .withBean(ExecutionTokenRepository.class, () -> tokenRepo)
                .withBean(WorkflowTaskRepository.class, () -> taskRepo)
                .withBean(TaskHistoryRepository.class, () -> histRepo)
                .withBean(CcRecordRepository.class, () -> ccRepo)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(WorkflowTemplate.class);
                    assertThat(context).doesNotHaveBean(InMemoryWorkflowStore.class);
                    assertThat(context.getBean(ProcessDefinitionRepository.class)).isSameAs(defRepo);
                    assertThat(context.getBean(CcRecordRepository.class)).isSameAs(ccRepo);
                });
    }

    @Test
    void shouldFailFastOnInvalidTablePrefix() {
        contextRunner.withPropertyValues("ateng.boot.workflow.table-prefix=123bad;")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void shouldAllowCustomSpiOverride() {
        WorkflowLockProvider customLock = new WorkflowLockProvider() {
            @Override
            public WorkflowLockHandle tryLock(String tenantId, Long instanceId, Duration waitTimeout, Duration leaseTime) {
                return new WorkflowLockHandle("custom", "tok", 0);
            }

            @Override
            public void unlock(WorkflowLockHandle handle) {
            }
        };
        WorkflowAssigneeResolver customResolver = ctx -> List.of("custom-user");

        contextRunner
                .withBean(WorkflowLockProvider.class, () -> customLock)
                .withBean(WorkflowAssigneeResolver.class, () -> customResolver)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(WorkflowLockProvider.class)).isSameAs(customLock);
                    assertThat(context.getBean(WorkflowAssigneeResolver.class)).isSameAs(customResolver);
                });
    }

    @Test
    void shouldWorkCleanlyWithoutOptionalDependenciesOnClasspath() {
        contextRunner
                .withClassLoader(new FilteredClassLoader(
                        StringRedisTemplate.class,
                        SqlSessionFactory.class,
                        FlywayModuleRegistration.class,
                        MeterRegistry.class,
                        PlatformTransactionManager.class,
                        MybatisPlusInterceptor.class
                ))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(WorkflowTemplate.class);
                    assertThat(context.getBean(ProcessDefinitionRepository.class))
                            .isInstanceOf(InMemoryProcessDefinitionRepository.class);
                    assertThat(context.getBean(WorkflowLockProvider.class))
                            .isInstanceOf(LocalWorkflowLockProvider.class);
                    assertThat(context.getBean(WorkflowTransactionExecutor.class))
                            .isInstanceOf(InMemoryWorkflowTransactionExecutor.class);
                    assertThat(context).doesNotHaveBean("workflowFlywayModuleRegistration");
                    assertThat(context).doesNotHaveBean("workflowTableNameHandler");
                    assertThat(context).doesNotHaveBean(WorkflowMetricsRecorder.class);
                });
    }

    private static SqlSessionFactory mockSqlSessionFactory() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment(
                "test",
                new SpringManagedTransactionFactory(),
                Mockito.mock(DataSource.class)
        ));
        SqlSessionFactory sqlSessionFactory = Mockito.mock(SqlSessionFactory.class);
        when(sqlSessionFactory.getConfiguration()).thenReturn(configuration);
        return sqlSessionFactory;
    }
}
