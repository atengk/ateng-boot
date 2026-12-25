package io.github.atengk.boot.mybatisplus.tenant;

import com.baomidou.mybatisplus.extension.plugins.handler.TableNameHandler;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.spi.TenantIgnoreTableProvider;
import io.github.atengk.boot.mybatisplus.annotation.DataScope;
import io.github.atengk.boot.mybatisplus.annotation.DataScopes;
import io.github.atengk.boot.mybatisplus.context.DataPermissionContextHolder;
import io.github.atengk.boot.mybatisplus.context.LogicDeleteContextHolder;
import io.github.atengk.boot.mybatisplus.enums.MissingTenantStrategy;
import io.github.atengk.boot.mybatisplus.enums.TenantIdType;
import io.github.atengk.boot.mybatisplus.permission.AtengDataPermissionInnerInterceptor;
import io.github.atengk.boot.mybatisplus.plugin.CompositeTableNameHandler;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.update.Update;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.Ordered;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 行级多租户、细粒度数据权限（@DataScopes / OrExpression 括号防卫）、动态表名防注入与逻辑删除嵌套闭包对抗测试
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("多租户安全防越权、@DataScopes、动态表名防注入与逻辑删除治理测试")
class GovernanceHardeningTest {

    interface RepeatableScopeMapper {
        @DataScope(alias = "u", deptColumn = "dept_id")
        @DataScope(alias = "o", userColumn = "create_by")
        void selectOrderWithUser();
    }

    @AfterEach
    void cleanUpContexts() {
        TenantContextHolder.clear();
        DataPermissionContextHolder.clear();
        LogicDeleteContextHolder.clear();
    }

    @Test
    @DisplayName("CompositeTableNameHandler 应按 @Order 排序展平并严格阻断二阶 SQL 注入表名")
    void shouldOrderFlattenAndBlockSqlInjectionInCompositeTableNameHandler() {
        TableNameHandler second = new OrderedHandler(20, (sql, t) -> t + "_shard");
        TableNameHandler first = new OrderedHandler(10, (sql, t) -> "biz_schema.`" + t + "_2026`");

        CompositeTableNameHandler nested = new CompositeTableNameHandler(List.of(second));
        CompositeTableNameHandler composite = CompositeTableNameHandler.merge(first, List.of(nested, first));
        assertThat(composite.getDelegates()).containsExactly(first, second);

        // 合法带 schema 与反引号表名放行
        CompositeTableNameHandler safeSchema = new CompositeTableNameHandler(List.of((sql, t) -> "public.`order_2026`"));
        assertThat(safeSchema.dynamicTableName("SELECT * FROM order", "order")).isEqualTo("public.`order_2026`");

        // SQL 注入载荷必须被 BusinessException 阻断
        List<String> maliciousTables = List.of(
                "sys_user; DROP TABLE sys_user",
                "sys_user--",
                "sys_user /* comment */",
                "sys_user UNION SELECT 1",
                "a.b.c.d",
                "`unclosed_quote",
                "123_starts_with_digit"
        );
        for (String evil : maliciousTables) {
            CompositeTableNameHandler evilHandler = new CompositeTableNameHandler(List.of((sql, t) -> evil));
            assertThatThrownBy(() -> evilHandler.dynamicTableName("SELECT * FROM t", "t"))
                    .as("恶意表名应被拦截: " + evil)
                    .isInstanceOf(BusinessException.class);
        }
    }

