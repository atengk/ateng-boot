package io.github.atengk.boot.mybatisplus.autoconfigure;

import io.github.atengk.boot.mybatisplus.dynamicquery.DynamicQueryTemplate;
import io.github.atengk.boot.mybatisplus.dynamicsql.DynamicSqlRegistry;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * MyBatis-Plus 通用动态查询模板自动装配类
 * <p>
 * 声明在 {@code MybatisPlusAutoConfiguration} 与 {@link AtengMybatisPlusAutoConfiguration} 之后装配，
 * 确保在 {@link SqlSessionFactory} 就绪后安全按需装配 {@link DynamicQueryTemplate}，
 * 避免因 {@link AtengMybatisPlusAutoConfiguration} 前置装配导致 {@code @ConditionalOnBean(SqlSessionFactory.class)} 失效。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-28
 */
@AutoConfiguration
@AutoConfigureAfter(
        value = AtengMybatisPlusAutoConfiguration.class,
        name = "com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration"
)
@ConditionalOnClass({DynamicQueryTemplate.class, SqlSessionFactory.class})
@ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(MybatisPlusProperties.class)
public class AtengMybatisPlusDynamicQueryAutoConfiguration {

    /**
     * 注册通用受管动态查询执行模板组件
     *
     * @param sqlSessionTemplateProvider 可选的 SqlSessionTemplate 提供者
     * @param sqlSessionFactoryProvider  可选的 SqlSessionFactory 提供者
     * @param dynamicSqlRegistryProvider 可选的动态 SQL 注册中心提供者
     * @return 动态查询执行模板实例
     */
    @Bean
    @ConditionalOnMissingBean(DynamicQueryTemplate.class)
    @ConditionalOnBean(SqlSessionFactory.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.dynamic-query", name = "enabled", havingValue = "true", matchIfMissing = true)
    public DynamicQueryTemplate dynamicQueryTemplate(
            ObjectProvider<SqlSessionTemplate> sqlSessionTemplateProvider,
            ObjectProvider<SqlSessionFactory> sqlSessionFactoryProvider,
            ObjectProvider<DynamicSqlRegistry> dynamicSqlRegistryProvider) {
        SqlSessionTemplate sqlSessionTemplate = sqlSessionTemplateProvider.getIfAvailable(() -> {
            SqlSessionFactory sqlSessionFactory = sqlSessionFactoryProvider.getIfAvailable();
            if (sqlSessionFactory != null) {
                return new SqlSessionTemplate(sqlSessionFactory);
            }
            throw new IllegalStateException("未能找到 SqlSessionTemplate 或 SqlSessionFactory 实例，无法初始化 DynamicQueryTemplate");
        });
        return new DynamicQueryTemplate(sqlSessionTemplate, dynamicSqlRegistryProvider.getIfAvailable());
    }
}
