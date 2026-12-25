package io.github.atengk.boot.mybatisplus.dynamicquery;

import io.github.atengk.boot.mybatisplus.util.PersistenceJsonSupport;
import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 外部/XML 动态 SQL 的 AST 投影解析引擎
 * 依托 JSqlParser 静态提取 SELECT 列表中的别名与底层物理列/表达式映射字典，并进行有界内存快照缓存，
 * 支持标准 JOIN、CTE（WITH）与集合查询（UNION / UNION ALL）的别名自愈抹平，使前端传输边界与 VO 保持纯 POJO 零注解解耦。
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Slf4j
public final class DynamicSqlProjectionResolver {

    /**
     * 投影缓存最大容量上限（防高基数临时 SQL 引发堆内存无界增长）
     */
    private static final int MAX_CACHE_SIZE = 4096;

    /**
     * 聚合函数与窗口函数特征匹配正则（用于 WHERE 子句前置拦截，防止生成非法的 WHERE COUNT(...) 语法错误）
     */
    private static final Pattern AGGREGATE_OR_WINDOW_PATTERN = Pattern.compile(
            "(?i)(?:^|[^a-zA-Z0-9_])(?:COUNT|SUM|AVG|MIN|MAX|GROUP_CONCAT|STRING_AGG|ARRAY_AGG|LISTAGG|STDDEV|VARIANCE)\\s*\\(|(?i)\\bOVER\\s*\\("
    );

    /**
     * 动态 SQL 中 {@code <where>...</where>} 块匹配正则（仅在完整 SQL 含孤立 AND 导致 AST 解析失败时兜底剔除）
     */
    private static final Pattern WHERE_TAG_BLOCK_PATTERN = Pattern.compile("(?is)<where\\b[^>]*>.*?</where>");

    /**
     * 投影映射字典有界缓存（ConcurrentHashMap 纳秒级快照）
     * key 为 statementId 或 SQL 文本
     */
    private static final Map<String, Map<String, String>> PROJECTION_CACHE = new ConcurrentHashMap<>();

    private DynamicSqlProjectionResolver() {
    }

