package io.github.atengk.boot.mybatisplus.audit;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.enums.SensitiveType;
import io.github.atengk.boot.mybatisplus.annotation.AuditChange;
import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;
import io.github.atengk.boot.mybatisplus.handler.EncryptTypeHandler;
import io.github.atengk.boot.mybatisplus.metrics.MybatisPlusMetrics;
import io.github.atengk.boot.mybatisplus.properties.AuditChangeProperties;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import io.github.atengk.boot.mybatisplus.properties.SqlLogProperties;
import io.github.atengk.boot.mybatisplus.slowsql.SlowSqlEvent;
import io.github.atengk.boot.mybatisplus.slowsql.SlowSqlInterceptor;
import io.github.atengk.boot.mybatisplus.sqllog.SqlLogInterceptor;
import io.github.atengk.boot.mybatisplus.sqllog.SqlParameterFormatter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.ParameterMapping;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * SQL 参数脱敏词法器、慢 SQL 防风暴告警、SQL 审计防重入采样、变更审计非重放与三层脱敏、
 * Micrometer 低基数指标与高并发压测综合对抗单元测试
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("可观测性、慢 SQL 防风暴、变更审计非重放/三层脱敏与高并发对抗测试")
class ObservabilityAuditAndMetricsHardeningTest {

    @TableName(value = "t_obs_audit", autoResultMap = true)
    @AuditChange(description = "敏感审计测试实体")
    static class SensitiveAuditEntity {
        @TableId
        private Long id;
        @FieldEncrypt
        @TableField(typeHandler = EncryptTypeHandler.class)
        private String secretCard;
        @FieldSensitive(SensitiveType.MOBILE_PHONE)
        private String mobile;
        private String longRemark;
        private BigDecimal amount;
        @TableField(updateStrategy = FieldStrategy.ALWAYS)
        private String clearableTag;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getSecretCard() { return secretCard; }
        public void setSecretCard(String secretCard) { this.secretCard = secretCard; }
        public String getMobile() { return mobile; }
        public void setMobile(String mobile) { this.mobile = mobile; }
        public String getLongRemark() { return longRemark; }
        public void setLongRemark(String longRemark) { this.longRemark = longRemark; }
        public BigDecimal getAmount() { return amount; }
        public void setAmount(BigDecimal amount) { this.amount = amount; }
        public String getClearableTag() { return clearableTag; }
        public void setClearableTag(String clearableTag) { this.clearableTag = clearableTag; }
    }

    @AfterEach
    void resetAll() {
        DataChangeAuditContextHolder.clear();
        EncryptTypeHandler.resetGlobalConfig();
    }

