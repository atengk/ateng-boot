package io.github.atengk.boot.sample.mybatisplus.config;

import com.baomidou.mybatisplus.extension.plugins.handler.TableNameHandler;
import io.github.atengk.boot.core.spi.TenantIgnoreTableProvider;
import io.github.atengk.boot.mybatisplus.audit.DataChangeEvent;
import io.github.atengk.boot.mybatisplus.plugin.MybatisPlusInterceptorCustomizer;
import io.github.atengk.boot.mybatisplus.sqllog.SqlLogEvent;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * MyBatis-Plus 扩展点与治理机制全真装配配置
 * <p>
 * 演示 Starter 对外暴露的四大生产扩展点与事件总线的零侵入接入方式：
 * <ol>
 *     <li>{@link TenantIgnoreTableProvider} SPI：动态向多租户处理器贡献全局公共表 {@code sys_dept}；</li>
 *     <li>{@link TableNameHandler} Bean：由框架自动聚合进 {@code CompositeTableNameHandler} 并执行防注入白名单校验；</li>
 *     <li>{@link MybatisPlusInterceptorCustomizer} SPI：非侵入式观测与定制内置插件链拓扑；</li>
 *     <li>Spring {@link SqlLogEvent} / {@link DataChangeEvent} 领域事件解耦订阅。</li>
 * </ol>
 * </p>
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Configuration
public class SampleGovernanceExtensionConfig {

    private final List<String> assembledInterceptors = new CopyOnWriteArrayList<>();
    private final AtomicInteger tableNameRouteCount = new AtomicInteger(0);
    private final AtomicInteger sqlLogEventCount = new AtomicInteger(0);
    private final AtomicInteger dataChangeEventCount = new AtomicInteger(0);
    private final AtomicBoolean h2SleepAliasReady = new AtomicBoolean(false);
    private final AtomicReference<String> detectedDatabaseKind = new AtomicReference<>("UNKNOWN");

    /**
     * 演示 Core {@link TenantIgnoreTableProvider} SPI：动态声明部门字典表 {@code sys_dept} 免多租户过滤
     *
     * @return 动态忽略表名提供者
     */
    @Bean
    public TenantIgnoreTableProvider sampleTenantIgnoreTableProvider() {
        return () -> Set.of("sys_dept");
    }

    /**
     * 演示动态表名处理器自动聚合为 {@code CompositeTableNameHandler}
     * 将虚拟逻辑表 {@code t_virtual_user} 路由至物理表 {@code sys_user}，其余物理表原样透传
     *
     * @return 样例动态表名处理器
     */
    @Bean
    public TableNameHandler sampleVirtualTableNameHandler() {
        return (sql, tableName) -> {
            tableNameRouteCount.incrementAndGet();
            if ("t_virtual_user".equalsIgnoreCase(tableName)) {
                return "sys_user";
            }
            return tableName;
        };
    }

    /**
     * 演示 {@link MybatisPlusInterceptorCustomizer} 增量定制扩展点（记录装配期插件链拓扑供运维观测）
     *
     * @return 插件链增量定制器
     */
    @Bean
    public MybatisPlusInterceptorCustomizer sampleInterceptorCustomizer() {
        return interceptor -> {
            assembledInterceptors.clear();
            interceptor.getInterceptors().forEach(item ->
                    assembledInterceptors.add(item.getClass().getSimpleName()));
        };
    }

    /**
     * 启动期探测当前底层数据库类型（H2 / MySQL / PostgreSQL）；
     * 在默认离线 H2 模式（非 {@code local} Profile）下额外注册受控休眠 SQL 函数 {@code SAMPLE_SLEEP}，
     * 使慢 SQL 演示端点在 H2、MySQL 与 PostgreSQL 下均能 100% 全真触发阈值告警。
     *
     * @param dataSource   数据源
     * @param jdbcTemplate JDBC 模板
     * @param environment  Spring 环境上下文
     * @return 启动初始化器
     */
    @Bean
    public ApplicationRunner databaseSlowSqlDialectInitializer(
            DataSource dataSource, JdbcTemplate jdbcTemplate, Environment environment) {
        return args -> {
            boolean localActive = Arrays.asList(environment.getActiveProfiles()).contains("local");
            try (Connection conn = dataSource.getConnection()) {
                String url = conn.getMetaData().getURL();
                String lowerUrl = url != null ? url.toLowerCase(Locale.ROOT) : "";
                if (lowerUrl.startsWith("jdbc:h2:")) {
                    detectedDatabaseKind.set("H2");
                    if (!localActive) {
                        jdbcTemplate.execute(
                                "CREATE ALIAS IF NOT EXISTS SAMPLE_SLEEP FOR "
                                        + "\"io.github.atengk.boot.sample.mybatisplus.slowsql.SampleSqlFunctions.sleepMs\"");
                        h2SleepAliasReady.set(true);
                    }
                } else if (lowerUrl.startsWith("jdbc:mysql:") || lowerUrl.startsWith("jdbc:mariadb:")) {
                    detectedDatabaseKind.set("MYSQL");
                } else if (lowerUrl.startsWith("jdbc:postgresql:")) {
                    detectedDatabaseKind.set("POSTGRESQL");
                }
            }
        };
    }

    /**
     * 解耦监听物理 SQL 结构化操作审计领域事件
     *
     * @param event SQL 日志事件
     */
    @EventListener
    public void onSqlLogEvent(SqlLogEvent event) {
        if (event != null && event.getLogModel() != null) {
            sqlLogEventCount.incrementAndGet();
        }
    }

    /**
     * 解耦监听事务提交后广播的数据变更 Diff 审计领域事件
     *
     * @param event 数据变更事件
     */
    @EventListener
    public void onDataChangeEvent(DataChangeEvent event) {
        if (event != null && event.getRecords() != null && !event.getRecords().isEmpty()) {
            dataChangeEventCount.addAndGet(event.getRecords().size());
        }
    }

    public List<String> getAssembledInterceptors() {
        return Collections.unmodifiableList(assembledInterceptors);
    }

    public int getTableNameRouteCount() {
        return tableNameRouteCount.get();
    }

    public int getSqlLogEventCount() {
        return sqlLogEventCount.get();
    }

    public int getDataChangeEventCount() {
        return dataChangeEventCount.get();
    }

    public boolean isH2SleepAliasReady() {
        return h2SleepAliasReady.get();
    }

    public String getDetectedDatabaseKind() {
        return detectedDatabaseKind.get();
    }

    public void resetEventCounters() {
        sqlLogEventCount.set(0);
        dataChangeEventCount.set(0);
    }
}
