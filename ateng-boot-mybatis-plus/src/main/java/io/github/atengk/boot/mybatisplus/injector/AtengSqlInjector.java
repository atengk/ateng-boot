package io.github.atengk.boot.mybatisplus.injector;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.core.injector.AbstractMethod;
import com.baomidou.mybatisplus.core.injector.DefaultSqlInjector;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.mapper.Mapper;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import com.baomidou.mybatisplus.core.toolkit.ReflectionKit;
import com.baomidou.mybatisplus.extension.injector.methods.InsertBatchSomeColumn;
import io.github.atengk.boot.mybatisplus.enums.MysqlStreamingMode;
import io.github.atengk.boot.mybatisplus.injector.methods.DeletePhysically;
import io.github.atengk.boot.mybatisplus.injector.methods.DeletePhysicallyBatchByIds;
import io.github.atengk.boot.mybatisplus.injector.methods.DeletePhysicallyById;
import io.github.atengk.boot.mybatisplus.injector.methods.SelectCursor;
import io.github.atengk.boot.mybatisplus.injector.methods.UpdateBatchSomeColumn;
import io.github.atengk.boot.mybatisplus.injector.methods.UpsertBatchSomeColumn;
import io.github.atengk.boot.mybatisplus.mapper.AtengBaseMapper;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.mapping.SqlSource;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.apache.ibatis.session.Configuration;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 增强型全局 SQL 注入器
 * <p>
 * 继承 MyBatis-Plus {@link DefaultSqlInjector}，仅面向继承 {@link AtengBaseMapper} 的业务 Mapper（或非 {@link BaseMapper} 的兼容场景）
 * 挂载 {@link InsertBatchSomeColumn}、{@link UpsertBatchSomeColumn}、{@link UpdateBatchSomeColumn}、{@link SelectCursor}
 * 与原生物理硬删除方法，避免向仅继承原生 {@link BaseMapper} 的第三方或外部 Mapper 注入冗余 {@link MappedStatement}。
 * 同时自动排除逻辑删除字段、仅插入审计字段与受保护的租户归属列，并联动流式游标驱动自适应策略与 MySQL 8 行别名语法。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-16
 */
public class AtengSqlInjector extends DefaultSqlInjector {

    private static final Set<String> LOGIC_DELETE_METHOD_NAMES = Set.of(
            "delete", "deleteByMap", "deleteById", "deleteByIds", "deleteBatchIds"
    );

    private static final Pattern WHERE_BOUNDARY_PATTERN = Pattern.compile("(?i)\\s+WHERE\\s+");

    private final DbType dbType;
    private final MybatisPlusProperties properties;

    public AtengSqlInjector() {
        this(null, null);
    }

    public AtengSqlInjector(DbType dbType) {
        this(dbType, null);
    }

    /**
     * 使用显式方言与全量模块配置构造增强型全局 SQL 注入器
     *
     * @param dbType     显式指定的数据库方言（可为 null，由注入器自动探测）
     * @param properties 模块强类型配置（可为 null，缺省使用安全默认值）
     */
    public AtengSqlInjector(DbType dbType, MybatisPlusProperties properties) {
        this.dbType = dbType;
        this.properties = properties;
    }

    @Override
    public List<AbstractMethod> getMethodList(Configuration configuration, Class<?> mapperClass, TableInfo tableInfo) {
        List<AbstractMethod> methodList = super.getMethodList(configuration, mapperClass, tableInfo);
        if (!shouldInjectAtengMethods(mapperClass)) {
            return methodList;
        }

        Set<String> excludedUpdateColumns = resolveExcludedUpdateColumns();
        boolean mysqlUpsertUseAlias = properties != null && properties.getBatch() != null
                && properties.getBatch().isMysqlUpsertUseAlias();
        int cursorFetchSize = (properties != null && properties.getStreaming() != null)
                ? properties.getStreaming().getFetchSize()
                : SelectCursor.DEFAULT_FETCH_SIZE;
        MysqlStreamingMode mysqlStreamingMode = (properties != null && properties.getStreaming() != null)
                ? properties.getStreaming().getMysqlStreamingMode()
                : MysqlStreamingMode.AUTO;

        // 1. 挂载原生多值批量插入方法：INSERT INTO table (col1, col2) VALUES (...), (...)
        methodList.add(new InsertBatchSomeColumn(field -> !field.isLogicDelete()));
        // 2. 挂载原生多方言多值批量 Upsert 方法：支持 MySQL/PostgreSQL/SQLite 并阻断非支持方言
        methodList.add(new UpsertBatchSomeColumn(field -> !field.isLogicDelete(), dbType)
                .setMysqlUpsertUseAlias(mysqlUpsertUseAlias)
                .setExcludedUpdateColumns(excludedUpdateColumns));
        // 3. 挂载原生单条多值 CASE WHEN 批量更新方法：自动去重并按主键升序排序防死锁
        methodList.add(new UpdateBatchSomeColumn(field -> !field.isLogicDelete())
                .setExcludedUpdateColumns(excludedUpdateColumns));
        // 4. 挂载原生受管游标查询方法：无反射构建并支持 MySQL 流式自适应
        methodList.add(new SelectCursor(cursorFetchSize, mysqlStreamingMode));
        // 5. 挂载原生物理硬删除方法（按主键）：DELETE FROM table WHERE id = #{id}
        methodList.add(new DeletePhysicallyById());
        // 6. 挂载原生物理硬删除方法（按主键集合）：DELETE FROM table WHERE id IN (...)
        methodList.add(new DeletePhysicallyBatchByIds());
        // 7. 挂载原生物理硬删除方法（按 Wrapper 条件）：DELETE FROM table <where> ...
        methodList.add(new DeletePhysically());
        return methodList;
    }

