package io.github.atengk.boot.mybatisplus.tenant;

import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.spi.TenantIgnoreTableProvider;
import io.github.atengk.boot.mybatisplus.autoconfigure.AtengMybatisPlusAutoConfiguration;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import io.github.atengk.boot.mybatisplus.util.BatchUtil;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.StringValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DefaultTenantLineHandler 单元测试
 * 验证租户列名解析、忽略表白名单比对、JSqlParser 表达式自适应构建（LongValue vs StringValue）
 *
 * @author Ateng
 * @since 2026-10-16
 */
@DisplayName("DefaultTenantLineHandler 租户行级处理器单元测试")
class DefaultTenantLineHandlerTest {

    @BeforeEach
    @AfterEach
    void clear() {
        TenantContextHolder.clear();
        BatchUtil.setCurrentUserProvider(null);
        BatchUtil.setAuditEnabled(true);
        BatchUtil.setDefaultOperator(null);
        BatchUtil.setDefaultBatchSize(0);
        PageUtil.setDefaultMaxLimit(500L);
    }

    @Test
    @DisplayName("1. 租户列名解析：支持默认 tenant_id 与自定义列名覆盖")
    void shouldResolveTenantColumn() {
        MybatisPlusProperties.TenantProperties defaultProps = new MybatisPlusProperties.TenantProperties();
        DefaultTenantLineHandler defaultHandler = new DefaultTenantLineHandler(defaultProps);
        assertThat(defaultHandler.getTenantIdColumn()).isEqualTo("tenant_id");

        MybatisPlusProperties.TenantProperties customProps = new MybatisPlusProperties.TenantProperties();
        customProps.setColumn("company_id");
        DefaultTenantLineHandler customHandler = new DefaultTenantLineHandler(customProps);
        assertThat(customHandler.getTenantIdColumn()).isEqualTo("company_id");
    }

    @Test
    @DisplayName("2. 忽略表白名单：忽略大小写并剥离反引号与双引号")
    void shouldMatchIgnoreTablesSafely() {
        MybatisPlusProperties.TenantProperties props = new MybatisPlusProperties.TenantProperties();
        props.setIgnoreTables(List.of("sys_dict", "SYS_LOG", "public_config"));
        DefaultTenantLineHandler handler = new DefaultTenantLineHandler(props);

        // 匹配普通表名（不区分大小写）
        assertThat(handler.ignoreTable("sys_dict")).isTrue();
        assertThat(handler.ignoreTable("SYS_DICT")).isTrue();
        assertThat(handler.ignoreTable("sys_log")).isTrue();

        // 匹配带数据库反引号与双引号的表名
        assertThat(handler.ignoreTable("`sys_dict`")).isTrue();
        assertThat(handler.ignoreTable("\"public_config\"")).isTrue();

        // 未在白名单中的表返回 false
        assertThat(handler.ignoreTable("sys_user")).isFalse();
        assertThat(handler.ignoreTable("sys_order")).isFalse();
        assertThat(handler.ignoreTable(null)).isFalse();
    }

    @Test
    @DisplayName("3. 表达式智能推断：纯数字生成 LongValue，字母字符生成 StringValue，空租户返回 NullValue")
    void shouldBuildAdaptiveExpression() {
        MybatisPlusProperties.TenantProperties props = new MybatisPlusProperties.TenantProperties();
        DefaultTenantLineHandler handler = new DefaultTenantLineHandler(props);

        // 3.1 纯数字租户 ID -> LongValue
        TenantContextHolder.setTenantId("10086");
        Expression exprLong = handler.getTenantId();
        assertThat(exprLong).isInstanceOf(LongValue.class);
        assertThat(((LongValue) exprLong).getValue()).isEqualTo(10086L);

        // 3.2 字符串租户 ID -> StringValue
        TenantContextHolder.setTenantId("tenant_corp_888");
        Expression exprStr = handler.getTenantId();
        assertThat(exprStr).isInstanceOf(StringValue.class);
        assertThat(((StringValue) exprStr).getValue()).isEqualTo("tenant_corp_888");

        // 3.3 未设置租户 ID -> NullValue
        TenantContextHolder.clear();
        Expression exprNull = handler.getTenantId();
        assertThat(exprNull).isInstanceOf(NullValue.class);
    }

    @Test
    @DisplayName("4. 跨模块 SPI 聚合：合并静态白名单与多个 TenantIgnoreTableProvider（含空值防御与不可变视图）")
    void shouldMergeStaticIgnoreTablesAndTenantIgnoreTableProviders() {
        MybatisPlusProperties.TenantProperties props = new MybatisPlusProperties.TenantProperties();
        props.setIgnoreTables(List.of("sys_dict", " `SYS_LOG` "));

        TenantIgnoreTableProvider flywayProvider = () -> Set.of(
                "flyway_schema_history",
                "FLYWAY_SCHEMA_HISTORY_WORKFLOW",
                "`flyway_schema_history_billing`",
                "   "
        );
        TenantIgnoreTableProvider nullReturningProvider = () -> null;
        TenantIgnoreTableProvider listWithNullProvider = () -> new java.util.HashSet<>(Arrays.asList(null, "\"sys_dict\"", "plugin_meta"));

        DefaultTenantLineHandler handler = new DefaultTenantLineHandler(
                props,
                Arrays.asList(flywayProvider, null, nullReturningProvider, listWithNullProvider)
        );

        assertThat(handler.ignoreTable("sys_dict")).isTrue();
        assertThat(handler.ignoreTable("sys_log")).isTrue();
        assertThat(handler.ignoreTable("flyway_schema_history")).isTrue();
        assertThat(handler.ignoreTable("`flyway_schema_history_workflow`")).isTrue();
        assertThat(handler.ignoreTable("\"FLYWAY_SCHEMA_HISTORY_BILLING\"")).isTrue();
        assertThat(handler.ignoreTable("plugin_meta")).isTrue();
        assertThat(handler.ignoreTable("biz_order")).isFalse();

        Set<String> ignoreTables = handler.getIgnoreTables();
        assertThat(ignoreTables).containsExactlyInAnyOrder(
                "sys_dict",
                "sys_log",
                "flyway_schema_history",
                "flyway_schema_history_workflow",
                "flyway_schema_history_billing",
                "plugin_meta"
        );
        assertThatThrownBy(() -> ignoreTables.add("hack_table"))
                .isInstanceOf(UnsupportedOperationException.class);

        DefaultTenantLineHandler nullProvidersHandler = new DefaultTenantLineHandler(props, null);
        assertThat(nullProvidersHandler.getIgnoreTables()).containsExactlyInAnyOrder("sys_dict", "sys_log");
    }

