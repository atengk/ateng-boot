package io.github.atengk.boot.mybatisplus.injector.methods;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.injector.AbstractMethod;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.core.toolkit.sql.SqlInjectionUtils;
import com.baomidou.mybatisplus.core.toolkit.sql.SqlScriptUtils;
import com.baomidou.mybatisplus.extension.toolkit.JdbcUtils;
import io.github.atengk.boot.mybatisplus.annotation.ConflictKeys;
import io.github.atengk.boot.mybatisplus.injector.AtengSqlInjector;
import io.github.atengk.boot.mybatisplus.util.PessimisticLockUtil;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.apache.ibatis.executor.keygen.Jdbc3KeyGenerator;
import org.apache.ibatis.executor.keygen.KeyGenerator;
import org.apache.ibatis.executor.keygen.NoKeyGenerator;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlSource;
import org.apache.ibatis.session.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 原生多方言单条多值批量插入或原地冲突更新（Upsert）SQL 注入器节点
 * <p>
 * 自适应识别数据源数据库方言，并按数据源维度缓存探测结果（避免每个 Mapper 重复申请物理连接）：
 * <ul>
 *   <li><b>MySQL / MariaDB 方言</b>：默认生成 {@code ON DUPLICATE KEY UPDATE col = VALUES(col)}，
 *       开启 {@code mysqlUpsertUseAlias} 时生成 MySQL 8.0.20+ 行别名语法 {@code AS _ateng_new ON DUPLICATE KEY UPDATE col = _ateng_new.col}；</li>
 *   <li><b>PostgreSQL 家族 / SQLite 方言</b>：生成 {@code ON CONFLICT (conflict_cols) [WHERE partial_predicate] DO UPDATE SET col = EXCLUDED.col}；</li>
 *   <li><b>不支持方言（Oracle / 达梦 / SQL Server 等）</b>：运行时 Fail-Fast 抛出 {@link UnsupportedOperationException}，严禁静默输出非法语法。</li>
 * </ul>
 * 自动排除主键列、逻辑删除列、乐观锁版本号列、{@link FieldStrategy#NEVER} 更新策略列、仅插入审计列及受保护的多租户归属列。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Getter
@Setter
@Accessors(chain = true)
public class UpsertBatchSomeColumn extends AbstractMethod {

    private static final Logger log = LoggerFactory.getLogger(UpsertBatchSomeColumn.class);

    /**
     * 默认方法名
     */
    public static final String METHOD_NAME = "upsertBatchSomeColumn";

    /**
     * MySQL 8.0.20+ 行别名标识符
     */
    private static final String MYSQL_ROW_ALIAS = "_ateng_new";

    /**
     * 合法 SQL 列名标识符校验正则
     */
    private static final Pattern SAFE_SQL_IDENTIFIER = Pattern.compile("^[a-zA-Z_][a-zA-Z0-9_]{0,63}$");

    /**
     * 明确不支持 MySQL/PG 原生 Upsert 语法的数据库方言集合（运行时 Fail-Fast）
     */
    private static final Set<DbType> UNSUPPORTED_UPSERT_DIALECTS = EnumSet.of(
            DbType.ORACLE,
            DbType.ORACLE_12C,
            DbType.DM,
            DbType.SQL_SERVER,
            DbType.SQL_SERVER2005,
            DbType.DB2,
            DbType.DERBY,
            DbType.HSQL,
            DbType.CLICK_HOUSE,
            DbType.HIVE2,
            DbType.PRESTO,
            DbType.TRINO,
            DbType.DUCKDB
    );

    /**
     * 按数据源维度缓存启动期探测到的数据库方言（使用 WeakHashMap 防止测试或热重载场景下 DataSource GC 泄漏）
     */
    private static final WeakHashMap<DataSource, DbType> DATASOURCE_DBTYPE_CACHE = new WeakHashMap<>();
    private static final ReentrantLock CACHE_LOCK = new ReentrantLock();

    /**
     * 字段筛选条件（默认排除逻辑删除字段）
     */
    private Predicate<TableFieldInfo> predicate;

    /**
     * 显式指定的目标数据库方言（为空时由注入器根据 Configuration / DataSource 自动探测）
     */
    private DbType dbType;

    /**
     * MySQL 8.0.20+ 是否启用行别名语法（{@code AS _ateng_new}）替代已弃用的 {@code VALUES(col)}
     */
    private boolean mysqlUpsertUseAlias = false;

    /**
     * 冲突更新时必须排除的受保护列名集合（如多租户归属列 {@code tenant_id}）
     */
    private Set<String> excludedUpdateColumns = Collections.emptySet();

    public UpsertBatchSomeColumn() {
        this(field -> !field.isLogicDelete(), null);
    }

    public UpsertBatchSomeColumn(Predicate<TableFieldInfo> predicate) {
        this(predicate, null);
    }

    public UpsertBatchSomeColumn(DbType dbType) {
        this(field -> !field.isLogicDelete(), dbType);
    }

    public UpsertBatchSomeColumn(Predicate<TableFieldInfo> predicate, DbType dbType) {
        this(METHOD_NAME, predicate, dbType);
    }

    public UpsertBatchSomeColumn(String name, Predicate<TableFieldInfo> predicate, DbType dbType) {
        super(name);
        this.predicate = predicate != null ? predicate : (field -> !field.isLogicDelete());
        this.dbType = dbType;
    }

    /**
     * 设置冲突更新时必须排除的受保护列名集合
     *
     * @param excludedUpdateColumns 受保护列名集合
     * @return 当前注入器实例
     */
    public UpsertBatchSomeColumn setExcludedUpdateColumns(Set<String> excludedUpdateColumns) {
        this.excludedUpdateColumns = (excludedUpdateColumns == null || excludedUpdateColumns.isEmpty())
                ? Collections.emptySet()
                : Set.copyOf(excludedUpdateColumns);
        return this;
    }

    @Override
    public MappedStatement injectMappedStatement(Class<?> mapperClass, Class<?> modelClass, TableInfo tableInfo) {
        KeyGenerator keyGenerator = NoKeyGenerator.INSTANCE;
        List<TableFieldInfo> fieldList = tableInfo.getFieldList();

        // 1. 构建 INSERT 目标列 (col1, col2, ...) 与防御空列实体
        String insertSqlColumn = tableInfo.getKeyInsertSqlColumn(true, null, false)
                + this.filterTableFieldInfo(fieldList, predicate, TableFieldInfo::getInsertSqlColumn, EMPTY);
        String insertSqlProperty = tableInfo.getKeyInsertSqlProperty(true, ENTITY_DOT, false)
                + this.filterTableFieldInfo(fieldList, predicate, i -> i.getInsertSqlProperty(ENTITY_DOT), EMPTY);
        if (insertSqlColumn.isBlank() || insertSqlProperty.isBlank()) {
            log.debug("实体 [{}] 不存在可插入列，跳过注入 {} 方法", modelClass.getName(), methodName);
            return null;
        }
        String trimmedInsertCols = insertSqlColumn.endsWith(COMMA)
                ? insertSqlColumn.substring(0, insertSqlColumn.length() - 1)
                : insertSqlColumn;
        String trimmedInsertProps = insertSqlProperty.endsWith(COMMA)
                ? insertSqlProperty.substring(0, insertSqlProperty.length() - 1)
                : insertSqlProperty;
        String columnScript = LEFT_BRACKET + trimmedInsertCols + RIGHT_BRACKET;
        String propertyScript = LEFT_BRACKET + trimmedInsertProps + RIGHT_BRACKET;

        // 2. 构建 VALUES 批量循环脚本
        String valuesScript = SqlScriptUtils.convertForeach(propertyScript, "list", null, ENTITY, COMMA);

        String keyProperty = null;
        String keyColumn = null;
        if (tableInfo.havePK()) {
            if (tableInfo.getIdType() == IdType.AUTO) {
                keyGenerator = Jdbc3KeyGenerator.INSTANCE;
                keyProperty = tableInfo.getKeyProperty();
                keyColumn = SqlInjectionUtils.removeEscapeCharacter(tableInfo.getKeyColumn());
            } else if (tableInfo.getKeySequence() != null) {
                keyGenerator = TableInfoHelper.genKeyGenerator(this.methodName, tableInfo, builderAssistant);
                keyProperty = tableInfo.getKeyProperty();
                keyColumn = tableInfo.getKeyColumn();
            }
        }

        // 3. 预编译 MySQL 与 ON CONFLICT（PostgreSQL / SQLite）两套 SqlSource 委托，并记录启动期探测的默认方言
        DbType resolvedDbType = resolveDbType(configuration);
        String sqlPrefix = "<script>\nINSERT INTO " + tableInfo.getTableName() + " " + columnScript
                + " VALUES " + valuesScript + "\n";

        String firstInsertColumn = extractFirstColumnName(trimmedInsertCols);
        String mySqlClause = buildMySqlClause(tableInfo, fieldList, firstInsertColumn);
        SqlSource mySqlSource = super.createSqlSource(configuration, sqlPrefix + mySqlClause + "\n</script>", modelClass);

        SqlSource onConflictSqlSource = null;
        RuntimeException onConflictBuildException = null;
        try {
            String pgClause = buildPostgreSqlClause(modelClass, tableInfo, fieldList);
            onConflictSqlSource = super.createSqlSource(configuration, sqlPrefix + pgClause + "\n</script>", modelClass);
        } catch (IllegalStateException | IllegalArgumentException ex) {
            // 若启动探测主方言即为 ON CONFLICT 系，保持注入期快速失败语义；否则延迟至运行期路由时抛出
            if (isOnConflictDialect(resolvedDbType)) {
                throw ex;
            }
            onConflictBuildException = ex;
        }

        // 4. 封装动态方言路由 SqlSource 并注册 MappedStatement
        SqlSource dynamicSqlSource = new DialectRoutingSqlSource(
                resolvedDbType, mySqlSource, onConflictSqlSource, onConflictBuildException);
        return this.addInsertMappedStatement(mapperClass, modelClass, methodName, dynamicSqlSource, keyGenerator, keyProperty, keyColumn);
    }

    /**
     * 构建冲突更新 SQL 子句（区分 ON CONFLICT 系与 MySQL 系）
     *
     * @param targetDbType 数据库类型
     * @param modelClass   实体模型 Class
     * @param tableInfo    数据表反射元数据
     * @param fieldList    字段列表
     * @return 冲突子句 SQL 字符串
     */
    protected String buildDuplicateKeyClause(DbType targetDbType, Class<?> modelClass, TableInfo tableInfo, List<TableFieldInfo> fieldList) {
        if (isOnConflictDialect(targetDbType)) {
            return buildPostgreSqlClause(modelClass, tableInfo, fieldList);
        }
        return buildMySqlClause(tableInfo, fieldList, tableInfo.getKeyColumn());
    }

    private static boolean isPostgresFamily(DbType targetDbType) {
        return targetDbType == DbType.POSTGRE_SQL
                || targetDbType == DbType.KINGBASE_ES
                || targetDbType == DbType.OPENGAUSS
                || targetDbType == DbType.HIGH_GO
                || targetDbType == DbType.GAUSS
                || targetDbType == DbType.GAUSS_DB;
    }

    private static boolean isOnConflictDialect(DbType targetDbType) {
        return isPostgresFamily(targetDbType) || targetDbType == DbType.SQLITE;
    }

    private static boolean isUnsupportedUpsertDialect(DbType targetDbType) {
        return targetDbType != null && UNSUPPORTED_UPSERT_DIALECTS.contains(targetDbType);
    }

    /**
     * 运行时多方言动态路由 SqlSource 包装器
     * <p>
     * 优先实时读取 {@link PessimisticLockUtil#getDbType()}，缺省回退至启动期探测的默认方言；
     * 特别保护 H2 兼容模式（当运行期全局标记为 {@code H2} 而启动探测识别为 {@code POSTGRE_SQL}/{@code MYSQL} 模式时，保持兼容模式方言不被覆盖），
     * 并对 Oracle / 达梦 / SQL Server 等非原生支持方言执行快速失败阻断。
     * </p>
     */
    private static final class DialectRoutingSqlSource implements SqlSource {

        private final DbType defaultDbType;
        private final SqlSource mySqlSource;
        private final SqlSource onConflictSqlSource;
        private final RuntimeException onConflictBuildException;

        private DialectRoutingSqlSource(
                DbType defaultDbType,
                SqlSource mySqlSource,
                SqlSource onConflictSqlSource,
                RuntimeException onConflictBuildException) {
            this.defaultDbType = defaultDbType != null ? defaultDbType : DbType.MYSQL;
            this.mySqlSource = mySqlSource;
            this.onConflictSqlSource = onConflictSqlSource;
            this.onConflictBuildException = onConflictBuildException;
        }

        @Override
        public BoundSql getBoundSql(Object parameterObject) {
            DbType runtimeDbType = PessimisticLockUtil.getDbType();
            DbType effectiveDbType;
            if (runtimeDbType == null) {
                effectiveDbType = defaultDbType;
            } else if (runtimeDbType == DbType.H2
                    && (isPostgresFamily(defaultDbType) || defaultDbType == DbType.MYSQL)) {
                // H2 内存库显式开启了 MODE=PostgreSQL 或 MODE=MySQL 时，不因全局 DbType.H2 覆盖兼容语法
                effectiveDbType = defaultDbType;
            } else {
                effectiveDbType = runtimeDbType;
            }

            if (isUnsupportedUpsertDialect(effectiveDbType)) {
                throw new UnsupportedOperationException(
                        "当前数据库方言 [" + effectiveDbType + "] 不支持 MySQL/PostgreSQL 原生批量 Upsert 语法，请改用显式 MERGE INTO 或分步读写策略");
            }
            if (isOnConflictDialect(effectiveDbType)) {
                if (onConflictSqlSource == null) {
                    throw onConflictBuildException != null
                            ? onConflictBuildException
                            : new IllegalStateException("ON CONFLICT Upsert SqlSource 未完成初始化");
                }
                return onConflictSqlSource.getBoundSql(parameterObject);
            }
            return mySqlSource.getBoundSql(parameterObject);
        }
    }

    /**
     * 构建 MySQL / MariaDB {@code ON DUPLICATE KEY UPDATE} 子句
     */
    private String buildMySqlClause(TableInfo tableInfo, List<TableFieldInfo> fieldList, String fallbackColumn) {
        String pkColumn = tableInfo.getKeyColumn();
        String normalizedPk = normalizeIdentifier(pkColumn);
        Set<String> normalizedExcluded = normalizeExcludedColumns();

        List<TableFieldInfo> updateFields = fieldList.stream()
                .filter(f -> isUpdatableField(f, normalizedPk, normalizedExcluded))
                .toList();

        if (updateFields.isEmpty()) {
            String safeCol = (pkColumn != null && !pkColumn.isBlank()) ? pkColumn : fallbackColumn;
            if (safeCol == null || safeCol.isBlank()) {
                throw new IllegalStateException("表 [" + tableInfo.getTableName() + "] 缺少有效列，无法构建 ON DUPLICATE KEY UPDATE 子句");
            }
            return "ON DUPLICATE KEY UPDATE " + safeCol + " = " + safeCol;
        }

        if (mysqlUpsertUseAlias) {
            String setClause = updateFields.stream()
                    .map(f -> f.getColumn() + " = " + MYSQL_ROW_ALIAS + "." + f.getColumn())
                    .collect(Collectors.joining(", "));
            return "AS " + MYSQL_ROW_ALIAS + " ON DUPLICATE KEY UPDATE " + setClause;
        }

        String setClause = updateFields.stream()
                .map(f -> f.getColumn() + " = VALUES(" + f.getColumn() + ")")
                .collect(Collectors.joining(", "));
        return "ON DUPLICATE KEY UPDATE " + setClause;
    }

    /**
     * 构建 PostgreSQL / SQLite {@code ON CONFLICT (conflict_cols) [WHERE ...] DO UPDATE SET} 子句
     */
    private String buildPostgreSqlClause(Class<?> modelClass, TableInfo tableInfo, List<TableFieldInfo> fieldList) {
        ConflictKeys conflictKeys = AnnotatedElementUtils.findMergedAnnotation(modelClass, ConflictKeys.class);
        List<String> conflictColumns = resolveConflictColumns(conflictKeys, modelClass, tableInfo, fieldList);
        String conflictTargets = String.join(", ", conflictColumns);
        String whereClause = resolveConflictWhereClause(conflictKeys, modelClass);

        Set<String> conflictColSet = new HashSet<>();
        for (String col : conflictColumns) {
            conflictColSet.add(normalizeIdentifier(col));
        }

        String pkColumn = tableInfo.getKeyColumn();
        String normalizedPk = normalizeIdentifier(pkColumn);
        Set<String> normalizedExcluded = normalizeExcludedColumns();

        List<TableFieldInfo> updateFields = fieldList.stream()
                .filter(f -> isUpdatableField(f, normalizedPk, normalizedExcluded)
                        && !conflictColSet.contains(normalizeIdentifier(f.getColumn())))
                .toList();

        String conflictHead = "ON CONFLICT (" + conflictTargets + ")" + whereClause;
        if (updateFields.isEmpty()) {
            return conflictHead + " DO NOTHING";
        }

        String setClause = updateFields.stream()
                .map(f -> f.getColumn() + " = EXCLUDED." + f.getColumn())
                .collect(Collectors.joining(", "));
        return conflictHead + " DO UPDATE SET " + setClause;
    }

    /**
     * 判断字段是否允许出现在冲突更新 SET 列表中
     */
    private boolean isUpdatableField(TableFieldInfo field, String normalizedPk, Set<String> normalizedExcluded) {
        if (!predicate.test(field)) {
            return false;
        }
        if (field.isLogicDelete() || field.isVersion() || field.getUpdateStrategy() == FieldStrategy.NEVER) {
            return false;
        }
        if (isCreateOnlyField(field)) {
            return false;
        }
        String normalizedCol = normalizeIdentifier(field.getColumn());
        if (normalizedPk != null && normalizedPk.equals(normalizedCol)) {
            return false;
        }
        return !normalizedExcluded.contains(normalizedCol);
    }

    private Set<String> normalizeExcludedColumns() {
        if (excludedUpdateColumns == null || excludedUpdateColumns.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> normalized = new HashSet<>(excludedUpdateColumns.size());
        for (String col : excludedUpdateColumns) {
            String key = normalizeIdentifier(col);
            if (key != null) {
                normalized.add(key);
            }
        }
        return normalized;
    }

    /**
     * 解析冲突列名（优先取 {@link ConflictKeys} 注解，自动映射属性名、去重并校验合法 SQL 标识符；缺省回退至主键列）
     */
    private List<String> resolveConflictColumns(
            ConflictKeys conflictKeys,
            Class<?> modelClass,
            TableInfo tableInfo,
            List<TableFieldInfo> fieldList) {
        LinkedHashSet<String> seenNormalized = new LinkedHashSet<>();
        List<String> columns = new ArrayList<>();
        if (conflictKeys != null && conflictKeys.value().length > 0) {
            for (String rawKey : conflictKeys.value()) {
                if (rawKey == null || rawKey.isBlank()) {
                    continue;
                }
                String key = rawKey.trim();
                String resolvedColumn = null;
                // 1. 优先匹配主键
                if (tableInfo.havePK() && isNameMatch(key, tableInfo.getKeyProperty(), tableInfo.getKeyColumn())) {
                    resolvedColumn = tableInfo.getKeyColumn();
                } else {
                    // 2. 匹配普通字段
                    for (TableFieldInfo field : fieldList) {
                        if (isNameMatch(key, field.getProperty(), field.getColumn())) {
                            resolvedColumn = field.getColumn();
                            break;
                        }
                    }
                }
                if (resolvedColumn == null) {
                    // 未命中实体元数据时严格校验标识符，阻断非法 SQL 片段注入
                    String stripped = stripQuotes(key);
                    if (!SAFE_SQL_IDENTIFIER.matcher(stripped).matches()) {
                        throw new IllegalArgumentException(
                                "实体 " + modelClass.getName() + " 的 @ConflictKeys 包含非法列名标识: " + rawKey);
                    }
                    resolvedColumn = key;
                }
                String normalized = normalizeIdentifier(resolvedColumn);
                if (seenNormalized.add(normalized)) {
                    columns.add(resolvedColumn);
                }
            }
        }

        if (columns.isEmpty()) {
            if (tableInfo.havePK()) {
                columns.add(tableInfo.getKeyColumn());
            } else {
                throw new IllegalStateException(
                        "实体 " + modelClass.getName() + " 未配置主键且未标注 @ConflictKeys，无法在 ON CONFLICT 方言下生成冲突更新子句");
            }
        }
        return columns;
    }

    /**
     * 解析并校验 {@link ConflictKeys#where()} 部分唯一索引谓词
     */
    private String resolveConflictWhereClause(ConflictKeys conflictKeys, Class<?> modelClass) {
        if (conflictKeys == null || conflictKeys.where() == null || conflictKeys.where().isBlank()) {
            return "";
        }
        String predicateSql = conflictKeys.where().trim();
        if (predicateSql.contains(";") || predicateSql.contains("--")
                || predicateSql.contains("/*") || predicateSql.contains("*/")) {
            throw new IllegalArgumentException(
                    "实体 " + modelClass.getName() + " 的 @ConflictKeys(where=...) 包含非法 SQL 控制字符");
        }
        return " WHERE " + predicateSql;
    }

    /**
     * 归一化比对属性名或列名（自适应驼峰与下划线，如 user_id 与 userId）
     */
    private boolean isNameMatch(String target, String property, String column) {
        if (target.equalsIgnoreCase(property) || target.equalsIgnoreCase(column)) {
            return true;
        }
        String normalizedTarget = normalizeIdentifier(target);
        if (property != null && normalizedTarget.equals(normalizeIdentifier(property))) {
            return true;
        }
        return column != null && normalizedTarget.equals(normalizeIdentifier(column));
    }

    private static String normalizeIdentifier(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return stripQuotes(raw).replace("_", "").toLowerCase(Locale.ROOT);
    }

    private static String stripQuotes(String identifier) {
        String s = identifier.trim();
        if (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '`' && last == '`') || (first == '"' && last == '"') || (first == '[' && last == ']')) {
                return s.substring(1, s.length() - 1).trim();
            }
        }
        return s;
    }

    private static String extractFirstColumnName(String commaSeparatedColumns) {
        if (commaSeparatedColumns == null || commaSeparatedColumns.isBlank()) {
            return null;
        }
        int commaIdx = commaSeparatedColumns.indexOf(',');
        String first = (commaIdx >= 0 ? commaSeparatedColumns.substring(0, commaIdx) : commaSeparatedColumns).trim();
        return first.isBlank() ? null : first;
    }

    /**
     * 判断是否为仅插入填充字段（如 create_time / create_by），冲突更新时不应覆盖
     */
    private boolean isCreateOnlyField(TableFieldInfo field) {
        return AtengSqlInjector.isCreateOnlyField(field);
    }

    /**
     * 智能解析当前目标数据库方言（按 DataSource 维度缓存，避免多 Mapper 启动期重复建连）
     *
     * @param configuration MyBatis 配置实例
     * @return 解析后的 DbType
     */
    public DbType resolveDbType(Configuration configuration) {
        if (this.dbType != null) {
            return this.dbType;
        }

        if (configuration != null) {
            // 1. 优先读取 MyBatis configuration.databaseId
            String databaseId = configuration.getDatabaseId();
            if (databaseId != null && !databaseId.isBlank()) {
                DbType fromId = parseDatabaseId(databaseId);
                if (fromId != null) {
                    return fromId;
                }
            }

            // 2. 探测 DataSource JDBC URL / MetaData / H2 MODE（按 DataSource 引用缓存）
            if (configuration.getEnvironment() != null && configuration.getEnvironment().getDataSource() != null) {
                DataSource dataSource = configuration.getEnvironment().getDataSource();
                DbType cached = getCachedDbType(dataSource);
                if (cached != null) {
                    return cached;
                }
                DbType detected = probeDataSourceDbType(dataSource);
                if (detected != null) {
                    putCachedDbType(dataSource, detected);
                    return detected;
                }
            }
        }

        // 3. 兜底默认 MySQL
        return DbType.MYSQL;
    }

    private static DbType parseDatabaseId(String databaseId) {
        String id = databaseId.toLowerCase(Locale.ROOT);
        if (id.contains("mysql") || id.contains("mariadb")) {
            return DbType.MYSQL;
        }
        if (id.contains("postgre") || id.contains("pg") || id.contains("kingbase") || id.contains("opengauss")) {
            return DbType.POSTGRE_SQL;
        }
        if (id.contains("sqlite")) {
            return DbType.SQLITE;
        }
        if (id.contains("oracle")) {
            return DbType.ORACLE;
        }
        if (id.contains("sqlserver") || id.contains("mssql")) {
            return DbType.SQL_SERVER;
        }
        if (id.contains("dm") || id.contains("dameng")) {
            return DbType.DM;
        }
        return null;
    }

    private static DbType getCachedDbType(DataSource dataSource) {
        CACHE_LOCK.lock();
        try {
            return DATASOURCE_DBTYPE_CACHE.get(dataSource);
        } finally {
            CACHE_LOCK.unlock();
        }
    }

    private static void putCachedDbType(DataSource dataSource, DbType dbType) {
        CACHE_LOCK.lock();
        try {
            DATASOURCE_DBTYPE_CACHE.put(dataSource, dbType);
        } finally {
            CACHE_LOCK.unlock();
        }
    }

    private static DbType probeDataSourceDbType(DataSource dataSource) {
        try (Connection conn = dataSource.getConnection()) {
            String url = conn.getMetaData().getURL();
            String prodName = conn.getMetaData().getDatabaseProductName();
            if (url != null) {
                String lowerUrl = url.toLowerCase(Locale.ROOT);
                if (lowerUrl.contains("mode=postgresql") || lowerUrl.contains("mode=postgres")) {
                    return DbType.POSTGRE_SQL;
                }
                if (lowerUrl.contains("mode=mysql") || lowerUrl.contains("mode=mariadb")) {
                    return DbType.MYSQL;
                }
                DbType detected = JdbcUtils.getDbType(url);
                if (detected != null && detected != DbType.OTHER && detected != DbType.H2) {
                    return detected;
                }
            }

            if (prodName != null) {
                String lowerProd = prodName.toLowerCase(Locale.ROOT);
                if (lowerProd.contains("postgre") || lowerProd.contains("kingbase") || lowerProd.contains("opengauss")) {
                    return DbType.POSTGRE_SQL;
                }
                if (lowerProd.contains("mysql") || lowerProd.contains("mariadb")) {
                    return DbType.MYSQL;
                }
                if (lowerProd.contains("sqlite")) {
                    return DbType.SQLITE;
                }
                if (lowerProd.contains("oracle")) {
                    return DbType.ORACLE;
                }
                if (lowerProd.contains("sql server")) {
                    return DbType.SQL_SERVER;
                }
                if (lowerProd.contains("dm dbms")) {
                    return DbType.DM;
                }
                // 针对 H2 内存库探查兼容方言模式 (MODE)
                if (lowerProd.contains("h2")) {
                    DbType h2Mode = probeH2Mode(conn);
                    if (h2Mode != null) {
                        return h2Mode;
                    }
                    return DbType.H2;
                }
            }
        } catch (Exception ex) {
            log.debug("UpsertBatchSomeColumn 自动探测数据源方言失败，将回退默认方言: {}", ex.getMessage());
        }
        return null;
    }

    private static DbType probeH2Mode(Connection conn) {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT SETTING_VALUE FROM INFORMATION_SCHEMA.SETTINGS WHERE SETTING_NAME = 'MODE'")) {
            if (rs.next()) {
                String mode = rs.getString(1);
                if (mode != null) {
                    if (mode.equalsIgnoreCase("PostgreSQL")) {
                        return DbType.POSTGRE_SQL;
                    }
                    if (mode.equalsIgnoreCase("MySQL") || mode.equalsIgnoreCase("MariaDB")) {
                        return DbType.MYSQL;
                    }
                    if (mode.equalsIgnoreCase("Oracle")) {
                        return DbType.ORACLE;
                    }
                    if (mode.equalsIgnoreCase("MSSQLServer")) {
                        return DbType.SQL_SERVER;
                    }
                }
            }
        } catch (Exception ignored) {
            // H2 低版本或受限权限时安全降级
        }
        return null;
    }
}
