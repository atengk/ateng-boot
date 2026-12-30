package io.github.atengk.boot.mybatisplus.injector.methods;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.core.injector.AbstractMethod;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.toolkit.sql.SqlScriptUtils;
import io.github.atengk.boot.mybatisplus.injector.AtengSqlInjector;
import io.github.atengk.boot.mybatisplus.util.BatchUtil;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * 原生单条 CASE WHEN 多值批量更新 SQL 注入器节点
 * <p>
 * 编译生成标准高效的单条 CASE WHEN 批量更新 SQL 语法树：
 * <pre>{@code
 * UPDATE table_name
 * SET
 *   col1 = CASE id WHEN ? THEN ? ELSE col1 END,
 *   col2 = CASE id WHEN ? THEN ? ELSE col2 END
 * WHERE id IN (?, ?) [AND logic_delete = 0]
 * }</pre>
 * 具备以下企业级工程特性：
 * <ul>
 *   <li><b>多方言 ANSI SQL 兼容</b>：基于标准 {@code CASE WHEN ... ELSE ... END} 语法，兼容 MySQL、PostgreSQL、H2 等主流数据库；</li>
 *   <li><b>优雅跳过与安全字段过滤</b>：对无主键或无可更新列的关联表自动跳过注入（不中断应用启动）；自动排除主键列、逻辑删除列、
 *       乐观锁版本号列、{@link FieldStrategy#NEVER} 更新策略列、仅插入审计列以及受保护的多租户归属列；</li>
 *   <li><b>重复主键 Last-Write-Wins 去重与防死锁升序排序</b>：在 {@link SqlSource#getBoundSql(Object)} 前过滤 {@code null} 元素，
 *       对同主键重复记录以最后一次写入为准去重，并强制按主键升序排列杜绝跨事务死锁；</li>
 *   <li><b>全 null 属性安全阻断</b>：若批次内所有记录的可更新字段全部为 {@code null}，在执行 SQL 前直接快速失败，杜绝非法空 SET 语法。</li>
 * </ul>
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Getter
@Setter
@Accessors(chain = true)
public class UpdateBatchSomeColumn extends AbstractMethod {

    private static final Logger log = LoggerFactory.getLogger(UpdateBatchSomeColumn.class);

    /**
     * 默认方法名
     */
    public static final String METHOD_NAME = "updateBatchSomeColumn";

    /**
     * 校验生成的 UPDATE SQL 是否包含有效 SET 子句
     */
    private static final Pattern CONTAINS_SET_CLAUSE = Pattern.compile("(?is)\\bSET\\b");

    /**
     * 字段筛选条件（默认排除逻辑删除字段）
     */
    private Predicate<TableFieldInfo> predicate;

    /**
     * 批量更新时必须排除的受保护列名集合（如多租户归属列 {@code tenant_id}）
     */
    private Set<String> excludedUpdateColumns = Collections.emptySet();

    public UpdateBatchSomeColumn() {
        this(field -> !field.isLogicDelete());
    }

    public UpdateBatchSomeColumn(Predicate<TableFieldInfo> predicate) {
        this(METHOD_NAME, predicate);
    }

    public UpdateBatchSomeColumn(String name, Predicate<TableFieldInfo> predicate) {
        super(name);
        this.predicate = predicate != null ? predicate : (field -> !field.isLogicDelete());
    }

    /**
     * 设置批量更新时必须排除的受保护列名集合
     *
     * @param excludedUpdateColumns 受保护列名集合
     * @return 当前注入器实例
     */
    public UpdateBatchSomeColumn setExcludedUpdateColumns(Set<String> excludedUpdateColumns) {
        this.excludedUpdateColumns = (excludedUpdateColumns == null || excludedUpdateColumns.isEmpty())
                ? Collections.emptySet()
                : Set.copyOf(excludedUpdateColumns);
        return this;
    }

    @Override
    public MappedStatement injectMappedStatement(Class<?> mapperClass, Class<?> modelClass, TableInfo tableInfo) {
        if (!tableInfo.havePK()) {
            log.debug("实体 [{}] 未配置主键，跳过注入 {} 方法", modelClass.getName(), methodName);
            return null;
        }

        String pkColumn = tableInfo.getKeyColumn();
        String pkProperty = tableInfo.getKeyProperty();
        List<TableFieldInfo> fieldList = tableInfo.getFieldList();
        Set<String> normalizedExcluded = normalizeExcludedColumns();
        String normalizedPk = normalizeIdentifier(pkColumn);

        // 1. 过滤可更新字段：排除主键、逻辑删除、乐观锁版本、NEVER 更新策略、仅插入审计列及受保护列（如租户列）
        List<TableFieldInfo> updateFields = fieldList.stream()
                .filter(f -> predicate.test(f)
                        && !f.isLogicDelete()
                        && !f.isVersion()
                        && f.getFieldFill() != FieldFill.INSERT
                        && f.getUpdateStrategy() != FieldStrategy.NEVER
                        && !isCreateOnlyField(f)
                        && (normalizedPk == null || !normalizedPk.equals(normalizeIdentifier(f.getColumn())))
                        && !normalizedExcluded.contains(normalizeIdentifier(f.getColumn())))
                .toList();

        if (updateFields.isEmpty()) {
            log.debug("实体 [{}] 未包含可更新的有效字段，跳过注入 {} 方法", modelClass.getName(), methodName);
            return null;
        }

        // 2. 构建 CASE WHEN SET 语法树片段
        StringBuilder setScript = new StringBuilder("<trim prefix=\"SET\" suffixOverrides=\",\">\n");
        for (TableFieldInfo field : updateFields) {
            String column = field.getColumn();
            String property = field.getProperty();
            String el = field.getEl();
            setScript.append("  <trim prefix=\"").append(column).append(" = CASE ").append(pkColumn).append(" \" suffix=\"ELSE ").append(column).append(" END,\">\n");
            setScript.append("    <foreach collection=\"list\" item=\"item\">\n");
            setScript.append("      <if test=\"item.").append(property).append(" != null\">\n");
            setScript.append("        WHEN ").append(SqlScriptUtils.safeParam("item." + pkProperty)).append(" THEN ").append(SqlScriptUtils.safeParam("item." + el)).append("\n");
            setScript.append("      </if>\n");
            setScript.append("    </foreach>\n");
            setScript.append("  </trim>\n");
        }
        setScript.append("</trim>\n");

        // 3. 构建 WHERE pk IN (...) 条件片段（若有逻辑删除则追加逻辑未删除过滤）
        String whereInScript = "WHERE " + pkColumn + " IN\n"
                + "<foreach collection=\"list\" item=\"item\" open=\"(\" separator=\",\" close=\")\">\n"
                + "  " + SqlScriptUtils.safeParam("item." + pkProperty) + "\n"
                + "</foreach>\n";
        if (tableInfo.isWithLogicDelete()) {
            whereInScript += tableInfo.getLogicDeleteSql(true, true) + "\n";
        }

        // 4. 拼装完整脚本并注入挂载去重防死锁 SqlSource
        String sql = "<script>\nUPDATE " + tableInfo.getTableName() + "\n"
                + setScript
                + whereInScript
                + "</script>";

        SqlSource originalSqlSource = super.createSqlSource(configuration, sql, modelClass);
        SqlSource antiDeadlockSqlSource = new AntiDeadlockSqlSource(originalSqlSource, tableInfo);

        return this.addUpdateMappedStatement(mapperClass, modelClass, methodName, antiDeadlockSqlSource);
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

    private static String normalizeIdentifier(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String s = raw.trim();
        if (s.length() >= 2) {
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '`' && last == '`') || (first == '"' && last == '"') || (first == '[' && last == ']')) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        return s.replace("_", "").toLowerCase(Locale.ROOT);
    }

    /**
     * 判断是否为仅插入填充字段（如 create_time / create_by），批量更新时不应覆盖
     */
    private boolean isCreateOnlyField(TableFieldInfo field) {
        return AtengSqlInjector.isCreateOnlyField(field);
    }

    /**
     * 挂载防死锁主键升序排序、null 过滤、重复主键 Last-Write-Wins 去重与空 SET 防御的 SqlSource 包装器
     */
    public static class AntiDeadlockSqlSource implements SqlSource {
        private final SqlSource delegate;
        private final TableInfo tableInfo;

        public AntiDeadlockSqlSource(SqlSource delegate, TableInfo tableInfo) {
            this.delegate = delegate;
            this.tableInfo = tableInfo;
        }

        @Override
        public BoundSql getBoundSql(Object parameterObject) {
            Object effectiveParam = normalizeParameterObject(parameterObject, tableInfo);
            BoundSql boundSql = delegate.getBoundSql(effectiveParam);
            String sql = boundSql.getSql();
            if (sql == null || !CONTAINS_SET_CLAUSE.matcher(sql).find()) {
                throw new IllegalArgumentException(
                        "updateBatchSomeColumn 批次中不包含任何非 null 的可更新字段，已阻断生成非法空 SET UPDATE 语句");
            }
            return boundSql;
        }

        /**
         * 清洗、按主键 Last-Write-Wins 去重并按主键升序重排参数字典中的批量实体列表
         *
         * @param parameterObject MyBatis 参数对象
         * @param tableInfo       表元数据信息
         */
        public static void sortListIfPresent(Object parameterObject, TableInfo tableInfo) {
            normalizeParameterObject(parameterObject, tableInfo);
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        private static Object normalizeParameterObject(Object parameterObject, TableInfo tableInfo) {
            if (!(parameterObject instanceof Map map)) {
                return parameterObject;
            }
            Object rawList = map.get("list");
            if (!(rawList instanceof Collection<?> col) || col.isEmpty()) {
                return parameterObject;
            }
            List<Object> normalized = normalizeAndSort(col, tableInfo);
            if (normalized.isEmpty()) {
                throw new IllegalArgumentException("updateBatchSomeColumn 待更新实体列表不能为空或全为 null");
            }
            // 若入参为只读 Map（如 Collections.singletonMap / Map.of）且元素未改变，直接复用原对象；若需写回则安全拷贝可变副本
            if (col.size() == normalized.size() && sameOrder(col, normalized)) {
                return parameterObject;
            }
            try {
                map.put("list", normalized);
                if (map.containsKey("collection")) {
                    map.put("collection", normalized);
                }
                if (map.containsKey("param1")) {
                    map.put("param1", normalized);
                }
                return parameterObject;
            } catch (UnsupportedOperationException ex) {
                Map<Object, Object> copy = new LinkedHashMap<>(map);
                copy.put("list", normalized);
                if (copy.containsKey("collection")) {
                    copy.put("collection", normalized);
                }
                if (copy.containsKey("param1")) {
                    copy.put("param1", normalized);
                }
                return copy;
            }
        }

        private static boolean sameOrder(Collection<?> original, List<Object> normalized) {
            int i = 0;
            for (Object item : original) {
                if (item != normalized.get(i++)) {
                    return false;
                }
            }
            return true;
        }

        private static List<Object> normalizeAndSort(Collection<?> col, TableInfo tableInfo) {
            Map<Comparable<?>, Object> dedupById = new LinkedHashMap<>(col.size());
            List<Object> nullIdEntities = null;
            for (Object item : col) {
                if (item == null) {
                    continue;
                }
                Comparable<?> id = extractId(item, tableInfo);
                if (id == null) {
                    if (nullIdEntities == null) {
                        nullIdEntities = new ArrayList<>();
                    }
                    nullIdEntities.add(item);
                } else {
                    // Last-Write-Wins：同主键后出现记录覆盖先出现记录，避免 SQL CASE WHEN 首条短路丢弃新值
                    dedupById.put(id, item);
                }
            }

            List<Object> result = new ArrayList<>(dedupById.size() + (nullIdEntities != null ? nullIdEntities.size() : 0));
            if (nullIdEntities != null) {
                result.addAll(nullIdEntities);
            }
            result.addAll(dedupById.values());
            if (result.size() > 1) {
                result.sort((a, b) -> BatchUtil.compareIds(extractId(a, tableInfo), extractId(b, tableInfo)));
            }
            return result;
        }

        private static Comparable<?> extractId(Object entity, TableInfo tableInfo) {
            if (entity == null || tableInfo == null || !tableInfo.havePK()) {
                return null;
            }
            try {
                Object val = tableInfo.getPropertyValue(entity, tableInfo.getKeyProperty());
                if (val instanceof Comparable<?> c) {
                    return c;
                }
            } catch (Exception ignored) {
                // 实体反射读值失败时返回 null
            }
            return null;
        }
    }
}
