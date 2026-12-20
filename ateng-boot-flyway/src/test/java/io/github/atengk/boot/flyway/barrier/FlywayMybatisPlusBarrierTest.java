package io.github.atengk.boot.flyway.barrier;

import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.autoconfigure.DdlApplicationRunner;
import com.baomidou.mybatisplus.autoconfigure.DdlAutoConfiguration;
import com.baomidou.mybatisplus.autoconfigure.MybatisPlusAutoConfiguration;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.ddl.IDdl;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.spi.TenantIgnoreTableProvider;
import io.github.atengk.boot.core.util.CryptoUtil;
import io.github.atengk.boot.flyway.autoconfigure.AtengFlywayAutoConfiguration;
import io.github.atengk.boot.flyway.autoconfigure.AtengFlywayIsolatedInitializer;
import io.github.atengk.boot.flyway.autoconfigure.AtengFlywayMigrationInitializer;
import io.github.atengk.boot.flyway.spi.FlywayModuleRegistration;
import io.github.atengk.boot.flyway.template.FlywayTemplate;
import io.github.atengk.boot.mybatisplus.autoconfigure.AtengMybatisPlusAutoConfiguration;
import io.github.atengk.boot.mybatisplus.dynamicsql.DynamicSqlRegistry;
import io.github.atengk.boot.mybatisplus.tenant.DefaultTenantLineHandler;
import io.github.atengk.boot.mybatisplus.util.BatchUtil;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Flyway 与 MyBatis-Plus 持久层初始化顺序屏障集成测试
 *
 * @author Ateng
 * @since 2026-11-17
 */
class FlywayMybatisPlusBarrierTest {

    @AfterEach
    void cleanupMybatisStaticState() {
        TenantContextHolder.clear();
        BatchUtil.setCurrentUserProvider(null);
        BatchUtil.setAuditEnabled(true);
        BatchUtil.setDefaultOperator(null);
        BatchUtil.setDefaultBatchSize(0);
        PageUtil.setDefaultMaxLimit(500L);
    }