    @Test
    @DisplayName("SqlParameterFormatter 应支持 PG 美元引号、JSONB ?|/?&、YearMonth/OffsetDateTime 及 MPGENVAL 列名上下文脱敏")
    void shouldHandlePostgresDollarQuotesJsonbTemporalAndColumnContextMasking() {
        Configuration config = new Configuration();
        String sql = "SELECT $tag$not?a?param$tag$, data ?| ARRAY['a'], data ?& ARRAY['b'] "
                + "FROM t_user WHERE password = ? AND ym = ? AND ts = ? AND opt = ?";

        Map<String, Object> paramMap = new LinkedHashMap<>();
        paramMap.put("ew", Map.of("paramNameValuePairs", Map.of("MPGENVAL1", "SuperSecret!123")));
        paramMap.put("ym", YearMonth.of(2026, 12));
        paramMap.put("ts", OffsetDateTime.of(2026, 12, 25, 10, 30, 0, 0, ZoneOffset.ofHours(8)));
        paramMap.put("opt", null);

        List<ParameterMapping> mappings = List.of(
                new ParameterMapping.Builder(config, "ew.paramNameValuePairs.MPGENVAL1", String.class).build(),
                new ParameterMapping.Builder(config, "ym", YearMonth.class).build(),
                new ParameterMapping.Builder(config, "ts", OffsetDateTime.class).build(),
                new ParameterMapping.Builder(config, "opt", String.class).build()
        );
        BoundSql boundSql = new BoundSql(config, sql, mappings, paramMap);

        // 1. 提取参数列表：MPGENVAL1 关联 SQL 列 password 必须被脱敏为 ******；null 保持 null（不误脱敏为字符串）
        List<Object> extracted = SqlParameterFormatter.extractParameters(boundSql, config, true);
        assertThat(extracted).hasSize(4);
        assertThat(extracted.get(0)).isEqualTo("******");
        assertThat(extracted.get(1)).isEqualTo(YearMonth.of(2026, 12));
        assertThat(extracted.get(3)).isNull();

        // 2. SQL 替换：PG $tag$...$tag$ 与 ?| / ?& 完整保留原样，password 参数替换为 '******'，YearMonth 正常格式化
        String formatted = SqlParameterFormatter.formatSql(boundSql, config, true, false);
        assertThat(formatted).contains("$tag$not?a?param$tag$");
        assertThat(formatted).contains("data ?| ARRAY['a']");
        assertThat(formatted).contains("data ?& ARRAY['b']");
        assertThat(formatted).contains("password = '******'");
        assertThat(formatted).contains("ym = '2026-12'");
        assertThat(formatted).contains("opt = NULL");
        assertThat(formatted).doesNotContain("SuperSecret!123");

        // 3. 带反引号与双引号列名的 QueryWrapper (MPGENVAL*) 必须穿透引号精准识别敏感列并脱敏
        String quotedSql = "SELECT * FROM `t_user` WHERE `password` = ? AND \"phone\" = ?";
        Map<String, Object> quotedParams = Map.of("ew", Map.of("paramNameValuePairs",
                Map.of("MPGENVAL1", "RawPwd#99", "MPGENVAL2", "13800138000")));
        List<ParameterMapping> quotedMappings = List.of(
                new ParameterMapping.Builder(config, "ew.paramNameValuePairs.MPGENVAL1", String.class).build(),
                new ParameterMapping.Builder(config, "ew.paramNameValuePairs.MPGENVAL2", String.class).build()
        );
        BoundSql quotedBoundSql = new BoundSql(config, quotedSql, quotedMappings, quotedParams);
        String quotedFormatted = SqlParameterFormatter.formatSql(quotedBoundSql, config, true, false);
        assertThat(quotedFormatted).doesNotContain("RawPwd#99").doesNotContain("13800138000");
        assertThat(quotedFormatted).contains("`password` = '******'").contains("\"phone\" = '******'");

        // 4. 异常摘要清洗截断
        String sanitized = SqlParameterFormatter.sanitizeErrorMessage(
                new RuntimeException("line1\nline2\r\n" + "x".repeat(600)), 80);
        assertThat(sanitized).doesNotContain("\n").doesNotContain("\r").endsWith("...");
        assertThat(sanitized.length()).isLessThanOrEqualTo(83);
    }

    @Test
    @DisplayName("PersistenceJsonSupport 应同时剥离 Web Long->String 与 @FieldSensitive，AtengJacksonTypeHandler 应穿透代理识别 PG jsonb")
    void shouldStripWebLongToStringAndDetectProxiedPostgreSqlStatement() throws Exception {
        // 1. 构造含 Web Long->String（ToStringSerializer）的源 ObjectMapper，派生持久层明文副本后 Long 必须保持原生数值
        com.fasterxml.jackson.databind.ObjectMapper webMapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.module.SimpleModule webLongModule = new com.fasterxml.jackson.databind.module.SimpleModule();
        webLongModule.addSerializer(Long.class, com.fasterxml.jackson.databind.ser.std.ToStringSerializer.instance);
        webLongModule.addSerializer(Long.TYPE, com.fasterxml.jackson.databind.ser.std.ToStringSerializer.instance);
        webMapper.registerModule(webLongModule);

        SensitiveAuditEntity entity = new SensitiveAuditEntity();
        entity.setId(9007199254740993L);
        entity.setMobile("13812345678");
        assertThat(webMapper.writeValueAsString(entity)).contains("\"id\":\"9007199254740993\"");

        com.fasterxml.jackson.databind.ObjectMapper persistenceMapper =
                io.github.atengk.boot.mybatisplus.util.PersistenceJsonSupport.createPlaintextMapper(webMapper);
        String dbJson = persistenceMapper.writeValueAsString(entity);
        assertThat(dbJson).contains("\"id\":9007199254740993");
        assertThat(dbJson).contains("\"mobile\":\"13812345678\"");

        assertThatThrownBy(() -> io.github.atengk.boot.mybatisplus.util.PersistenceJsonSupport.convertEntityToVo(entity, null))
                .isInstanceOf(NullPointerException.class);

        // 2. 模拟连接池/MyBatis JDK 动态代理 PreparedStatement，验证 PG 元数据穿透识别走 Types.OTHER
        java.sql.DatabaseMetaData pgMeta = mock(java.sql.DatabaseMetaData.class);
        when(pgMeta.getURL()).thenReturn("jdbc:postgresql://127.0.0.1:5432/ateng");
        java.sql.Connection pgConn = mock(java.sql.Connection.class);
        when(pgConn.getMetaData()).thenReturn(pgMeta);
        java.sql.PreparedStatement proxiedPs = mock(java.sql.PreparedStatement.class);
        when(proxiedPs.getConnection()).thenReturn(pgConn);

        io.github.atengk.boot.mybatisplus.handler.AtengJacksonTypeHandler<Map<String, Object>> handler =
                new io.github.atengk.boot.mybatisplus.handler.AtengJacksonTypeHandler<>(Map.class);
        handler.setNonNullParameter(proxiedPs, 1, Map.of("k", "v"), null);
        verify(proxiedPs, times(1)).setObject(org.mockito.ArgumentMatchers.eq(1),
                org.mockito.ArgumentMatchers.eq("{\"k\":\"v\"}"),
                org.mockito.ArgumentMatchers.eq(java.sql.Types.OTHER));
    }

