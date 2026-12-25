package io.github.atengk.boot.mybatisplus.logicdelete;

import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import io.github.atengk.boot.mybatisplus.context.LogicDeleteContextHolder;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.NotExpression;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExistsExpression;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.WithItem;
import net.sf.jsqlparser.statement.update.Update;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 逻辑删除动态穿透与误删恢复 AST 拦截器
 * <p>
 * 当且仅当 {@link LogicDeleteContextHolder} 激活穿透闭包时，依托 JSqlParser 5.4 AST 精准剥离
 * {@code SELECT}（含 {@code UNION} 集合查询、{@code WITH} CTE、子查询与 {@code JOIN ON}）及 {@code UPDATE} 中的逻辑未删除条件：
 * <ul>
 *     <li>原生适配 JSqlParser 5.4 {@link ParenthesedExpressionList} 括号节点，彻底淘汰废弃 {@code Parenthesis}；</li>
 *     <li>严守逻辑等价防线：仅剥离顶层与 {@link AndExpression} 合取分支中的逻辑未删条件，绝不篡改 {@link OrExpression} 与 {@link NotExpression} 内部语义；</li>
 *     <li>配合 {@link LogicDeleteContextHolder} 作用域内 {@link BoundSql} 去重标记，杜绝 {@code beforeQuery} 与 {@code beforePrepare} 重复 AST 解析。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-27
 */
