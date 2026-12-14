package io.github.atengk.boot.workflow.autoconfigure;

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
import io.github.atengk.boot.workflow.spi.repository.CcRecordRepository;
import io.github.atengk.boot.workflow.spi.repository.ExecutionTokenRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessInstanceRepository;
import io.github.atengk.boot.workflow.spi.repository.TaskHistoryRepository;
import io.github.atengk.boot.workflow.spi.repository.WorkflowTaskRepository;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.mapper.MapperFactoryBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 7 表持久化仓储条件装配配置类（优先级高于有界内存参考仓储，低于宿主自定义仓储 Bean）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = {
        "org.apache.ibatis.session.SqlSessionFactory",
        "com.baomidou.mybatisplus.core.mapper.BaseMapper",
        "org.mybatis.spring.mapper.MapperFactoryBean",
        "io.github.atengk.boot.mybatisplus.entity.BaseFullEntity"
})
@Conditional(AtengWorkflowAutoConfiguration.MybatisPlusStorageCondition.class)
@ConditionalOnBean(type = "org.apache.ibatis.session.SqlSessionFactory")
class WorkflowMybatisPlusRepositoryConfiguration {

    @Bean
    AtengWorkflowAutoConfiguration.MybatisPlusPersistenceMarker workflowMybatisPlusPersistenceMarker() {
        return new AtengWorkflowAutoConfiguration.MybatisPlusPersistenceMarker();
    }

    @Bean
    @ConditionalOnMissingBean(WfProcessDefMapper.class)
    public MapperFactoryBean<WfProcessDefMapper> wfProcessDefMapper(
            SqlSessionFactory sqlSessionFactory,
            ObjectProvider<SqlSessionTemplate> sqlSessionTemplateProvider) {
        return createMapperFactory(WfProcessDefMapper.class, sqlSessionFactory, sqlSessionTemplateProvider);
    }

    @Bean
    @ConditionalOnMissingBean(WfProcessDefVersionMapper.class)
    public MapperFactoryBean<WfProcessDefVersionMapper> wfProcessDefVersionMapper(
            SqlSessionFactory sqlSessionFactory,
            ObjectProvider<SqlSessionTemplate> sqlSessionTemplateProvider) {
        return createMapperFactory(WfProcessDefVersionMapper.class, sqlSessionFactory, sqlSessionTemplateProvider);
    }

    @Bean
    @ConditionalOnMissingBean(WfInstanceMapper.class)
    public MapperFactoryBean<WfInstanceMapper> wfInstanceMapper(
            SqlSessionFactory sqlSessionFactory,
            ObjectProvider<SqlSessionTemplate> sqlSessionTemplateProvider) {
        return createMapperFactory(WfInstanceMapper.class, sqlSessionFactory, sqlSessionTemplateProvider);
    }

    @Bean
    @ConditionalOnMissingBean(WfExecutionTokenMapper.class)
    public MapperFactoryBean<WfExecutionTokenMapper> wfExecutionTokenMapper(
            SqlSessionFactory sqlSessionFactory,
            ObjectProvider<SqlSessionTemplate> sqlSessionTemplateProvider) {
        return createMapperFactory(WfExecutionTokenMapper.class, sqlSessionFactory, sqlSessionTemplateProvider);
    }

    @Bean
    @ConditionalOnMissingBean(WfTaskMapper.class)
    public MapperFactoryBean<WfTaskMapper> wfTaskMapper(
            SqlSessionFactory sqlSessionFactory,
            ObjectProvider<SqlSessionTemplate> sqlSessionTemplateProvider) {
        return createMapperFactory(WfTaskMapper.class, sqlSessionFactory, sqlSessionTemplateProvider);
    }

    @Bean
    @ConditionalOnMissingBean(WfTaskHistoryMapper.class)
    public MapperFactoryBean<WfTaskHistoryMapper> wfTaskHistoryMapper(
            SqlSessionFactory sqlSessionFactory,
            ObjectProvider<SqlSessionTemplate> sqlSessionTemplateProvider) {
        return createMapperFactory(WfTaskHistoryMapper.class, sqlSessionFactory, sqlSessionTemplateProvider);
    }

    @Bean
    @ConditionalOnMissingBean(WfCcRecordMapper.class)
    public MapperFactoryBean<WfCcRecordMapper> wfCcRecordMapper(
            SqlSessionFactory sqlSessionFactory,
            ObjectProvider<SqlSessionTemplate> sqlSessionTemplateProvider) {
        return createMapperFactory(WfCcRecordMapper.class, sqlSessionFactory, sqlSessionTemplateProvider);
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

    private static <T> MapperFactoryBean<T> createMapperFactory(
            Class<T> mapperInterface,
            SqlSessionFactory sqlSessionFactory,
            ObjectProvider<SqlSessionTemplate> sqlSessionTemplateProvider) {
        MapperFactoryBean<T> factory = new MapperFactoryBean<>(mapperInterface);
        SqlSessionTemplate sqlSessionTemplate = sqlSessionTemplateProvider.getIfAvailable();
        if (sqlSessionTemplate != null) {
            factory.setSqlSessionTemplate(sqlSessionTemplate);
        } else {
            factory.setSqlSessionFactory(sqlSessionFactory);
        }
        return factory;
    }
}