    /**
     * 基于 SQL 文本静态分析 SELECT 投影并生成归一化属性映射字典（全自动有界快照缓存）
     *
     * @param sql 待解析的 SQL 语句
     * @return 归一化属性名至底层物理列或表达式的映射字典（不可变 Map）
     */
    public static Map<String, String> resolveProjections(String sql) {
        if (sql == null || sql.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        String key = sql.trim();
        Map<String, String> cached = PROJECTION_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        Map<String, String> parsed = parseSelectProjections(key);
        putBoundedCache(key, parsed);
        return parsed;
    }

    /**
     * 基于 StatementId 与 SQL 文本静态分析 SELECT 投影并生成归一化属性映射字典（以 StatementId 为主键缓存）
     *
     * @param statementId MyBatis Statement 唯一标识（优先作为缓存键）
     * @param sql         待解析的 SQL 语句
     * @return 归一化属性名至底层物理列或表达式的映射字典（不可变 Map）
     */
    public static Map<String, String> resolveProjections(String statementId, String sql) {
        if (statementId != null && !statementId.trim().isEmpty()) {
            String key = statementId.trim();
            Map<String, String> cached = PROJECTION_CACHE.get(key);
            if (cached != null) {
                return cached;
            }
            Map<String, String> parsed = parseSelectProjections(sql);
            putBoundedCache(key, parsed);
            return parsed;
        }
        return resolveProjections(sql);
    }

    /**
     * 刷新或更新目标 StatementId 的投影映射缓存（供动态 SQL 热替换即时生效）
     *
     * @param statementId 语句唯一标识
     * @param sql         最新的 SQL 脚本文本
     * @return 刷新后的投影映射字典
     */
    public static Map<String, String> refreshProjections(String statementId, String sql) {
        if (statementId == null || statementId.trim().isEmpty()) {
            return resolveProjections(sql);
        }
        Map<String, String> mapping = parseSelectProjections(sql);
        putBoundedCache(statementId.trim(), mapping);
        return mapping;
    }

    /**
     * 从全局缓存中精准移除指定 StatementId 的投影映射条目
     *
     * @param statementId 语句唯一标识
     */
    public static void invalidate(String statementId) {
        if (statementId != null && !statementId.trim().isEmpty()) {
            PROJECTION_CACHE.remove(statementId.trim());
        }
    }

    /**
     * 清空投影映射字典解析缓存（供动态脚本热加载或单元测试隔离）
     */
    public static void clearCache() {
        PROJECTION_CACHE.clear();
    }

    /**
     * 获取当前投影映射字典缓存容量
     *
     * @return 缓存中已解析的条目数量
     */
    public static int cacheSize() {
        return PROJECTION_CACHE.size();
    }

    /**
     * 判断 SQL 列表达式是否包含聚合函数或窗口函数（不可直接下推至 SQL WHERE 过滤子句）
     *
     * @param expression 解析出的物理列或表达式
     * @return true 表示包含聚合或窗口函数；false 表示普通列或标量表达式
     */
    public static boolean isAggregateOrWindowExpression(String expression) {
        if (expression == null || expression.isBlank()) {
            return false;
        }
        return AGGREGATE_OR_WINDOW_PATTERN.matcher(expression).find();
    }

    /**
     * 从投影映射字典中智能寻找目标属性匹配的底层物理列表达式
     * 支持驼峰、下划线、全小写等多种形态自愈匹配
     *
     * @param mapping  投影映射字典
     * @param property 目标属性名称（如 deptName 或 dept_name）
     * @return 底层物理列表达式（如 d.name），未命中时返回 null
     */
    public static String findColumn(Map<String, String> mapping, String property) {
        if (mapping == null || mapping.isEmpty() || property == null || property.trim().isEmpty()) {
            return null;
        }
        String prop = property.trim();
        // 1. 原始精确匹配
        String col = mapping.get(prop);
        if (col != null) {
            return col;
        }
        // 2. 全小写匹配
        col = mapping.get(prop.toLowerCase(Locale.ROOT));
        if (col != null) {
            return col;
        }
        // 3. 驼峰转下划线匹配
        String underline = camelToUnderline(prop);
        col = mapping.get(underline);
        if (col != null) {
            return col;
        }
        // 4. 下划线转驼峰匹配
        String camel = underlineToCamel(prop);
        col = mapping.get(camel);
        if (col != null) {
            return col;
        }
        // 5. 去除下划线小写匹配
        col = mapping.get(prop.replace("_", "").toLowerCase(Locale.ROOT));
        return col;
    }

    /**
     * 清洗待解析 SQL 中的 XML/MyBatis 动态标签及 #{...} / ${...} 占位符，以供 JSqlParser 纯粹语法解析。
     * <p>
     * 严格区分真实 XML 标签与 SQL 比较运算符（{@code <}、{@code <=}、{@code <>}、{@code >}），
     * 并保留 {@code <![CDATA[...]]>} 内部原始 SQL，杜绝正则误删 SQL 条件片段。
     * </p>
     *
     * @param sql 原始 SQL 或包含动态标签的脚本
     * @return 适合 JSqlParser 解析的纯净 SQL
     */
    public static String cleanSqlForAstParsing(String sql) {
        if (sql == null || sql.trim().isEmpty()) {
            return "";
        }
        // 1. 词法级剔除真实 XML 注释与标签，同时展开 CDATA 内部 SQL 并保留 SQL 比较符
        String cleaned = stripXmlTagsPreservingSqlOperators(sql);
        // 2. 还原常见 XML 比较实体（如 &lt; &gt; &amp;）以便 JSqlParser 识别
        cleaned = cleaned.replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
        // 3. 替换 #{...} 参数占位符为 0，使语法合法
        cleaned = cleaned.replaceAll("#\\{[^}]+\\}", "0");
        // 4. 移除 ${...} 动态拼接占位符（如 ${ew.customSqlSegment}）
        cleaned = cleaned.replaceAll("\\$\\{[^}]+\\}", " ");
        return cleaned.trim();
    }

    private static void putBoundedCache(String key, Map<String, String> value) {
        if (PROJECTION_CACHE.size() >= MAX_CACHE_SIZE && !PROJECTION_CACHE.containsKey(key)) {
            PROJECTION_CACHE.clear();
        }
        PROJECTION_CACHE.put(key, value);
    }

    /**
     * 词法级剥离 XML 注释与真实 XML 标签（仅匹配以字母或下划线开头的标签名，并感知属性值引号），
     * 完整保留 SQL 比较运算符（如 {@code a < 10 AND b > 5}）与 CDATA 内部文本。
     */
    private static String stripXmlTagsPreservingSqlOperators(String sql) {
        int len = sql.length();
        StringBuilder out = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            char ch = sql.charAt(i);
            if (ch == '<') {
                // 1. CDATA 块：保留内部 SQL 内容
                if (sql.startsWith("<![CDATA[", i)) {
                    int end = sql.indexOf("]]>", i + 9);
                    if (end >= 0) {
                        out.append(sql, i + 9, end);
                        i = end + 3;
                        continue;
                    }
                }
                // 2. XML 注释：剔除为空格
                if (sql.startsWith("<!--", i)) {
                    int end = sql.indexOf("-->", i + 4);
                    if (end >= 0) {
                        out.append(' ');
                        i = end + 3;
                        continue;
                    }
                }
                // 3. 真实 XML 标签（<tagName ...> 或 </tagName>）：仅在符合 XML 标签语法时剔除
                int tagEnd = findXmlTagEnd(sql, i);
                if (tagEnd > i) {
                    out.append(' ');
                    i = tagEnd + 1;
                    continue;
                }
            }
            out.append(ch);
            i++;
        }
        return out.toString();
    }

