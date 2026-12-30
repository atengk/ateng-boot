package io.github.atengk.boot.mybatisplus.autoconfigure;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.baomidou.mybatisplus.core.injector.ISqlInjector;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.handler.TableNameHandler;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.BlockAttackInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.DynamicTableNameInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import com.baomidou.mybatisplus.extension.toolkit.JdbcUtils;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.autoconfigure.AtengAsyncAutoConfiguration;
import io.github.atengk.boot.core.context.AsyncContextSnapshotProvider;
import io.github.atengk.boot.core.id.Snowflake;
import io.github.atengk.boot.core.spi.CurrentUserProvider;
import io.github.atengk.boot.core.spi.TenantIgnoreTableProvider;
import io.github.atengk.boot.core.util.IdUtil;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.mybatisplus.audit.DataChangeAuditInterceptor;
import io.github.atengk.boot.mybatisplus.audit.DataChangeAuditProvider;
import io.github.atengk.boot.mybatisplus.context.DataPermissionAsyncContextSnapshotProvider;
import io.github.atengk.boot.mybatisplus.dynamicquery.DynamicQueryHelper;
import io.github.atengk.boot.mybatisplus.dynamicquery.DynamicQueryTemplate;
import io.github.atengk.boot.mybatisplus.dynamicsql.DynamicSqlExecutor;
import io.github.atengk.boot.mybatisplus.dynamicsql.DynamicSqlRegistry;
import io.github.atengk.boot.mybatisplus.dynamicsql.ExternalSqlLoader;
import io.github.atengk.boot.mybatisplus.dynamicsql.ResourceExternalSqlLoader;
import io.github.atengk.boot.mybatisplus.guard.DynamicDatasourceGuard;
import io.github.atengk.boot.mybatisplus.handler.CryptoEntityStartupValidator;
import io.github.atengk.boot.mybatisplus.handler.DefaultMetaObjectHandler;
import io.github.atengk.boot.mybatisplus.handler.EncryptTypeHandler;
import io.github.atengk.boot.mybatisplus.injector.AtengSqlInjector;
import io.github.atengk.boot.mybatisplus.logicdelete.AtengLogicDeleteInnerInterceptor;
import io.github.atengk.boot.mybatisplus.metrics.MybatisPlusMetricsRecorder;
import io.github.atengk.boot.mybatisplus.permission.AtengDataPermissionInnerInterceptor;
import io.github.atengk.boot.mybatisplus.permission.DataPermissionHandler;
import io.github.atengk.boot.mybatisplus.permission.DefaultDataPermissionHandler;
import io.github.atengk.boot.mybatisplus.plugin.CompositeTableNameHandler;
import io.github.atengk.boot.mybatisplus.plugin.MybatisPlusInterceptorCustomizer;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import io.github.atengk.boot.mybatisplus.slowsql.SlowSqlAlertProvider;
import io.github.atengk.boot.mybatisplus.slowsql.SlowSqlInterceptor;
import io.github.atengk.boot.mybatisplus.sqllog.DefaultSqlLogStorageProvider;
import io.github.atengk.boot.mybatisplus.sqllog.SqlLogInterceptor;
import io.github.atengk.boot.mybatisplus.sqllog.SqlLogStorageProvider;
import io.github.atengk.boot.mybatisplus.tenant.AtengTenantLineInnerInterceptor;
import io.github.atengk.boot.mybatisplus.tenant.DefaultTenantLineHandler;
import io.github.atengk.boot.mybatisplus.util.BatchUtil;
import io.github.atengk.boot.mybatisplus.util.EntityContractHelper;
import io.github.atengk.boot.mybatisplus.util.OptimisticLockTemplate;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import io.github.atengk.boot.mybatisplus.util.PersistenceJsonSupport;
import io.github.atengk.boot.mybatisplus.util.PessimisticLockUtil;
import io.github.atengk.boot.mybatisplus.util.StreamingQueryTemplate;
import jakarta.annotation.PostConstruct;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.core.GenericTypeResolver;
import org.springframework.core.io.support.ResourcePatternResolver;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

/**
 * MyBatis-Plus 增强生态核心自动装配类
 * <p>
 * 按需防御性装配审计填充器、全顺序治理插件链（多租户 -> 数据权限 -> 动态表名 -> 逻辑删除 -> 分页 -> 防全表删改 -> 乐观锁）、
 * 雪花分布式发号器、透明加解密启动体检、受管批量/游标/锁/动态查询静态配置同步、低基数指标观测与容器销毁期静态状态确定性复位。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-15
 */