    @Test
    @DisplayName("SlowSqlEvent 应兼容含 null 元素的 JDBC 参数列表，SlowSqlInterceptor 冷却窗口应聚合防风暴并上报低基数指标")
    void shouldHandleNullParametersAndSuppressSlowSqlAlertStormWithMetrics() throws Throwable {
        // 1. 含 null 元素的参数列表构造 SlowSqlEvent 不再触发 List.copyOf NPE
        SlowSqlEvent nullParamEvent = new SlowSqlEvent(
                this, "com.demo.Mapper.find", "SELECT 1",
                Arrays.asList("alice", null, 42),
                Duration.ofMillis(50), Duration.ofMillis(10),
                Instant.now(), "main", "DemoService:12"
        );
        assertThat(nullParamEvent.getParameters()).containsExactly("alice", null, 42);

        // 2. SlowSqlInterceptor 冷却窗口聚合抑制 + 低基数 Micrometer 指标验证
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        MybatisPlusMetrics metrics = new MybatisPlusMetrics(meterRegistry);
        List<SlowSqlEvent> captured = new ArrayList<>();
        SlowSqlInterceptor interceptor = new SlowSqlInterceptor(
                Duration.ZERO, false, true, false,
                Duration.ofSeconds(60), 4096,
                List.of(captured::add), null, null, metrics
        );

        Configuration config = new Configuration();
        MappedStatement ms = new MappedStatement.Builder(
                config, "com.demo.OrderMapper.selectHot",
                new org.apache.ibatis.scripting.defaults.RawSqlSource(config, "SELECT 1", Object.class),
                SqlCommandType.SELECT
        ).build();

        // 连续触发 3 次同一 statementId 慢 SQL：第 1 次放行告警，后 2 次冷却抑制
        for (int i = 0; i < 3; i++) {
            Invocation inv = mockInvocation(ms, null, "SELECT 1", () -> List.of(1));
            interceptor.intercept(inv);
        }
        assertThat(captured).hasSize(1);
        assertThat(meterRegistry.get(MybatisPlusMetrics.SLOW_SQL_TOTAL_METRIC)
                .tag("sql_type", "SELECT").tag("status", "success").tag("suppressed", "false")
                .counter().count()).isEqualTo(1.0d);
        assertThat(meterRegistry.get(MybatisPlusMetrics.SLOW_SQL_TOTAL_METRIC)
                .tag("sql_type", "SELECT").tag("status", "success").tag("suppressed", "true")
                .counter().count()).isEqualTo(2.0d);

        // 3. 执行抛异常时捕获 failed=true 事件并原样透传异常（新 statementId 避开冷却）
        MappedStatement failMs = new MappedStatement.Builder(
                config, "com.demo.OrderMapper.failQuery",
                new org.apache.ibatis.scripting.defaults.RawSqlSource(config, "SELECT 1", Object.class),
                SqlCommandType.SELECT
        ).build();
        Invocation failInv = mockInvocation(failMs, null, "SELECT 1", () -> {
            throw new IllegalStateException("DB timeout");
        });
        assertThatThrownBy(() -> interceptor.intercept(failInv))
                .hasRootCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("DB timeout");
        assertThat(captured).hasSize(2);
        assertThat(captured.get(1).isFailed()).isTrue();
        assertThat(captured.get(1).getErrorMessage()).contains("DB timeout");
    }

