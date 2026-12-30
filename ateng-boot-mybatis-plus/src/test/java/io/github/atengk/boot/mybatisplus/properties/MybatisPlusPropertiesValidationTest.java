package io.github.atengk.boot.mybatisplus.properties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link MybatisPlusProperties} Spring 原生 {@code Validator} 启动期 Fail-Fast 校验极限单测
 * 覆盖全部默认配置放行、非法边界值精准拒绝及 Spring Boot 绑定阶段快速阻断启动
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("MyBatis-Plus 全量配置启动期 Fail-Fast 校验测试")
class MybatisPlusPropertiesValidationTest {

    @Configuration
    @EnableConfigurationProperties(MybatisPlusProperties.class)
    static class PropertiesOnlyConfig {
    }

    @Test
    @DisplayName("默认配置及合法零值边界（slowSql.threshold=0ms、fetchSize=MIN_VALUE）均应零错误通过")
    void shouldPassValidationForDefaultsAndValidBoundaries() {
        MybatisPlusProperties defaults = new MybatisPlusProperties();
        assertThat(validate(defaults).hasErrors()).isFalse();

        defaults.getSlowSql().setThreshold(Duration.ZERO);
        defaults.getSlowSql().setCooldown(Duration.ZERO);
        defaults.getStreaming().setFetchSize(Integer.MIN_VALUE);
        defaults.getStreaming().setTransactionTimeout(Duration.ZERO);
        defaults.getSnowflake().setWorkerId(0L);
        defaults.getSnowflake().setDatacenterId(31L);
        defaults.getCrypto().setActiveKeyId("k2");
        defaults.getCrypto().setKeys(Map.of("k1", "base64:MTIzNDU2Nzg5MDEyMzQ1Ng==", "k2", "raw:new-secret-key-2026"));

        Errors errors = validate(defaults);
        assertThat(errors.hasErrors()).as("合法边界配置不应报错: " + errors.getAllErrors()).isFalse();
    }

