package io.github.atengk.boot.mybatisplus.slowsql;

import lombok.Getter;
import lombok.ToString;
import org.springframework.context.ApplicationEvent;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 慢 SQL 性能审计事件
 * <p>
 * 继承 Spring 原生 {@link ApplicationEvent}，承载超时 SQL 的执行耗时、格式化 SQL 文本、
 * 允许包含 {@code null} 元素的不可变脱敏参数列表、线程名称、业务调用栈位置、失败异常状态、
 * 链路追踪与多租户诊断上下文以及冷却窗口期内聚合抑制次数。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-18
 */
@Getter
@ToString
public class SlowSqlEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * MappedStatement 唯一标识（如 io.github.atengk.boot.mapper.UserMapper.selectById）
     */
    private final String statementId;

    /**
     * 执行的 SQL 语句文本（支持多行美化缩进与超长截断）
     */
    private final String sql;

    /**
     * 绑定的参数列表（经过脱敏处理，不可变且安全兼容 null 参数元素）
     */
    private final List<Object> parameters;

    /**
     * 实际执行真实耗时
     */
    private final Duration executionTime;

    /**
     * 慢 SQL 判定阈值
     */
    private final Duration threshold;

    /**
     * 触发事件的时间戳
     */
    private final Instant triggerTime;

    /**
     * 执行线程名称
     */
    private final String threadName;

    /**
     * 业务代码首个调用栈位置（如 com.example.service.UserService.getById(UserService.java:35)）
     */
    private final String callLocation;

    /**
     * 物理 SQL 执行是否抛出异常（如超时中断或锁等待超时）
     */
    private final boolean failed;

    /**
     * 异常摘要信息（成功时为 null）
     */
    private final String errorMessage;

    /**
     * 全链路追踪 ID（来自 MDC traceId，可为 null）
     */
    private final String traceId;

    /**
     * 活跃多租户 ID（来自 TenantContextHolder，可为 null）
     */
    private final String tenantId;

    /**
     * SQL 命令类型（SELECT / INSERT / UPDATE / DELETE / OTHER）
     */
    private final String sqlType;

    /**
     * 上次告警至本次窗口放行期间因冷却防风暴被聚合抑制的慢 SQL 次数
     */
    private final long suppressedCount;

    public SlowSqlEvent(Object source,
                        String statementId,
                        String sql,
                        List<Object> parameters,
                        Duration executionTime,
                        Duration threshold,
                        Instant triggerTime,
                        String threadName,
                        String callLocation) {
        this(source, statementId, sql, parameters, executionTime, threshold, triggerTime, threadName, callLocation,
                false, null, null, null, null, 0L);
    }

    public SlowSqlEvent(Object source,
                        String statementId,
                        String sql,
                        List<Object> parameters,
                        Duration executionTime,
                        Duration threshold,
                        Instant triggerTime,
                        String threadName,
                        String callLocation,
                        boolean failed,
                        String errorMessage,
                        String traceId,
                        String tenantId,
                        String sqlType,
                        long suppressedCount) {
        super(source);
        this.statementId = statementId;
        this.sql = sql;
        // 严禁使用 List.copyOf(parameters)，JDBC 绑定参数允许包含 null 元素
        this.parameters = (parameters != null && !parameters.isEmpty())
                ? Collections.unmodifiableList(new ArrayList<>(parameters))
                : Collections.emptyList();
        this.executionTime = executionTime;
        this.threshold = threshold;
        this.triggerTime = triggerTime;
        this.threadName = threadName;
        this.callLocation = callLocation;
        this.failed = failed;
        this.errorMessage = errorMessage;
        this.traceId = traceId;
        this.tenantId = tenantId;
        this.sqlType = sqlType;
        this.suppressedCount = Math.max(0L, suppressedCount);
    }
}
