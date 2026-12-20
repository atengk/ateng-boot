package io.github.atengk.boot.flyway.module;

import com.baomidou.dynamic.datasource.provider.DynamicDataSourceProvider;
import com.baomidou.dynamic.datasource.toolkit.DynamicDataSourceContextHolder;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.spi.TenantIgnoreTableProvider;
import io.github.atengk.boot.datasource.properties.DatasourceProperties;
import io.github.atengk.boot.datasource.routing.AtengDynamicRoutingDataSource;
import io.github.atengk.boot.flyway.autoconfigure.AtengFlywayAutoConfiguration;
import io.github.atengk.boot.flyway.enums.BatchExecutionPolicy;
import io.github.atengk.boot.flyway.enums.FlywayResultCode;
import io.github.atengk.boot.flyway.enums.MigrationTargetKind;
import io.github.atengk.boot.flyway.enums.ObservabilityTargetScope;
import io.github.atengk.boot.flyway.exception.FlywayException;
import io.github.atengk.boot.flyway.model.BatchMigrationResult;
import io.github.atengk.boot.flyway.model.BatchOperationResult;
import io.github.atengk.boot.flyway.model.MigrationBaselineResult;
import io.github.atengk.boot.flyway.model.MigrationOutcome;
import io.github.atengk.boot.flyway.model.MigrationRepairResult;
import io.github.atengk.boot.flyway.model.MigrationScriptInfo;
import io.github.atengk.boot.flyway.model.MigrationSummary;
import io.github.atengk.boot.flyway.model.MigrationTarget;
import io.github.atengk.boot.flyway.model.MigrationTargetInfo;
import io.github.atengk.boot.flyway.observability.FlywayHealthIndicator;
import io.github.atengk.boot.flyway.observability.FlywayMetricsBinder;
import io.github.atengk.boot.flyway.properties.AtengFlywayProperties;
import io.github.atengk.boot.flyway.routing.FlywayHistoryTableRegistry;
import io.github.atengk.boot.flyway.security.TransientFlywayExecutor;
import io.github.atengk.boot.flyway.spi.FlywayModuleRegistration;
import io.github.atengk.boot.flyway.template.FlywayTemplate;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.JavaMigration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.Status;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.flyway.FlywayConfigurationCustomizer;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 同库多可插拔模块独立迁移注册（FlywayModuleRegistration SPI）对抗性单元测试
 *
 * @author Ateng
 * @since 2026-12-02
 */
@DisplayName("FlywayModuleRegistration 同库多模块独立迁移测试")
class FlywayModuleRegistrationTest {

    private final List<HikariDataSource> openedPools = new ArrayList<>();

    @AfterEach
    void cleanup() {
        TenantContextHolder.clear();
        DynamicDataSourceContextHolder.clear();
        for (HikariDataSource pool : openedPools) {
            if (pool != null && !pool.isClosed()) {
                pool.close();
            }
        }
        openedPools.clear();
    }

