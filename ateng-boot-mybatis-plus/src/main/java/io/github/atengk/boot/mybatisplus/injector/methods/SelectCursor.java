package io.github.atengk.boot.mybatisplus.injector.methods;

import com.baomidou.mybatisplus.core.enums.SqlMethod;
import com.baomidou.mybatisplus.core.injector.AbstractMethod;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import io.github.atengk.boot.mybatisplus.enums.MysqlStreamingMode;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.Accessors;
import org.apache.ibatis.executor.keygen.NoKeyGenerator;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ResultSetType;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.mapping.SqlSource;
import org.apache.ibatis.mapping.StatementType;
import org.apache.ibatis.session.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.Locale;
import java.util.WeakHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 原生受管游标查询 SQL 注入器节点
 * <p>
 * 注入与 {@code selectList} 一致的条件查询 SQL 语法树，通过 MyBatis 原生 {@code MapperBuilderAssistant.addMappedStatement}
 * 显式声明 {@code fetchSize}、{@link ResultSetType#FORWARD_ONLY} 与关闭二级缓存（零 JDK 反射侵入），
 * 并按 {@link MysqlStreamingMode} 自适应 MySQL Connector/J 真流式驱动协议，避免百万级大表导出发生堆内存 OOM。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Getter
@Setter
@Accessors(chain = true)
public class SelectCursor extends AbstractMethod {

    private static final Logger log = LoggerFactory.getLogger(SelectCursor.class);

    /**
     * 默认方法名
     */
    public static final String METHOD_NAME = "selectCursor";

    /**
     * 默认 JDBC fetchSize 批次大小（1000）
     */
    public static final int DEFAULT_FETCH_SIZE = 1000;

    /**
     * 缓存数据源的 JDBC URL 信息（按 DataSource 弱引用隔离，避免启动期多 Mapper 重复建连探测）
     */
    private static final WeakHashMap<DataSource, JdbcStreamProbe> DATASOURCE_PROBE_CACHE = new WeakHashMap<>();
    private static final ReentrantLock PROBE_LOCK = new ReentrantLock();

    /**
     * JDBC fetchSize 大小（正整数或 {@link Integer#MIN_VALUE}）
     */
    private int fetchSize;

    /**
     * MySQL 流式驱动协议自适应模式
     */
    private MysqlStreamingMode mysqlStreamingMode;

    public SelectCursor() {
        this(METHOD_NAME, DEFAULT_FETCH_SIZE, MysqlStreamingMode.AUTO);
    }

    public SelectCursor(int fetchSize) {
        this(METHOD_NAME, fetchSize, MysqlStreamingMode.AUTO);
    }

    public SelectCursor(int fetchSize, MysqlStreamingMode mysqlStreamingMode) {
        this(METHOD_NAME, fetchSize, mysqlStreamingMode);
    }

    public SelectCursor(String name, int fetchSize) {
        this(name, fetchSize, MysqlStreamingMode.AUTO);
    }

    public SelectCursor(String name, int fetchSize, MysqlStreamingMode mysqlStreamingMode) {
        super(name);
        this.fetchSize = isValidFetchSize(fetchSize) ? fetchSize : DEFAULT_FETCH_SIZE;
        this.mysqlStreamingMode = mysqlStreamingMode != null ? mysqlStreamingMode : MysqlStreamingMode.AUTO;
    }

    private static boolean isValidFetchSize(int value) {
        return value > 0 || value == Integer.MIN_VALUE;
    }

    @Override
    public MappedStatement injectMappedStatement(Class<?> mapperClass, Class<?> modelClass, TableInfo tableInfo) {
        String statementId = builderAssistant.applyCurrentNamespace(methodName, false);
        if (configuration.hasStatement(statementId)) {
            return null;
        }

        SqlMethod sqlMethod = SqlMethod.SELECT_LIST;
        String sql = sqlMethod.format(sqlFirst(), sqlSelectColumns(tableInfo, true), tableInfo.getTableName(),
                sqlWhereEntityWrapper(true, tableInfo), sqlOrderBy(tableInfo), sqlComment());
        SqlSource sqlSource = super.createSqlSource(configuration, sql, modelClass);

        int effectiveFetchSize = resolveEffectiveFetchSize(configuration);
        String resultMap = tableInfo.getResultMap();
        Class<?> resultType = (resultMap == null) ? tableInfo.getEntityType() : null;

        // 通过 MyBatis 标准建造者契约显式声明 fetchSize 与 FORWARD_ONLY，规避私有字段反射破解
        return builderAssistant.addMappedStatement(
                methodName,
                sqlSource,
                StatementType.PREPARED,
                SqlCommandType.SELECT,
                effectiveFetchSize,
                null,
                null,
                null,
                resultMap,
                resultType,
                ResultSetType.FORWARD_ONLY,
                false,
                false,
                false,
                NoKeyGenerator.INSTANCE,
                null,
                null,
                configuration.getDatabaseId(),
                languageDriver,
                null
        );
    }

    /**
     * 结合当前数据源 JDBC 驱动类型与 {@link MysqlStreamingMode} 策略决策最终生效的 JDBC {@code fetchSize}
     */
    private int resolveEffectiveFetchSize(Configuration configuration) {
        if (this.fetchSize == Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        if (this.mysqlStreamingMode == MysqlStreamingMode.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        JdbcStreamProbe probe = probeJdbcStreamCapability(configuration);
        if (probe == null || !probe.mysqlConnector) {
            return this.fetchSize;
        }
        if (this.mysqlStreamingMode == MysqlStreamingMode.AUTO && !probe.useCursorFetch) {
            if (probe.markLogged()) {
                log.info("SelectCursor 检测到 MySQL JDBC URL 未开启 useCursorFetch=true，已自动切换 fetchSize=Integer.MIN_VALUE 启用真流式防 OOM");
            }
            return Integer.MIN_VALUE;
        }
        if (this.mysqlStreamingMode == MysqlStreamingMode.CURSOR_FETCH && !probe.useCursorFetch && probe.markLogged()) {
            log.warn("SelectCursor 当前配置为 CURSOR_FETCH 模式（fetchSize={}），但 MySQL JDBC URL 未检测到 useCursorFetch=true，"
                    + "大表游标查询可能在驱动层全量缓存结果集，请在 JDBC URL 追加 useCursorFetch=true 或切回 AUTO 模式", this.fetchSize);
        }
        return this.fetchSize;
    }

    private static JdbcStreamProbe probeJdbcStreamCapability(Configuration configuration) {
        if (configuration == null || configuration.getEnvironment() == null
                || configuration.getEnvironment().getDataSource() == null) {
            return null;
        }
        DataSource dataSource = configuration.getEnvironment().getDataSource();
        PROBE_LOCK.lock();
        try {
            JdbcStreamProbe cached = DATASOURCE_PROBE_CACHE.get(dataSource);
            if (cached != null) {
                return cached;
            }
        } finally {
            PROBE_LOCK.unlock();
        }

        JdbcStreamProbe probed = doProbe(dataSource);
        PROBE_LOCK.lock();
        try {
            DATASOURCE_PROBE_CACHE.put(dataSource, probed);
        } finally {
            PROBE_LOCK.unlock();
        }
        return probed;
    }

    private static JdbcStreamProbe doProbe(DataSource dataSource) {
        try (Connection conn = dataSource.getConnection()) {
            String url = conn.getMetaData().getURL();
            if (url != null) {
                String lower = url.toLowerCase(Locale.ROOT);
                // 仅匹配真实 MySQL Connector/J（排除 H2 MODE=MySQL 与 MariaDB）
                boolean isMysqlConnector = lower.startsWith("jdbc:mysql:");
                boolean useCursorFetch = lower.contains("usecursorfetch=true");
                return new JdbcStreamProbe(isMysqlConnector, useCursorFetch);
            }
        } catch (Exception ex) {
            log.debug("SelectCursor 探测 JDBC 流式参数失败，保持默认 fetchSize: {}", ex.getMessage());
        }
        return new JdbcStreamProbe(false, false);
    }

    private static final class JdbcStreamProbe {
        private final boolean mysqlConnector;
        private final boolean useCursorFetch;
        private boolean logged;

        private JdbcStreamProbe(boolean mysqlConnector, boolean useCursorFetch) {
            this.mysqlConnector = mysqlConnector;
            this.useCursorFetch = useCursorFetch;
        }

        private boolean markLogged() {
            PROBE_LOCK.lock();
            try {
                if (logged) {
                    return false;
                }
                logged = true;
                return true;
            } finally {
                PROBE_LOCK.unlock();
            }
        }
    }
}
