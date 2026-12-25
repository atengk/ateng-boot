package io.github.atengk.boot.mybatisplus.util;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.mybatisplus.annotation.ConflictKeys;
import io.github.atengk.boot.mybatisplus.enums.LockMode;
import io.github.atengk.boot.mybatisplus.injector.methods.UpdateBatchSomeColumn;
import io.github.atengk.boot.mybatisplus.injector.methods.UpsertBatchSomeColumn;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.apache.ibatis.cursor.Cursor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 批量注入器、受管流式游标、乐观锁/悲观锁与分页白名单极限对抗单元测试
 *
 * @author Ateng
 * @since 2026-12-25
 */
@DisplayName("批量注入器、流式游标、并发锁与分页安全极限测试")
class BatchStreamLockHardeningTest {

    interface HardeningSkuMapper extends com.baomidou.mybatisplus.core.mapper.BaseMapper<HardeningSkuEntity> {
        int upsertBatchSomeColumn(List<HardeningSkuEntity> list);
        int updateBatchSomeColumn(List<HardeningSkuEntity> list);
    }

    @TableName("t_hardening_sku")
    @ConflictKeys(value = {"sku_code"}, where = "deleted = 0")
    static class HardeningSkuEntity {
        @TableId
        private Long id;
        private String skuCode;
        private String skuName;
        private String tenantId;
        @Version
        private Integer version;
        @TableField(updateStrategy = FieldStrategy.NEVER)
        private String immutableCode;
        @TableField(select = false)
        private String hiddenSecret;
        private String apiKey;

        HardeningSkuEntity() {}

        HardeningSkuEntity(Long id, String skuCode, String skuName) {
            this.id = id;
            this.skuCode = skuCode;
            this.skuName = skuName;
        }

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getSkuCode() { return skuCode; }
        public void setSkuCode(String skuCode) { this.skuCode = skuCode; }
        public String getSkuName() { return skuName; }
        public void setSkuName(String skuName) { this.skuName = skuName; }
        public String getTenantId() { return tenantId; }
        public void setTenantId(String tenantId) { this.tenantId = tenantId; }
        public Integer getVersion() { return version; }
        public void setVersion(Integer version) { this.version = version; }
        public String getImmutableCode() { return immutableCode; }
        public void setImmutableCode(String immutableCode) { this.immutableCode = immutableCode; }
        public String getHiddenSecret() { return hiddenSecret; }
        public void setHiddenSecret(String hiddenSecret) { this.hiddenSecret = hiddenSecret; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    }

    @AfterEach
    void resetAllStaticState() {
        PessimisticLockUtil.resetDbType();
        OptimisticLockTemplate.reset();
        BatchUtil.reset();
        PageUtil.setDefaultMaxLimit(PageUtil.DEFAULT_MAX_LIMIT);
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
    }