    private HikariDataSource newH2Pool(String dbName) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        config.setUsername("sa");
        config.setPassword("");
        config.setDriverClassName("org.h2.Driver");
        config.setMaximumPoolSize(4);
        HikariDataSource pool = new HikariDataSource(config);
        openedPools.add(pool);
        return pool;
    }

    private AtengDynamicRoutingDataSource buildRoutingDataSource(Map<String, DataSource> dsMap) {
        DynamicDataSourceProvider provider = () -> dsMap;
        AtengDynamicRoutingDataSource routingDataSource =
                new AtengDynamicRoutingDataSource(List.of(provider), new DatasourceProperties(), null);
        routingDataSource.setPrimary("master");
        return routingDataSource;
    }

    private void assertStartupFailureCode(AssertableApplicationContext context, FlywayResultCode expectedCode) {
        assertThat(context).hasFailed();
        Throwable failure = context.getStartupFailure();
        FlywayException matched = null;
        while (failure != null) {
            if (failure instanceof FlywayException flywayEx) {
                matched = flywayEx;
                break;
            }
            failure = failure.getCause();
        }
        assertThat(matched)
                .as("预期启动异常链中存在 FlywayException(%s)", expectedCode.getCode())
                .isNotNull();
        assertThat(matched.getCode()).isEqualTo(expectedCode.getCode());
    }

    private ApplicationContextRunner newSingleDsRunner(String dbName) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class,
                        AtengFlywayAutoConfiguration.class,
                        FlywayAutoConfiguration.class
                ))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1;MODE=MySQL",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=",
                        "spring.datasource.driver-class-name=org.h2.Driver"
                );
    }

    private void writeSql(Path dir, String fileName, String sql) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(fileName), sql, StandardCharsets.UTF_8);
    }

    private boolean tableExists(DataSource ds, String tableName) throws Exception {
        try (Connection conn = ds.getConnection();
             var rs = conn.getMetaData().getTables(null, null, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                if (tableName.equalsIgnoreCase(rs.getString("TABLE_NAME"))) {
                    return true;
                }
            }
            return false;
        }
    }

    @Test
    @DisplayName("1. 多个同库 SPI 模块共享主库并携带相同 V1 版本号：按 order+name 顺序独立建表且非空 Schema 下 V1 正常执行，容器仅暴露唯一 Flyway Bean")
    void shouldMigrateMultipleModulesSharingPrimaryDatabaseWithIndependentHistoryTables(@TempDir Path tempDir) throws Exception {
        Path coreSql = tempDir.resolve("core");
        Path workflowSql = tempDir.resolve("workflow");
        Path billingSql = tempDir.resolve("billing");
        Path auditSql = tempDir.resolve("audit");

        writeSql(coreSql, "V1__init_core.sql",
                "CREATE TABLE core_user (id BIGINT PRIMARY KEY, username VARCHAR(64) NOT NULL);"
                        + "INSERT INTO core_user (id, username) VALUES (1, 'admin');");
        writeSql(workflowSql, "V1__init_workflow.sql",
                "CREATE TABLE plugin_workflow_def (id BIGINT PRIMARY KEY, code VARCHAR(64) NOT NULL);"
                        + "INSERT INTO plugin_workflow_def (id, code) VALUES (10, 'leave-approval');");
        writeSql(billingSql, "V1__init_billing.sql",
                "CREATE TABLE plugin_billing_plan (id BIGINT PRIMARY KEY, plan_code VARCHAR(64) NOT NULL);"
                        + "INSERT INTO plugin_billing_plan (id, plan_code) VALUES (20, 'pro-monthly');");
        writeSql(auditSql, "V1__init_audit.sql",
                "CREATE TABLE plugin_audit_rule (id BIGINT PRIMARY KEY, rule_name VARCHAR(64) NOT NULL);"
                        + "INSERT INTO plugin_audit_rule (id, rule_name) VALUES (30, 'login-check');");

        String dbName = "flyway_mod_multi_" + UUID.randomUUID().toString().replace("-", "");
        newSingleDsRunner(dbName)
                .withPropertyValues("spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath())
                .withBean("workflowModule", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("workflow")
                                .locations("filesystem:" + workflowSql.toAbsolutePath())
                                .order(200)
                                .build())
                .withBean("billingModule", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("billing")
                                .locations("filesystem:" + billingSql.toAbsolutePath())
                                .order(100)
                                .build())
                .withBean("auditModule", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("audit")
                                .locations("filesystem:" + auditSql.toAbsolutePath())
                                .table("custom_audit_history")
                                .order(100)
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(Flyway.class);

                    DataSource ds = context.getBean(DataSource.class);
                    assertThat(tableExists(ds, "flyway_schema_history")).isTrue();
                    assertThat(tableExists(ds, "flyway_schema_history_workflow")).isTrue();
                    assertThat(tableExists(ds, "flyway_schema_history_billing")).isTrue();
                    assertThat(tableExists(ds, "custom_audit_history")).isTrue();

                    JdbcTemplate jdbc = new JdbcTemplate(ds);
                    assertThat(jdbc.queryForObject("SELECT username FROM core_user WHERE id = 1", String.class))
                            .isEqualTo("admin");
                    assertThat(jdbc.queryForObject("SELECT code FROM plugin_workflow_def WHERE id = 10", String.class))
                            .isEqualTo("leave-approval");
                    assertThat(jdbc.queryForObject("SELECT plan_code FROM plugin_billing_plan WHERE id = 20", String.class))
                            .isEqualTo("pro-monthly");
                    assertThat(jdbc.queryForObject("SELECT rule_name FROM plugin_audit_rule WHERE id = 30", String.class))
                            .isEqualTo("login-check");

                    FlywayTemplate template = context.getBean(FlywayTemplate.class);
                    MigrationSummary summary = template.getLastMigrationSummary();
                    assertThat(summary).isNotNull();
                    assertThat(summary.getTotalTargets()).isEqualTo(4);
                    assertThat(summary.getSuccessCount()).isEqualTo(4);
                    assertThat(summary.getOutcomes())
                            .extracting(MigrationOutcome::getTargetKey)
                            .containsExactly(
                                    "default",
                                    MigrationTarget.moduleTargetKey("audit"),
                                    MigrationTarget.moduleTargetKey("billing"),
                                    MigrationTarget.moduleTargetKey("workflow")
                            );

                    assertThat(template.resolveTargetKind("module:workflow")).isEqualTo(MigrationTargetKind.MODULE);

                    BatchOperationResult<MigrationTargetInfo> moduleInfos = template.infoAllModules(BatchExecutionPolicy.FAIL_FAST);
                    assertThat(moduleInfos.isAllSuccess()).isTrue();
                    assertThat(moduleInfos.getResults().keySet()).containsExactly(
                            "module:audit", "module:billing", "module:workflow");
                    assertThat(moduleInfos.getResults().get("module:workflow").getCurrentVersion()).isEqualTo("1");

                    BatchMigrationResult valModules = template.validateAllModules();
                    assertThat(valModules.isAllSuccess()).isTrue();
                    assertThat(template.validateModule("workflow").isValid()).isTrue();

                    Set<String> historyTables = template.getManagedHistoryTables();
                    assertThat(historyTables).containsExactlyInAnyOrder(
                            "flyway_schema_history",
                            "custom_audit_history",
                            "flyway_schema_history_billing",
                            "flyway_schema_history_workflow"
                    );

                    FlywayHistoryTableRegistry registry = context.getBean(FlywayHistoryTableRegistry.class);
                    assertThat(registry.getAllHistoryTables()).containsExactlyInAnyOrderElementsOf(historyTables);

                    TenantIgnoreTableProvider ignoreProvider =
                            context.getBean("flywayHistoryTenantIgnoreTableProvider", TenantIgnoreTableProvider.class);
                    assertThat(ignoreProvider.getIgnoreTables()).containsExactlyInAnyOrderElementsOf(historyTables);
                });
    }

    @Test
    @DisplayName("2. 插件裁剪后孤儿 YAML 覆写安全跳过（不触发 validate-on-migrate 失败），且显式历史表名仍保留在全量受管历史表中")
    void shouldSkipOrphanYamlModulesDuringPluginPruningWithValidateOnMigrateTrue(@TempDir Path tempDir) throws Exception {
        Path coreSql = tempDir.resolve("core");
        Path workflowSql = tempDir.resolve("workflow");
        writeSql(coreSql, "V1__init_core.sql", "CREATE TABLE core_cfg (id BIGINT PRIMARY KEY);");
        writeSql(workflowSql, "V1__init_wf.sql", "CREATE TABLE plugin_wf (id BIGINT PRIMARY KEY);");

        String dbName = "flyway_mod_orphan_" + UUID.randomUUID().toString().replace("-", "");

        // 阶段一：模块 SPI 正常在位时完成建表与迁移
        newSingleDsRunner(dbName)
                .withPropertyValues(
                        "spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath(),
                        "ateng.boot.flyway.modules.legacy.order=400",
                        "ateng.boot.flyway.modules.legacy.table=flyway_schema_history_legacy"
                )
                .withBean("workflowModule", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("workflow")
                                .locations("filesystem:" + workflowSql.toAbsolutePath())
                                .order(100)
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(tableExists(context.getBean(DataSource.class), "plugin_wf")).isTrue();
                    assertThat(tableExists(context.getBean(DataSource.class), "flyway_schema_history_workflow")).isTrue();
                });

        // 阶段二：裁剪移除 workflow SPI Bean，仅保留 YAML 中的 order/table 局部覆写，并强制 validate-on-migrate=true
        newSingleDsRunner(dbName)
                .withPropertyValues(
                        "spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath(),
                        "spring.flyway.validate-on-migrate=true",
                        "ateng.boot.flyway.modules.workflow.order=300",
                        "ateng.boot.flyway.modules.legacy.order=400",
                        "ateng.boot.flyway.modules.legacy.table=flyway_schema_history_legacy"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    FlywayTemplate template = context.getBean(FlywayTemplate.class);
                    MigrationSummary summary = template.getLastMigrationSummary();
                    assertThat(summary).isNotNull();
                    assertThat(summary.getTotalTargets()).isEqualTo(1);
                    assertThat(summary.getOutcomes()).extracting(MigrationOutcome::getTargetKey)
                            .containsExactly("default");
                    assertThat(template.getManagedHistoryTables())
                            .contains("flyway_schema_history", "flyway_schema_history_legacy")
                            .doesNotContain("flyway_schema_history_workflow");
                    assertThat(template.getEnabledHistoryTables())
                            .containsExactly("flyway_schema_history");
                });
    }

    @Test
    @DisplayName("3. SPI 与 YAML 合并覆写优先级：YAML 局部配置不误激活 disabled SPI、支持 pure YAML 目录注册、baseline 参数显式覆写生效")
    void shouldMergeSpiAndYamlOverridesWithoutClobberingDisabledDefault(@TempDir Path tempDir) throws Exception {
        Path coreSql = tempDir.resolve("core");
        Path disabledModSql = tempDir.resolve("disabled_mod");
        Path spiEnabledModSql = tempDir.resolve("spi_enabled_mod");
        Path pureYamlSql = tempDir.resolve("pure_yaml");

        writeSql(coreSql, "V1__init_core.sql", "CREATE TABLE core_base (id BIGINT PRIMARY KEY);");
        writeSql(disabledModSql, "V1__init_disabled.sql", "CREATE TABLE plugin_should_not_exist (id BIGINT PRIMARY KEY);");
        writeSql(spiEnabledModSql, "V1__init_spi_enabled.sql", "CREATE TABLE plugin_spi_disabled_by_yaml (id BIGINT PRIMARY KEY);");
        writeSql(pureYamlSql, "V1__init_yaml_v1.sql", "CREATE TABLE plugin_yaml_only (id BIGINT PRIMARY KEY, tag VARCHAR(32));");
        writeSql(pureYamlSql, "V2__seed_yaml_v2.sql", "CREATE TABLE plugin_yaml_v2 (id BIGINT PRIMARY KEY);");

        String dbName = "flyway_mod_merge_" + UUID.randomUUID().toString().replace("-", "");
        newSingleDsRunner(dbName)
                .withPropertyValues(
                        "spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath(),
                        // (a) 仅覆写 order，不得误激活 enabled=false 的 SPI 模块
                        "ateng.boot.flyway.modules.disabledMod.order=50",
                        // (b) YAML 显式禁用原本 enabled=true 的 SPI 模块
                        "ateng.boot.flyway.modules.spiEnabledMod.enabled=false",
                        // (c) 纯 YAML 声明显式 locations + 自定义 baselineVersion="1"，应跳过 V1 而仅执行 V2
                        "ateng.boot.flyway.modules.pure_yaml.locations=filesystem:" + pureYamlSql.toAbsolutePath(),
                        "ateng.boot.flyway.modules.pure_yaml.baseline-on-migrate=true",
                        "ateng.boot.flyway.modules.pure_yaml.baseline-version=1",
                        "ateng.boot.flyway.modules.pure_yaml.order=20"
                )
                .withBean("disabledMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("disabledMod")
                                .locations("filesystem:" + disabledModSql.toAbsolutePath())
                                .enabled(false)
                                .order(10)
                                .build())
                .withBean("spiEnabledMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("spiEnabledMod")
                                .locations("filesystem:" + spiEnabledModSql.toAbsolutePath())
                                .enabled(true)
                                .order(30)
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    DataSource ds = context.getBean(DataSource.class);
                    assertThat(tableExists(ds, "plugin_should_not_exist")).isFalse();
                    assertThat(tableExists(ds, "flyway_schema_history_disabledMod")).isFalse();
                    assertThat(tableExists(ds, "plugin_spi_disabled_by_yaml")).isFalse();
                    assertThat(tableExists(ds, "flyway_schema_history_spiEnabledMod")).isFalse();
                    assertThat(tableExists(ds, "plugin_yaml_v2")).isTrue();
                    assertThat(tableExists(ds, "plugin_yaml_only")).isFalse();

                    FlywayTemplate template = context.getBean(FlywayTemplate.class);
                    assertThat(template.getEnabledHistoryTables())
                            .containsExactlyInAnyOrder("flyway_schema_history", "flyway_schema_history_pure_yaml");
                });

        // (d) 显式覆写 baselineOnMigrate=false 时在非空主库下预期触发 MIGRATION_FAILED
        Path nonEmptyFailSql = tempDir.resolve("no_baseline_mod");
        writeSql(nonEmptyFailSql, "V1__init_fail.sql", "CREATE TABLE plugin_fail_tbl (id BIGINT PRIMARY KEY);");
        newSingleDsRunner(dbName)
                .withPropertyValues("spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath())
                .withBean("noBaselineMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("noBaselineMod")
                                .locations("filesystem:" + nonEmptyFailSql.toAbsolutePath())
                                .baselineOnMigrate(false)
                                .build())
                .run(context -> assertStartupFailureCode(context, FlywayResultCode.MIGRATION_FAILED));
    }

    @Test
    @DisplayName("4. 支持 {vendor} 与 H2 MODE=PostgreSQL 方言推导、prod 高危 DDL 扫描阻断与自定义器 cleanOnValidationError 事后硬熔断")
    void shouldResolveVendorAndEnforceProductionSafetyGuardsForModules(@TempDir Path tempDir) throws Exception {
        Path corePgSql = tempDir.resolve("core_pg");
        Path pgSql = tempDir.resolve("mod_vendor/postgresql");
        Path h2Sql = tempDir.resolve("mod_vendor/h2");
        writeSql(corePgSql, "V1__init_core.sql", "CREATE TABLE core_pg_base (id BIGINT PRIMARY KEY);");
        writeSql(pgSql, "V1__init_pg.sql", "CREATE TABLE vendor_marker (dialect VARCHAR(32));"
                + "INSERT INTO vendor_marker (dialect) VALUES ('postgresql');");
        writeSql(h2Sql, "V1__init_h2.sql", "CREATE TABLE vendor_marker (dialect VARCHAR(32));"
                + "INSERT INTO vendor_marker (dialect) VALUES ('h2');");

        String dbName = "flyway_mod_pg_" + UUID.randomUUID().toString().replace("-", "");
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class,
                        AtengFlywayAutoConfiguration.class,
                        FlywayAutoConfiguration.class
                ))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=",
                        "spring.datasource.driver-class-name=org.h2.Driver",
                        "spring.flyway.locations=filesystem:" + corePgSql.toAbsolutePath(),
                        "ateng.boot.flyway.vendor.resolve-h2-compatibility-mode=true"
                )
                .withBean("vendorMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("vendorMod")
                                .locations("filesystem:" + tempDir.resolve("mod_vendor").toAbsolutePath() + "/{vendor}")
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    String dialect = new JdbcTemplate(context.getBean(DataSource.class))
                            .queryForObject("SELECT dialect FROM vendor_marker", String.class);
                    assertThat(dialect).isEqualTo("postgresql");
                });

        // prod 环境下模块待执行脚本包含未豁免 DROP TABLE -> DESTRUCTIVE_DDL_FORBIDDEN (62010)
        Path dangerousSql = tempDir.resolve("mod_danger");
        writeSql(dangerousSql, "V1__drop_stmt.sql", "DROP TABLE IF EXISTS core_pg_base;");
        newSingleDsRunner("flyway_mod_danger_" + UUID.randomUUID().toString().replace("-", ""))
                .withPropertyValues(
                        "spring.profiles.active=prod",
                        "spring.flyway.locations=filesystem:" + corePgSql.toAbsolutePath()
                )
                .withBean("dangerMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("dangerMod")
                                .locations("filesystem:" + dangerousSql.toAbsolutePath())
                                .build())
                .run(context -> assertStartupFailureCode(context, FlywayResultCode.DESTRUCTIVE_DDL_FORBIDDEN));

        // prod 环境下模块局部 FlywayConfigurationCustomizer 偷偷开启 cleanOnValidationError(true) -> CLEAN_FORBIDDEN (62003)
        Path cleanErrModSql = tempDir.resolve("mod_clean_err");
        writeSql(cleanErrModSql, "V1__ok.sql", "CREATE TABLE plugin_safe_tbl (id BIGINT PRIMARY KEY);");
        newSingleDsRunner("flyway_mod_clean_err_" + UUID.randomUUID().toString().replace("-", ""))
                .withPropertyValues(
                        "spring.profiles.active=prod",
                        "spring.flyway.locations=filesystem:" + corePgSql.toAbsolutePath()
                )
                .withBean("cleanErrMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("cleanErrMod")
                                .locations("filesystem:" + cleanErrModSql.toAbsolutePath())
                                .customizer(cfg -> cfg.cleanOnValidationError(true))
                                .build())
                .run(context -> assertStartupFailureCode(context, FlywayResultCode.CLEAN_FORBIDDEN));
    }

    @Test
    @DisplayName("5. 全局 JavaMigration/Callback/Customizer/MigrationStrategy 零广播污染模块，且模块局部扩展仅作用于本模块")
    void shouldIsolateGlobalExtensionsAndApplyModuleLocalExtensions(@TempDir Path tempDir) throws Exception {
        Path coreSql = tempDir.resolve("core");
        Path alphaSql = tempDir.resolve("alpha");
        Path betaSql = tempDir.resolve("beta");
        writeSql(coreSql, "V1__init_core.sql",
                "CREATE TABLE ext_trace (source VARCHAR(64), note VARCHAR(128));"
                        + "INSERT INTO ext_trace (source, note) VALUES ('primary_sql', '${globalCustomProp}');");
        writeSql(alphaSql, "V1__init_alpha.sql",
                "CREATE TABLE alpha_tbl (id BIGINT PRIMARY KEY, note VARCHAR(64));"
                        + "INSERT INTO alpha_tbl (id, note) VALUES (1, '${alphaLocalProp}');");
        writeSql(betaSql, "V1__init_beta.sql",
                "CREATE TABLE beta_tbl (id BIGINT PRIMARY KEY);");

        AtomicInteger globalStrategyCount = new AtomicInteger(0);
        List<String> globalCallbackTargets = new ArrayList<>();
        List<String> alphaCallbackTables = new ArrayList<>();

        class V2__GlobalJavaSeed extends BaseJavaMigration {
            @Override
            public void migrate(org.flywaydb.core.api.migration.Context ctx) throws Exception {
                try (var stmt = ctx.getConnection().createStatement()) {
                    stmt.execute("INSERT INTO ext_trace (source, note) VALUES ('global_java', 'ran')");
                }
            }
        }
        class V2__AlphaLocalJava extends BaseJavaMigration {
            @Override
            public void migrate(org.flywaydb.core.api.migration.Context ctx) throws Exception {
                try (var stmt = ctx.getConnection().createStatement()) {
                    stmt.execute("INSERT INTO alpha_tbl (id, note) VALUES (2, 'alpha_local_java')");
                }
            }
        }

        String dbName = "flyway_mod_iso_" + UUID.randomUUID().toString().replace("-", "");
        newSingleDsRunner(dbName)
                .withPropertyValues("spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath())
                .withBean("globalJavaMigration", JavaMigration.class, V2__GlobalJavaSeed::new)
                .withBean("globalCallback", Callback.class, () -> new Callback() {
                    @Override
                    public boolean supports(Event event, Context context) {
                        return event == Event.AFTER_MIGRATE;
                    }

                    @Override
                    public boolean canHandleInTransaction(Event event, Context context) {
                        return true;
                    }

                    @Override
                    public void handle(Event event, Context context) {
                        globalCallbackTargets.add(context.getConfiguration().getTable());
                    }

                    @Override
                    public String getCallbackName() {
                        return "globalAfterMigrateCallback";
                    }
                })
                .withBean("globalCustomizer", FlywayConfigurationCustomizer.class, () ->
                        cfg -> cfg.placeholders(Map.of("globalCustomProp", "injected-by-global")))
                .withBean("globalStrategy", FlywayMigrationStrategy.class, () -> flyway -> {
                    globalStrategyCount.incrementAndGet();
                    flyway.migrate();
                })
                .withBean("alphaModule", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("alpha")
                                .locations("filesystem:" + alphaSql.toAbsolutePath())
                                .order(10)
                                .javaMigration(new V2__AlphaLocalJava())
                                .callback(new Callback() {
                                    @Override
                                    public boolean supports(Event event, Context context) {
                                        return event == Event.AFTER_MIGRATE;
                                    }

                                    @Override
                                    public boolean canHandleInTransaction(Event event, Context context) {
                                        return true;
                                    }

                                    @Override
                                    public void handle(Event event, Context context) {
                                        alphaCallbackTables.add(context.getConfiguration().getTable());
                                    }

                                    @Override
                                    public String getCallbackName() {
                                        return "alphaLocalCallback";
                                    }
                                })
                                .customizer(cfg -> cfg.placeholders(Map.of("alphaLocalProp", "from-alpha-customizer")))
                                .build())
                .withBean("betaModule", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("beta")
                                .locations("filesystem:" + betaSql.toAbsolutePath())
                                .order(20)
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    DataSource ds = context.getBean(DataSource.class);
                    JdbcTemplate jdbc = new JdbcTemplate(ds);

                    // 全局自定义器、全局 JavaMigration 与全局 MigrationStrategy 仅作用于主库
                    assertThat(jdbc.queryForObject(
                            "SELECT note FROM ext_trace WHERE source = 'primary_sql'", String.class))
                            .isEqualTo("injected-by-global");
                    assertThat(jdbc.queryForObject(
                            "SELECT COUNT(*) FROM ext_trace WHERE source = 'global_java'", Integer.class))
                            .isEqualTo(1);
                    assertThat(globalStrategyCount.get()).isEqualTo(1);
                    assertThat(globalCallbackTargets).containsExactly("flyway_schema_history");

                    // 全局 V2 JavaMigration 不得出现在 alpha / beta 历史表中
                    FlywayTemplate template = context.getBean(FlywayTemplate.class);
                    assertThat(template.infoModule("alpha").getScripts())
                            .extracting(MigrationScriptInfo::getDescription)
                            .contains("init alpha", "AlphaLocalJava")
                            .doesNotContain("GlobalJavaSeed");

                    // alpha 局部扩展仅作用于 alpha
                    assertThat(jdbc.queryForObject("SELECT note FROM alpha_tbl WHERE id = 1", String.class))
                            .isEqualTo("from-alpha-customizer");
                    assertThat(jdbc.queryForObject("SELECT note FROM alpha_tbl WHERE id = 2", String.class))
                            .isEqualTo("alpha_local_java");
                    assertThat(alphaCallbackTables).containsExactly("flyway_schema_history_alpha");
                    assertThat(template.infoModule("beta").getScripts())
                            .extracting(MigrationScriptInfo::getDescription)
                            .contains("init beta")
                            .doesNotContain("GlobalJavaSeed", "AlphaLocalJava");
                });
    }

    @Test
    @DisplayName("6. 上下文占位符自动注入宿主 dsKey、ateng_module_name 且允许用户自定义同名占位符覆盖")
    void shouldInjectReadOnlyContextPlaceholdersWithUserOverridePriority(@TempDir Path tempDir) throws Exception {
        Path coreSql = tempDir.resolve("core");
        Path autoPhSql = tempDir.resolve("auto_ph");
        Path customPhSql = tempDir.resolve("custom_ph");

        writeSql(coreSql, "V1__init_core.sql",
                "CREATE TABLE ph_audit (mod_key VARCHAR(64), ds_val VARCHAR(64), mod_val VARCHAR(64), ext_val VARCHAR(64));");
        writeSql(autoPhSql, "V1__insert_auto.sql",
                "INSERT INTO ph_audit (mod_key, ds_val, mod_val, ext_val) "
                        + "VALUES ('autoMod', '${ateng_ds_key}', '${ateng_module_name}', '${customKey}');");
        writeSql(customPhSql, "V1__insert_custom.sql",
                "INSERT INTO ph_audit (mod_key, ds_val, mod_val, ext_val) "
                        + "VALUES ('overrideMod', '${ateng_ds_key}', '${ateng_module_name}', '${customKey}');");

        String dbName = "flyway_mod_ph_" + UUID.randomUUID().toString().replace("-", "");
        newSingleDsRunner(dbName)
                .withPropertyValues(
                        "spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath(),
                        "ateng.boot.flyway.modules.overrideMod.placeholders.ateng_module_name=user-forced-name",
                        "ateng.boot.flyway.modules.overrideMod.placeholders.customKey=yaml-custom"
                )
                .withBean("autoMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("autoMod")
                                .locations("filesystem:" + autoPhSql.toAbsolutePath())
                                .placeholder("customKey", "spi-custom")
                                .order(10)
                                .build())
                .withBean("overrideMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("overrideMod")
                                .locations("filesystem:" + customPhSql.toAbsolutePath())
                                .order(20)
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
                    Map<String, Object> autoRow = jdbc.queryForMap(
                            "SELECT ds_val, mod_val, ext_val FROM ph_audit WHERE mod_key = 'autoMod'");
                    assertThat(autoRow.get("ds_val")).isEqualTo("default");
                    assertThat(autoRow.get("mod_val")).isEqualTo("autoMod");
                    assertThat(autoRow.get("ext_val")).isEqualTo("spi-custom");

                    Map<String, Object> overrideRow = jdbc.queryForMap(
                            "SELECT ds_val, mod_val, ext_val FROM ph_audit WHERE mod_key = 'overrideMod'");
                    assertThat(overrideRow.get("ds_val")).isEqualTo("default");
                    assertThat(overrideRow.get("mod_val")).isEqualTo("user-forced-name");
                    assertThat(overrideRow.get("ext_val")).isEqualTo("yaml-custom");
                });
    }

    @Test
    @DisplayName("7. 对抗性 Fail-Fast 防护：重名 SPI、同库历史表撞名、非法标识符、从库绑定、无效库标识与无条件拦截 module clean")
    void shouldFailFastOnCollisionsInvalidNamesAndAlwaysForbidModuleClean(@TempDir Path tempDir) throws Exception {
        Path coreSql = tempDir.resolve("core");
        Path modSql = tempDir.resolve("mod");
        writeSql(coreSql, "V1__init.sql", "CREATE TABLE ff_core (id BIGINT PRIMARY KEY);");
        writeSql(modSql, "V1__init.sql", "CREATE TABLE ff_mod (id BIGINT PRIMARY KEY);");

        // (a) 重复 SPI Bean（大小写不敏感）-> CONFIG_INVALID (62009)
        newSingleDsRunner("flyway_mod_dup_" + UUID.randomUUID().toString().replace("-", ""))
                .withPropertyValues("spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath())
                .withBean("m1", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("Workflow").locations("filesystem:" + modSql.toAbsolutePath()).build())
                .withBean("m2", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("workflow").locations("filesystem:" + modSql.toAbsolutePath()).build())
                .run(context -> assertStartupFailureCode(context, FlywayResultCode.CONFIG_INVALID));

        // (b) 即使主库 datasources.default.enabled=false，同库模块与主库历史表大小写撞名仍须拦截 -> CONFIG_INVALID (62009)
        newSingleDsRunner("flyway_mod_pri_col_" + UUID.randomUUID().toString().replace("-", ""))
                .withPropertyValues(
                        "spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath(),
                        "ateng.boot.flyway.datasources.default.enabled=false"
                )
                .withBean("colPrimary", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("colPrimary")
                                .locations("filesystem:" + modSql.toAbsolutePath())
                                .table("FLYWAY_SCHEMA_HISTORY")
                                .build())
                .run(context -> assertStartupFailureCode(context, FlywayResultCode.CONFIG_INVALID));

        // (c) 同库模块之间历史表撞名 -> CONFIG_INVALID (62009)
        newSingleDsRunner("flyway_mod_mod_col_" + UUID.randomUUID().toString().replace("-", ""))
                .withPropertyValues("spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath())
                .withBean("m1", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("m1")
                                .locations("filesystem:" + modSql.toAbsolutePath())
                                .table("shared_history_tbl")
                                .build())
                .withBean("m2", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("m2")
                                .locations("filesystem:" + modSql.toAbsolutePath())
                                .table("SHARED_HISTORY_TBL")
                                .build())
                .run(context -> assertStartupFailureCode(context, FlywayResultCode.CONFIG_INVALID));

        // (d) 非法模块名与非法表名 Fail-Fast -> CONFIG_INVALID (62009)
        assertThatThrownBy(() -> FlywayModuleRegistration.builder("../bad"))
                .isInstanceOf(FlywayException.class)
                .satisfies(ex -> assertThat(((FlywayException) ex).getCode())
                        .isEqualTo(FlywayResultCode.CONFIG_INVALID.getCode()));

        newSingleDsRunner("flyway_mod_bad_tbl_" + UUID.randomUUID().toString().replace("-", ""))
                .withPropertyValues("spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath())
                .withBean("badTblMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("badTblMod")
                                .locations("filesystem:" + modSql.toAbsolutePath())
                                .table("bad;drop table core")
                                .build())
                .run(context -> assertStartupFailureCode(context, FlywayResultCode.CONFIG_INVALID));

        // (e) 绑定 slave / 排除数据源 -> CONFIG_INVALID (62009)；绑定不存在的库 -> TARGET_NOT_FOUND (62004)
        HikariDataSource masterDs = newH2Pool("ff_master");
        HikariDataSource slaveDs = newH2Pool("ff_slave");
        Map<String, DataSource> dsMap = new LinkedHashMap<>();
        dsMap.put("master", masterDs);
        dsMap.put("slave", slaveDs);
        AtengDynamicRoutingDataSource routingDs = buildRoutingDataSource(dsMap);

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengFlywayAutoConfiguration.class, FlywayAutoConfiguration.class))
                .withBean(DataSource.class, () -> routingDs)
                .withPropertyValues("spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath())
                .withBean("slaveMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("slaveMod")
                                .dataSourceKey("slave")
                                .locations("filesystem:" + modSql.toAbsolutePath())
                                .build())
                .run(context -> assertStartupFailureCode(context, FlywayResultCode.CONFIG_INVALID));

        newSingleDsRunner("flyway_mod_missing_ds_" + UUID.randomUUID().toString().replace("-", ""))
                .withPropertyValues("spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath())
                .withBean("missingDsMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("missingDsMod")
                                .dataSourceKey("non_existent_ds")
                                .locations("filesystem:" + modSql.toAbsolutePath())
                                .build())
                .run(context -> assertStartupFailureCode(context, FlywayResultCode.TARGET_NOT_FOUND));

        // (f) 非生产环境且显式放开 clean-disabled=false 时，clean("module:workflow") 仍无条件拦截 -> CLEAN_FORBIDDEN (62003)
        newSingleDsRunner("flyway_mod_clean_block_" + UUID.randomUUID().toString().replace("-", ""))
                .withPropertyValues(
                        "spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath(),
                        "spring.flyway.clean-disabled=false",
                        "ateng.boot.flyway.guard.forbid-clean-always=false"
                )
                .withBean("workflow", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("workflow")
                                .locations("filesystem:" + modSql.toAbsolutePath())
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    FlywayTemplate template = context.getBean(FlywayTemplate.class);
                    assertThatThrownBy(() -> template.clean("module:workflow"))
                            .isInstanceOf(FlywayException.class)
                            .satisfies(ex -> assertThat(((FlywayException) ex).getCode())
                                    .isEqualTo(FlywayResultCode.CLEAN_FORBIDDEN.getCode()));
                });
    }

    @Test
    @DisplayName("8. L2 静态库绑定、DynamicRoutingDataSource 到单库平滑退化、以及隔离式 DDL 凭据瞬态关池零泄漏")
    void shouldBindStaticDataSourceSupportDynamicFallbackAndIsolatedCredential(@TempDir Path tempDir) throws Exception {
        Path masterSql = tempDir.resolve("master");
        Path logSql = tempDir.resolve("log_db");
        Path logModSql = tempDir.resolve("log_audit");
        writeSql(masterSql, "V1__init_master.sql", "CREATE TABLE m_root (id BIGINT PRIMARY KEY);");
        writeSql(logSql, "V1__init_log.sql", "CREATE TABLE l_base (id BIGINT PRIMARY KEY);");
        writeSql(logModSql, "V1__init_log_audit.sql",
                "CREATE TABLE l_audit_mod (id BIGINT PRIMARY KEY, ds_key VARCHAR(64));"
                        + "INSERT INTO l_audit_mod (id, ds_key) VALUES (1, '${ateng_ds_key}');");

        // (a) L2 静态业务库独立挂载模块，支持注入 log_db 上下文占位符
        HikariDataSource masterDs = newH2Pool("l2_master_" + UUID.randomUUID().toString().replace("-", ""));
        HikariDataSource logDs = newH2Pool("l2_log_" + UUID.randomUUID().toString().replace("-", ""));
        Map<String, DataSource> dsMap = new LinkedHashMap<>();
        dsMap.put("master", masterDs);
        dsMap.put("log_db", logDs);
        AtengDynamicRoutingDataSource routingDs = buildRoutingDataSource(dsMap);

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengFlywayAutoConfiguration.class, FlywayAutoConfiguration.class))
                .withBean(DataSource.class, () -> routingDs)
                .withPropertyValues(
                        "spring.flyway.locations=filesystem:" + masterSql.toAbsolutePath(),
                        "ateng.boot.flyway.datasources.log_db.enabled=true",
                        "ateng.boot.flyway.datasources.log_db.locations=filesystem:" + logSql.toAbsolutePath()
                )
                .withBean("logAuditMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("logAudit")
                                .dataSourceKey("log_db")
                                .locations("filesystem:" + logModSql.toAbsolutePath())
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(tableExists(logDs, "l_audit_mod")).isTrue();
                    assertThat(tableExists(masterDs, "l_audit_mod")).isFalse();
                    assertThat(new JdbcTemplate(logDs).queryForObject(
                            "SELECT ds_key FROM l_audit_mod WHERE id = 1", String.class))
                            .isEqualTo("log_db");
                });

        // (b) 即使 dynamic-datasource 在类路径上，当容器注入普通 DataSource 时平滑退化到单库解析，SPI 模块仍正常运行
        newSingleDsRunner("flyway_mod_fallback_" + UUID.randomUUID().toString().replace("-", ""))
                .withPropertyValues("spring.flyway.locations=filesystem:" + masterSql.toAbsolutePath())
                .withBean("fallbackMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("fallbackMod")
                                .locations("filesystem:" + logModSql.toAbsolutePath())
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(tableExists(context.getBean(DataSource.class), "l_audit_mod")).isTrue();
                });

        // (c) 全局隔离式 DDL 凭据模式下主库与模块均通过瞬态隔离连接池执行并在结束后彻底关闭归零
        String isoDbName = "flyway_mod_iso_cred_" + UUID.randomUUID().toString().replace("-", "");
        Path isoModSql = tempDir.resolve("iso_mod");
        writeSql(isoModSql, "V1__init_iso_mod.sql", "CREATE TABLE iso_plugin_tbl (id BIGINT PRIMARY KEY);");

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(
                        DataSourceAutoConfiguration.class,
                        AtengFlywayAutoConfiguration.class,
                        FlywayAutoConfiguration.class
                ))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:h2:mem:" + isoDbName + ";DB_CLOSE_DELAY=-1;MODE=MySQL",
                        "spring.datasource.username=sa",
                        "spring.datasource.password=",
                        "spring.datasource.driver-class-name=org.h2.Driver",
                        "spring.flyway.locations=filesystem:" + masterSql.toAbsolutePath(),
                        "ateng.boot.flyway.credential.enabled=true",
                        "ateng.boot.flyway.credential.username=sa",
                        "ateng.boot.flyway.credential.password="
                )
                .withBean("isoMod", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("isoMod")
                                .locations("filesystem:" + isoModSql.toAbsolutePath())
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(tableExists(context.getBean(DataSource.class), "iso_plugin_tbl")).isTrue();
                    TransientFlywayExecutor executor = context.getBean(TransientFlywayExecutor.class);
                    assertThat(executor.getActiveTransientPoolCount()).isZero();
                    assertThat(executor.getClosedTransientPoolCount()).isGreaterThanOrEqualTo(2L);

                    // Builder.migrationConfig 须完整保留内部携带的 credential，且手动 MODULE 目标缺省 moduleName 时不得构造含冒号目录
                    AtengFlywayProperties.CredentialProperties cfgCred = new AtengFlywayProperties.CredentialProperties();
                    cfgCred.setUsername("ddl_mod_user");
                    cfgCred.setPassword("secret");
                    AtengFlywayProperties.DataSourceMigrationProperties cfgProps =
                            new AtengFlywayProperties.DataSourceMigrationProperties();
                    cfgProps.setCredential(cfgCred);
                    FlywayModuleRegistration credReg = FlywayModuleRegistration.builder("credMod")
                            .migrationConfig(cfgProps)
                            .build();
                    assertThat(credReg.getMigrationConfig().getCredential()).isNotNull();
                    assertThat(credReg.getMigrationConfig().getCredential().getUsername()).isEqualTo("ddl_mod_user");

                    Flyway manualModuleFlyway = io.github.atengk.boot.flyway.config.FlywayConfigurationSupport.buildFlyway(
                            MigrationTarget.builder()
                                    .targetKey("module:custom_mod")
                                    .kind(MigrationTargetKind.MODULE)
                                    .dataSource(context.getBean(DataSource.class))
                                    .build(),
                            context.getBean(DataSource.class),
                            new org.springframework.boot.autoconfigure.flyway.FlywayProperties(),
                            new AtengFlywayProperties(),
                            new org.springframework.core.io.DefaultResourceLoader(),
                            null,
                            null,
                            null,
                            context.getBean(io.github.atengk.boot.flyway.guard.ProductionSafetyGuard.class)
                    );
                    assertThat(manualModuleFlyway.getConfiguration().getLocations())
                            .extracting(org.flywaydb.core.api.Location::getDescriptor)
                            .containsExactly("classpath:db/migration/custom_mod");
                });
    }

    @Test
    @DisplayName("9. FlywayTemplate 模块全生命周期与 HealthIndicator / MetricsBinder 低基数可观测联动")
    void shouldSupportModuleLifecycleOperationsAndObservability(@TempDir Path tempDir) throws Exception {
        Path coreSql = tempDir.resolve("core");
        Path wfSql = tempDir.resolve("wf");
        writeSql(coreSql, "V1__init_core.sql", "CREATE TABLE obs_core (id BIGINT PRIMARY KEY);");
        writeSql(wfSql, "V1__init_wf.sql", "CREATE TABLE obs_wf (id BIGINT PRIMARY KEY, name VARCHAR(64));");

        String dbName = "flyway_mod_obs_" + UUID.randomUUID().toString().replace("-", "");
        newSingleDsRunner(dbName)
                .withBean(SimpleMeterRegistry.class, SimpleMeterRegistry::new)
                .withPropertyValues(
                        "spring.flyway.locations=filesystem:" + coreSql.toAbsolutePath(),
                        "ateng.boot.flyway.observability.target-scope=PRIMARY_AND_STATIC"
                )
                .withBean("workflowModule", FlywayModuleRegistration.class, () ->
                        FlywayModuleRegistration.builder("workflow")
                                .locations("filesystem:" + wfSql.toAbsolutePath())
                                .order(50)
                                .build())
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    FlywayTemplate template = context.getBean(FlywayTemplate.class);
                    FlywayHealthIndicator healthIndicator = context.getBean(FlywayHealthIndicator.class);
                    MeterRegistry registry = context.getBean(MeterRegistry.class);

                    // 作用域验证：PRIMARY 排除模块，PRIMARY_AND_STATIC 与 ALL 包含模块
                    assertThat(template.resolveObservableTargetKeys(ObservabilityTargetScope.PRIMARY))
                            .containsExactly("default");
                    assertThat(template.resolveObservableTargetKeys(ObservabilityTargetScope.PRIMARY_AND_STATIC))
                            .containsExactly("default", "module:workflow");
                    assertThat(template.resolveObservableTargetKeys(ObservabilityTargetScope.ALL))
                            .containsExactly("default", "module:workflow");

                    Health initialHealth = healthIndicator.health();
                    assertThat(initialHealth.getStatus()).isEqualTo(Status.UP);
                    assertThat(initialHealth.getDetails().get("targetCount")).isEqualTo(2);
                    assertThat(initialHealth.getDetails()).containsKey("targets");
                    @SuppressWarnings("unchecked")
                    Map<String, Object> targetDetails = (Map<String, Object>) initialHealth.getDetails().get("targets");
                    assertThat(targetDetails).containsKeys("default", "module:workflow");

                    Counter moduleCounter = registry.find(FlywayMetricsBinder.METRIC_MIGRATIONS_TOTAL)
                            .tag("target", "module:workflow")
                            .tag("kind", "MODULE")
                            .counter();
                    assertThat(moduleCounter).isNotNull();
                    assertThat(moduleCounter.count()).isGreaterThanOrEqualTo(1.0);

                    // 动态追加 V2 并验证 pendingModule / pendingAllModules -> migrateModule -> infoModule
                    writeSql(wfSql, "V2__add_wf_col.sql",
                            "ALTER TABLE obs_wf ADD COLUMN status VARCHAR(32) DEFAULT 'ACTIVE';");

                    List<MigrationScriptInfo> pendingSingle = template.pendingModule("workflow");
                    assertThat(pendingSingle).hasSize(1);
                    assertThat(pendingSingle.get(0).getVersion()).isEqualTo("2");

                    BatchOperationResult<List<MigrationScriptInfo>> pendingBatch = template.pendingAllModules();
                    assertThat(pendingBatch.isAllSuccess()).isTrue();
                    assertThat(pendingBatch.getResults().get("module:workflow")).hasSize(1);

                    MigrationOutcome migrateOutcome = template.migrateModule("workflow");
                    assertThat(migrateOutcome.isSuccess()).isTrue();
                    assertThat(migrateOutcome.getMigrationsExecuted()).isEqualTo(1);
                    assertThat(migrateOutcome.getTargetSchemaVersion()).isEqualTo("2");

                    MigrationTargetInfo infoAfter = template.infoModule("workflow");
                    assertThat(infoAfter.getCurrentVersion()).isEqualTo("2");
                    assertThat(infoAfter.getPendingCount()).isZero();

                    // 已迁移模块调用 baselineModule 幂等成功跳过，传入冲突基线版本号触发 BASELINE_FAILED (62005)
                    MigrationBaselineResult baselineResult = template.baselineModule("workflow");
                    assertThat(baselineResult.isSuccessfullyBaselined()).isTrue();
                    assertThat(baselineResult.getBaselineVersion()).isEqualTo("0");

                    BatchOperationResult<MigrationBaselineResult> batchBaseline = template.baselineAllModules();
                    assertThat(batchBaseline.isAllSuccess()).isTrue();

                    assertThatThrownBy(() -> template.baselineModule("workflow", "5", "conflict-baseline"))
                            .isInstanceOf(FlywayException.class)
                            .satisfies(ex -> assertThat(((FlywayException) ex).getCode())
                                    .isEqualTo(FlywayResultCode.BASELINE_FAILED.getCode()));

                    // repairModule 与 repairAllModules 对称正常执行
                    MigrationRepairResult singleRepair = template.repairModule("workflow");
                    assertThat(singleRepair.getTargetKey()).isEqualTo("module:workflow");
                    BatchOperationResult<MigrationRepairResult> batchRepair = template.repairAllModules();
                    assertThat(batchRepair.isAllSuccess()).isTrue();
                });
    }
}
