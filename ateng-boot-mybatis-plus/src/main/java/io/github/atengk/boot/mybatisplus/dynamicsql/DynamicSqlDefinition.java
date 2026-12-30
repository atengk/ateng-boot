package io.github.atengk.boot.mybatisplus.dynamicsql;

import io.github.atengk.boot.mybatisplus.annotation.DataScope;
import org.apache.ibatis.mapping.SqlCommandType;
import org.springframework.util.Assert;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 外部动态 SQL 元数据契约实体
 * 承载 SQL 唯一标识（StatementId）、XML 脚本片段、命令类型、目标结果类型、AST 投影字典与声明式数据权限规则
 *
 * @author Ateng
 * @since 2026-10-18
 */
public class DynamicSqlDefinition {

    /**
     * 常见 MyBatis 动态 SQL 标签特征集
     */
    private static final Set<String> DYNAMIC_TAGS = Set.of(
            "<where", "<if", "<foreach", "<choose", "<when", "<otherwise", "<trim", "<set", "<bind"
    );

    /**
     * 前置 XML 注释匹配正则（用于容错识别前置注释后的 &lt;script&gt; 根标签）
     */
    private static final Pattern LEADING_XML_COMMENT = Pattern.compile("^(?:\\s*<!--.*?-->\\s*)+", Pattern.DOTALL);

    /**
     * 全局唯一 StatementId（例如 com.example.mapper.UserMapper.selectDynamicUsers 或 rpt_user_growth）
     */
    private final String id;

    /**
     * XML 格式的 SQL 脚本文本
     */
    private final String sqlScript;

    /**
     * SQL 命令类型（SELECT, INSERT, UPDATE, DELETE）
     */
    private final SqlCommandType commandType;

    /**
     * 目标返回结果类型（默认为 Map.class）
     */
    private final Class<?> resultType;

    /**
     * 语义化注释与业务说明
     */
    private final String description;

    /**
     * 是否开启智能容错包裹 {@code <script>} 根标签（默认 true）
     */
    private final boolean autoScriptWrap;

    /**
     * SQL SELECT AST 投影映射字典（归一化属性名 -> 物理表别名/列名）
     */
    private final Map<String, String> projections;

    /**
     * 外部动态 SQL 声明的数据权限规则集合（供 AtengDataPermissionInnerInterceptor 治理多表/外部查询）
     */
    private final List<DataScope> dataScopes;

    private DynamicSqlDefinition(Builder builder) {
        Assert.hasText(builder.id, "Dynamic SQL id must not be blank");
        Assert.hasText(builder.sqlScript, "Dynamic SQL script must not be blank");

        this.id = builder.id.trim();
        this.commandType = (builder.commandType != null) ? builder.commandType : SqlCommandType.SELECT;
        this.resultType = (builder.resultType != null) ? builder.resultType : Map.class;
        this.description = builder.description;
        this.autoScriptWrap = builder.autoScriptWrap;
        this.sqlScript = wrapScriptIfNecessary(builder.sqlScript, builder.autoScriptWrap);
        this.projections = (builder.projections != null && !builder.projections.isEmpty())
                ? Map.copyOf(builder.projections)
                : Collections.emptyMap();
        this.dataScopes = (builder.dataScopes != null && !builder.dataScopes.isEmpty())
                ? List.copyOf(builder.dataScopes)
                : Collections.emptyList();
    }

    /**
     * 内部拷贝构造：保持已规范化的 sqlScript 与原始 autoScriptWrap 语义不被二次破坏
     */
    private DynamicSqlDefinition(String id,
                                 String normalizedSqlScript,
                                 SqlCommandType commandType,
                                 Class<?> resultType,
                                 String description,
                                 boolean autoScriptWrap,
                                 Map<String, String> projections,
                                 List<DataScope> dataScopes) {
        this.id = id;
        this.sqlScript = normalizedSqlScript;
        this.commandType = commandType;
        this.resultType = resultType;
        this.description = description;
        this.autoScriptWrap = autoScriptWrap;
        this.projections = (projections != null && !projections.isEmpty())
                ? Map.copyOf(projections)
                : Collections.emptyMap();
        this.dataScopes = (dataScopes != null && !dataScopes.isEmpty())
                ? List.copyOf(dataScopes)
                : Collections.emptyList();
    }