    @Test
    @DisplayName("UpsertBatchSomeColumn 应支持 PG 部分索引 WHERE、SQLite、MySQL 8 行别名、排除危险更新列及 Oracle Fail-Fast")
    void shouldGenerateDialectAwareUpsertAndFailFastOnUnsupportedDialect() {
        MybatisConfiguration config = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        assistant.setCurrentNamespace(HardeningSkuMapper.class.getName());
        TableInfo tableInfo = TableInfoHelper.initTableInfo(assistant, HardeningSkuEntity.class);

        UpsertBatchSomeColumn method = new UpsertBatchSomeColumn();
        method.setExcludedUpdateColumns(Set.of("tenant_id"));
        method.inject(assistant, HardeningSkuMapper.class, HardeningSkuEntity.class, tableInfo);
        MappedStatement ms = config.getMappedStatement(HardeningSkuMapper.class.getName() + "." + UpsertBatchSomeColumn.METHOD_NAME);

        List<HardeningSkuEntity> rows = List.of(new HardeningSkuEntity(1L, "SKU-1", "商品1"));
        Object param = Collections.singletonMap("list", rows);

        // 1. PostgreSQL：包含 ON CONFLICT (sku_code) WHERE deleted = 0 DO UPDATE，且不覆盖 version / tenant_id / NEVER 列
        PessimisticLockUtil.runWithDbType(DbType.POSTGRE_SQL, () -> {
            BoundSql boundSql = ms.getBoundSql(param);
            String sql = boundSql.getSql();
            assertThat(sql).containsIgnoringCase("ON CONFLICT (sku_code) WHERE deleted = 0 DO UPDATE SET");
            assertThat(sql).contains("sku_name = EXCLUDED.sku_name");
            assertThat(sql).doesNotContain("version = EXCLUDED.version");
            assertThat(sql).doesNotContain("tenant_id = EXCLUDED.tenant_id");
            assertThat(sql).doesNotContain("immutable_code = EXCLUDED.immutable_code");
        });

        // 2. SQLite：同样生成标准 ON CONFLICT (...) DO UPDATE SET ... = excluded....
        PessimisticLockUtil.runWithDbType(DbType.SQLITE, () -> {
            String sql = ms.getBoundSql(param).getSql();
            assertThat(sql).containsIgnoringCase("ON CONFLICT (sku_code)");
            assertThat(sql).containsIgnoringCase("DO UPDATE SET");
        });

        // 3. Oracle：明确 Fail-Fast 抛出 UnsupportedOperationException，绝不静默生成 MySQL SQL
        PessimisticLockUtil.runWithDbType(DbType.ORACLE, () -> {
            assertThatThrownBy(() -> ms.getBoundSql(param))
                    .isInstanceOf(UnsupportedOperationException.class);
        });

        // 4. MySQL 8 行别名模式：生成 AS _ateng_new ON DUPLICATE KEY UPDATE sku_name = _ateng_new.sku_name
        MybatisConfiguration mysql8Config = new MybatisConfiguration();
        MapperBuilderAssistant mysql8Assistant = new MapperBuilderAssistant(mysql8Config, "");
        mysql8Assistant.setCurrentNamespace(HardeningSkuMapper.class.getName() + "Mysql8");
        UpsertBatchSomeColumn mysql8Method = new UpsertBatchSomeColumn(DbType.MYSQL)
                .setMysqlUpsertUseAlias(true)
                .setExcludedUpdateColumns(Set.of("tenant_id"));
        mysql8Method.inject(mysql8Assistant, HardeningSkuMapper.class, HardeningSkuEntity.class, tableInfo);
        MappedStatement mysql8Ms = mysql8Config.getMappedStatement(HardeningSkuMapper.class.getName() + "Mysql8." + UpsertBatchSomeColumn.METHOD_NAME);
        PessimisticLockUtil.runWithDbType(DbType.MYSQL, () -> {
            String sql = mysql8Ms.getBoundSql(param).getSql();
            assertThat(sql).contains("AS _ateng_new");
            assertThat(sql).contains("_ateng_new.sku_name");
            assertThat(sql).doesNotContain("VALUES(sku_name)");
        });
    }

    @Test
    @DisplayName("UpdateBatchSomeColumn 应对重复主键执行 Last-Write-Wins 去重并兼容不可变单元素 Map")
    void shouldDeduplicateDuplicatePrimaryKeysWithLastWriteWinsAndSupportImmutableMap() {
        MybatisConfiguration config = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(config, "");
        assistant.setCurrentNamespace(HardeningSkuMapper.class.getName() + "Upd");
        TableInfo tableInfo = TableInfoHelper.initTableInfo(assistant, HardeningSkuEntity.class);

        UpdateBatchSomeColumn method = new UpdateBatchSomeColumn();
        method.inject(assistant, HardeningSkuMapper.class, HardeningSkuEntity.class, tableInfo);
        MappedStatement ms = config.getMappedStatement(HardeningSkuMapper.class.getName() + "Upd." + UpdateBatchSomeColumn.METHOD_NAME);

        // 重复主键 ID=2 出现两次，且与 ID=1 乱序传入
        HardeningSkuEntity first = new HardeningSkuEntity(2L, "SKU-2", "旧名称");
        HardeningSkuEntity second = new HardeningSkuEntity(1L, "SKU-1", "商品1");
        HardeningSkuEntity latest = new HardeningSkuEntity(2L, "SKU-2", "最新名称");

        BoundSql boundSql = ms.getBoundSql(Collections.singletonMap("list", List.of(first, second, latest)));
        @SuppressWarnings("unchecked")
        List<HardeningSkuEntity> normalized = (List<HardeningSkuEntity>) ((java.util.Map<?, ?>) boundSql.getParameterObject()).get("list");
        assertThat(normalized).hasSize(2);
        assertThat(normalized.get(0).getId()).isEqualTo(1L);
        assertThat(normalized.get(1).getId()).isEqualTo(2L);
        assertThat(normalized.get(1).getSkuName()).isEqualTo("最新名称");
    }