@AutoConfiguration
@AutoConfigureBefore(
        value = AtengAsyncAutoConfiguration.class,
        name = "com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration"
)
@AutoConfigureAfter(name = "org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration")
@ConditionalOnClass({MybatisPlusInterceptor.class, MetaObjectHandler.class})
@ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus", name = "enabled", havingValue = "true", matchIfMissing = true)
@EnableConfigurationProperties(MybatisPlusProperties.class)
public class AtengMybatisPlusAutoConfiguration implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(AtengMybatisPlusAutoConfiguration.class);

    private final MybatisPlusProperties properties;

    public AtengMybatisPlusAutoConfiguration(MybatisPlusProperties properties) {
        this.properties = properties;
    }

    /**
     * 初始化全局持久层静态治理配置（加密密钥环、动态查询防 DoS 规则、批量/锁/分页/明文 JSON 配置）
     */
    @PostConstruct
    public void initGlobalConfig() {
        if (properties.getCrypto() != null) {
            EncryptTypeHandler.configure(properties.getCrypto());
        }
        if (properties.getDynamicQuery() != null) {
            DynamicQueryHelper.configure(properties.getDynamicQuery());
        }
        if (properties.getPagination() != null && properties.getPagination().getMaxLimit() != null) {
            PageUtil.setDefaultMaxLimit(properties.getPagination().getMaxLimit());
        }
        if (properties.getAudit() != null) {
            BatchUtil.setAuditEnabled(properties.getAudit().isEnabled());
            BatchUtil.setDefaultOperator(properties.getAudit().getDefaultOperator());
        }
        if (properties.getBatch() != null) {
            BatchUtil.setDefaultBatchSize(properties.getBatch().getDefaultSize());
            BatchUtil.setMaxParameters(properties.getBatch().getMaxParameters());
        }
        if (properties.getOptimisticLocker() != null) {
            OptimisticLockTemplate.configure(properties.getOptimisticLocker());
        }
        if (properties.getPessimisticLock() != null) {
            PessimisticLockUtil.setRequireTransaction(properties.getPessimisticLock().isRequireTransaction());
        }
        JacksonTypeHandler.setObjectMapper(PersistenceJsonSupport.init(null));
    }

    /**
     * 容器关闭时确定性复位全部静态持久层全局状态，杜绝多上下文重建、热部署与单测间静态状态污染
     */
    @Override
    public void destroy() {
        EncryptTypeHandler.resetGlobalConfig();
        PersistenceJsonSupport.reset();
        EntityContractHelper.reset();
        PessimisticLockUtil.resetDbType();
        BatchUtil.reset();
        OptimisticLockTemplate.reset();
        DynamicQueryHelper.reset();
        PageUtil.setDefaultMaxLimit(PageUtil.DEFAULT_MAX_LIMIT);
    }

    /**
     * 注册 JacksonTypeHandler 全局持久层纯净明文 ObjectMapper 绑定生命周期回调
     * 在所有单例 Bean 实例化完成后从 Spring 受管 ObjectMapper 派生独立明文副本（保留 JavaTimeModule，剥离 @FieldSensitive 脱敏器）
     *
     * @param objectMapperProvider 可选的 Spring 受管 ObjectMapper 提供者
     * @return 智能初始化单例回调
     */
    @Bean
    @ConditionalOnMissingBean(name = "jacksonTypeHandlerCustomizer")
    public SmartInitializingSingleton jacksonTypeHandlerCustomizer(ObjectProvider<ObjectMapper> objectMapperProvider) {
        return () -> {
            ObjectMapper objectMapper = objectMapperProvider.getIfAvailable();
            ObjectMapper plaintextMapper = PersistenceJsonSupport.init(objectMapper);
            JacksonTypeHandler.setObjectMapper(plaintextMapper);
        };
    }

    /**
     * 注册实体契约发号器同步与透明加密启动期一致性体检初始化器
     * <ol>
     *   <li>将 Spring 受管 {@link IdentifierGenerator} 与 MyBatis-Plus 全局 {@link IdType} 同步至 {@link EntityContractHelper}；</li>
     *   <li>针对当前 {@link SqlSessionFactory} 中实际注册的 Mapper 实体执行透明加密配置体检与默认密钥安全守卫。</li>
     * </ol>
     *
     * @param identifierGeneratorProvider 可选的受管主键发号器提供者
     * @param sqlSessionFactoryProvider   可选的 SqlSessionFactory 提供者
     * @return 智能初始化单例回调
     */
    @Bean
    @ConditionalOnMissingBean(name = "entityContractAndCryptoInitializer")
    public SmartInitializingSingleton entityContractAndCryptoInitializer(
            ObjectProvider<IdentifierGenerator> identifierGeneratorProvider,
            ObjectProvider<SqlSessionFactory> sqlSessionFactoryProvider) {
        return () -> {
            IdentifierGenerator generator = identifierGeneratorProvider.getIfAvailable();
            EntityContractHelper.setIdentifierGenerator(generator);

            SqlSessionFactory sessionFactory = sqlSessionFactoryProvider.getIfAvailable();
            if (sessionFactory == null || sessionFactory.getConfiguration() == null) {
                return;
            }
            GlobalConfig globalConfig = GlobalConfigUtils.getGlobalConfig(sessionFactory.getConfiguration());
            if (globalConfig != null && globalConfig.getDbConfig() != null) {
                IdType globalIdType = globalConfig.getDbConfig().getIdType();
                if (globalIdType != null) {
                    EntityContractHelper.setGlobalIdType(globalIdType);
                }
            }
            Collection<Class<?>> registeredMappers = sessionFactory.getConfiguration().getMapperRegistry().getMappers();
            if (registeredMappers != null && !registeredMappers.isEmpty()) {
                List<TableInfo> contextTableInfos = new ArrayList<>();
                for (Class<?> mapperClass : registeredMappers) {
                    Class<?> entityClass = GenericTypeResolver.resolveTypeArgument(mapperClass, BaseMapper.class);
                    if (entityClass != null && entityClass != Object.class) {
                        TableInfo ti = TableInfoHelper.getTableInfo(entityClass);
                        if (ti != null) {
                            contextTableInfos.add(ti);
                        }
                    }
                }
                CryptoEntityStartupValidator.validateTableInfos(contextTableInfos, properties.getCrypto());
            }
        };
    }

    /**
     * 注册悲观排队锁方言自适应与精确版本号探测初始化器
     *
     * @param dataSourceProvider 可选的数据源提供者
     * @return 智能初始化单例回调
     */
    @Bean
    @ConditionalOnMissingBean(name = "pessimisticLockDialectInitializer")
    public SmartInitializingSingleton pessimisticLockDialectInitializer(
            ObjectProvider<DataSource> dataSourceProvider) {
        return () -> {
            DbType configuredDbType = (properties.getPagination() != null) ? properties.getPagination().getDbType() : null;
            if (configuredDbType != null) {
                PessimisticLockUtil.setDbType(configuredDbType);
            }
            DataSource dataSource = dataSourceProvider.getIfAvailable();
            if (dataSource != null) {
                try (Connection conn = dataSource.getConnection()) {
                    DatabaseMetaData meta = conn.getMetaData();
                    String jdbcUrl = meta.getURL();
                    DbType detectedDbType = JdbcUtils.getDbType(jdbcUrl);
                    DbType effectiveDbType = (detectedDbType != null && detectedDbType != DbType.OTHER)
                            ? detectedDbType
                            : configuredDbType;
                    if (effectiveDbType != null) {
                        PessimisticLockUtil.setDbType(effectiveDbType);
                    }
                    String databaseProductVersion = meta.getDatabaseProductVersion();
                    // 携带确切方言类型设置版本，杜绝 H2/PG 版本号误污染 MySQL 8.0+ 特性开关
                    PessimisticLockUtil.setDatabaseVersion(effectiveDbType, databaseProductVersion);
                } catch (Exception e) {
                    log.debug("探测数据库方言及版本信息异常: {}", e.getMessage());
                }
            }
        };
    }

    /**
     * 注册数据持久层自动审计填充器
     *
     * @param currentUserProvider 可选的当前登录用户提供者 SPI 实现
     * @return 默认元对象审计填充处理器
     */
    @Bean
    @ConditionalOnMissingBean(MetaObjectHandler.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.audit", name = "enabled", havingValue = "true", matchIfMissing = true)
    public MetaObjectHandler metaObjectHandler(ObjectProvider<CurrentUserProvider> currentUserProvider) {
        CurrentUserProvider provider = currentUserProvider.getIfAvailable();
        if (provider != null) {
            BatchUtil.setCurrentUserProvider(provider);
        }
        return new DefaultMetaObjectHandler(
                provider,
                properties.getAudit().getDefaultOperator()
        );
    }

    /**
     * 注册默认行级多租户处理器
     *
     * @param ignoreTableProviders 可选的跨模块免租户过滤表名提供者 SPI 集合
     * @return 默认行级多租户处理器实例
     */
    @Bean
    @ConditionalOnMissingBean(TenantLineHandler.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.tenant", name = "enabled", havingValue = "true")
    public TenantLineHandler tenantLineHandler(ObjectProvider<TenantIgnoreTableProvider> ignoreTableProviders) {
        List<TenantIgnoreTableProvider> providers = ignoreTableProviders != null
                ? ignoreTableProviders.orderedStream().toList()
                : List.of();
        return new DefaultTenantLineHandler(properties.getTenant(), providers);
    }

    /**
     * 注册默认细粒度数据权限处理器
     *
     * @return 默认透传的数据权限处理器实例
     */
    @Bean
    @ConditionalOnMissingBean(DataPermissionHandler.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.data-permission", name = "enabled", havingValue = "true")
    public DataPermissionHandler dataPermissionHandler() {
        return new DefaultDataPermissionHandler();
    }

    /**
     * 注册数据权限异步上下文快照提供者 Bean
     * 接入 Core 模块 {@link AtengAsyncAutoConfiguration}，实现异步线程中数据权限忽略与超管深度快照的透明传播与现场还原
     *
     * @return 数据权限异步上下文快照提供者实例
     */
    @Bean
    @ConditionalOnClass(AsyncContextSnapshotProvider.class)
    @ConditionalOnMissingBean(DataPermissionAsyncContextSnapshotProvider.class)
    public DataPermissionAsyncContextSnapshotProvider dataPermissionAsyncContextSnapshotProvider() {
        return DataPermissionAsyncContextSnapshotProvider.sharedInstance();
    }

    /**
     * 注册 MyBatis-Plus 插件拦截器链
     * 顺序装配：多租户（内含前置防全表删改守卫） -> 数据权限 -> 动态表名 -> 逻辑删除 -> 分页 -> 防全表更新/删除 -> 乐观锁 -> 外部定制扩展点，
     * 并在定制器回调完毕后执行安全顺序体检与拓扑日志输出。
     *
     * @param tenantLineHandlerProvider           可选的多租户处理器提供者
     * @param dataPermissionHandlerProvider       可选的数据权限处理器提供者
     * @param ignoreTableProviders                可选的跨模块免租户过滤表名提供者 SPI 集合
     * @param tableNameHandlersProvider           可选的动态表名处理器 SPI 集合
     * @param dynamicTableNameInterceptorProvider 可选的宿主已有动态表名拦截器 Bean
     * @param customizersProvider                 可选的拦截器链增量定制扩展点集合
     * @return 组合插件拦截器
     */
    @Bean
    @ConditionalOnMissingBean(MybatisPlusInterceptor.class)
    public MybatisPlusInterceptor mybatisPlusInterceptor(
            ObjectProvider<TenantLineHandler> tenantLineHandlerProvider,
            ObjectProvider<DataPermissionHandler> dataPermissionHandlerProvider,
            ObjectProvider<TenantIgnoreTableProvider> ignoreTableProviders,
            ObjectProvider<TableNameHandler> tableNameHandlersProvider,
            ObjectProvider<DynamicTableNameInnerInterceptor> dynamicTableNameInterceptorProvider,
            ObjectProvider<MybatisPlusInterceptorCustomizer> customizersProvider) {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();

        // 1. 装配多租户插件（必须置于数据权限与分页插件之前，内建前置防全表删改守卫）
        MybatisPlusProperties.TenantProperties tenant = properties.getTenant();
        if (tenant.isEnabled()) {
            TenantLineHandler tenantLineHandler = tenantLineHandlerProvider.getIfAvailable(
                    () -> new DefaultTenantLineHandler(
                            tenant,
                            ignoreTableProviders != null ? ignoreTableProviders.orderedStream().toList() : List.of()
                    )
            );
            interceptor.addInnerInterceptor(new AtengTenantLineInnerInterceptor(
                    tenantLineHandler, tenant, properties.getBlockAttack().isEnabled()));
        }

        // 2. 装配细粒度数据权限插件（置于动态表名与分页插件之前，确保按逻辑表名精准限权且 count/列表同口径隔离）
        MybatisPlusProperties.DataPermissionProperties dataPermission = properties.getDataPermission();
        if (dataPermission.isEnabled()) {
            DataPermissionHandler dataPermissionHandler = dataPermissionHandlerProvider.getIfAvailable(
                    DefaultDataPermissionHandler::new
            );
            interceptor.addInnerInterceptor(new AtengDataPermissionInnerInterceptor(
                    dataPermissionHandler, dataPermission.getFailureStrategy()));
        }

        // 2.5 按需装配动态表名插件（置于多租户与数据权限之后，统一经由 CompositeTableNameHandler 实施 SQL 标识符防注入守卫）
        DynamicTableNameInnerInterceptor dynamicTableNameInterceptor = resolveDynamicTableNameInterceptor(
                dynamicTableNameInterceptorProvider, tableNameHandlersProvider);
        if (dynamicTableNameInterceptor != null) {
            interceptor.addInnerInterceptor(dynamicTableNameInterceptor);
        }

        // 3. 装配逻辑删除动态穿透与误删恢复插件（置于分页插件之前，保障穿透查询的分页 count 与数据列表同口径）
        if (properties.getLogicDelete().isEnabled()) {
            interceptor.addInnerInterceptor(new AtengLogicDeleteInnerInterceptor(
                    properties.getLogicDelete().getColumns()));
        }

        // 4. 装配分页插件
        MybatisPlusProperties.PaginationProperties pagination = properties.getPagination();
        if (pagination.isEnabled()) {
            PaginationInnerInterceptor paginationInnerInterceptor = pagination.getDbType() != null
                    ? new PaginationInnerInterceptor(pagination.getDbType())
                    : new PaginationInnerInterceptor();
            if (pagination.getMaxLimit() != null) {
                paginationInnerInterceptor.setMaxLimit(pagination.getMaxLimit());
            }
            paginationInnerInterceptor.setOverflow(pagination.isOverflow());
            interceptor.addInnerInterceptor(paginationInnerInterceptor);
        }

        // 5. 装配防全表更新与删除插件
        if (properties.getBlockAttack().isEnabled()) {
            interceptor.addInnerInterceptor(new BlockAttackInnerInterceptor());
        }

        // 6. 装配乐观锁插件
        if (properties.getOptimisticLocker().isEnabled()) {
            interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        }

        // 7. 回调外部拦截器增量定制扩展点
        if (customizersProvider != null) {
            customizersProvider.orderedStream()
                    .filter(Objects::nonNull)
                    .forEach(customizer -> customizer.customize(interceptor));
        }

        // 8. 定制器回调后的拦截器安全顺序审计与启动拓扑日志
        auditAndLogInterceptorTopology(interceptor);

        return interceptor;
    }

    private void auditAndLogInterceptorTopology(MybatisPlusInterceptor interceptor) {
        List<InnerInterceptor> list = interceptor.getInterceptors();
        if (list == null || list.isEmpty()) {
            log.info("MyBatis-Plus 内置插件链已就绪（当前未启用任何 InnerInterceptor）");
            return;
        }
        int tenantIdx = -1;
        int dpIdx = -1;
        int dynamicTableIdx = -1;
        int paginationIdx = -1;
        for (int i = 0; i < list.size(); i++) {
            InnerInterceptor item = list.get(i);
            if (item instanceof TenantLineInnerInterceptor && tenantIdx < 0) {
                tenantIdx = i;
            } else if (item instanceof DataPermissionInterceptor && dpIdx < 0) {
                dpIdx = i;
            } else if (item instanceof DynamicTableNameInnerInterceptor && dynamicTableIdx < 0) {
                dynamicTableIdx = i;
            } else if (item instanceof PaginationInnerInterceptor && paginationIdx < 0) {
                paginationIdx = i;
            }
        }
        if (tenantIdx >= 0 && paginationIdx >= 0 && tenantIdx > paginationIdx) {
            log.warn("[SECURITY WARNING] 检测到多租户拦截器位于分页拦截器之后 (tenantIdx={}, paginationIdx={})，可能导致分页 COUNT 未隔离租户数据！请检查自定义 MybatisPlusInterceptorCustomizer",
                    tenantIdx, paginationIdx);
        }
        if (dpIdx >= 0 && paginationIdx >= 0 && dpIdx > paginationIdx) {
            log.warn("[SECURITY WARNING] 检测到数据权限拦截器位于分页拦截器之后 (dpIdx={}, paginationIdx={})，可能导致分页总数与数据权限口径不一致！请检查自定义 MybatisPlusInterceptorCustomizer",
                    dpIdx, paginationIdx);
        }
        if (dynamicTableIdx >= 0 && tenantIdx >= 0 && dynamicTableIdx < tenantIdx) {
            log.warn("[SECURITY WARNING] 检测到动态表名拦截器位于多租户拦截器之前 (dynamicTableIdx={}, tenantIdx={})，可能导致租户忽略表名匹配逻辑表失效！",
                    dynamicTableIdx, tenantIdx);
        }
        String topology = list.stream()
                .map(it -> it.getClass().getSimpleName())
                .collect(Collectors.joining(" -> "));
        log.info("MyBatis-Plus 内置插件链装配完成 ({} 个): [{}]", list.size(), topology);
    }

    private DynamicTableNameInnerInterceptor resolveDynamicTableNameInterceptor(
            ObjectProvider<DynamicTableNameInnerInterceptor> hostProvider,
            ObjectProvider<TableNameHandler> handlersProvider) {
        DynamicTableNameInnerInterceptor hostDynamic = hostProvider != null ? hostProvider.getIfAvailable() : null;
        List<TableNameHandler> handlers = handlersProvider != null
                ? handlersProvider.orderedStream().filter(Objects::nonNull).toList()
                : List.of();
        if (hostDynamic == null && handlers.isEmpty()) {
            return null;
        }
        if (hostDynamic != null) {
            if (handlers.isEmpty()) {
                return hostDynamic;
            }
            TableNameHandler merged = CompositeTableNameHandler.merge(hostDynamic.getTableNameHandler(), handlers);
            DynamicTableNameInnerInterceptor combined = new DynamicTableNameInnerInterceptor(merged);
            if (hostDynamic.getHook() != null) {
                combined.setHook(hostDynamic.getHook());
            }
            return combined;
        }
        return new DynamicTableNameInnerInterceptor(new CompositeTableNameHandler(handlers));
    }

    /**
     * 注册分布式主键发号器，统一桥接委托至 ateng-boot-core 的 Snowflake 引擎与 IdUtil 静态门面
     *
     * @return 遵循 MyBatis-Plus 契约的分布式发号器
     */
    @Bean
    @ConditionalOnMissingBean(IdentifierGenerator.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.snowflake", name = "enabled", havingValue = "true", matchIfMissing = true)
    public IdentifierGenerator identifierGenerator() {
        MybatisPlusProperties.SnowflakeProperties snowflake = properties.getSnowflake();
        final Snowflake engine;
        if (snowflake.getWorkerId() != null && snowflake.getDatacenterId() != null) {
            engine = new Snowflake(snowflake.getWorkerId(), snowflake.getDatacenterId());
        } else {
            engine = IdUtil.getSnowflake();
        }
        return new IdentifierGenerator() {
            @Override
            public Number nextId(Object entity) {
                return engine.nextId();
            }

            @Override
            public String nextUUID(Object entity) {
                return IdUtil.fastSimpleUUID();
            }
        };
    }

    /**
     * 注册增强型全局 SQL 注入器（自动挂载批量写入、冲突更新、防死锁更新、游标流式与物理销毁方法，联动全量治理配置）
     *
     * @return 增强型 SQL 注入器实例
     */
    @Bean
    @ConditionalOnMissingBean(ISqlInjector.class)
    public ISqlInjector sqlInjector() {
        DbType configuredDbType = (properties.getPagination() != null) ? properties.getPagination().getDbType() : null;
        return new AtengSqlInjector(configuredDbType, properties);
    }

    /**
     * 注册默认物理 SQL 操作审计日志存储提供者（基于 SLF4J 输出格式化 JSON）
     * 仅在 {@code sql-log.enabled=true} 且 {@code sql-log.storage.enabled=true} 同时开启时按需装配，杜绝孤立空闲 Bean
     *
     * @param objectMapperProvider Jackson ObjectMapper 提供者
     * @return SqlLogStorageProvider 实例
     */
    @Bean
    @ConditionalOnMissingBean(SqlLogStorageProvider.class)
    @ConditionalOnExpression("${ateng.boot.mybatis-plus.sql-log.enabled:false} and ${ateng.boot.mybatis-plus.sql-log.storage.enabled:false}")
    public SqlLogStorageProvider defaultSqlLogStorageProvider(ObjectProvider<ObjectMapper> objectMapperProvider) {
        return new DefaultSqlLogStorageProvider(objectMapperProvider.getIfAvailable(JsonUtil::getObjectMapper));
    }

    /**
     * 注册 SQL 日志打印与可执行带参诊断拦截器
     *
     * @param storageProvider        可选的物理 SQL 审计存储 SPI 提供者
     * @param taskExecutorProvider   可选的受管异步任务执行器提供者
     * @param applicationContext     Spring 应用上下文（用于多 Executor 场景安全优先匹配受管线程池）
     * @param eventPublisher         Spring 事件发布器
     * @param metricsRecorderProvider 可选的低基数指标记录器提供者
     * @return SQL 日志拦截器实例
     */
    @Bean
    @ConditionalOnMissingBean(SqlLogInterceptor.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.sql-log", name = "enabled", havingValue = "true")
    public SqlLogInterceptor sqlLogInterceptor(
            ObjectProvider<SqlLogStorageProvider> storageProvider,
            ObjectProvider<Executor> taskExecutorProvider,
            ApplicationContext applicationContext,
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<MybatisPlusMetricsRecorder> metricsRecorderProvider) {
        Executor executor = resolveManagedExecutor(applicationContext, taskExecutorProvider);
        return new SqlLogInterceptor(
                properties.getSqlLog(),
                null,
                storageProvider.getIfAvailable(),
                executor,
                eventPublisher,
                metricsRecorderProvider.getIfAvailable(() -> MybatisPlusMetricsRecorder.NOOP)
        );
    }

    /**
     * 注册慢 SQL 性能审计与告警拦截器（联动防风暴冷却窗口、超长截断与低基数 Micrometer 指标）
     *
     * @param alertProvidersProvider  可选的慢 SQL 告警通知提供者 SPI 实现集合
     * @param eventPublisher          Spring 事件发布器
     * @param taskExecutorProvider    可选的受管异步任务执行器提供者
     * @param applicationContext      Spring 应用上下文
     * @param metricsRecorderProvider 可选的低基数指标记录器提供者
     * @return 慢 SQL 拦截器实例
     */
    @Bean
    @ConditionalOnMissingBean(SlowSqlInterceptor.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.slow-sql", name = "enabled", havingValue = "true", matchIfMissing = true)
    public SlowSqlInterceptor slowSqlInterceptor(
            ObjectProvider<SlowSqlAlertProvider> alertProvidersProvider,
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<Executor> taskExecutorProvider,
            ApplicationContext applicationContext,
            ObjectProvider<MybatisPlusMetricsRecorder> metricsRecorderProvider) {
        MybatisPlusProperties.SlowSqlProperties slowSql = properties.getSlowSql();
        List<SlowSqlAlertProvider> providers = alertProvidersProvider != null
                ? alertProvidersProvider.orderedStream().filter(Objects::nonNull).toList()
                : List.of();
        Executor taskExecutor = slowSql.isAsyncEnabled()
                ? resolveManagedExecutor(applicationContext, taskExecutorProvider)
                : null;
        return new SlowSqlInterceptor(
                slowSql.getThreshold(),
                slowSql.isFormatSql(),
                slowSql.isMaskSensitive(),
                slowSql.isAsyncEnabled(),
                slowSql.getCooldown(),
                slowSql.getMaxSqlLength(),
                providers,
                eventPublisher,
                taskExecutor,
                metricsRecorderProvider.getIfAvailable(() -> MybatisPlusMetricsRecorder.NOOP)
        );
    }

    /**
     * 注册受管游标流式查询模板与防 OOM 执行门面（联动事务超时与单批最大缓冲上限配置）
     *
     * @param transactionManager 平台事务管理器
     * @return 受管游标流式查询模板实例
     */
    @Bean
    @ConditionalOnMissingBean(StreamingQueryTemplate.class)
    @ConditionalOnBean(PlatformTransactionManager.class)
    public StreamingQueryTemplate streamingQueryTemplate(PlatformTransactionManager transactionManager) {
        return new StreamingQueryTemplate(transactionManager, properties.getStreaming());
    }

    /**
     * 注册多数据源协同诊断探针与上下文守卫组件
     *
     * @param applicationContext Spring 应用上下文
     * @return 多数据源守卫探针实例
     */
    @Bean
    @ConditionalOnMissingBean(DynamicDatasourceGuard.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.guard", name = "dynamic-datasource", havingValue = "true", matchIfMissing = true)
    public DynamicDatasourceGuard dynamicDatasourceGuard(ApplicationContext applicationContext) {
        return new DynamicDatasourceGuard(applicationContext, properties);
    }

    /**
     * 注册数据变更 Diff 审计拦截器（支持多 {@link DataChangeAuditProvider} 有序聚合与低基数指标上报）
     *
     * @param auditProvidersProvider  可选的数据变更审计消费 SPI 提供者集合
     * @param taskExecutorProvider    可选的受管异步任务执行器提供者
     * @param applicationContext      Spring 应用上下文
     * @param eventPublisher          Spring 事件发布器
     * @param currentUserProvider     可选的当前登录用户提供者
     * @param metricsRecorderProvider 可选的低基数指标记录器提供者
     * @return 数据变更审计拦截器实例
     */
    @Bean
    @ConditionalOnMissingBean(DataChangeAuditInterceptor.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.audit-change", name = "enabled", havingValue = "true")
    public DataChangeAuditInterceptor dataChangeAuditInterceptor(
            ObjectProvider<DataChangeAuditProvider> auditProvidersProvider,
            ObjectProvider<Executor> taskExecutorProvider,
            ApplicationContext applicationContext,
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<CurrentUserProvider> currentUserProvider,
            ObjectProvider<MybatisPlusMetricsRecorder> metricsRecorderProvider) {
        List<DataChangeAuditProvider> providers = auditProvidersProvider != null
                ? auditProvidersProvider.orderedStream().filter(Objects::nonNull).toList()
                : List.of();
        Executor executor = resolveManagedExecutor(applicationContext, taskExecutorProvider);
        return new DataChangeAuditInterceptor(
                properties.getAuditChange(),
                providers,
                executor,
                eventPublisher,
                currentUserProvider.getIfAvailable(),
                properties.getAudit().getDefaultOperator(),
                metricsRecorderProvider.getIfAvailable(() -> MybatisPlusMetricsRecorder.NOOP)
        );
    }

    /**
     * 注册外部动态 SQL 资源加载器 SPI 默认实现
     *
     * @param resourceResolver Spring 资源模式解析器
     * @return 基于 Spring Resource 模式的外部 SQL 加载器
     */
    @Bean
    @ConditionalOnMissingBean(ExternalSqlLoader.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.dynamic-sql", name = "enabled", havingValue = "true")
    public ExternalSqlLoader externalSqlLoader(ResourcePatternResolver resourceResolver) {
        return new ResourceExternalSqlLoader(properties.getDynamicSql(), resourceResolver);
    }

    /**
     * 注册外部动态 SQL 注册中心（使用 ObjectProvider 延迟解析 SqlSessionFactory，兼顾向后兼容与 Flyway 初始化屏障契约）
     *
     * @param configurationProvider     可选的 MyBatis Configuration 提供者
     * @param sqlSessionFactoryProvider 可选的 SqlSessionFactory 提供者
     * @param externalSqlLoader         外部 SQL 加载器
     * @return 动态 SQL 注册中心实例
     */
    @Bean
    @ConditionalOnMissingBean(DynamicSqlRegistry.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.dynamic-sql", name = "enabled", havingValue = "true")
    public DynamicSqlRegistry dynamicSqlRegistry(
            ObjectProvider<Configuration> configurationProvider,
            ObjectProvider<SqlSessionFactory> sqlSessionFactoryProvider,
            ExternalSqlLoader externalSqlLoader) {
        Configuration configuration = configurationProvider.getIfAvailable(() -> {
            SqlSessionFactory sqlSessionFactory = sqlSessionFactoryProvider.getIfAvailable();
            if (sqlSessionFactory != null) {
                return sqlSessionFactory.getConfiguration();
            }
            throw new IllegalStateException("未能找到 Configuration 或 SqlSessionFactory 实例，无法初始化 DynamicSqlRegistry");
        });
        return new DynamicSqlRegistry(configuration, externalSqlLoader, properties.getDynamicSql().isAutoScriptWrap());
    }

    /**
     * 注册通用编程式动态 SQL 执行器
     *
     * @param sqlSessionTemplateProvider   可选的 SqlSessionTemplate 提供者
     * @param sqlSessionFactoryProvider    可选的 SqlSessionFactory 提供者
     * @param dynamicSqlRegistry           动态 SQL 注册中心
     * @param dynamicQueryTemplateProvider 可选的动态查询执行模板提供者
     * @return 编程式动态 SQL 执行器实例
     */
    @Bean
    @ConditionalOnMissingBean(DynamicSqlExecutor.class)
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.dynamic-sql", name = "enabled", havingValue = "true")
    public DynamicSqlExecutor dynamicSqlExecutor(
            ObjectProvider<SqlSessionTemplate> sqlSessionTemplateProvider,
            ObjectProvider<SqlSessionFactory> sqlSessionFactoryProvider,
            DynamicSqlRegistry dynamicSqlRegistry,
            ObjectProvider<DynamicQueryTemplate> dynamicQueryTemplateProvider) {
        SqlSessionTemplate sqlSessionTemplate = sqlSessionTemplateProvider.getIfAvailable(() -> {
            SqlSessionFactory sqlSessionFactory = sqlSessionFactoryProvider.getIfAvailable();
            if (sqlSessionFactory != null) {
                return new SqlSessionTemplate(sqlSessionFactory);
            }
            throw new IllegalStateException("未能找到 SqlSessionTemplate 或 SqlSessionFactory 实例，无法初始化 DynamicSqlExecutor");
        });
        return new DynamicSqlExecutor(sqlSessionTemplate, dynamicSqlRegistry, dynamicQueryTemplateProvider.getIfAvailable());
    }

    /**
     * 注册动态 SQL 启动全量预热与数据权限外部规则无循环依赖桥接初始化器
     *
     * @param dynamicSqlRegistry             动态 SQL 注册中心
     * @param mybatisPlusInterceptorProvider 可选的 MyBatis-Plus 组合插件提供者
     * @return 单例初始化完成后的预热与联动回调
     */
    @Bean
    @ConditionalOnMissingBean(name = "dynamicSqlInitializer")
    @ConditionalOnProperty(prefix = "ateng.boot.mybatis-plus.dynamic-sql", name = "enabled", havingValue = "true")
    public SmartInitializingSingleton dynamicSqlInitializer(
            DynamicSqlRegistry dynamicSqlRegistry,
            ObjectProvider<MybatisPlusInterceptor> mybatisPlusInterceptorProvider) {
        return () -> {
            MybatisPlusInterceptor interceptor = mybatisPlusInterceptorProvider.getIfAvailable();
            if (interceptor != null) {
                List<InnerInterceptor> innerInterceptors = interceptor.getInterceptors();
                if (innerInterceptors != null) {
                    for (InnerInterceptor inner : innerInterceptors) {
                        if (inner instanceof AtengDataPermissionInnerInterceptor dpInterceptor) {
                            dpInterceptor.setExternalScopeResolver(dynamicSqlRegistry::resolveDataScopes);
                            dynamicSqlRegistry.addStatementChangeListener(dpInterceptor::invalidateScopeCache);
                        }
                    }
                }
            }
            dynamicSqlRegistry.loadAndRegisterAll();
        };
    }

    /**
     * 安全解析受管异步线程池（防容器内同时存在多个 Executor Bean 且无 {@code @Primary} 时触发 {@code NoUniqueBeanDefinitionException}）：
     * 优先取唯一 Bean -> 优先匹配 {@code taskExecutor} / {@code applicationTaskExecutor} -> 降级取首个有序 Executor
     */
    private static Executor resolveManagedExecutor(ApplicationContext applicationContext, ObjectProvider<Executor> executorProvider) {
        if (executorProvider == null) {
            return null;
        }
        Executor unique = executorProvider.getIfUnique();
        if (unique != null) {
            return unique;
        }
        if (applicationContext != null) {
            if (applicationContext.containsBean("taskExecutor")) {
                Object bean = applicationContext.getBean("taskExecutor");
                if (bean instanceof Executor exec) {
                    return exec;
                }
            }
            if (applicationContext.containsBean("applicationTaskExecutor")) {
                Object bean = applicationContext.getBean("applicationTaskExecutor");
                if (bean instanceof Executor exec) {
                    return exec;
                }
            }
        }
        return executorProvider.orderedStream().filter(Objects::nonNull).findFirst().orElse(null);
    }
}