    @Test
    @DisplayName("SqlLogInterceptor 应支持 sampleRate 采样降噪（失败 100% 必采）及存储回调防重入保护")
    void shouldEnforceSqlLogSamplingAndReentrancyGuard() throws Throwable {
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        MybatisPlusMetrics metrics = new MybatisPlusMetrics(meterRegistry);

        SqlLogProperties props = new SqlLogProperties();
        props.setEnabled(true);
        props.setConsoleEnabled(false);
        props.getStorage().setEnabled(true);
        props.getStorage().setIncludeSelect(true);
        props.getStorage().setAsync(false);
        props.getStorage().setSampleRate(0.0d);

        List<String> storedIds = new ArrayList<>();
        SqlLogInterceptor interceptor = new SqlLogInterceptor(
                props, null, model -> storedIds.add(model.getStatementId()),
                (java.util.concurrent.Executor) null, null, metrics);

        Configuration config = new Configuration();
        MappedStatement okMs = new MappedStatement.Builder(
                config, "com.demo.UserMapper.findOk",
                new org.apache.ibatis.scripting.defaults.RawSqlSource(config, "SELECT 1", Object.class),
                SqlCommandType.SELECT
        ).build();
        interceptor.intercept(mockInvocation(okMs, null, "SELECT 1", () -> List.of(1)));
        // sampleRate=0.0 时成功 SQL 被采样过滤
        assertThat(storedIds).isEmpty();
        assertThat(meterRegistry.get(MybatisPlusMetrics.SQL_LOG_TOTAL_METRIC)
                .tag("outcome", "sampled_out").counter().count()).isEqualTo(1.0d);

        // 失败 SQL 无论 sampleRate=0.0 必须 100% 捕获
        assertThatThrownBy(() -> interceptor.intercept(mockInvocation(okMs, null, "SELECT 1", () -> {
            throw new RuntimeException("syntax err");
        }))).hasRootCauseInstanceOf(RuntimeException.class);
        assertThat(storedIds).containsExactly("com.demo.UserMapper.findOk");
    }

    @Test
    @DisplayName("DataChangeAuditInterceptor 严禁在目标 SQL 异常时二次重放，并正确执行三层脱敏、BigDecimal 数值等值、多 Provider 隔离与拒绝降级")
    void shouldNeverReplayDbWriteAndEnforceThreeLayerRedactionAndProviderIsolation() throws Throwable {
        // 1. P0 非重放守卫：当 Executor.update 抛出异常时，invocation.proceed() 严格仅执行 1 次
        AuditChangeProperties props = new AuditChangeProperties();
        props.setEnabled(true);
        props.setAsync(false);
        props.setPublishEvent(false);
        DataChangeAuditInterceptor auditInterceptor = new DataChangeAuditInterceptor(
                props, (DataChangeAuditProvider) null, null, null, "SYSTEM");

        Configuration config = new Configuration();
        MappedStatement updateMs = new MappedStatement.Builder(
                config, "com.demo.AuditMapper.updateById",
                new org.apache.ibatis.scripting.defaults.RawSqlSource(config, "UPDATE t_obs_audit SET mobile = ? WHERE id = ?", Object.class),
                SqlCommandType.UPDATE
        ).build();

        Executor mockExecutor = mock(Executor.class);
        when(mockExecutor.update(any(), any())).thenThrow(new RuntimeException("unique constraint violation"));
        Method updateMethod = Executor.class.getMethod("update", MappedStatement.class, Object.class);
        Invocation invocation = new Invocation(mockExecutor, updateMethod, new Object[]{updateMs, new SensitiveAuditEntity()});

        assertThatThrownBy(() -> auditInterceptor.intercept(invocation))
                .hasRootCauseInstanceOf(RuntimeException.class)
                .hasRootCauseMessage("unique constraint violation");
        // 铁证：物理 SQL 只执行过严格 1 次，零重复扣款/重放风险
        verify(mockExecutor, times(1)).update(any(), any());

        // 2. 三层脱敏 + BigDecimal 数值等值（10.00 == 10.0）+ FieldStrategy.ALWAYS 置空探测 + 多 Provider 故障隔离 + 线程池拒绝同步降级
        props.setAsync(true);
        props.setMaxSnapshotValueLength(32);
        List<DataChangeRecord> survivingProviderRecords = new ArrayList<>();
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        MybatisPlusMetrics metrics = new MybatisPlusMetrics(meterRegistry);

        java.util.concurrent.Executor rejectingExecutor = task -> {
            throw new RejectedExecutionException("queue full");
        };

        DataChangeAuditInterceptor redactionInterceptor = new DataChangeAuditInterceptor(
                props,
                List.of(
                        records -> { throw new IllegalStateException("provider-1 down"); },
                        survivingProviderRecords::addAll
                ),
                rejectingExecutor,
                null,
                null,
                "SYSTEM",
                metrics
        );

        SensitiveAuditEntity before = new SensitiveAuditEntity();
        before.setId(100L);
        before.setSecretCard("6222021234567890");
        before.setMobile("13812345678");
        before.setLongRemark("old-remark");
        before.setAmount(new BigDecimal("10.00"));
        before.setClearableTag("VIP");

        SensitiveAuditEntity after = new SensitiveAuditEntity();
        after.setId(100L);
        after.setSecretCard("6222029999999999");
        after.setMobile("13987654321");
        after.setLongRemark("A".repeat(80));
        after.setAmount(new BigDecimal("10.0")); // 仅精度标度不同，数值相等不应产出 Diff
        after.setClearableTag(null); // FieldStrategy.ALWAYS 显式置空应被精准识别

        // 通过反射验证 computeDiffs 与 dispatchRecords（聚焦三层脱敏与降级分发核心契约）
        com.baomidou.mybatisplus.core.MybatisConfiguration mpConfig = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        org.apache.ibatis.builder.MapperBuilderAssistant assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(mpConfig, "");
        com.baomidou.mybatisplus.core.metadata.TableInfo tableInfo =
                com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, SensitiveAuditEntity.class);
        Method resolveAuditMeta = DataChangeAuditInterceptor.class.getDeclaredMethod("resolveAuditMeta", MappedStatement.class, Object.class);
        resolveAuditMeta.setAccessible(true);
        Object auditMeta = resolveAuditMeta.invoke(redactionInterceptor, updateMs, after);