    private static int findXmlTagEnd(String text, int start) {
        int len = text.length();
        int idx = start + 1;
        if (idx >= len) {
            return -1;
        }
        if (text.charAt(idx) == '/') {
            idx++;
        }
        if (idx >= len || !isXmlNameStartChar(text.charAt(idx))) {
            return -1;
        }
        idx++;
        while (idx < len && isXmlNameChar(text.charAt(idx))) {
            idx++;
        }
        if (idx < len) {
            char afterName = text.charAt(idx);
            if (afterName != '>' && afterName != '/' && !Character.isWhitespace(afterName)) {
                return -1;
            }
        }
        char quote = 0;
        while (idx < len) {
            char c = text.charAt(idx);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                }
            } else {
                if (c == '"' || c == '\'') {
                    quote = c;
                } else if (c == '>') {
                    return idx;
                } else if (c == '<') {
                    return -1;
                }
            }
            idx++;
        }
        return -1;
    }

    private static boolean isXmlNameStartChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isXmlNameChar(char c) {
        return isXmlNameStartChar(c) || (c >= '0' && c <= '9') || c == '-' || c == ':' || c == '.';
    }

    /**
     * 依托 JSqlParser 深度分析 SQL 的 SELECT 投影（支持普通 SELECT、CTE WITH 与 UNION 集合查询）
     */
    private static Map<String, String> parseSelectProjections(String sql) {
        if (sql == null || sql.trim().isEmpty()) {
            return Collections.emptyMap();
        }
        Statement statement = tryParseStatement(sql);
        if (!(statement instanceof Select select)) {
            if (statement != null) {
                log.debug("SQL 语句不是 SELECT 查询，跳过投影解析: {}", sql);
            }
            return Collections.emptyMap();
        }
        PlainSelect plainSelect = extractFirstPlainSelect(select);
        if (plainSelect == null) {
            log.debug("SELECT 语句未包含标准 PlainSelect 结构，跳过投影解析: {}", sql);
            return Collections.emptyMap();
        }
        List<SelectItem<?>> selectItems = plainSelect.getSelectItems();
        if (selectItems == null || selectItems.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<String, String> mapping = new HashMap<>();
        for (SelectItem<?> item : selectItems) {
            if (item == null) {
                continue;
            }
            net.sf.jsqlparser.expression.Alias alias = item.getAlias();
            if (alias != null && alias.getName() != null && !alias.getName().trim().isEmpty()) {
                String aliasName = cleanIdentifier(alias.getName().trim());
                String exprStr = item.getExpression() != null ? item.getExpression().toString().trim() : aliasName;
                registerAliasVariants(mapping, aliasName, exprStr);
            } else if (item.getExpression() instanceof Column column) {
                String colName = cleanIdentifier(column.getColumnName());
                String exprStr = column.toString().trim();
                registerAliasVariants(mapping, colName, exprStr);
            }
        }
        return Collections.unmodifiableMap(mapping);
    }

    private static Statement tryParseStatement(String sql) {
        String sanitizedSql = cleanSqlForAstParsing(sql);
        try {
            return CCJSqlParserUtil.parse(sanitizedSql);
        } catch (Throwable primaryError) {
            // 当 XML 中包含 <where><if>AND ...</if></where> 且去标签后出现孤立 AND 导致解析失败时，
            // 尝试剔除 <where>...</where> 块后重新解析 SELECT 投影列
            if (WHERE_TAG_BLOCK_PATTERN.matcher(sql).find()) {
                try {
                    String withoutWhereTag = WHERE_TAG_BLOCK_PATTERN.matcher(sql).replaceAll(" ");
                    return CCJSqlParserUtil.parse(cleanSqlForAstParsing(withoutWhereTag));
                } catch (Throwable ignored) {
                }
            }
            log.warn("JSqlParser 解析 SQL 投影失败，安全回退为空映射: {}", primaryError.getMessage());
            return null;
        }
    }

    /**
     * 递归提取主查询（兼容普通 PlainSelect、CTE WITH 查询、ParenthesedSelect 及 UNION/UNION ALL 集合查询）
     */
    private static PlainSelect extractFirstPlainSelect(Select select) {
        if (select == null) {
            return null;
        }
        if (select instanceof PlainSelect plainSelect) {
            return plainSelect;
        }
        if (select instanceof SetOperationList setOpList) {
            List<Select> selects = setOpList.getSelects();
            if (selects != null && !selects.isEmpty()) {
                return extractFirstPlainSelect(selects.get(0));
            }
            return null;
        }
        if (select instanceof ParenthesedSelect parenthesedSelect) {
            return extractFirstPlainSelect(parenthesedSelect.getSelect());
        }
        try {
            return select.getPlainSelect();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 清理标识符两端的转义引号（如反引号、双引号、单引号或方括号）
     */
    private static String cleanIdentifier(String identifier) {
        if (identifier == null) {
            return "";
        }
        String trimmed = identifier.trim();
        if ((trimmed.startsWith("`") && trimmed.endsWith("`"))
                || (trimmed.startsWith("\"") && trimmed.endsWith("\""))
                || (trimmed.startsWith("'") && trimmed.endsWith("'"))
                || (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
            return trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed;
    }

    /**
     * 注册别名/属性名称的各种变体（驼峰、下划线、全小写等）到映射表
     */
    private static void registerAliasVariants(Map<String, String> mapping, String name, String expr) {
        if (name == null || name.isEmpty() || expr == null || expr.isEmpty()) {
            return;
        }
        mapping.put(name, expr);
        mapping.put(name.toLowerCase(Locale.ROOT), expr);

        String camel = underlineToCamel(name);
        mapping.put(camel, expr);
        mapping.put(camel.toLowerCase(Locale.ROOT), expr);

        String underline = camelToUnderline(name);
        mapping.put(underline, expr);
        mapping.put(underline.toLowerCase(Locale.ROOT), expr);

        // 去下划线全小写
        mapping.put(name.replace("_", "").toLowerCase(Locale.ROOT), expr);
    }

    /**
     * 驼峰转下划线（纯原生零臃肿）
     */
    public static String camelToUnderline(String param) {
        if (param == null || param.isEmpty()) {
            return "";
        }
        int len = param.length();
        StringBuilder sb = new StringBuilder(len + 5);
        for (int i = 0; i < len; i++) {
            char c = param.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0 && param.charAt(i - 1) != '_') {
                    sb.append('_');
                }
                sb.append(Character.toLowerCase(c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 下划线转驼峰（纯原生零臃肿）
     */
    public static String underlineToCamel(String param) {
        if (param == null || param.isEmpty()) {
            return "";
        }
        String temp = param.toLowerCase(Locale.ROOT);
        int len = temp.length();
        StringBuilder sb = new StringBuilder(len);
        boolean upperCase = false;
        for (int i = 0; i < len; i++) {
            char c = temp.charAt(i);
            if (c == '_') {
                upperCase = true;
            } else {
                if (upperCase) {
                    sb.append(Character.toUpperCase(c));
                    upperCase = false;
                } else {
                    sb.append(c);
                }
            }
        }
        return sb.toString();
    }

    /**
     * 将原始对象（尤其是 Map 结果集）安全转换为目标类型，针对 Map 自动补齐驼峰键以支持 VO 反序列化。
     * <p>
     * 底层统一复用 {@link PersistenceJsonSupport#convertEntityToVo(Object, Class)}，
     * 保障实体/结果集在服务层与内存中始终维持“内存真明文”不变量，不提前触发展示层脱敏。
     * </p>
     *
     * @param raw        原始对象或 Map
     * @param targetType 目标类型
     * @param <T>        目标泛型
     * @return 转换后的目标对象
     */
    @SuppressWarnings("unchecked")
    public static <T> T convertValueWithCamelSupport(Object raw, Class<T> targetType) {
        if (raw == null) {
            return null;
        }
        if (targetType == null || targetType == Object.class || targetType.isInstance(raw)) {
            return (T) raw;
        }
        if (targetType == Map.class) {
            if (raw instanceof Map) {
                return (T) raw;
            }
            return (T) PersistenceJsonSupport.convertEntityToVo(raw, Map.class);
        }
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> camelMap = new HashMap<>(map.size() * 2);
            map.forEach((k, v) -> {
                if (k != null) {
                    Object normalizedVal = normalizeJdbcValue(v);
                    String keyStr = k.toString();
                    camelMap.put(keyStr, normalizedVal);
                    String camelKey = underlineToCamel(keyStr);
                    camelMap.putIfAbsent(camelKey, normalizedVal);
                }
            });
            return PersistenceJsonSupport.convertEntityToVo(camelMap, targetType);
        }
        return PersistenceJsonSupport.convertEntityToVo(raw, targetType);
    }

    /**
     * 归一化 JDBC 原生时间类型（如 java.sql.Timestamp / Date / Time）为 JSR-310 标准时间对象，
     * 避免 Map 结果集通过 Jackson convertValue 转换至含 LocalDateTime 字段的 VO 时发生带时区格式反序列化冲突
     */
    private static Object normalizeJdbcValue(Object value) {
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        if (value instanceof java.sql.Time t) {
            return t.toLocalTime();
        }
        if (value instanceof java.time.OffsetDateTime odt) {
            return odt.toLocalDateTime();
        }
        return value;
    }
}