    @Test
    @DisplayName("非法配置应被逐项精准拦截拒绝（雪花节点、密钥环、租户列注入、逻辑删除列、慢 SQL、流式、批量、动态查询与日志）")
    void shouldRejectAllInvalidPropertyValues() {
        MybatisPlusProperties props = new MybatisPlusProperties();
        props.getAudit().setDefaultOperator("   ");
        props.getPagination().setMaxLimit(0L);
        props.getBatch().setDefaultSize(0);
        props.getBatch().setMaxParameters(50);
        props.getOptimisticLocker().setDefaultMaxAttempts(101);
        props.getOptimisticLocker().setDefaultInitialDelay(Duration.ofMillis(-1));
        props.getStreaming().setFetchSize(0);
        props.getStreaming().setTransactionTimeout(Duration.ofSeconds(-1));
        props.getStreaming().setMaxBatchSize(0);
        props.getSnowflake().setWorkerId(32L);
        props.getSnowflake().setDatacenterId(null);
        props.getCrypto().setActiveKeyId("bad key!");
        props.getCrypto().setKeys(Map.of("ok", "   ", "bad;id", "secret"));
        props.getTenant().setColumn("tenant_id; DROP TABLE sys_user");
        props.getSlowSql().setThreshold(Duration.ofMillis(-1));
        props.getSlowSql().setCooldown(Duration.ofSeconds(-5));
        props.getSlowSql().setMaxSqlLength(-10);
        props.getLogicDelete().setColumns(List.of("deleted", "1bad_col;"));
        props.getAuditChange().setMaxDiffRows(0);
        props.getAuditChange().setMaxSnapshotValueLength(8);
        props.getDynamicQuery().setMaxConditions(0);
        props.getDynamicQuery().setMaxInSize(0);
        props.getDynamicQuery().setMaxOrGroups(0);
        props.getDynamicQuery().setMaxSorts(0);
        props.getDynamicQuery().setMaxLikeValueLength(0);
        props.getDynamicSql().setLocations(List.of("  "));
        props.getDynamicSql().setAllowedResultTypePackages(List.of(""));
        props.getSqlLog().setLevel("WARN");
        props.getSqlLog().setMaxSqlLength(-1);
        props.getSqlLog().getStorage().setMaxSqlLength(-1);
        props.getSqlLog().getStorage().setSampleRate(1.5d);

        Errors errors = validate(props);
        assertThat(errors.hasFieldErrors("audit.defaultOperator")).isTrue();
        assertThat(errors.hasFieldErrors("pagination.maxLimit")).isTrue();
        assertThat(errors.hasFieldErrors("batch.defaultSize")).isTrue();
        assertThat(errors.hasFieldErrors("batch.maxParameters")).isTrue();
        assertThat(errors.hasFieldErrors("optimisticLocker.defaultMaxAttempts")).isTrue();
        assertThat(errors.hasFieldErrors("optimisticLocker.defaultInitialDelay")).isTrue();
        assertThat(errors.hasFieldErrors("streaming.fetchSize")).isTrue();
        assertThat(errors.hasFieldErrors("streaming.transactionTimeout")).isTrue();
        assertThat(errors.hasFieldErrors("streaming.maxBatchSize")).isTrue();
        assertThat(errors.hasFieldErrors("snowflake.workerId")).isTrue();
        assertThat(errors.hasFieldErrors("crypto.activeKeyId")).isTrue();
        assertThat(errors.hasFieldErrors("crypto.keys")).isTrue();
        assertThat(errors.hasFieldErrors("tenant.column")).isTrue();
        assertThat(errors.hasFieldErrors("slowSql.threshold")).isTrue();
        assertThat(errors.hasFieldErrors("slowSql.cooldown")).isTrue();
        assertThat(errors.hasFieldErrors("slowSql.maxSqlLength")).isTrue();
        assertThat(errors.hasFieldErrors("logicDelete.columns[1]")).isTrue();
        assertThat(errors.hasFieldErrors("auditChange.maxDiffRows")).isTrue();
        assertThat(errors.hasFieldErrors("auditChange.maxSnapshotValueLength")).isTrue();
        assertThat(errors.hasFieldErrors("dynamicQuery.maxConditions")).isTrue();
        assertThat(errors.hasFieldErrors("dynamicQuery.maxInSize")).isTrue();
        assertThat(errors.hasFieldErrors("dynamicQuery.maxOrGroups")).isTrue();
        assertThat(errors.hasFieldErrors("dynamicQuery.maxSorts")).isTrue();
        assertThat(errors.hasFieldErrors("dynamicQuery.maxLikeValueLength")).isTrue();
        assertThat(errors.hasFieldErrors("dynamicSql.locations[0]")).isTrue();
        assertThat(errors.hasFieldErrors("dynamicSql.allowedResultTypePackages[0]")).isTrue();
        assertThat(errors.hasFieldErrors("sqlLog.level")).isTrue();
        assertThat(errors.hasFieldErrors("sqlLog.maxSqlLength")).isTrue();
        assertThat(errors.hasFieldErrors("sqlLog.storage.maxSqlLength")).isTrue();
        assertThat(errors.hasFieldErrors("sqlLog.storage.sampleRate")).isTrue();
    }

    @Test
    @DisplayName("密钥环未包含 activeKeyId 且无历史 secretKey 时应拦截")
    void shouldRejectMissingActiveKeyInKeyRing() {
        MybatisPlusProperties props = new MybatisPlusProperties();
        props.getCrypto().setActiveKeyId("k2");
        props.getCrypto().setKeys(Map.of("k1", "raw:only-k1-key"));

        Errors errors = validate(props);
        assertThat(errors.hasFieldErrors("crypto.activeKeyId")).isTrue();
    }

    @Test
    @DisplayName("Spring Boot 上下文绑定非法配置时应在启动期立即 Fail-Fast 阻断")
    void shouldFailFastDuringSpringBootPropertyBinding() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PropertiesOnlyConfig.class))
                .withPropertyValues("ateng.boot.mybatis-plus.tenant.column=tenant_id OR 1=1")
                .run(context -> assertThat(context).hasFailed());

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PropertiesOnlyConfig.class))
                .withPropertyValues("ateng.boot.mybatis-plus.snowflake.worker-id=5")
                .run(context -> assertThat(context).hasFailed());

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PropertiesOnlyConfig.class))
                .withPropertyValues("ateng.boot.mybatis-plus.sql-log.storage.sample-rate=-0.1")
                .run(context -> assertThat(context).hasFailed());

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PropertiesOnlyConfig.class))
                .withPropertyValues("ateng.boot.mybatis-plus.slow-sql.threshold=0ms")
                .run(context -> assertThat(context).hasNotFailed());
    }

    private static Errors validate(MybatisPlusProperties target) {
        assertThat(target.supports(MybatisPlusProperties.class)).isTrue();
        BeanPropertyBindingResult errors = new BeanPropertyBindingResult(target, "mybatisPlusProperties");
        target.validate(target, errors);
        return errors;
    }
}