    @Test
    @DisplayName("StreamingQueryTemplate 应支持 forEachBatchWhile 短路、maxBatchSize 钳制、executeInNewTransaction 与 executeWritable")
    void shouldEnforceBatchCapShortCircuitAndTransactionModesInStreamingQueryTemplate() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        List<TransactionDefinition> capturedDefs = new ArrayList<>();
        when(tm.getTransaction(any())).thenAnswer(invocation -> {
            capturedDefs.add(invocation.getArgument(0));
            return new SimpleTransactionStatus();
        });

        MybatisPlusProperties.StreamingProperties streamingProps = new MybatisPlusProperties.StreamingProperties();
        streamingProps.setMaxBatchSize(3);
        streamingProps.setTransactionTimeout(Duration.ofSeconds(120));
        StreamingQueryTemplate template = new StreamingQueryTemplate(tm, streamingProps);

        // 1. forEachBatchWhile：超过 maxBatchSize=3 立即 Fail-Fast 阻断；合法 batchSize=3 处理 2 批后返回 false 短路退出
        assertThatThrownBy(() -> template.forEachBatchWhile(
                () -> stubCursor(List.of(1, 2, 3, 4), new AtomicBoolean()),
                10,
                batch -> true
        )).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxBatchSize");

        AtomicBoolean cursorClosed = new AtomicBoolean(false);
        List<List<Integer>> seenBatches = new ArrayList<>();
        template.forEachBatchWhile(
                () -> stubCursor(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9), cursorClosed),
                3,
                batch -> {
                    seenBatches.add(batch);
                    return seenBatches.size() < 2;
                }
        );
        assertThat(seenBatches).containsExactly(List.of(1, 2, 3), List.of(4, 5, 6));
        assertThat(cursorClosed.get()).isTrue();

        // 2. executeInNewTransaction 与 executeWritable 事务传播和只读属性校验
        capturedDefs.clear();
        template.executeInNewTransaction(() -> stubCursor(List.of("a"), new AtomicBoolean()), cursor -> {
            cursor.iterator().next();
            return 1;
        });
        template.executeWritable(() -> stubCursor(List.of("b"), new AtomicBoolean()), cursor -> {
            cursor.iterator().next();
            return 1;
        });
        assertThat(capturedDefs).hasSize(2);
        assertThat(capturedDefs.get(0).getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThat(capturedDefs.get(0).isReadOnly()).isTrue();
        assertThat(capturedDefs.get(0).getTimeout()).isEqualTo(120);
        assertThat(capturedDefs.get(1).isReadOnly()).isFalse();
        verify(tm, org.mockito.Mockito.atLeast(3)).commit(any(TransactionStatus.class));
    }