    /**
     * 判断目标 Mapper 是否应挂载 Ateng 扩展方法。
     * 仅继承 MyBatis-Plus 原生 {@link BaseMapper} 但未继承 {@link AtengBaseMapper} 的外部 Mapper 跳过扩展注入，
     * 避免污染第三方框架 Mapper 的 MappedStatement 缓存。
     */
    private static boolean shouldInjectAtengMethods(Class<?> mapperClass) {
        if (mapperClass == null) {
            return true;
        }
        if (AtengBaseMapper.class.isAssignableFrom(mapperClass)) {
            return true;
        }
        return !BaseMapper.class.isAssignableFrom(mapperClass);
    }

    /**
     * 解析批量更新 / Upsert 冲突更新时必须禁止修改的受保护列名集合（如多租户归属列）
     */
    private Set<String> resolveExcludedUpdateColumns() {
        if (properties == null || properties.getTenant() == null) {
            return Collections.emptySet();
        }
        MybatisPlusProperties.TenantProperties tenant = properties.getTenant();
        if (!tenant.isEnabled() || !tenant.isBlockTenantColumnUpdate()) {
            return Collections.emptySet();
        }
        String tenantCol = tenant.getColumn();
        if (tenantCol == null || tenantCol.isBlank()) {
            return Collections.emptySet();
        }
        return Set.of(tenantCol.trim());
    }

    @Override
    public void inspectInject(MapperBuilderAssistant builderAssistant, Class<?> mapperClass) {
        super.inspectInject(builderAssistant, mapperClass);
        rewriteCharSequenceLogicDeleteStatements(builderAssistant, mapperClass);
    }