    private ApplicationContextRunner newMybatisRunner(String dbName, List<String> initOrder) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class,
                        DataSourceTransactionManagerAutoConfiguration.class,
                        AtengFlywayAutoConfiguration.class,
                        FlywayAutoConfiguration.class,
                        MybatisPlusAutoConfiguration.class,
                        DdlAutoConfiguration.class,
                        AtengMybatisPlusAutoConfiguration.class
                ))
                .withUserConfiguration(MapperTestConfiguration.class)
                .withBean("orderTracker", BeanPostProcessor.class, () -> new InitOrderRecorder(initOrder))
                .withBean("noopDdl", IDdl.class, () -> new IDdl() {
                    @Override
                    public void runScript(Consumer<DataSource> consumer) {
                    }

                    @Override
                    public List<String> getSqlFiles() {
                        return List.of();
                    }
                })
                .withPropertyValues(
                        "spring.datasource.url=jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1;MODE=MySQL",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=",
                        "spring.datasource.driver-class-name=org.h2.Driver",
                        "spring.flyway.locations=classpath:db/slice1",
                        "ateng.boot.mybatis-plus.dynamic-sql.enabled=true",
                        "ateng.boot.mybatis-plus.tenant.enabled=false"
                );
    }

    @Test
    @DisplayName("普通模式下 Flyway 迁移应严格早于 SqlSessionFactory、SqlSessionTemplate、DynamicSqlRegistry 与 DdlApplicationRunner 且 Mapper 可直接读写")
    void shouldMigrateStrictlyBeforeMybatisPlusInfrastructureInNormalMode() {
        String dbName = "flyway_mp_norm_" + UUID.randomUUID().toString().replace("-", "");
        List<String> initOrder = new CopyOnWriteArrayList<>();

        newMybatisRunner(dbName, initOrder).run(context -> {
            assertThat(context).hasNotFailed();

            // 1. 验证 BeanDefinition 显式注入了前置依赖关系
            BeanDefinition factoryBd = context.getBeanFactory().getBeanDefinition("sqlSessionFactory");
            BeanDefinition templateBd = context.getBeanFactory().getBeanDefinition("sqlSessionTemplate");
            BeanDefinition registryBd = context.getBeanFactory().getBeanDefinition("dynamicSqlRegistry");
            BeanDefinition ddlRunnerBd = context.getBeanFactory().getBeanDefinition("ddlApplicationRunner");
            assertThat(factoryBd.getDependsOn()).contains("atengFlywayMigrationInitializer");
            assertThat(templateBd.getDependsOn()).contains("atengFlywayMigrationInitializer");
            assertThat(registryBd.getDependsOn()).contains("atengFlywayMigrationInitializer");
            assertThat(ddlRunnerBd.getDependsOn()).contains("atengFlywayMigrationInitializer");

            // 2. 验证真实初始化时间戳顺序
            int flywayIdx = initOrder.indexOf("flyway-initializer");
            assertThat(flywayIdx).isNotNegative();
            assertThat(initOrder.indexOf("sqlSessionFactory")).isGreaterThan(flywayIdx);
            assertThat(initOrder.indexOf("sqlSessionTemplate")).isGreaterThan(flywayIdx);
            assertThat(initOrder.indexOf("dynamicSqlRegistry")).isGreaterThan(flywayIdx);
            assertThat(initOrder.indexOf("ddlApplicationRunner")).isGreaterThan(flywayIdx);

            // 3. 验证就绪后 Mapper 可直接读写 Flyway 新建表
            SampleUserMapper mapper = context.getBean(SampleUserMapper.class);
            List<SampleUserEntity> rows = mapper.selectList(null);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).getUsername()).isEqualTo("ateng");

            SampleUserEntity added = new SampleUserEntity();
            added.setId(2L);
            added.setUsername("mp-barrier-user");
            assertThat(mapper.insert(added)).isEqualTo(1);
            assertThat(mapper.selectCount(null)).isEqualTo(2L);
        });
    }

    @Test
    @DisplayName("隔离 DDL 凭据模式下 AtengFlywayIsolatedInitializer 同样应严格阻塞至持久层基础设施之前")
    void shouldEnforceInitializationBarrierInIsolatedCredentialMode() {
        byte[] aesKey = CryptoUtil.generateKey(128);
        byte[] aesIv = CryptoUtil.generateIv();
        String encPwd = "enc:aes:" + CryptoUtil.encodeBase64(aesKey) + ":" + CryptoUtil.encodeBase64(aesIv)
                + ":" + CryptoUtil.encryptCbc("", aesKey, aesIv);

        String dbName = "flyway_mp_iso_" + UUID.randomUUID().toString().replace("-", "");
        List<String> initOrder = new CopyOnWriteArrayList<>();

        newMybatisRunner(dbName, initOrder)
                .withPropertyValues(
                        "ateng.boot.flyway.credential.username=sa",
                        "ateng.boot.flyway.credential.password=" + encPwd
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(AtengFlywayIsolatedInitializer.class);

                    assertThat(context.getBeanFactory().getBeanDefinition("sqlSessionFactory").getDependsOn())
                            .contains("atengFlywayIsolatedInitializer");
                    assertThat(context.getBeanFactory().getBeanDefinition("sqlSessionTemplate").getDependsOn())
                            .contains("atengFlywayIsolatedInitializer");
                    assertThat(context.getBeanFactory().getBeanDefinition("dynamicSqlRegistry").getDependsOn())
                            .contains("atengFlywayIsolatedInitializer");
                    assertThat(context.getBeanFactory().getBeanDefinition("ddlApplicationRunner").getDependsOn())
                            .contains("atengFlywayIsolatedInitializer");

                    int flywayIdx = -1;
                    for (int i = 0; i < initOrder.size(); i++) {
                        if (initOrder.get(i).toLowerCase(java.util.Locale.ROOT).contains("flyway")) {
                            flywayIdx = i;
                            break;
                        }
                    }
                    assertThat(flywayIdx).isNotNegative();
                    assertThat(initOrder.indexOf("sqlSessionFactory")).isGreaterThan(flywayIdx);
                    assertThat(initOrder.indexOf("sqlSessionTemplate")).isGreaterThan(flywayIdx);
                    assertThat(initOrder.indexOf("dynamicSqlRegistry")).isGreaterThan(flywayIdx);
                    assertThat(initOrder.indexOf("ddlApplicationRunner")).isGreaterThan(flywayIdx);

                    SampleUserMapper mapper = context.getBean(SampleUserMapper.class);
                    assertThat(mapper.selectCount(null)).isEqualTo(1L);
                });
    }

    @Test
    @DisplayName("启用多租户时自动忽略受管 Flyway 主库与全量模块历史表且零循环依赖")
    void shouldAutoIgnoreFlywayHistoryTablesWhenTenantEnabled(@TempDir Path tempDir) throws Exception {
        Path mainSql = tempDir.resolve("main");
        Path wfSql = tempDir.resolve("workflow");
        Path legacySql = tempDir.resolve("legacy");
        Files.createDirectories(mainSql);
        Files.createDirectories(wfSql);
        Files.createDirectories(legacySql);
        Files.writeString(mainSql.resolve("V1__init_tenant_users.sql"),
                "CREATE TABLE tenant_sample_user (id BIGINT PRIMARY KEY, tenant_id VARCHAR(64) NOT NULL, username VARCHAR(64) NOT NULL);"
                        + "INSERT INTO tenant_sample_user (id, tenant_id, username) VALUES (1, '1001', 'alice'), (2, '1002', 'bob');",
                StandardCharsets.UTF_8);
        Files.writeString(wfSql.resolve("V1__init_wf.sql"),
                "CREATE TABLE wf_barrier_task (id BIGINT PRIMARY KEY);",
                StandardCharsets.UTF_8);
        Files.writeString(legacySql.resolve("V1__init_legacy.sql"),
                "CREATE TABLE legacy_barrier_task (id BIGINT PRIMARY KEY);",
                StandardCharsets.UTF_8);

        List<String> initOrder = new ArrayList<>();
        newMybatisRunner("flyway_mp_tenant_ignore_" + System.nanoTime(), initOrder)
                .withPropertyValues(
                        "spring.flyway.locations=filesystem:" + mainSql.toAbsolutePath(),
                        "ateng.boot.mybatis-plus.tenant.enabled=true"
                )
                .withBean("workflowModule", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("workflow")
                                .locations("filesystem:" + wfSql.toAbsolutePath())
                                .order(100)
                                .build())
                .withBean("legacyModule", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("legacy")
                                .locations("filesystem:" + legacySql.toAbsolutePath())
                                .enabled(false)
                                .order(200)
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();

                    int flywayIdx = -1;
                    for (int i = 0; i < initOrder.size(); i++) {
                        if (initOrder.get(i).toLowerCase(Locale.ROOT).contains("flyway")) {
                            flywayIdx = i;
                            break;
                        }
                    }
                    assertThat(flywayIdx).isNotNegative();
                    assertThat(initOrder.indexOf("sqlSessionFactory")).isGreaterThan(flywayIdx);
                    assertThat(initOrder.indexOf("sqlSessionTemplate")).isGreaterThan(flywayIdx);
                    assertThat(initOrder.indexOf("dynamicSqlRegistry")).isGreaterThan(flywayIdx);
                    assertThat(initOrder.indexOf("ddlApplicationRunner")).isGreaterThan(flywayIdx);

                    DefaultTenantLineHandler handler = context.getBean(DefaultTenantLineHandler.class);
                    assertThat(handler.ignoreTable("flyway_schema_history")).isTrue();
                    assertThat(handler.ignoreTable("flyway_schema_history_workflow")).isTrue();
                    assertThat(handler.ignoreTable("flyway_schema_history_legacy")).isTrue();
                    assertThat(handler.ignoreTable("FLYWAY_SCHEMA_HISTORY_WORKFLOW")).isTrue();
                    assertThat(handler.ignoreTable("tenant_sample_user")).isFalse();

                    TenantUserMapper tenantUserMapper = context.getBean(TenantUserMapper.class);
                    TenantContextHolder.runWithTenant("1001", () ->
                            assertThat(tenantUserMapper.selectCount(null)).isEqualTo(1L));

                    FlywayTemplate template = context.getBean(FlywayTemplate.class);
                    assertThat(template.infoModule("workflow").getCurrentVersion()).isEqualTo("1");
                });
    }

    @Test
    @DisplayName("关闭 auto-ignore-tenant-history-tables 时不向 MyBatis-Plus 注册历史表忽略 SPI")
    void shouldRespectAutoIgnoreTenantHistoryTablesDisabledSwitch(@TempDir Path tempDir) throws Exception {
        Path wfSql = tempDir.resolve("workflow");
        Files.createDirectories(wfSql);
        Files.writeString(wfSql.resolve("V1__init_wf.sql"),
                "CREATE TABLE wf_barrier_off (id BIGINT PRIMARY KEY);",
                StandardCharsets.UTF_8);

        List<String> initOrder = new ArrayList<>();
        newMybatisRunner("flyway_mp_tenant_noignore_" + System.nanoTime(), initOrder)
                .withPropertyValues(
                        "ateng.boot.mybatis-plus.tenant.enabled=true",
                        "ateng.boot.flyway.auto-ignore-tenant-history-tables=false"
                )
                .withBean("workflowModule", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("workflow")
                                .locations("filesystem:" + wfSql.toAbsolutePath())
                                .order(100)
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.containsBean("flywayHistoryTenantIgnoreTableProvider")).isFalse();
                    assertThat(context).doesNotHaveBean(TenantIgnoreTableProvider.class);

                    DefaultTenantLineHandler handler = context.getBean(DefaultTenantLineHandler.class);
                    assertThat(handler.ignoreTable("flyway_schema_history_workflow")).isFalse();
                });
    }

    @TableName("tenant_sample_user")
    static class TenantUserEntity {
        private Long id;
        private String tenantId;
        private String username;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public String getTenantId() {
            return tenantId;
        }

        public void setTenantId(String tenantId) {
            this.tenantId = tenantId;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }
    }

    interface TenantUserMapper extends BaseMapper<TenantUserEntity> {
    }

    @Configuration(proxyBeanMethods = false)
    @MapperScan(basePackageClasses = SampleUserMapper.class)
    static class MapperTestConfiguration {
    }

    @TableName("sample_user")
    static class SampleUserEntity {

        @TableId
        private Long id;
        private String username;

        public Long getId() {
            return id;
        }

        public void setId(Long id) {
            this.id = id;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }
    }

    interface SampleUserMapper extends BaseMapper<SampleUserEntity> {
    }

    private static final class InitOrderRecorder implements BeanPostProcessor {

        private final List<String> initOrder;

        private InitOrderRecorder(List<String> initOrder) {
            this.initOrder = initOrder;
        }

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
            if (bean instanceof AtengFlywayMigrationInitializer) {
                initOrder.add("flyway-initializer");
            } else if (bean instanceof AtengFlywayIsolatedInitializer) {
                initOrder.add("flyway-isolated-initializer");
            } else if (bean instanceof SqlSessionFactory) {
                initOrder.add("sqlSessionFactory");
            } else if (bean instanceof SqlSessionTemplate) {
                initOrder.add("sqlSessionTemplate");
            } else if (bean instanceof DynamicSqlRegistry) {
                initOrder.add("dynamicSqlRegistry");
            } else if (bean instanceof DdlApplicationRunner) {
                initOrder.add("ddlApplicationRunner");
            }
            return bean;
        }
    }
}
