package io.github.atengk.boot.mybatisplus.sqllog;

import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;
import io.github.atengk.boot.mybatisplus.handler.EncryptTypeHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.apache.ibatis.session.Configuration;

import java.lang.reflect.Field;
import java.sql.Blob;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 自研纯原生字符流参数安全反填引擎与敏感脱敏引擎
 * <p>
 * 采用零依赖单遍 Token 状态机流式逐字符扫描，统一支持单/双/反引号、PostgreSQL Dollar-Quoted
 * ({@code $tag$...$tag$}) 字符串、SQL 单/多行注释与 PG JSONB 运算符（{@code ?|} / {@code ?&}）；
 * 内置基于 {@link ClassValue} 无类加载器泄漏缓存的敏感字段探测（覆盖 {@link FieldEncrypt}、
 * {@link FieldSensitive}、{@link EncryptTypeHandler}、{@code <foreach>} 展开项、Wrapper {@code MPGENVAL}
 * SQL 列上下文反查以及受管密文头识别），同时安全兼容全套 JSR-310 时间类型。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-22
 */
public final class SqlParameterFormatter {

    /**
     * 敏感字段默认掩码标识
     */
    public static final String SENSITIVE_MASK = "******";

    private static final DateTimeFormatter DATETIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    /**
     * 预编译美化与空白压缩正则，消除高频日志路径重复 Pattern.compile 开销
     */
    private static final Pattern PRETTIFY_CLAUSE_PATTERN = Pattern.compile(
            "(?i)\\b(SELECT|FROM|WHERE|GROUP BY|HAVING|ORDER BY|LIMIT|INSERT INTO|VALUES|UPDATE|SET|DELETE FROM)\\b");
    private static final Pattern PRETTIFY_LOGIC_PATTERN = Pattern.compile("(?i)\\b(AND|OR)\\b");
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("\\s+");

    /**
     * 基于 ClassValue 的实体敏感字段探测缓存（覆盖 @FieldEncrypt 与 @FieldSensitive），随类卸载自动回收杜绝内存泄漏
     */
    private static final ClassValue<Map<String, Boolean>> ENTITY_SENSITIVE_FIELD_CACHE = new ClassValue<>() {
        @Override
        protected Map<String, Boolean> computeValue(Class<?> type) {
            return scanSensitiveFields(type);
        }
    };

    /**
     * 单条 SQL 多行排版美化性能阈值（32KB），超出时短路降级为单行压缩，避免超长报文引发 GC 抖动
     */
    private static final int MAX_PRETTIFY_LENGTH = 32768;

    private SqlParameterFormatter() {
        // 工具类私有构造
    }

    /**
     * 将 JDBC 参数对象格式化为符合 ANSI SQL 语法的字面量字符串（安全兼容全部 TemporalAccessor 子类）
     *
     * @param value 原始参数对象
     * @return ANSI SQL 字面量字符串
     */
    public static String formatValue(Object value) {
        if (value == null) {
            return "NULL";
        }
        if (value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }
        if (value instanceof CharSequence || value instanceof Character) {
            return "'" + escapeSql(value.toString()) + "'";
        }
        if (value instanceof LocalDateTime ldt) {
            return "'" + DATETIME_FORMATTER.format(ldt) + "'";
        }
        if (value instanceof LocalDate ld) {
            return "'" + DATE_FORMATTER.format(ld) + "'";
        }
        if (value instanceof LocalTime lt) {
            return "'" + TIME_FORMATTER.format(lt) + "'";
        }
        if (value instanceof Instant instant) {
            return "'" + DATETIME_FORMATTER.format(instant.atZone(ZoneId.systemDefault())) + "'";
        }
        if (value instanceof OffsetDateTime odt) {
            return "'" + DATETIME_FORMATTER.format(odt.atZoneSameInstant(ZoneId.systemDefault())) + "'";
        }
        if (value instanceof ZonedDateTime zdt) {
            return "'" + DATETIME_FORMATTER.format(zdt) + "'";
        }
        if (value instanceof TemporalAccessor ta) {
            try {
                return "'" + DATETIME_FORMATTER.format(ta) + "'";
            } catch (DateTimeException ex) {
                // 兼容 YearMonth / MonthDay / Year 等非完整日期时间 TemporalAccessor，防 UnsupportedTemporalTypeException
                return "'" + escapeSql(ta.toString()) + "'";
            }
        }
        if (value instanceof java.sql.Date sqlDate) {
            return "'" + DATE_FORMATTER.format(sqlDate.toLocalDate()) + "'";
        }
        if (value instanceof java.sql.Time sqlTime) {
            return "'" + TIME_FORMATTER.format(sqlTime.toLocalTime()) + "'";
        }
        if (value instanceof java.sql.Timestamp sqlTimestamp) {
            return "'" + DATETIME_FORMATTER.format(sqlTimestamp.toLocalDateTime()) + "'";
        }
        if (value instanceof Date utilDate) {
            return "'" + DATETIME_FORMATTER.format(Instant.ofEpochMilli(utilDate.getTime()).atZone(ZoneId.systemDefault())) + "'";
        }
        if (value instanceof byte[] || value instanceof Byte[] || value instanceof Blob || value instanceof java.sql.Clob) {
            return "'<BLOB>'";
        }
        if (value instanceof Enum<?> e) {
            return "'" + e.name() + "'";
        }
        return "'" + escapeSql(value.toString()) + "'";
    }