    /**
     * 修正字符串/字符序列类型逻辑删除字段在 {@code delval = "id"} 占位语义下被 MyBatis-Plus 误加单引号的问题
     *
     * @param builderAssistant Mapper 构建助手
     * @param mapperClass      当前 Mapper 接口类
     */
    private void rewriteCharSequenceLogicDeleteStatements(MapperBuilderAssistant builderAssistant, Class<?> mapperClass) {
        if (builderAssistant == null || mapperClass == null) {
            return;
        }
        Class<?> modelClass = ReflectionKit.getSuperClassGenericType(mapperClass, Mapper.class, 0);
        if (modelClass == null) {
            return;
        }
        TableInfo tableInfo = TableInfoHelper.getTableInfo(modelClass);
        if (tableInfo == null || !tableInfo.isWithLogicDelete() || !tableInfo.havePK()) {
            return;
        }
        TableFieldInfo logicField = tableInfo.getLogicDeleteFieldInfo();
        if (logicField == null) {
            return;
        }
        String logicDeleteValue = logicField.getLogicDeleteValue();
        if (logicDeleteValue == null || logicDeleteValue.isBlank()) {
            return;
        }
        String keyColumn = tableInfo.getKeyColumn();
        String keyProperty = tableInfo.getKeyProperty();
        boolean isIdPlaceholder = "id".equalsIgnoreCase(logicDeleteValue)
                || logicDeleteValue.equals(keyColumn)
                || logicDeleteValue.equals(keyProperty);
        if (!isIdPlaceholder || keyColumn == null || keyColumn.isBlank()) {
            return;
        }

        Pattern setClausePattern;
        if (logicField.isCharSequence()) {
            // 字符型逻辑删除列：剥离被 MyBatis-Plus 误加的单引号（SET deleted = 'id' -> SET deleted=<keyColumn>）
            setClausePattern = Pattern.compile(
                    "(?<=^|[,\\s])" + Pattern.quote(logicField.getColumn()) + "\\s*=\\s*'" + Pattern.quote(logicDeleteValue) + "'"
            );
        } else if (!logicDeleteValue.equalsIgnoreCase(keyColumn)) {
            // 非字符型逻辑删除列且自定义主键列名（如 @TableId("order_id") 继承默认 delval="id"）：替换为真实主键列名
            setClausePattern = Pattern.compile(
                    "(?<=^|[,\\s])" + Pattern.quote(logicField.getColumn()) + "\\s*=\\s*" + Pattern.quote(logicDeleteValue) + "(?=$|[,\\s])"
            );
        } else {
            return;
        }

        Configuration configuration = builderAssistant.getConfiguration();
        String namespace = mapperClass.getName();
        String logicColumn = logicField.getColumn();
        String replacement = Matcher.quoteReplacement(logicColumn + "=" + keyColumn);

        for (String methodName : LOGIC_DELETE_METHOD_NAMES) {
            String statementId = namespace + "." + methodName;
            if (!configuration.hasStatement(statementId, false)) {
                continue;
            }
            MappedStatement ms = configuration.getMappedStatement(statementId, false);
            if (ms == null || ms.getSqlCommandType() != SqlCommandType.UPDATE) {
                continue;
            }
            SqlSource originalSqlSource = ms.getSqlSource();
            if (originalSqlSource != null && !(originalSqlSource instanceof LogicDeleteColumnPlaceholderSqlSource)) {
                SystemMetaObject.forObject(ms).setValue(
                        "sqlSource",
                        new LogicDeleteColumnPlaceholderSqlSource(originalSqlSource, setClausePattern, replacement)
                );
            }
        }
    }

    /**
     * 拦截 {@code SET} 子句并将被引号包裹的主键占位符还原为裸主键列名赋值
     */
    private static final class LogicDeleteColumnPlaceholderSqlSource implements SqlSource {

        private final SqlSource delegate;
        private final Pattern setClausePattern;
        private final String replacement;

        private LogicDeleteColumnPlaceholderSqlSource(SqlSource delegate, Pattern setClausePattern, String replacement) {
            this.delegate = delegate;
            this.setClausePattern = setClausePattern;
            this.replacement = replacement;
        }

        @Override
        public BoundSql getBoundSql(Object parameterObject) {
            BoundSql boundSql = delegate.getBoundSql(parameterObject);
            String originalSql = boundSql.getSql();
            if (originalSql == null || originalSql.isBlank()) {
                return boundSql;
            }
            String rewritten = rewriteSetClauseOnly(originalSql);
            if (!originalSql.equals(rewritten)) {
                PluginUtils.mpBoundSql(boundSql).sql(rewritten);
            }
            return boundSql;
        }

        private String rewriteSetClauseOnly(String sql) {
            Matcher whereMatcher = WHERE_BOUNDARY_PATTERN.matcher(sql);
            int whereIdx = whereMatcher.find() ? whereMatcher.start() : -1;
            String setPart = whereIdx >= 0 ? sql.substring(0, whereIdx) : sql;
            String wherePart = whereIdx >= 0 ? sql.substring(whereIdx) : "";

            String rewrittenSet = setClausePattern.matcher(setPart).replaceAll(replacement);
            if (rewrittenSet.equals(setPart)) {
                return sql;
            }
            return rewrittenSet + wherePart;
        }
    }

    /**
     * 判断字段是否为仅插入填充字段（如 create_time / create_by 或 FieldFill.INSERT）
     * 批量更新或冲突更新时不应覆盖此类审计字段
     *
     * @param field MyBatis-Plus 字段元数据信息
     * @return true 若为仅插入字段；否则 false
     */
    public static boolean isCreateOnlyField(com.baomidou.mybatisplus.core.metadata.TableFieldInfo field) {
        if (field == null) {
            return false;
        }
        if (field.getFieldFill() == com.baomidou.mybatisplus.annotation.FieldFill.INSERT) {
            return true;
        }
        String prop = field.getProperty();
        return "createTime".equalsIgnoreCase(prop) || "createBy".equalsIgnoreCase(prop) || "gmtCreate".equalsIgnoreCase(prop);
    }
}