    @Test
    @DisplayName("OptimisticLockTemplate 应拦截外层活跃事务、支持 executeInNewTransaction 并校验 maxAttempts 上限")
    void shouldGuardActiveTransactionAndSupportNewTxRetryInOptimisticLockTemplate() {
        // 1. 外层活跃事务 + failOnActiveTransaction=true 必须快速失败
        OptimisticLockTemplate.setFailOnActiveTransaction(true);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThatThrownBy(() -> OptimisticLockTemplate.execute(() -> "entity", e -> true, 3, Duration.ofMillis(1)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("REPEATABLE READ");

        // 2. 超过 maxAttempts=100 上限快速失败
        TransactionSynchronizationManager.setActualTransactionActive(false);
        assertThatThrownBy(() -> OptimisticLockTemplate.execute(() -> "entity", e -> true, 101, Duration.ofMillis(1)))
                .isInstanceOf(IllegalArgumentException.class);

        // 3. executeInNewTransaction 在外层活跃事务中每轮独立 REQUIRES_NEW 重试成功
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        List<Integer> propagations = new ArrayList<>();
        when(tm.getTransaction(any())).thenAnswer(inv -> {
            TransactionDefinition def = inv.getArgument(0);
            propagations.add(def.getPropagationBehavior());
            return new SimpleTransactionStatus();
        });
        AtomicInteger attempt = new AtomicInteger(0);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        String result = OptimisticLockTemplate.executeInNewTransaction(
                tm,
                () -> "v" + attempt.incrementAndGet(),
                e -> attempt.get() >= 2,
                3,
                Duration.ofMillis(1)
        );
        assertThat(result).isEqualTo("v2");
        assertThat(propagations).containsExactly(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW,
                TransactionDefinition.PROPAGATION_REQUIRES_NEW
        );
    }

    @Test
    @DisplayName("PessimisticLockUtil 应按方言与 MySQL 版本 Fail-Fast、校验活跃事务并无损恢复调用方 Wrapper")
    void shouldEnforceDialectVersionTransactionAndWrapperRestorationInPessimisticLockUtil() {
        // 1. SQL Server 不支持尾部 FOR UPDATE
        PessimisticLockUtil.runWithDbType(DbType.SQL_SERVER, () -> {
            LambdaQueryWrapper<HardeningSkuEntity> w = new LambdaQueryWrapper<>();
            assertThatThrownBy(() -> PessimisticLockUtil.forUpdate(w))
                    .isInstanceOf(UnsupportedOperationException.class);
        });

        // 2. Oracle 不支持 FOR SHARE
        PessimisticLockUtil.runWithDbType(DbType.ORACLE, () -> {
            LambdaQueryWrapper<HardeningSkuEntity> w = new LambdaQueryWrapper<>();
            assertThatThrownBy(() -> PessimisticLockUtil.apply(w, LockMode.FOR_SHARE))
                    .isInstanceOf(UnsupportedOperationException.class);
        });

        // 3. MySQL 5.7 拒绝 SKIP_LOCKED / NOWAIT
        PessimisticLockUtil.setDbType(DbType.MYSQL);
        PessimisticLockUtil.setDatabaseVersion(DbType.MYSQL, "5.7.44-log");
        assertThatThrownBy(() -> PessimisticLockUtil.apply(new LambdaQueryWrapper<>(), LockMode.SKIP_LOCKED))
                .isInstanceOf(UnsupportedOperationException.class)
                .hasMessageContaining("MySQL 8.0");
        assertThatThrownBy(() -> PessimisticLockUtil.apply(new LambdaQueryWrapper<>(), LockMode.NOWAIT))
                .isInstanceOf(UnsupportedOperationException.class);

        // 3.5 多数据源跨方言版本隔离：主库 H2(2.2.224) 或 MySQL 5.7 不得误伤切换至 POSTGRE_SQL / MARIADB 的 SKIP_LOCKED
        PessimisticLockUtil.setDbType(DbType.H2);
        PessimisticLockUtil.setDatabaseVersion(DbType.H2, "2.2.224");
        PessimisticLockUtil.runWithDbType(DbType.POSTGRE_SQL, () -> {
            LambdaQueryWrapper<HardeningSkuEntity> pgW = new LambdaQueryWrapper<>();
            PessimisticLockUtil.apply(pgW, LockMode.SKIP_LOCKED);
            assertThat(pgW.getSqlSegment()).contains("FOR UPDATE SKIP LOCKED");
        });
        PessimisticLockUtil.runWithDbType(DbType.MARIADB, () -> {
            LambdaQueryWrapper<HardeningSkuEntity> mariaW = new LambdaQueryWrapper<>();
            PessimisticLockUtil.apply(mariaW, LockMode.NOWAIT);
            assertThat(mariaW.getSqlSegment()).contains("FOR UPDATE NOWAIT");
        });

        // 4. requireTransaction=true 时在无事务上下文调用立即抛错
        PessimisticLockUtil.resetDbType();
        PessimisticLockUtil.setRequireTransaction(true);
        assertThatThrownBy(() -> PessimisticLockUtil.validateTransactionContext("getByIdForUpdate"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("事务");

        // 5. restoreLastSql 无损恢复调用方 Wrapper
        LambdaQueryWrapper<HardeningSkuEntity> callerWrapper = new LambdaQueryWrapper<>();
        callerWrapper.last("LIMIT 5");
        String snapshot = PessimisticLockUtil.getExistingLastSql(callerWrapper);
        PessimisticLockUtil.apply(callerWrapper, LockMode.FOR_UPDATE);
        assertThat(callerWrapper.getSqlSegment()).contains("FOR UPDATE");
        PessimisticLockUtil.restoreLastSql(callerWrapper, snapshot);
        assertThat(PessimisticLockUtil.getExistingLastSql(callerWrapper)).isEqualTo(snapshot).contains("LIMIT 5");
    }

    @Test
    @DisplayName("PageUtil 应拦截分页偏移溢出、@TableField(select=false) 及尾部敏感词排序，并钳制最大排序项")
    void shouldGuardOffsetOverflowSensitiveSortAndMaxSortsInPageUtil() {
        // 1. 偏移溢出阻断
        PageQuery overflowQuery = new PageQuery();
        overflowQuery.setCurrent(Long.MAX_VALUE / 2);
        overflowQuery.setSize(100L);
        assertThatThrownBy(() -> PageUtil.toPage(overflowQuery))
                .isInstanceOf(BusinessException.class);

        // 2. @TableField(select=false) 与敏感尾部字段（apiKey）均被拦截剔除，仅合法业务字段放行
        PageQuery sortQuery = new PageQuery();
        sortQuery.setCurrent(1L);
        sortQuery.setSize(10L);
        sortQuery.addSort("skuCode", true);
        sortQuery.addSort("hiddenSecret", false);
        sortQuery.addSort("apiKey", false);
        var page = PageUtil.toPage(sortQuery, HardeningSkuEntity.class);
        assertThat(page.orders()).hasSize(1);
        assertThat(page.orders().get(0).getColumn()).isEqualTo("sku_code");

        // 3. 敏感字段判定单点真源验证（支持表别名剥离与尾词）
        assertThat(PageUtil.isSensitiveFieldName("u.apiKey")).isTrue();
        assertThat(PageUtil.isSensitiveFieldName("access_token")).isTrue();
        assertThat(PageUtil.isSensitiveFieldName("sku_code")).isFalse();
    }

    private static <T> Cursor<T> stubCursor(List<T> items, AtomicBoolean closedFlag) {
        return new Cursor<>() {
            private int idx = -1;

            @Override
            public boolean isOpen() {
                return !closedFlag.get();
            }

            @Override
            public boolean isConsumed() {
                return idx >= items.size() - 1;
            }

            @Override
            public int getCurrentIndex() {
                return idx;
            }

            @Override
            public Iterator<T> iterator() {
                Iterator<T> delegate = items.iterator();
                return new Iterator<>() {
                    @Override
                    public boolean hasNext() {
                        return delegate.hasNext();
                    }

                    @Override
                    public T next() {
                        idx++;
                        return delegate.next();
                    }
                };
            }

            @Override
            public void close() {
                closedFlag.set(true);
            }
        };
    }
}
