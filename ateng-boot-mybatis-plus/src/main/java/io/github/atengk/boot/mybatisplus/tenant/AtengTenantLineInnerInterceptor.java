package io.github.atengk.boot.mybatisplus.tenant;

import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import com.baomidou.mybatisplus.extension.plugins.handler.TenantLineHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.BlockAttackInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.TenantLineInnerInterceptor;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mybatisplus.annotation.IgnoreTenant;
import io.github.atengk.boot.mybatisplus.enums.MissingTenantStrategy;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import io.github.atengk.boot.mybatisplus.util.MybatisInterceptorUtil;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.JdbcParameter;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NullValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.update.Update;
import net.sf.jsqlparser.statement.update.UpdateSet;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.ParameterMode;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 增强型行级多租户拦截器
 * <p>
 * 继承 MyBatis-Plus {@link TenantLineInnerInterceptor}，提供五大工业级安全治理能力：
 * <ol>
 *     <li>支持 {@link IgnoreTenant#value()} 方法级覆写（{@code @IgnoreTenant(false)} 恢复隔离）与有界元数据缓存；</li>
 *     <li>前置防全表删改守卫：在多租户注入 {@code WHERE tenant_id = ?} 之前拦截空 WHERE 或永真条件（如 {@code deletePhysically(null)} / {@code 1 = 1}），杜绝多租户掩盖全表误删穿透 {@code BlockAttackInnerInterceptor}；</li>
 *     <li>缺失租户上下文按 {@link MissingTenantStrategy} 执行安全兜底（默认 {@code DENY_ALL}：SELECT 注入 {@code 1 = 0}，INSERT/UPDATE/DELETE 快速失败阻断）；</li>
 *     <li>非忽略态下阻断 {@code UPDATE SET tenant_id = ...} 篡改租户归属列，防止跨租户数据劫持；</li>
 *     <li>无缝协同 {@link TenantContextHolder#runWithoutTenant} 编程式闭包短路放行。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class AtengTenantLineInnerInterceptor extends TenantLineInnerInterceptor {

    private static final int MAX_CACHE_SIZE = 4096;

    /**
     * MappedStatement ID 到 @IgnoreTenant 有效值的有界高速缓存（O(1) 读取，杜绝动态代理类或动态 SQL 引起无界膨胀）
     */
    private final ConcurrentHashMap<String, Boolean> ignoreCache = new ConcurrentHashMap<>();

    private final MissingTenantStrategy missingTenantStrategy;
    private final boolean blockTenantColumnUpdate;
    private final BlockAttackInnerInterceptor preTenantBlockAttack;

    /**
     * 仅在 {@code beforePrepare -> parserMulti -> processUpdate} 同步调用栈期间暂存的 BoundSql 上下文，
     * 用于精准核对 {@code UPDATE SET tenant_id = ?} 参数值是否真的试图篡改为其他租户（放行同租户 {@code updateById} 回写），
     * 并在 {@code finally} 块确定性清理。
     */
    private static final ThreadLocal<PrepareContext> CURRENT_PREPARE_CONTEXT = new ThreadLocal<>();

    private record PrepareContext(Configuration configuration, BoundSql boundSql) {
    }

    public AtengTenantLineInnerInterceptor() {
        this(null, null, false);
    }

    public AtengTenantLineInnerInterceptor(TenantLineHandler tenantLineHandler) {
        this(tenantLineHandler, null, false);
    }

    /**
     * 构造带完整安全治理策略的行级多租户拦截器
     *
     * @param tenantLineHandler  行级多租户处理器
     * @param tenantProperties   多租户配置属性（为 null 时若 handler 为 {@link DefaultTenantLineHandler} 则自动继承其策略）
     * @param blockAttackEnabled 是否在租户 WHERE 注入前启用前置防全表更新/删除守卫
     */
    public AtengTenantLineInnerInterceptor(
            TenantLineHandler tenantLineHandler,
            MybatisPlusProperties.TenantProperties tenantProperties,
            boolean blockAttackEnabled) {
        super(tenantLineHandler);
        if (tenantProperties != null) {
            this.missingTenantStrategy = tenantProperties.getMissingTenantStrategy() != null
                    ? tenantProperties.getMissingTenantStrategy()
                    : MissingTenantStrategy.DENY_ALL;
            this.blockTenantColumnUpdate = tenantProperties.isBlockTenantColumnUpdate();
        } else if (tenantLineHandler instanceof DefaultTenantLineHandler defaultHandler) {
            this.missingTenantStrategy = defaultHandler.getMissingTenantStrategy();
            this.blockTenantColumnUpdate = defaultHandler.isBlockTenantColumnUpdate();
        } else {
            this.missingTenantStrategy = MissingTenantStrategy.ALLOW_NULL;
            this.blockTenantColumnUpdate = true;
        }
        this.preTenantBlockAttack = blockAttackEnabled ? new BlockAttackInnerInterceptor() : null;
    }

    @Override
    public void beforeQuery(Executor executor, MappedStatement ms, Object parameter, RowBounds rowBounds, ResultHandler resultHandler, BoundSql boundSql) throws SQLException {
        if (shouldIgnore(ms)) {
            return;
        }
        super.beforeQuery(executor, ms, parameter, rowBounds, resultHandler, boundSql);
    }

    @Override
    public void beforePrepare(StatementHandler sh, Connection connection, Integer transactionTimeout) {
        // 前置防全表删改守卫：务必在多租户注入 WHERE tenant_id = ? 之前执行，防止无 WHERE 误删/误改被租户条件掩盖穿透
        if (preTenantBlockAttack != null) {
            preTenantBlockAttack.beforePrepare(sh, connection, transactionTimeout);
        }
        PluginUtils.MPStatementHandler mpSh = PluginUtils.mpStatementHandler(sh);
        MappedStatement ms = mpSh.mappedStatement();
        if (shouldIgnore(ms)) {
            return;
        }
        PrepareContext previous = CURRENT_PREPARE_CONTEXT.get();
        CURRENT_PREPARE_CONTEXT.set(new PrepareContext(mpSh.configuration(), mpSh.boundSql()));
        try {
            super.beforePrepare(sh, connection, transactionTimeout);
        } finally {
            if (previous != null) {
                CURRENT_PREPARE_CONTEXT.set(previous);
            } else {
                CURRENT_PREPARE_CONTEXT.remove();
            }
        }
    }

    @Override
    public Expression buildTableExpression(Table table, Expression where, String whereSegment) {
        TenantLineHandler handler = getTenantLineHandler();
        if (handler == null || table == null || handler.ignoreTable(table.getName())) {
            return null;
        }
        if (isMissingTenant(handler)) {
            if (missingTenantStrategy == MissingTenantStrategy.DENY_ALL) {
                return new EqualsTo(new LongValue(1), new LongValue(0));
            }
            if (missingTenantStrategy == MissingTenantStrategy.THROW) {
                throw new BusinessException(CommonResultCode.FORBIDDEN,
                        "多租户上下文缺失有效 tenantId，已按 THROW 策略拒绝访问表 [" + table.getName() + "]");
            }
        }
        return super.buildTableExpression(table, where, whereSegment);
    }

    @Override
    protected void processInsert(Insert insert, int index, String sql, Object obj) {
        TenantLineHandler handler = getTenantLineHandler();
        if (handler != null && insert.getTable() != null && !handler.ignoreTable(insert.getTable().getName())) {
            enforceTenantPresentForDml(handler, "INSERT", insert.getTable().getName());
        }
        super.processInsert(insert, index, sql, obj);
    }

    @Override
    protected void processUpdate(Update update, int index, String sql, Object obj) {
        TenantLineHandler handler = getTenantLineHandler();
        Table table = update.getTable();
        if (handler != null && table != null && !handler.ignoreTable(table.getName())) {
            enforceTenantPresentForDml(handler, "UPDATE", table.getName());
            if (blockTenantColumnUpdate) {
                rejectTenantColumnModification(update, handler, table.getName());
            }
        }
        super.processUpdate(update, index, sql, obj);
    }

    @Override
    protected void processDelete(Delete delete, int index, String sql, Object obj) {
        TenantLineHandler handler = getTenantLineHandler();
        Table table = delete.getTable();
        if (handler != null && table != null && !handler.ignoreTable(table.getName())) {
            enforceTenantPresentForDml(handler, "DELETE", table.getName());
        }
        super.processDelete(delete, index, sql, obj);
    }

    /**
     * 判断当前 MappedStatement 是否跳过行级多租户 SQL 改写
     * 支持方法级 {@code @IgnoreTenant(false)} 覆写类级 {@code @IgnoreTenant}
     *
     * @param ms MappedStatement 实例
     * @return true 表示跳过租户拦截；false 表示正常执行行级租户改写
     */
    protected boolean shouldIgnore(MappedStatement ms) {
        if (TenantContextHolder.isIgnoreTenant()) {
            return true;
        }
        if (ms == null || ms.getId() == null) {
            return false;
        }
        String msId = ms.getId();
        Boolean cached = ignoreCache.get(msId);
        if (cached != null) {
            return cached;
        }
        boolean resolved = MybatisInterceptorUtil.resolveMapperAnnotation(msId, IgnoreTenant.class)
                .map(IgnoreTenant::value)
                .orElse(Boolean.FALSE);
        if (ignoreCache.size() < MAX_CACHE_SIZE) {
            ignoreCache.putIfAbsent(msId, resolved);
        }
        return resolved;
    }

    private boolean isMissingTenant(TenantLineHandler handler) {
        if (TenantContextHolder.isIgnoreTenant()) {
            return false;
        }
        if (handler instanceof DefaultTenantLineHandler) {
            String tenantId = TenantContextHolder.getTenantId();
            return tenantId == null || tenantId.isBlank();
        }
        Expression expr = handler.getTenantId();
        return expr == null || expr instanceof NullValue;
    }

    private void enforceTenantPresentForDml(TenantLineHandler handler, String dmlType, String tableName) {
        if (!isMissingTenant(handler)) {
            return;
        }
        if (missingTenantStrategy == MissingTenantStrategy.DENY_ALL
                || missingTenantStrategy == MissingTenantStrategy.THROW) {
            throw new BusinessException(CommonResultCode.FORBIDDEN,
                    "多租户上下文缺失有效 tenantId，已按 " + missingTenantStrategy.name()
                            + " 策略阻断 " + dmlType + " 写操作（table=" + tableName + "）");
        }
    }

    /**
     * 校验 UPDATE SET 子句是否试图篡改或清空租户归属列：
     * <ul>
     *     <li>若目标值为与当前租户完全一致的字面量或 JDBC 绑定参数（例如常规 {@code entity = getById(id); updateById(entity)} 携带原租户值回写），放行不误伤且不破坏参数索引对齐；</li>
     *     <li>若目标值为不同租户、{@code NULL}、列/函数表达式或无法核验的占位符，立即以 {@link BusinessException} 阻断跨租户劫持。</li>
     * </ul>
     */
    private static void rejectTenantColumnModification(Update update, TenantLineHandler handler, String tableName) {
        String tenantColumn = handler.getTenantIdColumn();
        if (tenantColumn == null || tenantColumn.isBlank() || update.getUpdateSets() == null) {
            return;
        }
        String expected = cleanColumnName(tenantColumn);
        String currentTenantValue = resolveCurrentTenantText(handler);

        for (UpdateSet updateSet : update.getUpdateSets()) {
            List<Column> columns = updateSet.getColumns();
            if (columns == null) {
                continue;
            }
            List<? extends Expression> values = updateSet.getValues();
            for (int i = 0; i < columns.size(); i++) {
                Column col = columns.get(i);
                if (col == null || col.getColumnName() == null
                        || !expected.equals(cleanColumnName(col.getColumnName()))) {
                    continue;
                }
                Expression valueExpr = (values != null && i < values.size()) ? values.get(i) : null;
                if (!isBenignSameTenantAssignment(valueExpr, currentTenantValue)) {
                    throw new BusinessException(CommonResultCode.FORBIDDEN,
                            "禁止在非忽略租户态下通过 UPDATE SET 修改多租户隔离列 [" + tenantColumn
                                    + "]（table=" + tableName + "），跨租户运维请显式使用 TenantContextHolder.runWithoutTenant");
                }
            }
        }
    }

    private static String resolveCurrentTenantText(TenantLineHandler handler) {
        if (handler instanceof DefaultTenantLineHandler) {
            String ctx = TenantContextHolder.getTenantId();
            return (ctx != null && !ctx.isBlank()) ? ctx.trim() : null;
        }
        Expression expr = handler.getTenantId();
        return extractLiteralText(expr);
    }

    private static boolean isBenignSameTenantAssignment(Expression valueExpr, String currentTenantValue) {
        if (valueExpr == null || currentTenantValue == null || valueExpr instanceof NullValue) {
            return false;
        }
        String literal = extractLiteralText(valueExpr);
        if (literal != null) {
            return currentTenantValue.equals(literal);
        }
        if (valueExpr instanceof JdbcParameter jdbcParam) {
            PrepareContext ctx = CURRENT_PREPARE_CONTEXT.get();
            if (ctx == null || ctx.boundSql() == null || ctx.configuration() == null) {
                return false;
            }
            Object boundValue = resolveJdbcParameterValue(ctx.configuration(), ctx.boundSql(), jdbcParam.getIndex());
            if (boundValue == null) {
                return false;
            }
            return currentTenantValue.equals(String.valueOf(boundValue).trim());
        }
        return false;
    }

    private static String extractLiteralText(Expression expr) {
        if (expr instanceof StringValue sv) {
            return sv.getValue() != null ? sv.getValue().trim() : null;
        }
        if (expr instanceof LongValue lv) {
            return String.valueOf(lv.getValue());
        }
        return null;
    }

    private static Object resolveJdbcParameterValue(Configuration configuration, BoundSql boundSql, Integer oneBasedIndex) {
        if (oneBasedIndex == null || oneBasedIndex < 1) {
            return null;
        }
        List<ParameterMapping> mappings = boundSql.getParameterMappings();
        if (mappings == null || oneBasedIndex > mappings.size()) {
            return null;
        }
        ParameterMapping mapping = mappings.get(oneBasedIndex - 1);
        if (mapping == null || mapping.getMode() == ParameterMode.OUT) {
            return null;
        }
        String propName = mapping.getProperty();
        if (boundSql.hasAdditionalParameter(propName)) {
            return boundSql.getAdditionalParameter(propName);
        }
        Object paramObj = boundSql.getParameterObject();
        if (paramObj == null) {
            return null;
        }
        if (configuration.getTypeHandlerRegistry().hasTypeHandler(paramObj.getClass())) {
            return paramObj;
        }
        MetaObject metaObject = configuration.newMetaObject(paramObj);
        return metaObject.hasGetter(propName) ? metaObject.getValue(propName) : null;
    }

    private static String cleanColumnName(String columnName) {
        return columnName.replace("`", "")
                .replace("\"", "")
                .replace("[", "")
                .replace("]", "")
                .trim()
                .toLowerCase(Locale.ROOT);
    }
}