    /**
     * 将原始 SQL 与参数列表按统一字符流状态机安全拼装为可执行带参 SQL
     * 智能识别并跳过单/双/反引号常量、PostgreSQL {@code $tag$...$tag$} 字符串、SQL 注释中的问号，
     * 并识别 PG JSONB 运算符 {@code ?|} / {@code ?&} 不误耗 JDBC 参数。
     *
     * @param rawSql     包含 ? 占位符的原始 SQL
     * @param parameters 参数列表（已脱敏或原始对象）
     * @return 完整带参可执行 SQL
     */
    public static String formatSql(String rawSql, List<?> parameters) {
        if (rawSql == null || rawSql.isBlank()) {
            return rawSql;
        }
        if (parameters == null || parameters.isEmpty()) {
            return rawSql;
        }

        List<SqlSegment> segments = splitSegments(rawSql);
        StringBuilder sb = new StringBuilder(rawSql.length() + parameters.size() * 16);
        int paramIndex = 0;
        int paramCount = parameters.size();

        for (SqlSegment seg : segments) {
            String text = seg.text();
            if (seg.isLiteral()) {
                sb.append(text);
                continue;
            }
            int len = text.length();
            for (int i = 0; i < len; i++) {
                char c = text.charAt(i);
                if (c == '?') {
                    char next = (i + 1 < len) ? text.charAt(i + 1) : '\0';
                    // PostgreSQL JSONB 键存在运算符 ?| / ?& 不是 JDBC 占位符
                    if (next == '|' || next == '&') {
                        sb.append(c).append(next);
                        i++;
                        continue;
                    }
                    if (paramIndex < paramCount) {
                        Object param = parameters.get(paramIndex++);
                        sb.append(formatValue(param));
                    } else {
                        sb.append('?');
                    }
                } else {
                    sb.append(c);
                }
            }
        }

        return sb.toString();
    }

    /**
     * 从 MyBatis BoundSql 提取参数、应用敏感字段脱敏掩码，并反填生成完整可执行带参 SQL
     *
     * @param boundSql      MyBatis BoundSql
     * @param configuration MyBatis Configuration（可为 null）
     * @param maskSensitive 是否开启敏感数据脱敏掩码
     * @return 完整带参可执行 SQL
     */
    public static String formatSql(BoundSql boundSql, Configuration configuration, boolean maskSensitive) {
        if (boundSql == null) {
            return "";
        }
        List<Object> parameters = extractParameters(boundSql, configuration, maskSensitive);
        return formatSql(boundSql.getSql(), parameters);
    }

    /**
     * 从 MyBatis BoundSql 提取参数并反填生成带参 SQL，并根据 formatSql 开关决定是否美化
     *
     * @param boundSql      MyBatis BoundSql
     * @param configuration MyBatis Configuration（可为 null）
     * @param maskSensitive 是否开启敏感数据脱敏掩码
     * @param formatSql     是否进行多行缩进美化
     * @return 最终 SQL
     */
    public static String formatSql(BoundSql boundSql, Configuration configuration, boolean maskSensitive, boolean formatSql) {
        String sql = formatSql(boundSql, configuration, maskSensitive);
        return formatSql ? prettify(sql) : compress(sql);
    }

