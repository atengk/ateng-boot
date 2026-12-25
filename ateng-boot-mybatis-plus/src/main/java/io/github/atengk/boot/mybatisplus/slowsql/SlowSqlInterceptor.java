package io.github.atengk.boot.mybatisplus.slowsql;

import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.mybatisplus.metrics.MybatisPlusMetricsRecorder;
import io.github.atengk.boot.mybatisplus.sqllog.SqlParameterFormatter;
import io.github.atengk.boot.mybatisplus.util.MybatisInterceptorUtil;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.reflection.MetaObject;
import org.apache.ibatis.reflection.SystemMetaObject;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ResultHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;

import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 慢 SQL 性能审计与告警拦截器
 * <p>
 * 拦截 MyBatis 原生 StatementHandler 执行（query/update/batch/queryCursor），
 * 基于 {@link System#nanoTime()} 高精度纳秒时钟统计包含底层 JDBC 交互与网络 IO 的真实耗时；
 * 统一复用 {@link SqlParameterFormatter} 实现敏感参数全链路脱敏，内置按 {@code statementId} 维度的
 * 告警防风暴冷却窗口（{@code cooldown}）、超长 SQL 截断、执行失败现场标注与低基数 Micrometer 指标上报，
 * 恪守生产防雪崩铁律严禁自动发起 EXPLAIN。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-18
 */
@Intercepts({
        @Signature(type = StatementHandler.class, method = "query", args = {Statement.class, ResultHandler.class}),
        @Signature(type = StatementHandler.class, method = "update", args = {Statement.class}),
        @Signature(type = StatementHandler.class, method = "batch", args = {Statement.class}),
        @Signature(type = StatementHandler.class, method = "queryCursor", args = {Statement.class})
})
public class SlowSqlInterceptor implements Interceptor {

    private static final Logger log = LoggerFactory.getLogger(SlowSqlInterceptor.class);

    private static final int MAX_COOLDOWN_ENTRIES = 4096;
    private static final int DEFAULT_MAX_SQL_LENGTH = 4096;
    private static final int MAX_ERROR_MESSAGE_LENGTH = 512;
    private static final String MDC_TRACE_ID_KEY = "traceId";

    private final Duration threshold;
    private final long thresholdNanos;
    private final boolean formatSql;
    private final boolean maskSensitive;
    private final boolean asyncEnabled;
    private final Duration cooldown;
    private final long cooldownNanos;
    private final int maxSqlLength;
    private final List<SlowSqlAlertProvider> alertProviders;
    private final ApplicationEventPublisher eventPublisher;
    private final Executor taskExecutor;
    private final MybatisPlusMetricsRecorder metricsRecorder;

    /**
     * 按 statementId 聚合的防风暴冷却状态表（有界容量防内存泄漏）
     */
    private final ConcurrentHashMap<String, CooldownState> cooldownStates = new ConcurrentHashMap<>();

    public SlowSqlInterceptor(Duration threshold,
                              boolean formatSql,
                              boolean maskSensitive,
                              boolean asyncEnabled,
                              Duration cooldown,
                              int maxSqlLength,
                              List<SlowSqlAlertProvider> alertProviders,
                              ApplicationEventPublisher eventPublisher,
                              Executor taskExecutor,
                              MybatisPlusMetricsRecorder metricsRecorder) {
        this.threshold = (threshold != null) ? threshold : Duration.ofSeconds(1);
        this.thresholdNanos = this.threshold.toNanos();
        this.formatSql = formatSql;
        this.maskSensitive = maskSensitive;
        this.asyncEnabled = asyncEnabled;
        this.cooldown = (cooldown != null && !cooldown.isNegative()) ? cooldown : Duration.ZERO;
        this.cooldownNanos = this.cooldown.toNanos();
        this.maxSqlLength = Math.max(0, maxSqlLength);
        this.alertProviders = (alertProviders != null) ? List.copyOf(alertProviders) : List.of();
        this.eventPublisher = eventPublisher;
        this.taskExecutor = taskExecutor;
        this.metricsRecorder = (metricsRecorder != null) ? metricsRecorder : MybatisPlusMetricsRecorder.NOOP;
    }

    public SlowSqlInterceptor(Duration threshold,
                              boolean formatSql,
                              boolean maskSensitive,
                              boolean asyncEnabled,
                              List<SlowSqlAlertProvider> alertProviders,
                              ApplicationEventPublisher eventPublisher,
                              Executor taskExecutor) {
        // 兼容历史直调构造：默认 cooldown = ZERO，避免单测连续执行同一语句被误抑制
        this(threshold, formatSql, maskSensitive, asyncEnabled, Duration.ZERO, DEFAULT_MAX_SQL_LENGTH,
                alertProviders, eventPublisher, taskExecutor, MybatisPlusMetricsRecorder.NOOP);
    }

    public SlowSqlInterceptor(Duration threshold,
                              boolean formatSql,
                              boolean maskSensitive,
                              List<SlowSqlAlertProvider> alertProviders,
                              ApplicationEventPublisher eventPublisher) {
        this(threshold, formatSql, maskSensitive, false, alertProviders, eventPublisher, null);
    }

    public SlowSqlInterceptor(Duration threshold,
                              boolean formatSql,
                              boolean maskSensitive,
                              SlowSqlAlertProvider alertProvider,
                              ApplicationEventPublisher eventPublisher) {
        this(threshold, formatSql, maskSensitive, false, alertProvider != null ? List.of(alertProvider) : List.of(), eventPublisher, null);
    }

    public SlowSqlInterceptor(Duration threshold) {
        this(threshold, true, true, false, null, null, null);
    }

    public SlowSqlInterceptor() {
        this(Duration.ofSeconds(1));
    }

    public Duration getThreshold() {
        return threshold;
    }

    public boolean isFormatSql() {
        return formatSql;
    }

    public boolean isMaskSensitive() {
        return maskSensitive;
    }

    public boolean isAsyncEnabled() {
        return asyncEnabled;
    }

    public Duration getCooldown() {
        return cooldown;
    }

    public int getMaxSqlLength() {
        return maxSqlLength;
    }

    public Executor getTaskExecutor() {
        return taskExecutor;
    }

    public SlowSqlAlertProvider getAlertProvider() {
        return (alertProviders != null && !alertProviders.isEmpty()) ? alertProviders.get(0) : null;
    }

    public List<SlowSqlAlertProvider> getAlertProviders() {
        return alertProviders;
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        long startNanos = System.nanoTime();
        Throwable failure = null;
        try {
            return invocation.proceed();
        } catch (Throwable t) {
            failure = t;
            throw t;
        } finally {
            long endNanos = System.nanoTime();
            long elapsedNanos = endNanos - startNanos;
            // 零损耗纳秒差值快速比对，未超时 SQL 直接放行，零额外对象分配
            if (elapsedNanos >= thresholdNanos) {
                processSlowSql(invocation, elapsedNanos, endNanos, failure);
            }
        }
    }

    private void processSlowSql(Invocation invocation, long elapsedNanos, long nowNanos, Throwable failure) {
        try {
            Object target = MybatisInterceptorUtil.realTarget(invocation.getTarget());
            if (!(target instanceof StatementHandler statementHandler)) {
                return;
            }

            MetaObject metaObject = SystemMetaObject.forObject(statementHandler);
            MappedStatement mappedStatement = null;
            if (metaObject.hasGetter("delegate.mappedStatement")) {
                mappedStatement = (MappedStatement) metaObject.getValue("delegate.mappedStatement");
            } else if (metaObject.hasGetter("mappedStatement")) {
                mappedStatement = (MappedStatement) metaObject.getValue("mappedStatement");
            }

            String statementId = (mappedStatement != null) ? mappedStatement.getId() : "UNKNOWN";
            String sqlType = resolveSqlType(mappedStatement != null ? mappedStatement.getSqlCommandType() : null);
            boolean failed = (failure != null);
            Duration elapsed = Duration.ofNanos(elapsedNanos);

            // 1. 冷却窗口防风暴判定（同一 statementId 在冷却期内仅累加抑制计数并上报指标，避免日志与告警雪崩）
            long suppressedCount = 0L;
            if (cooldownNanos > 0L) {
                CooldownDecision decision = checkCooldown(statementId, nowNanos);
                if (decision.suppressed()) {
                    metricsRecorder.recordSlowSql(sqlType, failed, true, elapsed);
                    return;
                }
                suppressedCount = decision.suppressedSinceLast();
            }

            metricsRecorder.recordSlowSql(sqlType, failed, false, elapsed);

            // 2. 格式化与超长截断 SQL，统一复用 SqlParameterFormatter 脱敏提取参数
            BoundSql boundSql = statementHandler.getBoundSql();
            String rawSql = (boundSql != null) ? boundSql.getSql() : "";
            String finalSql = (formatSql) ? formatSql(rawSql) : SqlParameterFormatter.compress(rawSql);
            finalSql = truncateSql(finalSql);

            Configuration configuration = (mappedStatement != null) ? mappedStatement.getConfiguration() : null;
            List<Object> parameters = SqlParameterFormatter.extractParameters(boundSql, configuration, maskSensitive);

            Instant triggerTime = Instant.now();
            String threadName = Thread.currentThread().getName();
            String callLocation = MybatisInterceptorUtil.resolveCallLocation();
            String errorMessage = failed ? SqlParameterFormatter.sanitizeErrorMessage(failure, MAX_ERROR_MESSAGE_LENGTH) : null;
            String traceId = MDC.get(MDC_TRACE_ID_KEY);
            String tenantId = TenantContextHolder.getTenantId();

            SlowSqlEvent event = new SlowSqlEvent(
                    this,
                    statementId,
                    finalSql,
                    parameters,
                    elapsed,
                    threshold,
                    triggerTime,
                    threadName,
                    callLocation,
                    failed,
                    errorMessage,
                    traceId,
                    tenantId,
                    sqlType,
                    suppressedCount
            );

            log.warn("""
                    ====== [MyBatis-Plus 慢 SQL 性能审计告警] ======
                    MappedStatement : {}
                    实际执行耗时   : {} ms (判定阈值: {} ms, 执行状态: {}, 窗口期聚合抑制: {} 次)
                    链路与租户信息 : traceId={}, tenantId={}
                    代码调用位置   : {}
                    执行线程       : {}
                    执行 SQL 语句  :
                    {}
                    绑定参数列表   : {}
                    异常摘要       : {}
                    排查建议       : 严禁在线上直接执行 EXPLAIN；建议在测试库分析索引命中与扫描行数
                    ===============================================""",
                    statementId,
                    elapsed.toMillis(),
                    threshold.toMillis(),
                    failed ? "FAILED" : "SUCCESS",
                    suppressedCount,
                    traceId,
                    tenantId,
                    callLocation,
                    threadName,
                    finalSql,
                    parameters,
                    failed ? errorMessage : "无"
            );

            dispatchSlowSqlNotifications(statementId, event);
        } catch (Throwable t) {
            log.error("处理慢 SQL 审计与告警异常", t);
        }
    }

    private CooldownDecision checkCooldown(String statementId, long nowNanos) {
        if (cooldownStates.size() >= MAX_COOLDOWN_ENTRIES && !cooldownStates.containsKey(statementId)) {
            cooldownStates.clear();
        }
        CooldownState state = cooldownStates.computeIfAbsent(statementId, k -> new CooldownState());
        long lastNanos = state.lastAlertNanos.get();
        if (lastNanos != 0L && (nowNanos - lastNanos) < cooldownNanos) {
            state.suppressedCount.incrementAndGet();
            return new CooldownDecision(true, 0L);
        }
        if (state.lastAlertNanos.compareAndSet(lastNanos, nowNanos)) {
            long previousSuppressed = state.suppressedCount.getAndSet(0L);
            return new CooldownDecision(false, previousSuppressed);
        }
        // CAS 竞争败北表示并发线程已刚刚触发本次窗口告警，归入抑制计数
        state.suppressedCount.incrementAndGet();
        return new CooldownDecision(true, 0L);
    }

    private String truncateSql(String sql) {
        if (sql == null || maxSqlLength <= 0 || sql.length() <= maxSqlLength) {
            return sql;
        }
        return sql.substring(0, maxSqlLength) + "\n... [慢 SQL 总长度 " + sql.length() + "，已截断至前 " + maxSqlLength + " 字符]";
    }

    private static String resolveSqlType(SqlCommandType commandType) {
        if (commandType == null) {
            return "OTHER";
        }
        return switch (commandType) {
            case SELECT -> "SELECT";
            case INSERT -> "INSERT";
            case UPDATE -> "UPDATE";
            case DELETE -> "DELETE";
            default -> "OTHER";
        };
    }

    private void dispatchSlowSqlNotifications(String statementId, SlowSqlEvent event) {
        if ((alertProviders == null || alertProviders.isEmpty()) && eventPublisher == null) {
            return;
        }
        if (asyncEnabled && taskExecutor != null) {
            try {
                Runnable task = AsyncContext.wrap(() -> safeDispatchAlertsAndEvents(event));
                taskExecutor.execute(task);
            } catch (Throwable t) {
                log.warn("异步派发慢 SQL 告警失败，降级为同步执行: statementId={}, error={}",
                        statementId, t.getMessage(), t);
                safeDispatchAlertsAndEvents(event);
            }
            return;
        }
        if (asyncEnabled) {
            log.warn("已开启 slow-sql.async-enabled=true 但未检测到受管 Executor 线程池，降级同步派发慢 SQL 告警: statementId={}",
                    statementId);
        }
        safeDispatchAlertsAndEvents(event);
    }

    private void safeDispatchAlertsAndEvents(SlowSqlEvent event) {
        if (alertProviders != null && !alertProviders.isEmpty()) {
            for (SlowSqlAlertProvider provider : alertProviders) {
                try {
                    provider.onSlowSql(event);
                } catch (Throwable t) {
                    log.error("调用慢 SQL 告警通知提供者 [{}] 失败", provider.getClass().getName(), t);
                }
            }
        }

        if (eventPublisher != null) {
            try {
                eventPublisher.publishEvent(event);
            } catch (Throwable t) {
                log.error("发布 SlowSqlEvent 慢 SQL 审计事件失败", t);
            }
        }
    }

    static String formatSql(String sql) {
        return SqlParameterFormatter.prettify(sql);
    }

    private static final class CooldownState {
        final AtomicLong lastAlertNanos = new AtomicLong(0L);
        final AtomicLong suppressedCount = new AtomicLong(0L);
    }

    private record CooldownDecision(boolean suppressed, long suppressedSinceLast) {
    }
}