public class AtengLogicDeleteInnerInterceptor implements InnerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AtengLogicDeleteInnerInterceptor.class);

    private static final Set<String> DEFAULT_COLUMNS = Set.of("deleted", "is_deleted", "del_flag");

    private final Set<String> targetColumns;

    public AtengLogicDeleteInnerInterceptor() {
        this(DEFAULT_COLUMNS);
    }

    public AtengLogicDeleteInnerInterceptor(Collection<String> columns) {
        if (columns == null || columns.isEmpty()) {
            this.targetColumns = DEFAULT_COLUMNS;
        } else {
            this.targetColumns = Collections.unmodifiableSet(
                    columns.stream()
                            .filter(c -> c != null && !c.isBlank())
                            .map(c -> cleanIdentifier(c).toLowerCase(Locale.ROOT))
                            .collect(Collectors.toSet())
            );
        }
    }

    @Override
    public void beforeQuery(Executor executor, MappedStatement ms, Object parameter, RowBounds rowBounds, ResultHandler resultHandler, BoundSql boundSql) {
        if (!LogicDeleteContextHolder.isWithDeleted() || boundSql == null) {
            return;
        }
        processBoundSql(boundSql);
    }

    @Override
    public void beforePrepare(StatementHandler sh, Connection connection, Integer transactionTimeout) {
        if (!LogicDeleteContextHolder.isWithDeleted()) {
            return;
        }
        PluginUtils.MPStatementHandler mpSh = PluginUtils.mpStatementHandler(sh);
        BoundSql boundSql = sh.getBoundSql();
        if (boundSql == null) {
            return;
        }
        String originalSql = mpSh.mPBoundSql().sql();
        if (LogicDeleteContextHolder.isAlreadyProcessed(boundSql, originalSql)) {
            return;
        }
        String transformedSql = stripLogicDeleteFromSql(originalSql, targetColumns);
        if (!originalSql.equals(transformedSql)) {
            mpSh.mPBoundSql().sql(transformedSql);
        }
        LogicDeleteContextHolder.markProcessed(boundSql, transformedSql);
    }

    private void processBoundSql(BoundSql boundSql) {
        PluginUtils.MPBoundSql mpBs = PluginUtils.mpBoundSql(boundSql);
        String originalSql = mpBs.sql();
        if (LogicDeleteContextHolder.isAlreadyProcessed(boundSql, originalSql)) {
            return;
        }
        String transformedSql = stripLogicDeleteFromSql(originalSql, targetColumns);
        if (!originalSql.equals(transformedSql)) {
            mpBs.sql(transformedSql);
        }
        LogicDeleteContextHolder.markProcessed(boundSql, transformedSql);
    }

    /**
     * 基于 JSqlParser 5.4 AST 递归剥离 SQL 语句中的逻辑未删除合取条件（支持 UNION / CTE / 子查询 / JOIN ON / UPDATE）
     *
     * @param sql           原始 SQL
     * @param targetColumns 逻辑删除列名集合（小写）
     * @return 剥离后的 SQL
     */
    public static String stripLogicDeleteFromSql(String sql, Set<String> targetColumns) {
        if (sql == null || sql.isBlank() || targetColumns == null || targetColumns.isEmpty()) {
            return sql;
        }
        if (!containsAnyTargetColumn(sql, targetColumns)) {
            return sql;
        }
        try {
            Statement statement = CCJSqlParserUtil.parse(sql);
            boolean modified = false;

            if (statement instanceof Select select) {
                modified = processSelect(select, targetColumns);
            } else if (statement instanceof Update update) {
                if (update.getWithItemsList() != null) {
                    for (WithItem withItem : update.getWithItemsList()) {
                        if (withItem != null && withItem.getSelect() != null) {
                            modified |= processSelect(withItem.getSelect(), targetColumns);
                        }
                    }
                }
                if (update.getWhere() != null) {
                    RewriteResult rewritten = removeLogicDeleteTracked(update.getWhere(), targetColumns);
                    if (rewritten.modified()) {
                        update.setWhere(rewritten.expression());
                        modified = true;
                    }
                }
            }

            return modified ? statement.toString() : sql;
        } catch (Exception ex) {
            log.warn("JSqlParser 解析或改写 SQL 逻辑删除条件失败，降级保持原 SQL: [{}]", ex.getMessage());
            return sql;
        }
    }

    /**
     * 从 WHERE / JOIN ON 表达式树中递归移除逻辑未删除等值条件（形如 deleted = 0）
     * <p>
     * 严守逻辑等价不变量：仅剥离顶层与 {@link AndExpression} 合取分支及纯括号包裹的节点；
     * 遇到 {@link OrExpression} 或 {@link NotExpression} 时绝不剥离其逻辑删除原子，但会继续向其内嵌子查询递归穿透。
     * </p>
     *
     * @param expression    原始表达式
     * @param targetColumns 逻辑删除目标字段集合
     * @return 移除后的表达式，若被完全移除则返回 null
     */
    public static Expression removeLogicDelete(Expression expression, Set<String> targetColumns) {
        return removeLogicDeleteTracked(expression, targetColumns).expression();
    }

    private static RewriteResult removeLogicDeleteTracked(Expression expression, Set<String> targetColumns) {
        if (expression == null) {
            return new RewriteResult(null, false);
        }

        // 1. 当前节点为逻辑未删除等值条件 -> 剔除
        if (isLogicNotDeleteEquals(expression, targetColumns)) {
            return new RewriteResult(null, true);
        }

        // 2. AndExpression：递归剥离左右合取分支
        if (expression instanceof AndExpression andExpr) {
            RewriteResult left = removeLogicDeleteTracked(andExpr.getLeftExpression(), targetColumns);
            RewriteResult right = removeLogicDeleteTracked(andExpr.getRightExpression(), targetColumns);
            boolean changed = left.modified() || right.modified();
            if (!changed) {
                return new RewriteResult(andExpr, false);
            }
            if (left.expression() == null && right.expression() == null) {
                return new RewriteResult(null, true);
            }
            if (left.expression() == null) {
                return new RewriteResult(right.expression(), true);
            }
            if (right.expression() == null) {
                return new RewriteResult(left.expression(), true);
            }
            andExpr.setLeftExpression(left.expression());
            andExpr.setRightExpression(right.expression());
            return new RewriteResult(andExpr, true);
        }

        // 3. JSqlParser 5.4 括号节点 ParenthesedExpressionList：仅单子表达式括号可向内剥离
        if (expression instanceof ParenthesedExpressionList<?> parenthesed && parenthesed.size() == 1) {
            RewriteResult inner = removeLogicDeleteTracked(parenthesed.get(0), targetColumns);
            if (!inner.modified()) {
                return new RewriteResult(parenthesed, false);
            }
            if (inner.expression() == null) {
                return new RewriteResult(null, true);
            }
            return new RewriteResult(new ParenthesedExpressionList<>(inner.expression()), true);
        }

        // 4. OrExpression / NotExpression：严禁剥离其顶层析取/否定分支中的 deleted=0，仅向下穿透内嵌子查询
        if (expression instanceof OrExpression orExpr) {
            boolean subChanged = processSubqueriesInExpression(orExpr.getLeftExpression(), targetColumns)
                    | processSubqueriesInExpression(orExpr.getRightExpression(), targetColumns);
            return new RewriteResult(orExpr, subChanged);
        }
        if (expression instanceof NotExpression notExpr) {
            boolean subChanged = processSubqueriesInExpression(notExpr.getExpression(), targetColumns);
            return new RewriteResult(notExpr, subChanged);
        }

        // 5. 其他表达式（IN (SELECT ...) / EXISTS (SELECT ...) 等）：递归处理内嵌子查询
        boolean subChanged = processSubqueriesInExpression(expression, targetColumns);
        return new RewriteResult(expression, subChanged);
    }

    private record RewriteResult(Expression expression, boolean modified) {
    }

    private static boolean processSelect(Select select, Set<String> targetColumns) {
        if (select == null) {
            return false;
        }
        boolean modified = false;
        if (select.getWithItemsList() != null) {
            for (WithItem withItem : select.getWithItemsList()) {
                if (withItem != null && withItem.getSelect() != null) {
                    modified |= processSelect(withItem.getSelect(), targetColumns);
                }
            }
        }
        if (select instanceof PlainSelect plainSelect) {
            modified |= processPlainSelect(plainSelect, targetColumns);
        } else if (select instanceof SetOperationList setOpList) {
            if (setOpList.getSelects() != null) {
                for (Select sub : setOpList.getSelects()) {
                    modified |= processSelect(sub, targetColumns);
                }
            }
        } else if (select instanceof ParenthesedSelect parenthesedSelect) {
            modified |= processSelect(parenthesedSelect.getSelect(), targetColumns);
        }
        return modified;
    }

    private static boolean processPlainSelect(PlainSelect plainSelect, Set<String> targetColumns) {
        if (plainSelect == null) {
            return false;
        }
        boolean modified = false;

        // 1. FROM 子查询穿透
        modified |= processFromItem(plainSelect.getFromItem(), targetColumns);

        // 2. JOIN 子查询与 JOIN ON 条件穿透
        if (plainSelect.getJoins() != null) {
            for (Join join : plainSelect.getJoins()) {
                if (join == null) {
                    continue;
                }
                modified |= processFromItem(join.getFromItem(), targetColumns);
                Collection<Expression> onExprs = join.getOnExpressions();
                if (onExprs != null && !onExprs.isEmpty()) {
                    List<Expression> rewrittenOns = new ArrayList<>(onExprs.size());
                    boolean joinModified = false;
                    for (Expression onExpr : onExprs) {
                        RewriteResult stripped = removeLogicDeleteTracked(onExpr, targetColumns);
                        if (stripped.modified()) {
                            joinModified = true;
                        }
                        if (stripped.expression() != null) {
                            rewrittenOns.add(stripped.expression());
                        }
                    }
                    if (joinModified) {
                        join.setOnExpressions(rewrittenOns);
                        modified = true;
                    }
                }
            }
        }

        // 3. WHERE 子句穿透
        if (plainSelect.getWhere() != null) {
            RewriteResult rewritten = removeLogicDeleteTracked(plainSelect.getWhere(), targetColumns);
            if (rewritten.modified()) {
                plainSelect.setWhere(rewritten.expression());
                modified = true;
            }
        }
        return modified;
    }

    private static boolean processFromItem(FromItem fromItem, Set<String> targetColumns) {
        if (fromItem instanceof ParenthesedSelect parenthesedSelect) {
            return processSelect(parenthesedSelect.getSelect(), targetColumns);
        }
        if (fromItem instanceof Select subSelect) {
            return processSelect(subSelect, targetColumns);
        }
        return false;
    }

    private static boolean processSubqueriesInExpression(Expression expression, Set<String> targetColumns) {
        if (expression == null) {
            return false;
        }
        if (expression instanceof ParenthesedSelect parenthesedSelect) {
            return processSelect(parenthesedSelect.getSelect(), targetColumns);
        }
        if (expression instanceof Select subSelect) {
            return processSelect(subSelect, targetColumns);
        }
        if (expression instanceof ExistsExpression exists) {
            return processSubqueriesInExpression(exists.getRightExpression(), targetColumns);
        }
        if (expression instanceof InExpression inExpr) {
            return processSubqueriesInExpression(inExpr.getRightExpression(), targetColumns);
        }
        if (expression instanceof AndExpression andExpr) {
            return processSubqueriesInExpression(andExpr.getLeftExpression(), targetColumns)
                    | processSubqueriesInExpression(andExpr.getRightExpression(), targetColumns);
        }
        if (expression instanceof OrExpression orExpr) {
            return processSubqueriesInExpression(orExpr.getLeftExpression(), targetColumns)
                    | processSubqueriesInExpression(orExpr.getRightExpression(), targetColumns);
        }
        if (expression instanceof NotExpression notExpr) {
            return processSubqueriesInExpression(notExpr.getExpression(), targetColumns);
        }
        if (expression instanceof ParenthesedExpressionList<?> list) {
            boolean modified = false;
            for (Expression item : list) {
                modified |= processSubqueriesInExpression(item, targetColumns);
            }
            return modified;
        }
        if (expression instanceof EqualsTo eq) {
            return processSubqueriesInExpression(eq.getLeftExpression(), targetColumns)
                    | processSubqueriesInExpression(eq.getRightExpression(), targetColumns);
        }
        return false;
    }

    private static boolean containsAnyTargetColumn(String sql, Set<String> targetColumns) {
        String lower = sql.toLowerCase(Locale.ROOT);
        for (String col : targetColumns) {
            if (col != null && !col.isEmpty() && lower.contains(col)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isLogicNotDeleteEquals(Expression expression, Set<String> targetColumns) {
        if (expression instanceof EqualsTo equalsTo) {
            Expression left = equalsTo.getLeftExpression();
            Expression right = equalsTo.getRightExpression();
            if (isTargetColumn(left, targetColumns) && isNotDeleteValue(right)) {
                return true;
            }
            if (isTargetColumn(right, targetColumns) && isNotDeleteValue(left)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTargetColumn(Expression expr, Set<String> targetColumns) {
        if (expr instanceof Column col) {
            String columnName = col.getColumnName();
            if (columnName != null) {
                return targetColumns.contains(cleanIdentifier(columnName).toLowerCase(Locale.ROOT));
            }
        }
        return false;
    }

    private static String cleanIdentifier(String name) {
        return name.replace("`", "")
                .replace("\"", "")
                .replace("[", "")
                .replace("]", "")
                .trim();
    }

    private static boolean isNotDeleteValue(Expression expr) {
        if (expr instanceof LongValue lv) {
            return lv.getValue() == 0;
        }
        if (expr instanceof StringValue sv) {
            return "0".equals(sv.getValue()) || "false".equalsIgnoreCase(sv.getValue());
        }
        String text = expr.toString().replace("'", "").replace("\"", "").trim();
        return "0".equals(text) || "false".equalsIgnoreCase(text);
    }
}
