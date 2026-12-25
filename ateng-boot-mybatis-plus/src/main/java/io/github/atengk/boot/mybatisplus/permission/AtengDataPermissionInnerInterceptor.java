package io.github.atengk.boot.mybatisplus.permission;

import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import com.baomidou.mybatisplus.extension.plugins.handler.MultiDataPermissionHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mybatisplus.annotation.DataScope;
import io.github.atengk.boot.mybatisplus.context.DataPermissionContextHolder;
import io.github.atengk.boot.mybatisplus.enums.DataPermissionFailureStrategy;
import io.github.atengk.boot.mybatisplus.util.MybatisInterceptorUtil;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.conditional.XorExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Table;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * 增强型细粒度数据权限拦截器
 * <p>
 * 继承 MyBatis-Plus {@link DataPermissionInterceptor}，提供：
 * <ol>
 *     <li>声明式 {@link DataScope} 与可重复 {@code @DataScopes} 解析、外部动态 SQL 权限元数据扩展钩子与有界元数据缓存；</li>
 *     <li>表别名与物理表名引号/方括号/schema 清洗比对，精准支持多表 JOIN 分别限权；</li>
 *     <li>超管及编程式闭包秒级短路放行、{@link OrExpression}/{@link XorExpression} 递归优先级括号防卫（Copy-on-Write）与 Fail-Closed 可配失败策略。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class AtengDataPermissionInnerInterceptor extends DataPermissionInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AtengDataPermissionInnerInterceptor.class);

    private static final int MAX_CACHE_SIZE = 4096;

    /**
     * MappedStatement ID 到 @DataScope 规则集合的有界缓存（杜绝高频反射与无界膨胀）
     */
    private final ConcurrentHashMap<String, List<DataScope>> scopeCache = new ConcurrentHashMap<>();

    /**
     * 自定义数据权限 SPI 处理器
     */
    private final DataPermissionHandler customHandler;

    /**
     * 数据权限 SPI 异常失败策略（默认 DENY_ALL 安全拒止）
     */
    private final DataPermissionFailureStrategy failureStrategy;

    /**
     * 可选外部动态 SQL 数据权限元数据解析器（供 DynamicSqlRegistry 无循环依赖挂载外部 XML 的 dataScope 属性）
     */
    private volatile Function<String, List<DataScope>> externalScopeResolver;

    public AtengDataPermissionInnerInterceptor() {
        this(new DefaultDataPermissionHandler(), DataPermissionFailureStrategy.DENY_ALL);
    }

    public AtengDataPermissionInnerInterceptor(DataPermissionHandler customHandler) {
        this(customHandler, DataPermissionFailureStrategy.DENY_ALL);
    }

    /**
     * 构造带显式失败策略的数据权限拦截器
     *
     * @param customHandler   自定义数据权限 SPI 处理器
     * @param failureStrategy 异常失败策略（为 null 时默认 {@link DataPermissionFailureStrategy#DENY_ALL}）
     */
    public AtengDataPermissionInnerInterceptor(DataPermissionHandler customHandler,
                                               DataPermissionFailureStrategy failureStrategy) {
        super();
        this.customHandler = customHandler != null ? customHandler : new DefaultDataPermissionHandler();
        this.failureStrategy = failureStrategy != null ? failureStrategy : DataPermissionFailureStrategy.DENY_ALL;
        super.setDataPermissionHandler(new MultiDataPermissionHandler() {
            @Override
            public Expression getSqlSegment(Table table, Expression where, String mappedStatementId) {
                return AtengDataPermissionInnerInterceptor.this.buildTableExpression(table, where, mappedStatementId);
            }
        });
    }

    /**
     * 获取当前拦截器生效的异常失败策略
     *
     * @return 数据权限异常失败策略
     */
    public DataPermissionFailureStrategy getFailureStrategy() {
        return failureStrategy;
    }

    /**
     * 注册外部动态 SQL 的 {@link DataScope} 元数据解析钩子（并同步失效旧缓存）
     *
     * @param resolver 按 mappedStatementId 解析外部数据权限注解集合的函数（可为 null）
     */
    public void setExternalScopeResolver(Function<String, List<DataScope>> resolver) {
        this.externalScopeResolver = resolver;
        this.scopeCache.clear();
    }

    /**
     * 失效指定语句的数据权限元数据缓存（外部动态 SQL 热更新或卸载时联动清理）
     *
     * @param statementId 语句唯一标识（为 null 时清空全量缓存）
     */
    public void invalidateScopeCache(String statementId) {
        if (statementId == null || statementId.isBlank()) {
            scopeCache.clear();
            return;
        }
        String key = statementId.trim();
        scopeCache.remove(key);
        scopeCache.remove(key + "_mpCount");
        scopeCache.remove(key + "$dynamicAdaptive");
        scopeCache.remove(key + "$dynamicAdaptive_mpCount");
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
        PluginUtils.MPStatementHandler mpSh = PluginUtils.mpStatementHandler(sh);
        MappedStatement ms = mpSh.mappedStatement();
        if (shouldIgnore(ms)) {
            return;
        }
        super.beforePrepare(sh, connection, transactionTimeout);
    }

    @Override
    public Expression buildTableExpression(Table table, Expression where, String whereSegment) {
        if (customHandler == null || whereSegment == null || table == null) {
            return null;
        }

        List<DataScope> scopes = resolveDataScopesCached(whereSegment);
        if (scopes.isEmpty()) {
            return null;
        }

        Expression combined = null;
        for (DataScope dataScope : scopes) {
            if (dataScope == null || dataScope.ignore()) {
                continue;
            }
            if (!matchesTargetTable(table, dataScope)) {
                continue;
            }
            Expression segment;
            try {
                Expression rawSegment = customHandler.getSqlSegment(table, where, whereSegment, dataScope);
                segment = protectExpressionPrecedence(rawSegment);
            } catch (BusinessException ex) {
                // 业务 SPI 主动抛出的显式鉴权或校验异常必须原样透传，严禁降级吞咽
                throw ex;
            } catch (Exception ex) {
                segment = handleFailure(table, whereSegment, ex);
            }
            if (segment != null) {
                combined = (combined == null) ? segment : new AndExpression(combined, segment);
            }
        }
        return combined;
    }

    /**
     * 校验当前 AST 表节点是否匹配 {@link DataScope} 声明的 {@code alias} 与 {@code table} 限定条件
     */
    private static boolean matchesTargetTable(Table table, DataScope dataScope) {
        String targetAlias = dataScope.alias();
        if (targetAlias != null && !targetAlias.isBlank()) {
            String expectedAlias = cleanIdentifier(targetAlias);
            String currentAlias = table.getAlias() != null
                    ? cleanIdentifier(table.getAlias().getName())
                    : stripSchema(cleanIdentifier(table.getName()));
            if (!expectedAlias.equalsIgnoreCase(currentAlias)) {
                return false;
            }
        }
        String targetTable = dataScope.table();
        if (targetTable != null && !targetTable.isBlank()) {
            String expectedTable = stripSchema(cleanIdentifier(targetTable));
            String currentTable = stripSchema(cleanIdentifier(table.getName()));
            if (!expectedTable.equalsIgnoreCase(currentTable)) {
                return false;
            }
        }
        return true;
    }

    private static String cleanIdentifier(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace("`", "")
                .replace("\"", "")
                .replace("[", "")
                .replace("]", "")
                .trim();
    }

    private static String stripSchema(String cleanedTableName) {
        int dot = cleanedTableName.lastIndexOf('.');
        return (dot >= 0 && dot < cleanedTableName.length() - 1)
                ? cleanedTableName.substring(dot + 1).trim()
                : cleanedTableName;
    }

    /**
     * 递归保护数据权限 AST 表达式的运算符优先级（支持 OrExpression 与 XorExpression，Copy-on-Write）
     */
    private Expression protectExpressionPrecedence(Expression expression) {
        return normalizePrecedence(expression, true);
    }

    private Expression normalizePrecedence(Expression expression, boolean wrapWeakOp) {
        if (expression == null) {
            return null;
        }
        if (expression instanceof ParenthesedExpressionList<?> parenthesed) {
            if (parenthesed.size() == 1) {
                Expression inner = parenthesed.get(0);
                Expression normalizedInner = normalizePrecedence(inner, false);
                if (normalizedInner != inner) {
                    return new ParenthesedExpressionList<>(normalizedInner);
                }
            }
            return expression;
        }
        if (expression instanceof OrExpression orExpr) {
            Expression left = normalizePrecedence(orExpr.getLeftExpression(), false);
            Expression right = normalizePrecedence(orExpr.getRightExpression(), false);
            OrExpression target = (left != orExpr.getLeftExpression() || right != orExpr.getRightExpression())
                    ? new OrExpression(left, right)
                    : orExpr;
            return wrapWeakOp ? new ParenthesedExpressionList<>(target) : target;
        }
        if (expression instanceof XorExpression xorExpr) {
            Expression left = normalizePrecedence(xorExpr.getLeftExpression(), true);
            Expression right = normalizePrecedence(xorExpr.getRightExpression(), true);
            XorExpression target = (left != xorExpr.getLeftExpression() || right != xorExpr.getRightExpression())
                    ? new XorExpression(left, right)
                    : xorExpr;
            return wrapWeakOp ? new ParenthesedExpressionList<>(target) : target;
        }
        if (expression instanceof AndExpression andExpr) {
            Expression left = normalizePrecedence(andExpr.getLeftExpression(), true);
            Expression right = normalizePrecedence(andExpr.getRightExpression(), true);
            if (left != andExpr.getLeftExpression() || right != andExpr.getRightExpression()) {
                return new AndExpression(left, right).withUseOperator(andExpr.isUseOperator());
            }
            return expression;
        }
        if (expression instanceof NotExpression notExpr) {
            Expression inner = normalizePrecedence(notExpr.getExpression(), true);
            if (inner != notExpr.getExpression()) {
                return new NotExpression(inner, notExpr.isExclamationMark());
            }
            return expression;
        }
        return expression;
    }

    /**
     * 按配置失败策略处理 {@link DataPermissionHandler} 非受控异常
     */
    private Expression handleFailure(Table table, String whereSegment, Exception ex) {
        String tableName = table != null ? table.getName() : "unknown";
        return switch (failureStrategy) {
            case THROW -> throw new BusinessException(
                    CommonResultCode.INTERNAL_SERVER_ERROR,
                    "数据权限 AST 条件生成失败: table=[" + tableName + "], ms=[" + whereSegment + "]",
                    ex
            );
            case FAIL_OPEN -> {
                log.error("数据权限 AST 条件生成异常，按 FAIL_OPEN 策略降级跳过当前表拦截: table=[{}], ms=[{}], error=[{}]",
                        tableName, whereSegment, ex.getMessage(), ex);
                yield null;
            }
            case DENY_ALL -> {
                log.error("数据权限 AST 条件生成异常，按 DENY_ALL 策略注入 1 = 0 安全拒止条件: table=[{}], ms=[{}], error=[{}]",
                        tableName, whereSegment, ex.getMessage(), ex);
                yield new EqualsTo(new LongValue(1), new LongValue(0));
            }
        };
    }

    /**
     * 判断当前 MappedStatement 是否跳过数据权限拦截
     *
     * @param ms MappedStatement 实例
     * @return true 表示跳过权限拦截；false 表示执行正常权限拦截与 AST 改写
     */
    protected boolean shouldIgnore(MappedStatement ms) {
        if (DataPermissionContextHolder.isIgnore() || DataPermissionContextHolder.isSuperAdmin()) {
            return true;
        }
        if (ms == null || ms.getId() == null) {
            return true;
        }
        List<DataScope> scopes = resolveDataScopesCached(ms.getId());
        if (scopes.isEmpty()) {
            return true;
        }
        // 当所有规则均声明 ignore=true 时跳过拦截
        for (DataScope scope : scopes) {
            if (scope != null && !scope.ignore()) {
                return false;
            }
        }
        return true;
    }

    private List<DataScope> resolveDataScopesCached(String mappedStatementId) {
        List<DataScope> cached = scopeCache.get(mappedStatementId);
        if (cached != null) {
            return cached;
        }
        List<DataScope> resolved = resolveDataScopes(mappedStatementId);
        if (scopeCache.size() < MAX_CACHE_SIZE) {
            scopeCache.putIfAbsent(mappedStatementId, resolved);
        }
        return resolved;
    }

    private List<DataScope> resolveDataScopes(String mappedStatementId) {
        java.util.Set<DataScope> mapperScopes = MybatisInterceptorUtil.resolveRepeatableMapperAnnotations(mappedStatementId, DataScope.class);
        if (!mapperScopes.isEmpty()) {
            return List.copyOf(mapperScopes);
        }
        Function<String, List<DataScope>> resolver = this.externalScopeResolver;
        if (resolver != null) {
            String normalizedId = stripDerivedSuffixes(mappedStatementId);
            List<DataScope> externalScopes = resolver.apply(normalizedId);
            if (externalScopes != null && !externalScopes.isEmpty()) {
                return List.copyOf(externalScopes);
            }
        }
        return List.of();
    }

    private static String stripDerivedSuffixes(String statementId) {
        String current = statementId;
        boolean changed = true;
        while (changed && current != null) {
            changed = false;
            if (current.endsWith("_mpCount")) {
                current = current.substring(0, current.length() - "_mpCount".length());
                changed = true;
            } else if (current.endsWith("$dynamicAdaptive")) {
                current = current.substring(0, current.length() - "$dynamicAdaptive".length());
                changed = true;
            } else if (current.toLowerCase(Locale.ROOT).endsWith("_count")) {
                current = current.substring(0, current.length() - "_COUNT".length());
                changed = true;
            }
        }
        return current;
    }
}