    /**
     * 智能容错包裹 {@code <script>} 根标签
     * 若 SQL 包含动态标签且首尾未显式包裹 {@code <script>...</script>} 时自动包裹（大小写不敏感且容忍前置 XML 注释），
     * 并对裸露在 XML 标签与 CDATA 之外的 SQL 比较运算符（如 {@code <}、{@code <=}、{@code <>}）做 XML 实体安全转义。
     *
     * @param sql            原始 SQL 脚本文本
     * @param autoScriptWrap 是否开启容错包裹
     * @return 最终 SQL 脚本文本
     */
    public static String wrapScriptIfNecessary(String sql, boolean autoScriptWrap) {
        if (sql == null) {
            return null;
        }
        String trimmed = sql.trim();
        if (!autoScriptWrap) {
            return sql;
        }
        if (isAlreadyWrappedWithScript(trimmed)) {
            return trimmed;
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        boolean containsDynamicTag = DYNAMIC_TAGS.stream().anyMatch(lower::contains);
        if (containsDynamicTag) {
            return "<script>\n" + escapeBareSqlXmlOperators(trimmed) + "\n</script>";
        }
        return trimmed;
    }

    /**
     * 判断脚本是否已经由 {@code <script>...</script>} 完整包裹（忽略大小写及前置 XML 注释）
     */
    public static boolean isAlreadyWrappedWithScript(String sql) {
        if (sql == null) {
            return false;
        }
        String candidate = LEADING_XML_COMMENT.matcher(sql.trim()).replaceFirst("").trim();
        if (candidate.length() < 17) {
            return false;
        }
        String lower = candidate.toLowerCase(Locale.ROOT);
        return lower.startsWith("<script>") && lower.endsWith("</script>");
    }

    /**
     * 转义暴露在 XML 标签、注释与 CDATA 之外的裸 SQL 比较符（如 {@code < }、{@code <=}、{@code <>}）及裸 {@code &}，
     * 避免自动包裹 {@code <script>} 后被 MyBatis XMLLanguageDriver 判定为非法 XML 标签。
     *
     * @param script 原始动态 SQL 片段
     * @return XML 安全的动态 SQL 片段
     */
    public static String escapeBareSqlXmlOperators(String script) {
        if (script == null || script.isEmpty()) {
            return script;
        }
        int len = script.length();
        StringBuilder out = new StringBuilder(len + 16);
        int i = 0;
        while (i < len) {
            char ch = script.charAt(i);
            if (ch == '<') {
                // 1. 完整保留 CDATA 块
                if (script.startsWith("<![CDATA[", i)) {
                    int end = script.indexOf("]]>", i + 9);
                    if (end >= 0) {
                        out.append(script, i, end + 3);
                        i = end + 3;
                        continue;
                    }
                }
                // 2. 完整保留 XML 注释
                if (script.startsWith("<!--", i)) {
                    int end = script.indexOf("-->", i + 4);
                    if (end >= 0) {
                        out.append(script, i, end + 3);
                        i = end + 3;
                        continue;
                    }
                }
                // 3. 判断是否为合法 XML 标签（<tagName ...> 或 </tagName>）
                int tagEnd = findXmlTagEnd(script, i);
                if (tagEnd > i) {
                    out.append(script, i, tagEnd + 1);
                    i = tagEnd + 1;
                    continue;
                }
                // 4. 其余裸露 '<'（如 age < 18、a <= b、a <> b）安全转义为 &lt;
                out.append("&lt;");
                i++;
                continue;
            }
            if (ch == '&') {
                // 仅在不是合法 XML 实体引用时转义为 &amp;
                if (!isXmlEntityReference(script, i)) {
                    out.append("&amp;");
                    i++;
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

    private static boolean isXmlEntityReference(String text, int ampIndex) {
        int semi = text.indexOf(';', ampIndex + 1);
        if (semi < 0 || semi - ampIndex > 10) {
            return false;
        }
        String entity = text.substring(ampIndex + 1, semi);
        if ("amp".equals(entity) || "lt".equals(entity) || "gt".equals(entity)
                || "quot".equals(entity) || "apos".equals(entity)) {
            return true;
        }
        if (entity.startsWith("#x") || entity.startsWith("#X")) {
            return entity.length() > 2 && entity.substring(2).chars().allMatch(c -> Character.digit(c, 16) >= 0);
        }
        if (entity.startsWith("#")) {
            return entity.length() > 1 && entity.substring(1).chars().allMatch(Character::isDigit);
        }
        return false;
    }

    public static Builder builder() {
        return new Builder();
    }

    public String getId() {
        return id;
    }

    public String getSqlScript() {
        return sqlScript;
    }

    public SqlCommandType getCommandType() {
        return commandType;
    }

    public Class<?> getResultType() {
        return resultType;
    }

    public String getDescription() {
        return description;
    }

    public boolean isAutoScriptWrap() {
        return autoScriptWrap;
    }

    public Map<String, String> getProjections() {
        return projections != null ? projections : Collections.emptyMap();
    }

    /**
     * 获取当前外部动态 SQL 声明的数据权限规则集合（不可变列表）
     *
     * @return 数据权限规则集合，未声明时返回空集合
     */
    public List<DataScope> getDataScopes() {
        return dataScopes != null ? dataScopes : Collections.emptyList();
    }

    /**
     * 衍生绑定了 AST 投影字典的新 Definition 实例（完整保留原始 autoScriptWrap 与 dataScopes 属性）
     *
     * @param projections 归一化 AST 投影映射字典
     * @return 挂载了投影字典的全新不可变实例
     */
    public DynamicSqlDefinition withProjections(Map<String, String> projections) {
        return new DynamicSqlDefinition(
                this.id,
                this.sqlScript,
                this.commandType,
                this.resultType,
                this.description,
                this.autoScriptWrap,
                projections,
                this.dataScopes
        );
    }

    /**
     * 衍生绑定了数据权限规则集合的新 Definition 实例
     *
     * @param dataScopes 数据权限规则集合
     * @return 挂载了数据权限规则的全新不可变实例
     */
    public DynamicSqlDefinition withDataScopes(List<DataScope> dataScopes) {
        return new DynamicSqlDefinition(
                this.id,
                this.sqlScript,
                this.commandType,
                this.resultType,
                this.description,
                this.autoScriptWrap,
                this.projections,
                dataScopes
        );
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        DynamicSqlDefinition that = (DynamicSqlDefinition) o;
        return Objects.equals(id, that.id);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id);
    }

    @Override
    public String toString() {
        return "DynamicSqlDefinition{" +
                "id='" + id + '\'' +
                ", commandType=" + commandType +
                ", resultType=" + (resultType != null ? resultType.getName() : "null") +
                ", description='" + description + '\'' +
                ", autoScriptWrap=" + autoScriptWrap +
                ", projectionsCount=" + (projections != null ? projections.size() : 0) +
                ", dataScopesCount=" + (dataScopes != null ? dataScopes.size() : 0) +
                '}';
    }

    /**
     * 构建器
     */
    public static class Builder {
        private String id;
        private String sqlScript;
        private SqlCommandType commandType;
        private Class<?> resultType;
        private String description;
        private boolean autoScriptWrap = true;
        private Map<String, String> projections;
        private List<DataScope> dataScopes;

        public Builder id(String id) {
            this.id = id;
            return this;
        }

        public Builder sqlScript(String sqlScript) {
            this.sqlScript = sqlScript;
            return this;
        }

        public Builder commandType(SqlCommandType commandType) {
            this.commandType = commandType;
            return this;
        }

        public Builder resultType(Class<?> resultType) {
            this.resultType = resultType;
            return this;
        }

        public Builder description(String description) {
            this.description = description;
            return this;
        }

        public Builder autoScriptWrap(boolean autoScriptWrap) {
            this.autoScriptWrap = autoScriptWrap;
            return this;
        }

        public Builder projections(Map<String, String> projections) {
            this.projections = projections;
            return this;
        }

        public Builder dataScopes(List<DataScope> dataScopes) {
            this.dataScopes = dataScopes;
            return this;
        }

        public DynamicSqlDefinition build() {
            return new DynamicSqlDefinition(this);
        }
    }
}