        Method computeDiffs = DataChangeAuditInterceptor.class.getDeclaredMethod(
                "computeDiffs", Object.class, Object.class, com.baomidou.mybatisplus.core.metadata.TableInfo.class, auditMeta.getClass());
        computeDiffs.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<FieldDiff> diffs = (List<FieldDiff>) computeDiffs.invoke(redactionInterceptor, before, after, tableInfo, auditMeta);

        Map<String, FieldDiff> diffMap = new LinkedHashMap<>();
        diffs.forEach(d -> diffMap.put(d.getPropertyName(), d));

        // 规则 A：@FieldEncrypt 强制熔断掩码，绝不泄露明文卡号
        assertThat(diffMap).containsKey("secretCard");
        assertThat(diffMap.get("secretCard").getOldValue()).isEqualTo("***[REDACTED]");
        assertThat(diffMap.get("secretCard").getNewValue()).isEqualTo("***[REDACTED]");
        // 规则 B：@FieldSensitive 按 MOBILE_PHONE 动态脱敏
        assertThat(diffMap).containsKey("mobile");
        assertThat(String.valueOf(diffMap.get("mobile").getOldValue())).isEqualTo("138****5678");
        assertThat(String.valueOf(diffMap.get("mobile").getNewValue())).isEqualTo("139****4321");
        // 规则 C：超长字段截断保护
        assertThat(diffMap).containsKey("longRemark");
        assertThat(String.valueOf(diffMap.get("longRemark").getNewValue())).endsWith("...").hasSize(35);
        // 规则 D：BigDecimal 10.00 vs 10.0 无虚假 Diff
        assertThat(diffMap).doesNotContainKey("amount");
        // 规则 E：FieldStrategy.ALWAYS 置空被精准捕捉
        assertThat(diffMap).containsKey("clearableTag");
        assertThat(diffMap.get("clearableTag").getOldValue()).isEqualTo("VIP");
        assertThat(diffMap.get("clearableTag").getNewValue()).isNull();

        // 验证多 Provider 故障隔离 + 线程池拒绝同步降级 + 指标记录
        DataChangeRecord rec = new DataChangeRecord();
        rec.setTableName("t_obs_audit");
        rec.setChangeType(ChangeType.UPDATE);
        rec.setDiffs(diffs);
        Method scheduleRecords = DataChangeAuditInterceptor.class.getDeclaredMethod("scheduleRecords", List.class);
        scheduleRecords.setAccessible(true);
        scheduleRecords.invoke(redactionInterceptor, Collections.singletonList(rec));

