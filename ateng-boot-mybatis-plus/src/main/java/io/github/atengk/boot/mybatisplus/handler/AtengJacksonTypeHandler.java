package io.github.atengk.boot.mybatisplus.handler;

import com.baomidou.mybatisplus.core.toolkit.StringUtils;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mybatisplus.util.PersistenceJsonSupport;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.sql.CallableStatement;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.Locale;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 生产加固型受管 JSON / JSONB 字段类型处理器
 * <p>
 * 核心保障：
 * <ol>
 *     <li>绑定持久层纯净明文 {@link PersistenceJsonSupport#getObjectMapper()}（继承 Spring {@code JavaTimeModule} 与时区，
 *     同时剥离 {@code SensitiveJsonSerializer}，杜绝 {@code @FieldSensitive} 脱敏星号落盘污染真实库表数据）；</li>
 *     <li>反序列化空值（{@code NULL} 或空白串）对 {@link List}/{@link Set}/{@link Map} 保底返回全新可写空容器
 *     （{@link ArrayList}/{@link LinkedHashSet}/{@link LinkedHashMap} 及有序/链表特化子类），兼顾防 NPE 与业务追加写入；</li>
 *     <li>原生兼容 PostgreSQL {@code json}/{@code jsonb}（{@link Types#OTHER} 写入与结果读取）及 Oracle/DM {@link Clob} 读取；</li>
 *     <li>实例内缓存 {@link JavaType}（自动感知 ObjectMapper 变更），异常统一转译为脱敏 {@link BusinessException}（不泄露原始 JSON 敏感载荷）。</li>
 * </ol>
 * </p>
 *
 * @param <T> 实体属性目标类型
 * @author Ateng
 * @since 2026-10-27
 */
@MappedJdbcTypes(value = {JdbcType.VARCHAR, JdbcType.OTHER, JdbcType.CLOB, JdbcType.LONGVARCHAR}, includeNullJdbcType = true)
@MappedTypes({Object.class})
public class AtengJacksonTypeHandler<T> extends JacksonTypeHandler {

    private static final Logger log = LoggerFactory.getLogger(AtengJacksonTypeHandler.class);

    static {
        try {
            JacksonTypeHandler.setObjectMapper(PersistenceJsonSupport.getObjectMapper());
        } catch (Exception e) {
            log.debug("静态预设持久层明文 ObjectMapper 忽略异常: {}", e.getMessage());
        }
    }

    protected final Class<?> targetClass;
    protected final Type targetType;

    /**
     * 缓存与当前 ObjectMapper 实例绑定的 JavaType，消除高频行解析的类型构建开销
     */
    private volatile CachedJavaType cachedJavaType;

    public AtengJacksonTypeHandler(Class<?> type) {
        super(type);
        this.targetClass = type;
        this.targetType = type;
    }

    public AtengJacksonTypeHandler(Class<?> type, Field field) {
        super(type, field);
        this.targetClass = type;
        this.targetType = (field != null) ? field.getGenericType() : type;
    }

    protected AtengJacksonTypeHandler(Class<?> type, Type genericType) {
        super(type);
        this.targetClass = type;
        this.targetType = (genericType != null) ? genericType : type;
        this.genericType = this.targetType;
    }

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, Object parameter, JdbcType jdbcType) throws SQLException {
        String json = toJson(parameter);
        if (jdbcType == JdbcType.OTHER || isPostgreSqlStatement(ps)) {
            ps.setObject(i, json, Types.OTHER);
        } else {
            ps.setString(i, json);
        }
    }

    @Override
    public Object getNullableResult(ResultSet rs, String columnName) throws SQLException {
        String json = extractJsonString(rs, columnName);
        if (StringUtils.isBlank(json)) {
            return resolveDefaultValue();
        }
        return parse(json);
    }

    @Override
    public Object getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        String json = extractJsonString(rs, columnIndex);
        if (StringUtils.isBlank(json)) {
            return resolveDefaultValue();
        }
        return parse(json);
    }

    @Override
    public Object getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        String json = extractJsonString(cs, columnIndex);
        if (StringUtils.isBlank(json)) {
            return resolveDefaultValue();
        }
        return parse(json);
    }

    @Override
    public Object parse(String json) {
        if (StringUtils.isBlank(json)) {
            return resolveDefaultValue();
        }
        try {
            ObjectMapper mapper = resolveObjectMapper();
            JavaType javaType = resolveJavaType(mapper);
            Object result = mapper.readValue(json, javaType);
            return result != null ? result : resolveDefaultValue();
        } catch (Exception e) {
            throw new BusinessException(
                    CommonResultCode.INTERNAL_SERVER_ERROR,
                    "JSON 字段反序列化失败（目标类型: " + describeTargetType() + ", 载荷长度: " + json.length() + "）",
                    e);
        }
    }

    @Override
    public String toJson(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return resolveObjectMapper().writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            throw new BusinessException(
                    CommonResultCode.INTERNAL_SERVER_ERROR,
                    "JSON 字段序列化失败（源类型: " + obj.getClass().getSimpleName() + "）",
                    e);
        }
    }

    @Override
    public Type getFieldType() {
        if (this.targetType != null) {
            return this.targetType;
        }
        return super.getFieldType();
    }

    /**
     * 获取持久层纯净明文 {@link ObjectMapper}（volatile 线程安全读取，不含视图脱敏序列化器）
     *
     * @return 当前生效的持久层 ObjectMapper 实例
     */
    protected ObjectMapper resolveObjectMapper() {
        return PersistenceJsonSupport.getObjectMapper();
    }

    /**
     * 根据目标属性类型安全推导全新可写空容器保底值（杜绝不可变集合导致业务追加写入触发 {@link UnsupportedOperationException}）
     *
     * @return 空安全保底默认值（List/Set/Map 返回全新可写空容器，其余返回 null）
     */
    protected Object resolveDefaultValue() {
        Class<?> rawClass = resolveRawClass(getFieldType());
        if (rawClass == null) {
            return null;
        }
        if (List.class.isAssignableFrom(rawClass)) {
            if (LinkedList.class.isAssignableFrom(rawClass)) {
                return new LinkedList<>();
            }
            return new ArrayList<>();
        }
        if (Set.class.isAssignableFrom(rawClass)) {
            if (NavigableSet.class.isAssignableFrom(rawClass)
                    || SortedSet.class.isAssignableFrom(rawClass)
                    || TreeSet.class.isAssignableFrom(rawClass)) {
                return new TreeSet<>();
            }
            return new LinkedHashSet<>();
        }
        if (Map.class.isAssignableFrom(rawClass)) {
            if (NavigableMap.class.isAssignableFrom(rawClass)
                    || SortedMap.class.isAssignableFrom(rawClass)
                    || TreeMap.class.isAssignableFrom(rawClass)) {
                return new TreeMap<>();
            }
            return new LinkedHashMap<>();
        }
        return null;
    }

    private JavaType resolveJavaType(ObjectMapper mapper) {
        CachedJavaType current = this.cachedJavaType;
        if (current != null && current.mapper == mapper) {
            return current.javaType;
        }
        JavaType constructed = mapper.getTypeFactory().constructType(getFieldType());
        this.cachedJavaType = new CachedJavaType(mapper, constructed);
        return constructed;
    }

    private Class<?> resolveRawClass(Type type) {
        if (type instanceof Class<?> clazz) {
            return clazz;
        }
        if (type instanceof ParameterizedType pt && pt.getRawType() instanceof Class<?> rawClass) {
            return rawClass;
        }
        return targetClass;
    }

    private String describeTargetType() {
        Class<?> raw = resolveRawClass(getFieldType());
        return raw != null ? raw.getSimpleName() : "Object";
    }

    private static boolean isPostgreSqlStatement(PreparedStatement ps) {
        if (ps == null) {
            return false;
        }
        String className = ps.getClass().getName();
        if (className.startsWith("org.postgresql.")) {
            return true;
        }
        // 穿透 HikariCP / Druid / MyBatis 日志动态代理，经由 Connection 元数据识别 PostgreSQL 及国产 PG 协议驱动
        try {
            Connection conn = ps.getConnection();
            if (conn != null) {
                DatabaseMetaData meta = conn.getMetaData();
                if (meta != null) {
                    String url = meta.getURL();
                    if (url != null) {
                        String lowerUrl = url.toLowerCase(Locale.ROOT);
                        if (lowerUrl.startsWith("jdbc:postgresql:")
                                || lowerUrl.startsWith("jdbc:kingbase")
                                || lowerUrl.startsWith("jdbc:opengauss:")
                                || lowerUrl.startsWith("jdbc:highgo:")) {
                            return true;
                        }
                    }
                    String driverName = meta.getDriverName();
                    if (driverName != null && driverName.toLowerCase(Locale.ROOT).contains("postgresql")) {
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {
            // 降级按标准 VARCHAR 写入，不干扰非 PG 或测试桩驱动
        }
        return false;
    }

    private static String extractJsonString(ResultSet rs, String columnName) throws SQLException {
        String str = rs.getString(columnName);
        if (str != null) {
            return str;
        }
        return extractFromJdbcObject(rs.getObject(columnName));
    }

    private static String extractJsonString(ResultSet rs, int columnIndex) throws SQLException {
        String str = rs.getString(columnIndex);
        if (str != null) {
            return str;
        }
        return extractFromJdbcObject(rs.getObject(columnIndex));
    }

    private static String extractJsonString(CallableStatement cs, int columnIndex) throws SQLException {
        String str = cs.getString(columnIndex);
        if (str != null) {
            return str;
        }
        return extractFromJdbcObject(cs.getObject(columnIndex));
    }

    private static String extractFromJdbcObject(Object raw) throws SQLException {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String s) {
            return s;
        }
        if (raw instanceof Clob clob) {
            return readClob(clob);
        }
        // 兼容 PostgreSQL PGobject（其 toString() 返回原始 JSON 字符串）及其他厂商 JSON 包装对象
        return raw.toString();
    }

    private static String readClob(Clob clob) throws SQLException {
        try (Reader reader = clob.getCharacterStream()) {
            if (reader == null) {
                return null;
            }
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) != -1) {
                sb.append(buf, 0, n);
            }
            return sb.toString();
        } catch (IOException e) {
            throw new SQLException("读取 JSON CLOB 字段流失败", e);
        }
    }

    private record CachedJavaType(ObjectMapper mapper, JavaType javaType) {
    }
}