    @Test
    @DisplayName("5. 自动装配协同：开启多租户时自动聚合容器内全部 TenantIgnoreTableProvider Bean")
    void shouldAutoAggregateTenantIgnoreTableProvidersInSpringContext() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AtengMybatisPlusAutoConfiguration.class))
                .withBean("flywayHistoryProvider", TenantIgnoreTableProvider.class,
                        () -> () -> Set.of("flyway_schema_history", "flyway_schema_history_workflow"))
                .withBean("customModuleProvider", TenantIgnoreTableProvider.class,
                        () -> () -> Collections.singleton("sys_plugin_registry"))
                .withPropertyValues(
                        "ateng.boot.mybatis-plus.tenant.enabled=true",
                        "ateng.boot.mybatis-plus.tenant.ignore-tables=sys_dict"
                )
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(TenantLineHandler.class);
                    TenantLineHandler handler = context.getBean(TenantLineHandler.class);
                    assertThat(handler.ignoreTable("sys_dict")).isTrue();
                    assertThat(handler.ignoreTable("flyway_schema_history")).isTrue();
                    assertThat(handler.ignoreTable("flyway_schema_history_workflow")).isTrue();
                    assertThat(handler.ignoreTable("sys_plugin_registry")).isTrue();
                    assertThat(handler.ignoreTable("biz_order")).isFalse();
                });
    }

    @Test
    @DisplayName("6. 通配表名、schema/方括号清洗、前导零保护与 TenantIdType/MissingTenantStrategy 强校验")
    void shouldSupportWildcardsSchemaStrippingLeadingZeroAndTypedTenantStrategy() {
        MybatisPlusProperties.TenantProperties props = new MybatisPlusProperties.TenantProperties();
        props.setIgnoreTables(List.of("sys_*", "*_audit_log", "public.global_cfg"));
        DefaultTenantLineHandler autoHandler = new DefaultTenantLineHandler(props);

        // 通配符、SQL Server 方括号与 schema.table 清洗匹配
        assertThat(autoHandler.ignoreTable("sys_dict")).isTrue();
        assertThat(autoHandler.ignoreTable("[dbo].[sys_menu]")).isTrue();
        assertThat(autoHandler.ignoreTable("public.order_audit_log")).isTrue();
        assertThat(autoHandler.ignoreTable("`public`.`global_cfg`")).isTrue();
        assertThat(autoHandler.ignoreTable("biz_order")).isFalse();

        // AUTO 策略保护前导零编码型租户不被吞噬为 LongValue(123)
        TenantContextHolder.setTenantId(" 00123 ");
        Expression leadingZero = autoHandler.getTenantId();
        assertThat(leadingZero).isInstanceOf(StringValue.class);
        assertThat(((StringValue) leadingZero).getValue()).isEqualTo("00123");

        // AUTO 策略拒绝非 ASCII 阿拉伯数字转为 LongValue
        TenantContextHolder.setTenantId("\u0661\u0662\u0663");
        assertThat(autoHandler.getTenantId()).isInstanceOf(StringValue.class);

        // STRING 策略：纯数字也保持 StringValue
        props.setIdType(io.github.atengk.boot.mybatisplus.enums.TenantIdType.STRING);
        DefaultTenantLineHandler stringHandler = new DefaultTenantLineHandler(props);
        TenantContextHolder.setTenantId("10086");
        assertThat(stringHandler.getTenantId()).isInstanceOf(StringValue.class);

        // LONG 策略：非法字符串 Fail-Fast 抛 BusinessException
        props.setIdType(io.github.atengk.boot.mybatisplus.enums.TenantIdType.LONG);
        DefaultTenantLineHandler longHandler = new DefaultTenantLineHandler(props);
        TenantContextHolder.setTenantId("not-a-long");
        assertThatThrownBy(longHandler::getTenantId)
                .isInstanceOf(io.github.atengk.boot.core.exception.BusinessException.class);

        // THROW 策略：缺失租户上下文直接拒止
        props.setMissingTenantStrategy(io.github.atengk.boot.mybatisplus.enums.MissingTenantStrategy.THROW);
        DefaultTenantLineHandler throwHandler = new DefaultTenantLineHandler(props);
        TenantContextHolder.clear();
        assertThatThrownBy(throwHandler::getTenantId)
                .isInstanceOf(io.github.atengk.boot.core.exception.BusinessException.class);
    }
}