    /**
     * 从 MyBatis BoundSql 提取参数列表（支持嵌套属性、动态 SQL additionalParameters、
     * {@code <foreach>} 项级脱敏、Wrapper {@code MPGENVAL} 列名反查脱敏及受管密文识别）
     *
     * @param boundSql      MyBatis BoundSql
     * @param configuration MyBatis Configuration（可为 null）
     * @param maskSensitive 是否开启敏感数据脱敏掩码
     * @return 提取后的参数列表
     */
    public static List<Object> extractParameters(BoundSql boundSql, Configuration configuration, boolean maskSensitive) {
        if (boundSql == null) {
            return Collections.emptyList();
        }
        Object parameterObject = boundSql.getParameterObject();
        List<ParameterMapping> parameterMappings = boundSql.getParameterMappings();
        if (parameterMappings == null || parameterMappings.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> columnHints = maskSensitive ? resolvePlaceholderColumnHints(boundSql.getSql(), parameterMappings.size()) : Collections.emptyList();

        List<Object> result = new ArrayList<>(parameterMappings.size());
        MetaObject metaParam = null;
        if (parameterObject != null) {
            metaParam = (configuration != null)
                    ? configuration.newMetaObject(parameterObject)
                    : SystemMetaObject.forObject(parameterObject);
        }

        for (int idx = 0; idx < parameterMappings.size(); idx++) {
            ParameterMapping mapping = parameterMappings.get(idx);
            String propName = mapping.getProperty();
            Object value = null;
            try {
                if (boundSql.hasAdditionalParameter(propName)) {
                    value = boundSql.getAdditionalParameter(propName);
                } else if (parameterObject != null) {
                    if (configuration != null && configuration.getTypeHandlerRegistry().hasTypeHandler(parameterObject.getClass())) {
                        value = parameterObject;
                    } else if (metaParam != null && metaParam.hasGetter(propName)) {
                        value = metaParam.getValue(propName);
                    } else if (parameterMappings.size() == 1 && configuration != null) {
                        value = parameterObject;
                    }
                }
            } catch (Throwable ignored) {
                // 防御性容错降级：属性提取异常时保底为 null，绝不阻断业务事务执行
                value = null;
            }

            try {
                if (value != null && maskSensitive) {
                    String columnHint = (idx < columnHints.size()) ? columnHints.get(idx) : null;
                    if (isSensitiveWithContext(mapping, boundSql, parameterObject, propName, columnHint, value)) {
                        value = SENSITIVE_MASK;
                    }
                }
            } catch (Throwable ignored) {
                // 脱敏判定遇异常时安全兜底
            }
            result.add(value);
        }
        return result;
    }

    /**
     * 结合 SQL 列上下文、{@code <foreach>} 附加对象与受管密文头判定参数是否需脱敏
     */
    private static boolean isSensitiveWithContext(ParameterMapping mapping,
                                                  BoundSql boundSql,
                                                  Object parameterObject,
                                                  String propName,
                                                  String columnHint,
                                                  Object value) {
        // 1. 若参数值本身为受管密文（v1:/v2:），直接脱敏防密文结构暴露
        if (value instanceof String str && EncryptTypeHandler.isManagedCiphertext(str)) {
            return true;
        }
        // 2. 标准映射、实体注解（@FieldEncrypt / @FieldSensitive）与属性名关键词判定
        if (isSensitive(mapping, parameterObject, propName)) {
            return true;
        }
        // 3. <foreach> 展开参数（如 __frch_item_0.phone）按项对象反射探测注解
        if (propName != null && propName.startsWith("__frch_") && propName.contains(".")) {
            int firstDot = propName.indexOf('.');
            String itemKey = propName.substring(0, firstDot);
            String subProp = propName.substring(firstDot + 1);
            if (boundSql != null && boundSql.hasAdditionalParameter(itemKey)) {
                Object itemObj = boundSql.getAdditionalParameter(itemKey);
                if (isFieldAnnotatedSensitive(itemObj, subProp) || isSensitiveKeyword(subProp)) {
                    return true;
                }
            }
        }
        // 4. SQL 列名上下文反查（堵住 Wrapper ew.paramNameValuePairs.MPGENVAL* 与 <foreach> 裸项参数脱敏盲区）
        return columnHint != null && isSensitiveKeyword(columnHint);
    }

    /**
     * 判断指定属性或映射是否为敏感字段（支持 @FieldEncrypt、@FieldSensitive、EncryptTypeHandler 及关键词匹配）
     *
     * @param mapping         参数映射（可为 null）
     * @param parameterObject 参数根对象（可为 null）
     * @param propName        属性路径名（可为 null）
     * @return 是否为敏感属性
     */
    public static boolean isSensitive(ParameterMapping mapping, Object parameterObject, String propName) {
        // 1. 若映射声明了 EncryptTypeHandler，直接判定为敏感
        if (mapping != null && mapping.getTypeHandler() != null) {
            if (mapping.getTypeHandler() instanceof EncryptTypeHandler
                    || mapping.getTypeHandler().getClass().getName().contains("EncryptTypeHandler")) {
                return true;
            }
        }

        // 2. 检查实体字段是否标注 @FieldEncrypt 或 @FieldSensitive
        if (isFieldAnnotatedSensitive(parameterObject, propName)) {
            return true;
        }

        // 3. 检查属性名是否包含密码/凭据或常见个人敏感隐私关键字
        return isSensitiveKeyword(propName);
    }

    /**
     * 判断属性名或列名是否命中敏感凭据与常见 PII 关键词
     */
    public static boolean isSensitiveKeyword(String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.contains("password")
                || lower.contains("passwd")
                || lower.contains("pwd")
                || lower.contains("secret")
                || lower.contains("token")
                || lower.contains("credential")
                || lower.contains("idcard")
                || lower.contains("id_card")
                || lower.contains("phone")
                || lower.contains("mobile")
                || lower.contains("bankcard")
                || lower.contains("bank_card")
                || lower.contains("cvv")
                || lower.contains("passphrase")
                || (lower.contains("key") && lower.contains("private"));
    }

    /**
     * 清理并截断异常消息（剥离换行控制符，防日志注入与超长堆栈撑爆存储）
     *
     * @param t      异常对象
     * @param maxLen 最大保留字符长度
     * @return 清洗截断后的异常摘要
     */
    public static String sanitizeErrorMessage(Throwable t, int maxLen) {
        if (t == null) {
            return "UNKNOWN ERROR";
        }
        // 剥离 MyBatis Invocation.proceed() 反射调用包装的 InvocationTargetException，暴露真实根因
        Throwable actual = t;
        int depth = 0;
        while (actual instanceof java.lang.reflect.InvocationTargetException ite
                && ite.getTargetException() != null
                && depth++ < 8) {
            actual = ite.getTargetException();
        }
        String msg = actual.getMessage();
        String raw = actual.getClass().getSimpleName() + (msg != null ? (": " + msg) : "");
        String singleLine = raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        if (maxLen > 0 && singleLine.length() > maxLen) {
            return singleLine.substring(0, maxLen) + "...";
        }
        return singleLine;
    }

    /**
     * 对 SQL 进行多行缩进美化排版
     * 智能识别并绝对保护字符串字面量、双引号/反引号标识符、PG Dollar-Quoted 字符串与 SQL 注释，
     * 仅对外部 SQL 关键字执行格式化与缩进，彻底杜绝破坏字面量内部内容。
     *
     * @param sql 原始 SQL
     * @return 美化后的 SQL
     */
    public static String prettify(String sql) {
        if (sql == null || sql.isBlank()) {
            return "";
        }
        // 超出性能阈值时短路降级为单行压缩，避免超长报文引发 GC 抖动
        if (sql.length() > MAX_PRETTIFY_LENGTH) {
            return compress(sql);
        }
        // 先进行字面量保护的单行规范化
        String compressed = compress(sql);
        List<SqlSegment> segments = splitSegments(compressed);
        StringBuilder sb = new StringBuilder(compressed.length() + 64);
        for (SqlSegment seg : segments) {
            if (seg.isLiteral()) {
                sb.append(seg.text());
            } else {
                String step1 = PRETTIFY_CLAUSE_PATTERN.matcher(seg.text()).replaceAll("\n  $1");
                String formatted = PRETTIFY_LOGIC_PATTERN.matcher(step1).replaceAll("\n    $1");
                sb.append(formatted);
            }
        }
        return sb.toString().trim();
    }

    /**
     * 将 SQL 压缩为紧凑单行格式
     * 智能识别并绝对保护字符串字面量、双引号标识符、PG Dollar-Quoted 字符串与 SQL 注释内部的连续空白，仅压缩外部多余空白。
     *
     * @param sql 原始 SQL
     * @return 单行压缩 SQL
     */
    public static String compress(String sql) {
        if (sql == null || sql.isBlank()) {
            return "";
        }
        List<SqlSegment> segments = splitSegments(sql);
        StringBuilder sb = new StringBuilder(sql.length());
        for (SqlSegment seg : segments) {
            if (seg.isLiteral()) {
                sb.append(seg.text());
            } else {
                String code = WHITESPACE_PATTERN.matcher(seg.text()).replaceAll(" ");
                if (!sb.isEmpty() && Character.isWhitespace(sb.charAt(sb.length() - 1)) && code.startsWith(" ")) {
                    code = code.substring(1);
                }
                sb.append(code);
            }
        }
        while (!sb.isEmpty() && Character.isWhitespace(sb.charAt(0))) {
            sb.deleteCharAt(0);
        }
        while (!sb.isEmpty() && Character.isWhitespace(sb.charAt(sb.length() - 1))) {
            sb.deleteCharAt(sb.length() - 1);
        }
        return sb.toString();
    }

    /**
     * 轻量解析 SQL 中每个 JDBC {@code ?} 占位符对应的目标列名提示（覆盖 WHERE col = ? / col IN (?,?) / SET col = ? / INSERT (c1,c2) VALUES (?,?)）
     */
    private static List<String> resolvePlaceholderColumnHints(String sql, int expectedCount) {
        if (sql == null || sql.isBlank() || expectedCount <= 0) {
            return Collections.emptyList();
        }
        List<String> hints = new ArrayList<>(expectedCount);
        // 仅提取代码区片段拼接（字面量用占位符替换以保定位准确且不误读字符串内 ?）
        List<SqlSegment> segments = splitSegments(sql);
        StringBuilder codeOnly = new StringBuilder(sql.length());
        for (SqlSegment seg : segments) {
            if (seg.isLiteral()) {
                String unquotedIdent = tryExtractQuotedIdentifier(seg.text());
                if (unquotedIdent != null) {
                    codeOnly.append(' ').append(unquotedIdent).append(' ');
                } else {
                    codeOnly.append(" _LIT_ ");
                }
            } else {
                codeOnly.append(seg.text());
            }
        }
        String code = codeOnly.toString();
        // 针对 INSERT INTO t (c1, c2, ...) VALUES (?, ?, ...) 预先解析列序映射
        List<String> insertCols = extractInsertColumns(code);

        int len = code.length();
        int valuesPos = findKeywordPosition(code, "VALUES");
        int inValuesIndex = 0;

        for (int i = 0; i < len && hints.size() < expectedCount; i++) {
            char c = code.charAt(i);
            if (c == '?') {
                char next = (i + 1 < len) ? code.charAt(i + 1) : '\0';
                if (next == '|' || next == '&') {
                    i++;
                    continue;
                }
                String hint = null;
                if (!insertCols.isEmpty() && valuesPos >= 0 && i > valuesPos) {
                    hint = insertCols.get(inValuesIndex % insertCols.size());
                    inValuesIndex++;
                } else {
                    hint = findPrecedingColumnIdentifier(code, i);
                }
                hints.add(hint);
            }
        }
        return hints;
    }

    private static List<String> extractInsertColumns(String code) {
        String upper = code.toUpperCase(Locale.ROOT);
        int insertPos = upper.indexOf("INSERT");
        int valuesPos = findKeywordPosition(code, "VALUES");
        if (insertPos < 0 || valuesPos < 0 || valuesPos <= insertPos) {
            return Collections.emptyList();
        }
        int openParen = code.indexOf('(', insertPos);
        int closeParen = (openParen >= 0 && openParen < valuesPos) ? code.indexOf(')', openParen) : -1;
        if (openParen < 0 || closeParen < 0 || closeParen > valuesPos) {
            return Collections.emptyList();
        }
        String colsPart = code.substring(openParen + 1, closeParen);
        String[] rawCols = colsPart.split(",");
        List<String> cols = new ArrayList<>(rawCols.length);
        for (String col : rawCols) {
            String clean = col.trim().replace("`", "").replace("\"", "").replace("[", "").replace("]", "");
            if (!clean.isEmpty()) {
                cols.add(clean);
            }
        }
        return cols;
    }

    private static int findKeywordPosition(String code, String keyword) {
        int len = code.length();
        int kwLen = keyword.length();
        for (int i = 0; i + kwLen <= len; i++) {
            if (code.regionMatches(true, i, keyword, 0, kwLen)) {
                boolean leftOk = i == 0 || !isIdentChar(code.charAt(i - 1));
                int after = i + kwLen;
                boolean rightOk = after == len || !isIdentChar(code.charAt(after));
                if (leftOk && rightOk) {
                    return i;
                }
            }
        }
        return -1;
    }

    /**
     * 从占位符索引向前跳过运算符（=、<>、!=、>、<、LIKE、IN、(、,、?、AND/BETWEEN）提取最近的列标识符
     */
    private static String findPrecedingColumnIdentifier(String code, int qIndex) {
        int cursor = qIndex - 1;
        int parenDepth = 0;
        while (cursor >= 0) {
            // 跳过空白与比较符号
            while (cursor >= 0) {
                char c = code.charAt(cursor);
                if (Character.isWhitespace(c) || c == '=' || c == '<' || c == '>' || c == '!' || c == ',' || c == '?') {
                    cursor--;
                } else if (c == '(') {
                    cursor--;
                    if (parenDepth > 0) {
                        parenDepth--;
                    }
                } else if (c == ')') {
                    parenDepth++;
                    cursor--;
                } else {
                    break;
                }
            }
            if (cursor < 0) {
                return null;
            }
            // 读取一个完整标识符（可带表别名前缀 t.col）
            int end = cursor + 1;
            while (cursor >= 0 && (isIdentChar(code.charAt(cursor)) || code.charAt(cursor) == '.')) {
                cursor--;
            }
            int start = cursor + 1;
            if (start >= end) {
                cursor--;
                continue;
            }
            String token = code.substring(start, end);
            String upper = token.toUpperCase(Locale.ROOT);
            // 跳过运算符关键字（LIKE / NOT / IN / ILIKE / BETWEEN / AND / OR / _LIT_）继续向前找真实列名
            if ("LIKE".equals(upper) || "ILIKE".equals(upper) || "NOT".equals(upper)
                    || "IN".equals(upper) || "BETWEEN".equals(upper) || "AND".equals(upper)
                    || "_LIT_".equals(upper)) {
                continue;
            }
            int dot = token.lastIndexOf('.');
            return (dot >= 0 && dot < token.length() - 1) ? token.substring(dot + 1) : token;
        }
        return null;
    }

    private static boolean isIdentChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /**
     * 若片段为双引号（{@code "..."}）或反引号（{@code `...`}）包裹且不含问号的 SQL 标识符，剥离外层引号还原真实列名，
     * 确保 {@code WHERE `password` = ?} / {@code "phone" = ?} 在 {@code QueryWrapper}（{@code MPGENVAL*}）场景下精准触发脱敏。
     */
    private static String tryExtractQuotedIdentifier(String segmentText) {
        if (segmentText == null || segmentText.length() < 3) {
            return null;
        }
        char first = segmentText.charAt(0);
        char last = segmentText.charAt(segmentText.length() - 1);
        if ((first == '`' && last == '`') || (first == '"' && last == '"')) {
            String inner = segmentText.substring(1, segmentText.length() - 1).trim();
            if (!inner.isEmpty() && inner.indexOf('?') < 0) {
                return inner;
            }
        }
        return null;
    }

    /**
     * SQL 语法片段，区分普通代码区与字面量保护区
     */
    private record SqlSegment(String text, boolean isLiteral) {
    }

    /**
     * 统一单遍词法扫描：将 SQL 拆分为代码片段与字面量片段序列
     * 完整识别：单行注释 {@code --}、块注释 {@code /*...*&#47;}、单引号字符串 {@code '...'}、
     * 双引号标识符 {@code "..."}、反引号标识符 {@code `...`} 与 PostgreSQL Dollar-Quoted 字符串 {@code $tag$...$tag$}。
     */
    private static List<SqlSegment> splitSegments(String sql) {
        if (sql == null || sql.isEmpty()) {
            return Collections.emptyList();
        }
        List<SqlSegment> segments = new ArrayList<>();
        int len = sql.length();
        int i = 0;
        int codeStart = 0;

        while (i < len) {
            char c = sql.charAt(i);

            // 1. 单行注释 --
            if (c == '-' && i + 1 < len && sql.charAt(i + 1) == '-') {
                if (i > codeStart) {
                    segments.add(new SqlSegment(sql.substring(codeStart, i), false));
                }
                int literalStart = i;
                i += 2;
                while (i < len && sql.charAt(i) != '\n') {
                    i++;
                }
                if (i < len && sql.charAt(i) == '\n') {
                    i++;
                }
                segments.add(new SqlSegment(sql.substring(literalStart, i), true));
                codeStart = i;
                continue;
            }

            // 2. 多行注释 /* ... */
            if (c == '/' && i + 1 < len && sql.charAt(i + 1) == '*') {
                if (i > codeStart) {
                    segments.add(new SqlSegment(sql.substring(codeStart, i), false));
                }
                int literalStart = i;
                i += 2;
                while (i + 1 < len && !(sql.charAt(i) == '*' && sql.charAt(i + 1) == '/')) {
                    i++;
                }
                if (i + 1 < len) {
                    i += 2;
                } else {
                    i = len;
                }
                segments.add(new SqlSegment(sql.substring(literalStart, i), true));
                codeStart = i;
                continue;
            }

            // 3. PostgreSQL Dollar-Quoted 字符串 $$ ... $$ 或 $tag$ ... $tag$
            if (c == '$') {
                String dollarTag = matchDollarQuoteTag(sql, i);
                if (dollarTag != null) {
                    int closingPos = sql.indexOf(dollarTag, i + dollarTag.length());
                    if (closingPos >= 0) {
                        if (i > codeStart) {
                            segments.add(new SqlSegment(sql.substring(codeStart, i), false));
                        }
                        int literalEnd = closingPos + dollarTag.length();
                        segments.add(new SqlSegment(sql.substring(i, literalEnd), true));
                        i = literalEnd;
                        codeStart = i;
                        continue;
                    }
                }
            }

            // 4. 单引号字符串常量 '...'（支持标准 '' 与 MySQL \' 转义）
            if (c == '\'') {
                if (i > codeStart) {
                    segments.add(new SqlSegment(sql.substring(codeStart, i), false));
                }
                int literalStart = i;
                i++;
                while (i < len) {
                    char ch = sql.charAt(i);
                    if (ch == '\'') {
                        if (i + 1 < len && sql.charAt(i + 1) == '\'') {
                            i += 2;
                            continue;
                        }
                        if ((countPrecedingBackslashes(sql, i) % 2) == 0) {
                            i++;
                            break;
                        }
                    }
                    i++;
                }
                segments.add(new SqlSegment(sql.substring(literalStart, i), true));
                codeStart = i;
                continue;
            }

            // 5. 双引号标识符 "..."
            if (c == '"') {
                if (i > codeStart) {
                    segments.add(new SqlSegment(sql.substring(codeStart, i), false));
                }
                int literalStart = i;
                i++;
                while (i < len) {
                    char ch = sql.charAt(i);
                    if (ch == '"') {
                        if (i + 1 < len && sql.charAt(i + 1) == '"') {
                            i += 2;
                            continue;
                        }
                        if ((countPrecedingBackslashes(sql, i) % 2) == 0) {
                            i++;
                            break;
                        }
                    }
                    i++;
                }
                segments.add(new SqlSegment(sql.substring(literalStart, i), true));
                codeStart = i;
                continue;
            }

            // 6. 反引号标识符 `...`
            if (c == '`') {
                if (i > codeStart) {
                    segments.add(new SqlSegment(sql.substring(codeStart, i), false));
                }
                int literalStart = i;
                i++;
                while (i < len) {
                    char ch = sql.charAt(i);
                    if (ch == '`') {
                        if (i + 1 < len && sql.charAt(i + 1) == '`') {
                            i += 2;
                            continue;
                        }
                        i++;
                        break;
                    }
                    i++;
                }
                segments.add(new SqlSegment(sql.substring(literalStart, i), true));
                codeStart = i;
                continue;
            }

            i++;
        }

        if (codeStart < len) {
            segments.add(new SqlSegment(sql.substring(codeStart, len), false));
        }

        return segments;
    }

    /**
     * 匹配 PostgreSQL Dollar-Quote 起始定界符（如 {@code $$} 或 {@code $body$}）
     */
    private static String matchDollarQuoteTag(String sql, int start) {
        int len = sql.length();
        if (start + 1 >= len) {
            return null;
        }
        if (sql.charAt(start + 1) == '$') {
            return "$$";
        }
        char first = sql.charAt(start + 1);
        if (!((first >= 'a' && first <= 'z') || (first >= 'A' && first <= 'Z') || first == '_')) {
            return null;
        }
        int cursor = start + 2;
        while (cursor < len && cursor - start <= 32) {
            char ch = sql.charAt(cursor);
            if (ch == '$') {
                return sql.substring(start, cursor + 1);
            }
            if (!isIdentChar(ch)) {
                return null;
            }
            cursor++;
        }
        return null;
    }

    private static String escapeSql(String s) {
        return s.replace("'", "''");
    }

    private static int countPrecedingBackslashes(String str, int index) {
        int count = 0;
        int k = index - 1;
        while (k >= 0 && str.charAt(k) == '\\') {
            count++;
            k--;
        }
        return count;
    }

    private static boolean isFieldAnnotatedSensitive(Object parameterObject, String propName) {
        if (parameterObject == null || propName == null || propName.isBlank()) {
            return false;
        }
        try {
            Class<?> targetClass = parameterObject.getClass();
            String fieldName = propName;

            if (propName.contains(".")) {
                String[] parts = propName.split("\\.");
                Object currentObj = parameterObject;
                for (int i = 0; i < parts.length - 1; i++) {
                    if (currentObj instanceof Map<?, ?> map) {
                        currentObj = map.get(parts[i]);
                    } else if (currentObj != null) {
                        try {
                            MetaObject mo = SystemMetaObject.forObject(currentObj);
                            if (mo.hasGetter(parts[i])) {
                                currentObj = mo.getValue(parts[i]);
                            } else {
                                currentObj = null;
                            }
                        } catch (Exception ignored) {
                            currentObj = null;
                        }
                    }
                    if (currentObj == null) {
                        break;
                    }
                }
                if (currentObj != null) {
                    targetClass = currentObj.getClass();
                }
                fieldName = parts[parts.length - 1];
            }

            Map<String, Boolean> sensitiveFields = ENTITY_SENSITIVE_FIELD_CACHE.get(targetClass);
            return Boolean.TRUE.equals(sensitiveFields.get(fieldName));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Map<String, Boolean> scanSensitiveFields(Class<?> entityClass) {
        if (entityClass == null || entityClass == Object.class || entityClass.isPrimitive()
                || Map.class.isAssignableFrom(entityClass) || entityClass.getName().startsWith("java.")) {
            return Collections.emptyMap();
        }
        Map<String, Boolean> result = new HashMap<>();
        Class<?> current = entityClass;
        while (current != null && current != Object.class) {
            for (Field field : current.getDeclaredFields()) {
                if (field.isAnnotationPresent(FieldEncrypt.class) || field.isAnnotationPresent(FieldSensitive.class)) {
                    result.put(field.getName(), Boolean.TRUE);
                }
            }
            current = current.getSuperclass();
        }
        return result.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(result);
    }
}