        assertThat(survivingProviderRecords).hasSize(1);
        assertThat(meterRegistry.get(MybatisPlusMetrics.AUDIT_CHANGE_TOTAL_METRIC)
                .tag("outcome", "rejected").counter().count()).isEqualTo(1.0d);
    }

    @Test
    @DisplayName("并发对抗压测：多线程并发执行 EncryptTypeHandler 与 DataChangeAuditContextHolder 重入闭环零竞态零残留")
    void shouldRemainThreadSafeUnderHighConcurrency() throws Exception {
        MybatisPlusProperties.CryptoProperties cryptoProps = new MybatisPlusProperties.CryptoProperties();
        cryptoProps.setSecretKey("raw:concurrency-stress-key-2026");
        EncryptTypeHandler.configure(cryptoProps);

        int threads = 16;
        int iterations = 100;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                futures.add(pool.submit(() -> {
                    startGate.await();
                    for (int i = 0; i < iterations; i++) {
                        String plain = "user-" + tid + "-" + i;
                        String cipher = EncryptTypeHandler.encrypt(plain);
                        assertThat(EncryptTypeHandler.decrypt(cipher)).isEqualTo(plain);

                        String det = EncryptTypeHandler.encryptDeterministic(plain);
                        assertThat(EncryptTypeHandler.decrypt(det)).isEqualTo(plain);

                        assertThat(DataChangeAuditContextHolder.isAuditDisabled()).isFalse();
                        DataChangeAuditContextHolder.runWithoutAudit(() -> {
                            assertThat(DataChangeAuditContextHolder.isAuditDisabled()).isTrue();
                            DataChangeAuditContextHolder.runWithoutAudit(() ->
                                    assertThat(DataChangeAuditContextHolder.getDisableDepth()).isEqualTo(2));
                            assertThat(DataChangeAuditContextHolder.getDisableDepth()).isEqualTo(1);
                        });
                        assertThat(DataChangeAuditContextHolder.isAuditDisabled()).isFalse();
                    }
                    return null;
                }));
            }
            startGate.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private static Invocation mockInvocation(
            MappedStatement ms, Object param, String sql, java.util.concurrent.Callable<Object> action) throws Exception {
        Configuration config = ms.getConfiguration();
        BoundSql boundSql = new BoundSql(config, sql, List.of(), param);
        StatementHandlerHolder holder = new StatementHandlerHolder(ms, boundSql, action);
        Method queryMethod = org.apache.ibatis.executor.statement.StatementHandler.class
                .getMethod("query", java.sql.Statement.class, org.apache.ibatis.session.ResultHandler.class);
        return new Invocation(holder, queryMethod, new Object[]{null, null});
    }

    static class StatementHandlerHolder implements org.apache.ibatis.executor.statement.StatementHandler {
        private final MappedStatement mappedStatement;
        private final BoundSql boundSql;
        private final java.util.concurrent.Callable<Object> action;

        StatementHandlerHolder(MappedStatement mappedStatement, BoundSql boundSql, java.util.concurrent.Callable<Object> action) {
            this.mappedStatement = mappedStatement;
            this.boundSql = boundSql;
            this.action = action;
        }

        public MappedStatement getMappedStatement() {
            return mappedStatement;
        }

        @Override
        public java.sql.Statement prepare(java.sql.Connection connection, Integer transactionTimeout) {
            return null;
        }

        @Override
        public void parameterize(java.sql.Statement statement) {
        }

        @Override
        public void batch(java.sql.Statement statement) {
        }

        @Override
        public int update(java.sql.Statement statement) {
            return 0;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <E> List<E> query(java.sql.Statement statement, org.apache.ibatis.session.ResultHandler resultHandler) throws java.sql.SQLException {
            try {
                return (List<E>) action.call();
            } catch (RuntimeException re) {
                throw re;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Override
        public <E> org.apache.ibatis.cursor.Cursor<E> queryCursor(java.sql.Statement statement) {
            return null;
        }

        @Override
        public BoundSql getBoundSql() {
            return boundSql;
        }

        @Override
        public org.apache.ibatis.executor.parameter.ParameterHandler getParameterHandler() {
            return null;
        }
    }
}