    @Test
    @DisplayName("DefaultTenantLineHandler 应支持通配符忽略表、SPI 聚合、前导零租户保真与 MissingTenantStrategy")
    void shouldSupportWildcardIgnoreTablesSpiAggregationLeadingZeroIdAndMissingStrategy() {
        MybatisPlusProperties.TenantProperties props = new MybatisPlusProperties.TenantProperties();
        props.setEnabled(true);
        props.setColumn("tenant_id");
        props.setIgnoreTables(List.of("sys_*", "audit_log"));
        props.setIdType(TenantIdType.AUTO);
        props.setMissingTenantStrategy(MissingTenantStrategy.THROW);

        TenantIgnoreTableProvider spiProvider = () -> Set.of("plugin_meta", "ext_*");
        DefaultTenantLineHandler handler = new DefaultTenantLineHandler(props, List.of(spiProvider));

        // 精确、通配符、带 schema 忽略表均应命中
        assertThat(handler.ignoreTable("sys_user")).isTrue();
        assertThat(handler.ignoreTable("public.sys_dict")).isTrue();
        assertThat(handler.ignoreTable("`audit_log`")).isTrue();
        assertThat(handler.ignoreTable("plugin_meta")).isTrue();
        assertThat(handler.ignoreTable("ext_custom_job")).isTrue();
        assertThat(handler.ignoreTable("biz_order")).isFalse();

        // AUTO 模式：前导零数字串保持 StringValue，普通纯数字转为 LongValue
        TenantContextHolder.setTenantId("00123");
        assertThat(handler.getTenantId()).isInstanceOf(StringValue.class);
        assertThat(((StringValue) handler.getTenantId()).getValue()).isEqualTo("00123");

        TenantContextHolder.setTenantId("10086");
        assertThat(handler.getTenantId()).isInstanceOf(LongValue.class);
        assertThat(((LongValue) handler.getTenantId()).getValue()).isEqualTo(10086L);

        // 缺失租户上下文 + THROW 策略立即抛出 BusinessException
        TenantContextHolder.clear();
        assertThatThrownBy(handler::getTenantId).isInstanceOf(BusinessException.class);

        // STRING 模式强制全按字符串输出；LONG 模式拒绝非数字
        props.setIdType(TenantIdType.STRING);
        DefaultTenantLineHandler stringHandler = new DefaultTenantLineHandler(props, List.of());
        TenantContextHolder.setTenantId("10086");
        assertThat(stringHandler.getTenantId()).isInstanceOf(StringValue.class);

        props.setIdType(TenantIdType.LONG);
        DefaultTenantLineHandler longHandler = new DefaultTenantLineHandler(props, List.of());
        TenantContextHolder.setTenantId("not-a-number");
        assertThatThrownBy(longHandler::getTenantId).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("AtengTenantLineInnerInterceptor 应阻断 UPDATE SET tenant_id 篡改与缺失租户时 DENY_ALL 拒止")
    void shouldBlockTenantColumnTamperingAndEnforceMissingTenantDenyAll() throws Exception {
        MybatisPlusProperties.TenantProperties props = new MybatisPlusProperties.TenantProperties();
        props.setEnabled(true);
        props.setColumn("tenant_id");
        props.setMissingTenantStrategy(MissingTenantStrategy.DENY_ALL);
        props.setBlockTenantColumnUpdate(true);

        DefaultTenantLineHandler handler = new DefaultTenantLineHandler(props, List.of());
        AtengTenantLineInnerInterceptor interceptor = new AtengTenantLineInnerInterceptor(handler, props, true);

        // 1. 活跃租户态下：同租户回写（如 updateById 携带原 tenant_id）允许放行；跨租户篡改或置 NULL 必须阻断
        TenantContextHolder.setTenantId("tenant_A");
        Method processUpdate = AtengTenantLineInnerInterceptor.class.getDeclaredMethod("processUpdate", Update.class, int.class, String.class, Object.class);
        processUpdate.setAccessible(true);

        Update benignSameTenantUpdate = (Update) CCJSqlParserUtil.parse("UPDATE biz_order SET order_no = 'X', tenant_id = 'tenant_A' WHERE id = 1");
        processUpdate.invoke(interceptor, benignSameTenantUpdate, 0, benignSameTenantUpdate.toString(), null);

        Update tamperUpdate = (Update) CCJSqlParserUtil.parse("UPDATE biz_order SET order_no = 'X', tenant_id = 'tenant_B' WHERE id = 1");
        assertThatThrownBy(() -> {
            try {
                processUpdate.invoke(interceptor, tamperUpdate, 0, tamperUpdate.toString(), null);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getTargetException();
            }
        }).isInstanceOf(BusinessException.class)
                .hasMessageContaining("tenant_id");

        Update nullTenantUpdate = (Update) CCJSqlParserUtil.parse("UPDATE biz_order SET tenant_id = NULL WHERE id = 1");
        assertThatThrownBy(() -> {
            try {
                processUpdate.invoke(interceptor, nullTenantUpdate, 0, nullTenantUpdate.toString(), null);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getTargetException();
            }
        }).isInstanceOf(BusinessException.class)
                .hasMessageContaining("tenant_id");

        // 2. 缺失租户上下文 + DENY_ALL：SELECT 注入 1 = 0 拒止条件，UPDATE 快速失败阻断
        TenantContextHolder.clear();
        PlainSelect select = (PlainSelect) CCJSqlParserUtil.parse("SELECT * FROM biz_order WHERE status = 'PAID'");
        Method processPlainSelect = com.baomidou.mybatisplus.extension.plugins.inner.BaseMultiTableInnerInterceptor.class
                .getDeclaredMethod("processPlainSelect", PlainSelect.class, String.class);
        processPlainSelect.setAccessible(true);
        processPlainSelect.invoke(interceptor, select, null);
        assertThat(select.getWhere().toString()).contains("1 = 0");

        Update noTenantUpdate = (Update) CCJSqlParserUtil.parse("UPDATE biz_order SET status = 'PAID' WHERE id = 1");
        assertThatThrownBy(() -> {
            try {
                processUpdate.invoke(interceptor, noTenantUpdate, 0, noTenantUpdate.toString(), null);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getTargetException();
            }
        }).isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("AtengDataPermissionInnerInterceptor 应支持 @DataScopes 多表重复注解与 OrExpression 自动括号防卫")
    void shouldSupportRepeatableDataScopesAndWrapOrExpressionWithParenthesis() {
        class ExposableDpInterceptor extends AtengDataPermissionInnerInterceptor {
            ExposableDpInterceptor(io.github.atengk.boot.mybatisplus.permission.DataPermissionHandler handler) {
                super(handler);
            }
            @Override
            public boolean shouldIgnore(MappedStatement ms) {
                return super.shouldIgnore(ms);
            }
        }
        ExposableDpInterceptor interceptor = new ExposableDpInterceptor(
                (table, where, mappedStatementId, scope) -> {
                    if ("u".equals(scope.alias())) {
                        EqualsTo left = new EqualsTo(new Column("u.dept_id"), new LongValue(10L));
                        EqualsTo right = new EqualsTo(new Column("u.create_by"), new StringValue("alice"));
                        return new OrExpression(left, right);
                    }
                    if ("o".equals(scope.alias())) {
                        return new EqualsTo(new Column("o.create_by"), new StringValue("alice"));
                    }
                    return null;
                }
        );

        String msId = RepeatableScopeMapper.class.getName() + ".selectOrderWithUser";
        Table userTable = new Table("sys_user").withAlias(new net.sf.jsqlparser.expression.Alias("u"));
        Table orderTable = new Table("biz_order").withAlias(new net.sf.jsqlparser.expression.Alias("o"));
        Table otherTable = new Table("sys_dict").withAlias(new net.sf.jsqlparser.expression.Alias("d"));

        Expression userExpr = interceptor.buildTableExpression(userTable, null, msId);
        assertThat(userExpr).isInstanceOf(ParenthesedExpressionList.class);
        assertThat(userExpr.toString()).isEqualTo("(u.dept_id = 10 OR u.create_by = 'alice')");

        Expression orderExpr = interceptor.buildTableExpression(orderTable, null, msId);
        assertThat(orderExpr).isNotNull();
        assertThat(orderExpr.toString()).isEqualTo("o.create_by = 'alice'");

        assertThat(interceptor.buildTableExpression(otherTable, null, msId)).isNull();

        // 外部动态 SQL DataScope 解析器委派校验
        DataScope syntheticScope = RepeatableScopeMapper.class.getDeclaredMethods()[0].getAnnotation(DataScopes.class).value()[0];
        interceptor.setExternalScopeResolver(id -> "external.user.list".equals(id) ? List.of(syntheticScope) : List.of());
        Configuration config = new Configuration();
        MappedStatement extMs = new MappedStatement.Builder(
                config,
                "external.user.list",
                new org.apache.ibatis.scripting.defaults.RawSqlSource(config, "SELECT * FROM sys_user u", Object.class),
                SqlCommandType.SELECT
        ).build();
        assertThat(interceptor.shouldIgnore(extMs)).isFalse();
        Expression extExpr = interceptor.buildTableExpression(userTable, null, "external.user.list");
        assertThat(extExpr).isInstanceOf(ParenthesedExpressionList.class);
    }

    @Test
    @DisplayName("LogicDeleteContextHolder 嵌套重入闭包应按深度精准退栈，退出外层后归零")
    void shouldSupportReentrantNestedLogicDeleteContextClosures() {
        assertThat(LogicDeleteContextHolder.isWithDeleted()).isFalse();
        String result = LogicDeleteContextHolder.callWithDeleted(() -> {
            assertThat(LogicDeleteContextHolder.isWithDeleted()).isTrue();
            LogicDeleteContextHolder.runWithDeleted(() ->
                    assertThat(LogicDeleteContextHolder.isWithDeleted()).isTrue());
            // 退出内层闭包后，外层仍保持激活状态
            assertThat(LogicDeleteContextHolder.isWithDeleted()).isTrue();
            return "ok";
        });
        assertThat(result).isEqualTo("ok");
        assertThat(LogicDeleteContextHolder.isWithDeleted()).isFalse();
    }

    private static final class OrderedHandler implements TableNameHandler, Ordered {
        private final int order;
        private final TableNameHandler delegate;

        private OrderedHandler(int order, TableNameHandler delegate) {
            this.order = order;
            this.delegate = delegate;
        }

        @Override
        public int getOrder() {
            return order;
        }

        @Override
        public String dynamicTableName(String sql, String tableName) {
            return delegate.dynamicTableName(sql, tableName);
        }
    }
}
