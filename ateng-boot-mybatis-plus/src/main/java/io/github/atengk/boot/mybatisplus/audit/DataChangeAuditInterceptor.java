package io.github.atengk.boot.mybatisplus.audit;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.enums.SqlMethod;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import io.github.atengk.boot.core.annotation.FieldSensitive;
import io.github.atengk.boot.core.context.AsyncContext;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.spi.CurrentUserProvider;
import io.github.atengk.boot.mybatisplus.annotation.AuditChange;
import io.github.atengk.boot.mybatisplus.annotation.FieldEncrypt;
import io.github.atengk.boot.mybatisplus.context.LogicDeleteContextHolder;
import io.github.atengk.boot.mybatisplus.dynamicquery.DynamicSqlProjectionResolver;
import io.github.atengk.boot.mybatisplus.handler.EncryptTypeHandler;
import io.github.atengk.boot.mybatisplus.metrics.MybatisPlusMetricsRecorder;
import io.github.atengk.boot.mybatisplus.properties.AuditChangeProperties;
import io.github.atengk.boot.mybatisplus.util.MybatisInterceptorUtil;
import io.github.atengk.boot.mybatisplus.util.PageUtil;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.RowBounds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.GenericTypeResolver;
import org.springframework.core.Ordered;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.Serializable;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 数据变更 Diff 审计拦截器
 * <p>
 * 拦截 MyBatis {@link Executor#update}（覆盖 UPDATE 与 DELETE 操作），并实现 {@link Ordered}
 * 保证外层顺序稳定；具备三级立体开关治理、严格非重放异常隔离（杜绝业务 SQL 抛错后被二次执行）、
 * 批量 {@code selectBatchIds} 单查询消解 N+1、三道隐私安全防线（加密字段脱敏熔断 / {@link FieldSensitive}
 * 展示掩码 / 超长截断）、{@link BigDecimal}/{@link Date}/数组精确等价判别、{@link FieldStrategy#ALWAYS}
 * 置空变更感知、合并态真实 {@code afterSnapshot}、事务前冻结异步四维上下文快照及多 Provider 异常隔离。
 * </p>
 *
 * @author Ateng
 * @since 2026-10-19
 */
@Intercepts({
        @Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class})
})
public class DataChangeAuditInterceptor implements Interceptor, Ordered {

    private static final Logger log = LoggerFactory.getLogger(DataChangeAuditInterceptor.class);

    private static final String MDC_TRACE_ID_KEY = "traceId";
    private static final String ENCRYPTED_REDACTED = "***[REDACTED]";

    private final AuditChangeProperties properties;
    private final List<DataChangeAuditProvider> auditProviders;
    private final java.util.concurrent.Executor taskExecutor;
    private final ApplicationEventPublisher eventPublisher;
    private final CurrentUserProvider currentUserProvider;
    private final String defaultOperator;
    private final MybatisPlusMetricsRecorder metricsRecorder;

    private final Map<String, AuditMeta> auditMetaCache = new ConcurrentHashMap<>();

    public DataChangeAuditInterceptor(AuditChangeProperties properties,
                                      DataChangeAuditProvider auditProvider,
                                      java.util.concurrent.Executor taskExecutor,
                                      ApplicationEventPublisher eventPublisher,
                                      String defaultOperator) {
        this(properties, auditProvider != null ? List.of(auditProvider) : List.of(),
                taskExecutor, eventPublisher, null, defaultOperator, MybatisPlusMetricsRecorder.NOOP);
    }

    public DataChangeAuditInterceptor(AuditChangeProperties properties,
                                      DataChangeAuditProvider auditProvider,
                                      java.util.concurrent.Executor taskExecutor,
                                      ApplicationEventPublisher eventPublisher,
                                      CurrentUserProvider currentUserProvider,
                                      String defaultOperator) {
        this(properties, auditProvider != null ? List.of(auditProvider) : List.of(),
                taskExecutor, eventPublisher, currentUserProvider, defaultOperator, MybatisPlusMetricsRecorder.NOOP);
    }

    public DataChangeAuditInterceptor(AuditChangeProperties properties,
                                      List<DataChangeAuditProvider> auditProviders,
                                      java.util.concurrent.Executor taskExecutor,
                                      ApplicationEventPublisher eventPublisher,
                                      CurrentUserProvider currentUserProvider,
                                      String defaultOperator,
                                      MybatisPlusMetricsRecorder metricsRecorder) {
        this.properties = properties != null ? properties : new AuditChangeProperties();
        this.auditProviders = (auditProviders != null && !auditProviders.isEmpty())
                ? List.copyOf(auditProviders)
                : List.of();
        this.taskExecutor = taskExecutor;
        this.eventPublisher = eventPublisher;
        this.currentUserProvider = currentUserProvider;
        this.defaultOperator = (defaultOperator != null && !defaultOperator.isBlank()) ? defaultOperator : "SYSTEM";
        this.metricsRecorder = metricsRecorder != null ? metricsRecorder : MybatisPlusMetricsRecorder.NOOP;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 100;
    }

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        // 1. 第一级开关、编程式禁用闭包与审计回调重入防线
        if (!properties.isEnabled()
                || DataChangeAuditContextHolder.isAuditDisabled()
                || DataChangeAuditContextHolder.isInAuditCallback()) {
            return invocation.proceed();
        }
        if (auditProviders.isEmpty() && !properties.isPublishEvent()) {
            return invocation.proceed();
        }

        MappedStatement ms = (MappedStatement) invocation.getArgs()[0];
        SqlCommandType commandType = ms.getSqlCommandType();
        if (commandType != SqlCommandType.UPDATE && commandType != SqlCommandType.DELETE) {
            return invocation.proceed();
        }

        Object parameter = invocation.getArgs()[1];
        Executor executor = (Executor) invocation.getTarget();

        // 2. 第二级：前置审计元数据解析与前置快照捕获（独立旁路隔离，异常绝不影响业务 SQL 执行）
        PreAuditPlan prePlan = null;
        try {
            AuditMeta meta = resolveAuditMeta(ms, parameter);
            if (meta != null && meta.shouldAudit()) {
                TableInfo tableInfo = meta.getTableInfo();
                if (tableInfo != null && tableInfo.havePK()) {
                    prePlan = preparePreAudit(executor, ms, parameter, commandType, tableInfo, meta);
                }
            }
        } catch (Throwable preEx) {
            log.warn("数据变更审计前置快照阶段异常，已跳过本次审计不影响业务执行: statementId={}, error={}",
                    ms.getId(), preEx.getMessage(), preEx);
            prePlan = null;
        }

        // 3. 第三级：严格非包裹执行业务 DML（物理 SQL 绝对只执行一次，严禁捕获后重放！）
        Object result = invocation.proceed();

        // 4. 第四级：后置 Diff 计算与事务提交后派发（独立旁路隔离，异常绝不回滚业务事务）
        if (prePlan != null) {
            try {
                completePostAudit(executor, ms, prePlan, result);
            } catch (Throwable postEx) {
                log.warn("数据变更审计后置 Diff 派发阶段异常，已旁路忽略不影响业务结果: statementId={}, error={}",
                        ms.getId(), postEx.getMessage(), postEx);
            }
        }

        return result;
    }

    /**
     * 前置审计规划与快照抓取阶段（独立于主 DML 执行）
     */
    private PreAuditPlan preparePreAudit(Executor executor,
                                         MappedStatement ms,
                                         Object parameter,
                                         SqlCommandType commandType,
                                         TableInfo tableInfo,
                                         AuditMeta meta) {
        int maxDiffRows = properties.getMaxDiffRows() > 0 ? properties.getMaxDiffRows() : 100;
        boolean logicDelete = (commandType == SqlCommandType.UPDATE) && isLogicDelete(ms, tableInfo, parameter);

        // ---------- 分支 A: DELETE（物理删除或识别出的逻辑删除） ----------
        if (commandType == SqlCommandType.DELETE || logicDelete) {
            Collection<?> batchIds = extractBatchIds(parameter);
            if (batchIds != null && !batchIds.isEmpty()) {
                if (batchIds.size() > maxDiffRows) {
                    return PreAuditPlan.batchDeleteDegraded(tableInfo, meta, maxDiffRows);
                }
                Map<Object, Object> beforeSnapshots = fetchRecordsByIds(executor, ms, tableInfo, batchIds);
                return PreAuditPlan.batchDelete(tableInfo, meta, maxDiffRows, batchIds, beforeSnapshots);
            }

            Object id = extractSingleId(parameter, tableInfo);
            if (id != null) {
                Object beforeEntity = fetchRecordById(executor, ms, tableInfo, id, true);
                return PreAuditPlan.singleDelete(tableInfo, meta, maxDiffRows, id, beforeEntity);
            }

            return PreAuditPlan.conditionalDelete(tableInfo, meta, maxDiffRows);
        }

        // ---------- 分支 B: UPDATE ----------
        Collection<?> batchEntities = extractBatchEntities(parameter);
        if (batchEntities != null) {
            if (batchEntities.size() > maxDiffRows) {
                return PreAuditPlan.batchUpdateDegraded(tableInfo, meta, maxDiffRows);
            }
            List<Object> ids = new ArrayList<>(batchEntities.size());
            for (Object entity : batchEntities) {
                if (entity != null) {
                    Object id = tableInfo.getPropertyValue(entity, tableInfo.getKeyProperty());
                    if (id != null) {
                        ids.add(id);
                    }
                }
            }
            Map<Object, Object> beforeSnapshots = fetchRecordsByIds(executor, ms, tableInfo, ids);
            return PreAuditPlan.batchUpdate(tableInfo, meta, maxDiffRows, batchEntities, beforeSnapshots);
        }

        Object entity = extractSingleEntity(parameter, meta.getEntityClass());
        if (entity != null) {
            Object id = tableInfo.getPropertyValue(entity, tableInfo.getKeyProperty());
            Object beforeEntity = id != null ? fetchRecordById(executor, ms, tableInfo, id, true) : null;
            return PreAuditPlan.singleUpdate(tableInfo, meta, maxDiffRows, id, entity, beforeEntity);
        }

        Object wrapperId = extractSingleId(parameter, tableInfo);
        Object beforeEntity = wrapperId != null ? fetchRecordById(executor, ms, tableInfo, wrapperId, true) : null;
        return PreAuditPlan.conditionalUpdate(tableInfo, meta, maxDiffRows, wrapperId, beforeEntity);
    }

    /**
     * 后置 Diff 计算与记录调度阶段（仅在主 DML 执行成功后触发）
     */
    private void completePostAudit(Executor executor, MappedStatement ms, PreAuditPlan plan, Object result) {
        int affectedRows = result instanceof Integer ? (Integer) result : 0;
        if (affectedRows <= 0) {
            return;
        }
        TableInfo tableInfo = plan.tableInfo;
        AuditMeta meta = plan.meta;
        int maxDiffRows = plan.maxDiffRows;

        switch (plan.mode) {
            case BATCH_DELETE_DEGRADED -> scheduleRecord(buildDegradedRecord(
                    tableInfo.getTableName(), meta.getEntityClass(), ChangeType.DELETE,
                    affectedRows, meta.getDescription(), maxDiffRows));

            case BATCH_DELETE -> {
                List<DataChangeRecord> records = new ArrayList<>();
                for (Object id : plan.batchItems) {
                    Object before = plan.beforeSnapshots.get(id);
                    if (before != null) {
                        records.add(buildRecord(tableInfo.getTableName(), meta.getEntityClass(), id, ChangeType.DELETE,
                                1, false, meta.getDescription(), Collections.emptyList(),
                                snapshot(before, tableInfo, meta), null));
                    }
                }
                if (records.isEmpty()) {
                    records.add(buildRecord(tableInfo.getTableName(), meta.getEntityClass(), null, ChangeType.DELETE,
                            affectedRows, true, meta.getDescription(), Collections.emptyList(), null, null));
                }
                scheduleRecords(records);
            }

            case SINGLE_DELETE -> {
                boolean degraded = (plan.beforeEntity == null);
                Map<String, Object> beforeSnap = plan.beforeEntity != null ? snapshot(plan.beforeEntity, tableInfo, meta) : null;
                scheduleRecord(buildRecord(tableInfo.getTableName(), meta.getEntityClass(), plan.singleId, ChangeType.DELETE,
                        affectedRows, degraded, meta.getDescription(), Collections.emptyList(), beforeSnap, null));
            }

            case CONDITIONAL_DELETE -> {
                boolean degraded = affectedRows > maxDiffRows;
                scheduleRecord(buildRecord(tableInfo.getTableName(), meta.getEntityClass(), null, ChangeType.DELETE,
                        affectedRows, degraded, meta.getDescription(), Collections.emptyList(), null, null));
            }

            case BATCH_UPDATE_DEGRADED -> scheduleRecord(buildDegradedRecord(
                    tableInfo.getTableName(), meta.getEntityClass(), ChangeType.UPDATE,
                    affectedRows, meta.getDescription(), maxDiffRows));

            case BATCH_UPDATE -> {
                List<DataChangeRecord> records = new ArrayList<>();
                for (Object entity : plan.batchItems) {
                    if (entity == null) {
                        continue;
                    }
                    Object id = tableInfo.getPropertyValue(entity, tableInfo.getKeyProperty());
                    Object before = plan.beforeSnapshots.get(id);
                    if (before != null) {
                        List<FieldDiff> diffs = computeDiffs(before, entity, tableInfo, meta);
                        if (!diffs.isEmpty()) {
                            records.add(buildRecord(tableInfo.getTableName(), meta.getEntityClass(), id, ChangeType.UPDATE,
                                    1, false, meta.getDescription(), diffs,
                                    snapshot(before, tableInfo, meta),
                                    mergedAfterSnapshot(before, entity, tableInfo, meta)));
                        }
                    }
                }
                scheduleRecords(records);
            }

            case SINGLE_UPDATE -> {
                if (plan.beforeEntity != null) {
                    List<FieldDiff> diffs = computeDiffs(plan.beforeEntity, plan.singleEntity, tableInfo, meta);
                    if (!diffs.isEmpty()) {
                        scheduleRecord(buildRecord(tableInfo.getTableName(), meta.getEntityClass(), plan.singleId, ChangeType.UPDATE,
                                affectedRows, false, meta.getDescription(), diffs,
                                snapshot(plan.beforeEntity, tableInfo, meta),
                                mergedAfterSnapshot(plan.beforeEntity, plan.singleEntity, tableInfo, meta)));
                    }
                } else {
                    scheduleRecord(buildRecord(tableInfo.getTableName(), meta.getEntityClass(), plan.singleId, ChangeType.UPDATE,
                            affectedRows, true, meta.getDescription(), Collections.emptyList(),
                            null, snapshot(plan.singleEntity, tableInfo, meta)));
                }
            }

            case CONDITIONAL_UPDATE -> {
                if (plan.beforeEntity != null && plan.singleId != null) {
                    Object afterEntity = fetchRecordById(executor, ms, tableInfo, plan.singleId, true);
                    Map<String, Object> beforeSnap = snapshot(plan.beforeEntity, tableInfo, meta);
                    Map<String, Object> afterSnap = afterEntity != null ? snapshot(afterEntity, tableInfo, meta) : null;
                    List<FieldDiff> diffs = afterEntity != null ? computeDiffs(plan.beforeEntity, afterEntity, tableInfo, meta) : Collections.emptyList();
                    scheduleRecord(buildRecord(tableInfo.getTableName(), meta.getEntityClass(), plan.singleId, ChangeType.UPDATE,
                            affectedRows, false, meta.getDescription(), diffs, beforeSnap, afterSnap));
                } else {
                    boolean degraded = affectedRows > maxDiffRows;
                    scheduleRecord(buildRecord(tableInfo.getTableName(), meta.getEntityClass(), null, ChangeType.UPDATE,
                            affectedRows, degraded, meta.getDescription(), Collections.emptyList(), null, null));
                }
            }
        }
    }

    /**
     * 批量按主键集合一次查出前置快照（优先复用 {@code selectBatchIds} 单查询彻底消解 N+1，缺失语句时优雅降级逐条查）
     */
    private Map<Object, Object> fetchRecordsByIds(Executor executor, MappedStatement ms, TableInfo tableInfo, Collection<?> rawIds) {
        if (rawIds == null || rawIds.isEmpty() || tableInfo == null) {
            return Collections.emptyMap();
        }
        Set<Object> uniqueIds = new LinkedHashSet<>();
        for (Object id : rawIds) {
            if (id != null) {
                uniqueIds.add(id);
            }
        }
        if (uniqueIds.isEmpty()) {
            return Collections.emptyMap();
        }
        if (uniqueIds.size() == 1) {
            Object onlyId = uniqueIds.iterator().next();
            Object entity = fetchRecordById(executor, ms, tableInfo, onlyId, true);
            return entity != null ? Collections.singletonMap(onlyId, entity) : Collections.emptyMap();
        }

        Map<Object, Object> snapshotMap = new LinkedHashMap<>(uniqueIds.size());
        Configuration configuration = ms.getConfiguration();
        String selectBatchIdsStatement = tableInfo.getSqlStatement(SqlMethod.SELECT_BY_IDS.getMethod());
        if (configuration.hasStatement(selectBatchIdsStatement, false)) {
            List<?> rows = LogicDeleteContextHolder.callWithDeleted(() -> {
                try {
                    MappedStatement batchMs = configuration.getMappedStatement(selectBatchIdsStatement);
                    // 仅清理一次一级缓存防同会话原位修改命中脏引用，严禁 N 次循环清理
                    executor.clearLocalCache();
                    Map<String, Object> param = Collections.singletonMap("coll", new ArrayList<>(uniqueIds));
                    return executor.query(batchMs, param, RowBounds.DEFAULT, Executor.NO_RESULT_HANDLER);
                } catch (Throwable t) {
                    log.debug("批量抓取前置快照 selectBatchIds 降级 (table: {}): {}", tableInfo.getTableName(), t.getMessage());
                    return null;
                }
            });
            if (rows != null) {
                for (Object row : rows) {
                    if (row != null) {
                        Object pk = tableInfo.getPropertyValue(row, tableInfo.getKeyProperty());
                        if (pk != null) {
                            snapshotMap.put(pk, row);
                        }
                    }
                }
                return snapshotMap;
            }
        }

        // 兜底：若 Mapper 未注册 selectBatchIds，则清一次缓存后逐条查
        executor.clearLocalCache();
        for (Object id : uniqueIds) {
            Object before = fetchRecordById(executor, ms, tableInfo, id, false);
            if (before != null) {
                snapshotMap.put(id, before);
            }
        }
        return snapshotMap;
    }

    /**
     * 根据主键 ID 在当前事务中抓取实体快照（包裹于 LogicDeleteContextHolder 穿透闭包中，支持回收站恢复与物理销毁快照捕获）
     */
    private Object fetchRecordById(Executor executor, MappedStatement ms, TableInfo tableInfo, Object id, boolean clearCacheFirst) {
        if (id == null || tableInfo == null) {
            return null;
        }
        return LogicDeleteContextHolder.callWithDeleted(() -> {
            try {
                String selectByIdId = tableInfo.getSqlStatement(SqlMethod.SELECT_BY_ID.getMethod());
                Configuration configuration = ms.getConfiguration();
                if (!configuration.hasStatement(selectByIdId, false)) {
                    return null;
                }
                MappedStatement selectMs = configuration.getMappedStatement(selectByIdId);
                if (clearCacheFirst) {
                    executor.clearLocalCache();
                }
                List<?> list = executor.query(selectMs, id, RowBounds.DEFAULT, Executor.NO_RESULT_HANDLER);
                return (list != null && !list.isEmpty()) ? list.get(0) : null;
            } catch (Throwable t) {
                log.debug("抓取实体快照跳过 (table: {}, id: {}): {}", tableInfo.getTableName(), id, t.getMessage());
                return null;
            }
        });
    }

    /**
     * 比对实体属性差异并生成 FieldDiff 列表：
     * <ul>
     *   <li>支持 {@link BigDecimal#compareTo}、{@link Date} 时间戳、数组深等值比较；</li>
     *   <li>支持 {@link FieldStrategy#ALWAYS} 置空（oldVal -> null）变更感知；</li>
     *   <li>先按原始真值精准判等，落盘 {@link FieldDiff} 前再执行三道脱敏/截断安全清洗，杜绝敏感明文泄露。</li>
     * </ul>
     */
    private List<FieldDiff> computeDiffs(Object beforeEntity, Object newEntity, TableInfo tableInfo, AuditMeta meta) {
        if (beforeEntity == null || newEntity == null || tableInfo == null) {
            return Collections.emptyList();
        }
        List<FieldDiff> diffs = new ArrayList<>();
        for (TableFieldInfo fieldInfo : tableInfo.getFieldList()) {
            if (!meta.isFieldAuditable(fieldInfo)) {
                continue;
            }
            String property = fieldInfo.getProperty();
            Object newVal = tableInfo.getPropertyValue(newEntity, property);
            // MyBatis-Plus 默认 NOT_NULL 策略下 null 表示未传不更新；若显式声明 FieldStrategy.ALWAYS 则允许置空更新
            if (newVal == null && fieldInfo.getUpdateStrategy() != FieldStrategy.ALWAYS) {
                continue;
            }
            Object oldVal = tableInfo.getPropertyValue(beforeEntity, property);
            if (!isValueEqual(oldVal, newVal)) {
                Object safeOld = sanitizeAuditValue(fieldInfo, oldVal);
                Object safeNew = sanitizeAuditValue(fieldInfo, newVal);
                diffs.add(FieldDiff.builder()
                        .propertyName(property)
                        .columnName(fieldInfo.getColumn())
                        .oldValue(safeOld)
                        .newValue(safeNew)
                        .fieldType(fieldInfo.getPropertyType().getName())
                        .build());
            }
        }
        return diffs;
    }

    /**
     * 生成受 {@code includeFields / excludeFields} 与三道安全脱敏防线保护的实体快照 Map
     */
    private Map<String, Object> snapshot(Object entity, TableInfo tableInfo, AuditMeta meta) {
        if (entity == null || tableInfo == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> map = new LinkedHashMap<>();
        if (tableInfo.havePK()) {
            map.put(tableInfo.getKeyProperty(), tableInfo.getPropertyValue(entity, tableInfo.getKeyProperty()));
        }
        for (TableFieldInfo fieldInfo : tableInfo.getFieldList()) {
            if (meta != null && !meta.isFieldAuditable(fieldInfo)) {
                continue;
            }
            Object rawVal = tableInfo.getPropertyValue(entity, fieldInfo.getProperty());
            map.put(fieldInfo.getProperty(), sanitizeAuditValue(fieldInfo, rawVal));
        }
        return map;
    }

    /**
     * 针对部分字段更新（{@code updateById} / {@code updateBatch}）合成真实变更后的 {@code afterSnapshot}：
     * 以 {@code beforeEntity} 为基线叠加本次真实写入的新值（含 {@link FieldStrategy#ALWAYS} 置空值），
     * 避免未传入的 {@code null} 字段把原有库内有效值抹成 {@code null}。
     */
    private Map<String, Object> mergedAfterSnapshot(Object beforeEntity, Object newEntity, TableInfo tableInfo, AuditMeta meta) {
        if (beforeEntity == null) {
            return snapshot(newEntity, tableInfo, meta);
        }
        if (newEntity == null || tableInfo == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> map = new LinkedHashMap<>();
        if (tableInfo.havePK()) {
            Object pk = tableInfo.getPropertyValue(newEntity, tableInfo.getKeyProperty());
            if (pk == null) {
                pk = tableInfo.getPropertyValue(beforeEntity, tableInfo.getKeyProperty());
            }
            map.put(tableInfo.getKeyProperty(), pk);
        }
        for (TableFieldInfo fieldInfo : tableInfo.getFieldList()) {
            if (meta != null && !meta.isFieldAuditable(fieldInfo)) {
                continue;
            }
            String property = fieldInfo.getProperty();
            Object newVal = tableInfo.getPropertyValue(newEntity, property);
            Object effectiveVal = (newVal != null || fieldInfo.getUpdateStrategy() == FieldStrategy.ALWAYS)
                    ? newVal
                    : tableInfo.getPropertyValue(beforeEntity, property);
            map.put(property, sanitizeAuditValue(fieldInfo, effectiveVal));
        }
        return map;
    }

    /**
     * 三道审计值安全清洗防线：
     * <ol>
     *   <li>加密与高敏凭据字段（{@code @FieldEncrypt} / {@link EncryptTypeHandler} / 敏感尾词根）强制熔断红字掩码；</li>
     *   <li>标注 {@link FieldSensitive} 的字段按其脱敏策略经 {@code SensitiveType#mask} 展示脱敏；</li>
     *   <li>超长字符串按 {@code maxSnapshotValueLength} 截断防日志与存储膨胀。</li>
     * </ol>
     */
    private Object sanitizeAuditValue(TableFieldInfo fieldInfo, Object rawVal) {
        if (rawVal == null) {
            return null;
        }
        if (properties.isMaskSensitive() && fieldInfo != null) {
            if (isEncryptedOrCredentialField(fieldInfo)) {
                return ENCRYPTED_REDACTED;
            }
            Field field = fieldInfo.getField();
            FieldSensitive fieldSensitive = (field != null) ? field.getAnnotation(FieldSensitive.class) : null;
            if (fieldSensitive != null && rawVal instanceof CharSequence cs) {
                String masked = fieldSensitive.value().mask(
                        cs.toString(),
                        fieldSensitive.startInclude(),
                        fieldSensitive.endExclude(),
                        fieldSensitive.keepHead(),
                        fieldSensitive.keepTail(),
                        fieldSensitive.maskChar()
                );
                return truncateIfOversized(masked);
            }
        }
        return truncateIfOversized(rawVal);
    }

    private static boolean isEncryptedOrCredentialField(TableFieldInfo fieldInfo) {
        Class<?> typeHandler = fieldInfo.getTypeHandler();
        if (typeHandler != null && EncryptTypeHandler.class.isAssignableFrom(typeHandler)) {
            return true;
        }
        Field field = fieldInfo.getField();
        if (field != null && field.isAnnotationPresent(FieldEncrypt.class)) {
            return true;
        }
        return PageUtil.isSensitiveFieldName(fieldInfo.getProperty())
                || PageUtil.isSensitiveFieldName(fieldInfo.getColumn());
    }

    private Object truncateIfOversized(Object val) {
        int maxLen = properties.getMaxSnapshotValueLength();
        if (maxLen > 0 && val instanceof String str && str.length() > maxLen) {
            return str.substring(0, maxLen) + "...";
        }
        return val;
    }

    /**
     * 高精度领域等价判别（兼容 BigDecimal 标度差异、Date/Timestamp 毫秒对齐及原生/对象数组深比对）
     */
    private static boolean isValueEqual(Object oldVal, Object newVal) {
        if (oldVal == newVal) {
            return true;
        }
        if (oldVal == null || newVal == null) {
            return false;
        }
        if (oldVal instanceof BigDecimal bd1 && newVal instanceof BigDecimal bd2) {
            return bd1.compareTo(bd2) == 0;
        }
        if (oldVal instanceof Date d1 && newVal instanceof Date d2) {
            return d1.getTime() == d2.getTime();
        }
        if (oldVal.getClass().isArray() && newVal.getClass().isArray()) {
            return Arrays.deepEquals(new Object[]{oldVal}, new Object[]{newVal});
        }
        return Objects.equals(oldVal, newVal);
    }

    /**
     * 构建标准变更审计记录
     */
    private DataChangeRecord buildRecord(String tableName,
                                         Class<?> entityClass,
                                         Object entityId,
                                         ChangeType changeType,
                                         Integer affectedRows,
                                         boolean degraded,
                                         String description,
                                         List<FieldDiff> diffs,
                                         Map<String, Object> beforeSnapshot,
                                         Map<String, Object> afterSnapshot) {
        return DataChangeRecord.builder()
                .tableName(tableName)
                .entityClass(entityClass != null ? entityClass.getName() : null)
                .entityId(entityId)
                .changeType(changeType)
                .operator(resolveCurrentUser())
                .tenantId(TenantContextHolder.getTenantId())
                .traceId(MDC.get(MDC_TRACE_ID_KEY))
                .changeTime(LocalDateTime.now())
                .affectedRows(affectedRows)
                .degraded(degraded)
                .description(description)
                .diffs(diffs)
                .beforeSnapshot(beforeSnapshot)
                .afterSnapshot(afterSnapshot)
                .build();
    }

    /**
     * 构建超限熔断降级摘要记录
     */
    private DataChangeRecord buildDegradedRecord(String tableName,
                                                 Class<?> entityClass,
                                                 ChangeType changeType,
                                                 Integer affectedRows,
                                                 String description,
                                                 int maxDiffRows) {
        String msg = (description != null && !description.isBlank()) ? description : "";
        msg = msg.isEmpty() ? "批量更新影响行数 (" + affectedRows + ") 超出阈值 (" + maxDiffRows + ")，自动熔断降级为摘要记录"
                : msg + " [超限熔断降级: " + affectedRows + " > " + maxDiffRows + "]";
        return buildRecord(tableName, entityClass, null, changeType, affectedRows, true, msg, Collections.emptyList(), null, null);
    }

    /**
     * 调度投递单条审计记录（在拦截当下立即冻结异步上下文快照，事务提交后回调投递）
     */
    private void scheduleRecord(DataChangeRecord record) {
        if (record != null) {
            scheduleRecords(List.of(record));
        }
    }

    /**
     * 调度投递多条审计记录：
     * 在当前线程进入事务同步注册前即刻冻结 {@link AsyncContext} 快照，确保 {@code afterCommit()} 与异步工作线程均完整保留四维上下文
     */
    private void scheduleRecords(List<DataChangeRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        List<DataChangeRecord> immutableRecords = List.copyOf(records);
        Runnable frozenDelivery = AsyncContext.wrap(() -> deliverRecords(immutableRecords));

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatch(immutableRecords, frozenDelivery);
                }
            });
        } else {
            dispatch(immutableRecords, frozenDelivery);
        }
    }

    /**
     * 执行分发（根据配置决定异步派发或同步执行；队列拒绝时降级同步并上报指标）
     */
    private void dispatch(List<DataChangeRecord> records, Runnable frozenDelivery) {
        if (properties.isAsync()) {
            if (taskExecutor != null) {
                try {
                    taskExecutor.execute(frozenDelivery);
                    return;
                } catch (RejectedExecutionException ree) {
                    recordAuditMetrics(records, "rejected");
                    log.warn("数据变更审计异步线程池队列饱和拒绝任务，自动降级为同步投递: count={}", records.size());
                    frozenDelivery.run();
                    return;
                } catch (Throwable t) {
                    log.warn("数据变更审计异步派发失败，降级为同步投递: error={}", t.getMessage(), t);
                    frozenDelivery.run();
                    return;
                }
            }
            log.warn("未检测到受管 TaskExecutor 异步线程池，降级为同步分发数据变更审计事件");
        }
        frozenDelivery.run();
    }

    /**
     * 在回调重入守卫内逐一隔离调用所有 {@link DataChangeAuditProvider} 与 {@link ApplicationEventPublisher}
     */
    private void deliverRecords(List<DataChangeRecord> records) {
        DataChangeAuditContextHolder.runInAuditCallback(() -> {
            boolean anyFailed = false;
            for (DataChangeAuditProvider provider : auditProviders) {
                try {
                    provider.onDataChanged(records);
                } catch (Throwable t) {
                    anyFailed = true;
                    log.error("调用数据变更审计提供者 [{}] 投递异常", provider.getClass().getName(), t);
                }
            }
            if (properties.isPublishEvent() && eventPublisher != null) {
                try {
                    eventPublisher.publishEvent(new DataChangeEvent(this, records));
                } catch (Throwable t) {
                    anyFailed = true;
                    log.error("发布 DataChangeEvent 变更审计事件异常", t);
                }
            }
            recordAuditMetrics(records, anyFailed ? "failed" : "dispatched");
        });
    }

    private void recordAuditMetrics(List<DataChangeRecord> records, String outcome) {
        for (DataChangeRecord rec : records) {
            String changeType = rec.getChangeType() != null ? rec.getChangeType().name() : "UNKNOWN";
            metricsRecorder.recordAuditChange(changeType, rec.isDegraded(), outcome);
        }
    }

    /**
     * 解析操作人标识
     */
    private String resolveCurrentUser() {
        String user = null;
        if (currentUserProvider != null) {
            try {
                user = currentUserProvider.getCurrentUser();
            } catch (Throwable ignored) {
            }
        }
        if (user == null || user.isBlank()) {
            user = UserContextHolder.get();
        }
        if (user == null || user.isBlank()) {
            user = defaultOperator;
        }
        return user;
    }

    /**
     * 解析并缓存 MappedStatement 对应的 @AuditChange 元数据（兼容驼峰与下划线双形态字段配置）
     */
    private AuditMeta resolveAuditMeta(MappedStatement ms, Object parameter) {
        String msId = ms.getId();
        return auditMetaCache.computeIfAbsent(msId, id -> {
            AuditChange auditChange = MybatisInterceptorUtil.resolveMapperAnnotation(id, AuditChange.class).orElse(null);

            Class<?> mapperClass = null;
            int lastDot = id.lastIndexOf('.');
            if (lastDot > 0) {
                String className = id.substring(0, lastDot);
                try {
                    mapperClass = Class.forName(className);
                } catch (ClassNotFoundException ignored) {
                }
            }

            Class<?> entityClass = resolveEntityClass(mapperClass);
            if (entityClass == null && parameter != null) {
                entityClass = extractEntityClass(parameter);
            }

            if (auditChange == null && entityClass != null) {
                auditChange = entityClass.getAnnotation(AuditChange.class);
            }

            if (auditChange == null || !auditChange.enabled()) {
                return AuditMeta.DISABLED;
            }

            TableInfo tableInfo = entityClass != null ? TableInfoHelper.getTableInfo(entityClass) : null;
            Set<String> includes = normalizeFieldNames(auditChange.includeFields());
            Set<String> excludes = normalizeFieldNames(auditChange.excludeFields());

            return new AuditMeta(true, auditChange, includes, excludes, auditChange.description(), entityClass, tableInfo);
        });
    }

    /**
     * 将 includeFields / excludeFields 双向归一化为小写驼峰与小写下划线集合，兼容 Java 属性名与数据库列名两种写法
     */
    private static Set<String> normalizeFieldNames(String[] rawFields) {
        if (rawFields == null || rawFields.length == 0) {
            return Collections.emptySet();
        }
        Set<String> normalized = new HashSet<>(rawFields.length * 2);
        for (String raw : rawFields) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String trimmed = raw.trim();
            normalized.add(trimmed.toLowerCase(Locale.ROOT));
            normalized.add(DynamicSqlProjectionResolver.camelToUnderline(trimmed).toLowerCase(Locale.ROOT));
            normalized.add(DynamicSqlProjectionResolver.underlineToCamel(trimmed).toLowerCase(Locale.ROOT));
        }
        return Collections.unmodifiableSet(normalized);
    }

    private Class<?> resolveEntityClass(Class<?> mapperClass) {
        if (mapperClass == null) {
            return null;
        }
        Class<?> resolved = GenericTypeResolver.resolveTypeArgument(mapperClass, BaseMapper.class);
        if (resolved != null && resolved != Object.class) {
            return resolved;
        }
        return null;
    }

    private Class<?> extractEntityClass(Object parameter) {
        if (parameter == null) {
            return null;
        }
        if (parameter instanceof Map<?, ?> map) {
            if (map.containsKey("et") && map.get("et") != null) {
                return map.get("et").getClass();
            }
            if (map.containsKey("entity") && map.get("entity") != null) {
                return map.get("entity").getClass();
            }
            if (map.containsKey("list") && map.get("list") instanceof Collection<?> col && !col.isEmpty()) {
                Object first = col.iterator().next();
                return first != null ? first.getClass() : null;
            }
        }
        return parameter.getClass();
    }

    private Collection<?> extractBatchEntities(Object parameter) {
        if (parameter instanceof Map<?, ?> map) {
            if (map.containsKey("list") && map.get("list") instanceof Collection<?> col) {
                return col;
            }
        }
        if (parameter instanceof Collection<?> col) {
            return col;
        }
        return null;
    }

    private Object extractSingleEntity(Object parameter, Class<?> entityClass) {
        if (parameter == null) {
            return null;
        }
        if (entityClass != null && entityClass.isInstance(parameter)) {
            return parameter;
        }
        if (parameter instanceof Map<?, ?> map) {
            if (map.containsKey("et")) {
                return map.get("et");
            }
            if (map.containsKey("entity")) {
                return map.get("entity");
            }
            if (map.containsKey("param1")) {
                Object p1 = map.get("param1");
                if (entityClass != null && entityClass.isInstance(p1)) {
                    return p1;
                }
            }
        }
        return null;
    }

    private Object extractSingleId(Object parameter, TableInfo tableInfo) {
        if (parameter == null || tableInfo == null) {
            return null;
        }
        if (parameter instanceof Serializable && !(parameter instanceof Map)) {
            if (tableInfo.getEntityType() == null || !tableInfo.getEntityType().isInstance(parameter)) {
                return parameter;
            }
        }
        if (tableInfo.getEntityType() != null && tableInfo.getEntityType().isInstance(parameter)) {
            return tableInfo.getPropertyValue(parameter, tableInfo.getKeyProperty());
        }
        if (parameter instanceof Map<?, ?> map) {
            if (map.containsKey("id") && map.get("id") != null) {
                return map.get("id");
            }
            if (map.containsKey("et") && map.get("et") != null) {
                return tableInfo.getPropertyValue(map.get("et"), tableInfo.getKeyProperty());
            }
            if (map.containsKey("entity") && map.get("entity") != null) {
                return tableInfo.getPropertyValue(map.get("entity"), tableInfo.getKeyProperty());
            }
            if (map.containsKey("ew") && map.get("ew") instanceof AbstractWrapper<?, ?, ?> wrapper) {
                if (wrapper.getEntity() != null) {
                    Object id = tableInfo.getPropertyValue(wrapper.getEntity(), tableInfo.getKeyProperty());
                    if (id != null) {
                        return id;
                    }
                }
                Object wrapperId = extractIdFromWrapper(wrapper, tableInfo);
                if (wrapperId != null) {
                    return wrapperId;
                }
            }
            if (map.containsKey("param1") && map.get("param1") != null && !(map.get("param1") instanceof Collection) && !(map.get("param1") instanceof Wrapper)) {
                Object p1 = map.get("param1");
                if (tableInfo.getEntityType() != null && tableInfo.getEntityType().isInstance(p1)) {
                    return tableInfo.getPropertyValue(p1, tableInfo.getKeyProperty());
                }
                return p1;
            }
        }
        return null;
    }

    private Collection<?> extractBatchIds(Object parameter) {
        if (parameter == null) {
            return null;
        }
        if (parameter instanceof Collection<?> col) {
            return col;
        }
        if (parameter instanceof Map<?, ?> map) {
            if (map.containsKey("coll") && map.get("coll") instanceof Collection<?> col) {
                return col;
            }
            if (map.containsKey("collection") && map.get("collection") instanceof Collection<?> col) {
                return col;
            }
            if (map.containsKey("list") && map.get("list") instanceof Collection<?> col) {
                return col;
            }
            if (map.containsKey("ids") && map.get("ids") instanceof Collection<?> col) {
                return col;
            }
            if (map.containsKey("param1") && map.get("param1") instanceof Collection<?> col) {
                return col;
            }
        }
        return null;
    }

    /**
     * Wrapper 主键匹配正则表达式缓存（避免拦截高频链路反复编译 Pattern）
     */
    private static final ConcurrentHashMap<String, Pattern> WRAPPER_ID_PATTERN_CACHE = new ConcurrentHashMap<>();

    private static Pattern getWrapperIdPattern(String columnOrProperty) {
        return WRAPPER_ID_PATTERN_CACHE.computeIfAbsent(columnOrProperty, key -> {
            String quoted = Pattern.quote(key);
            return Pattern.compile("(?:^|[^a-zA-Z0-9_`])`?" + quoted + "`?\\s*=\\s*#\\{[^}]*paramNameValuePairs\\.([a-zA-Z0-9_]+)\\}", Pattern.CASE_INSENSITIVE);
        });
    }

    private Object extractParamValue(String sql, Map<String, Object> paramMap, String columnOrProperty) {
        if (columnOrProperty == null || columnOrProperty.isBlank()) {
            return null;
        }
        Pattern pattern = getWrapperIdPattern(columnOrProperty);
        Matcher matcher = pattern.matcher(sql);
        if (matcher.find()) {
            return paramMap.get(matcher.group(1));
        }
        return null;
    }

    private Object extractIdFromWrapper(AbstractWrapper<?, ?, ?> wrapper, TableInfo tableInfo) {
        if (wrapper == null || tableInfo == null || tableInfo.getKeyColumn() == null) {
            return null;
        }
        try {
            String sql = wrapper.getSqlSegment();
            Map<String, Object> paramMap = wrapper.getParamNameValuePairs();
            if (sql != null && paramMap != null && !paramMap.isEmpty()) {
                Object id = extractParamValue(sql, paramMap, tableInfo.getKeyColumn());
                if (id != null) {
                    return id;
                }
                if (tableInfo.getKeyProperty() != null && !tableInfo.getKeyProperty().equalsIgnoreCase(tableInfo.getKeyColumn())) {
                    return extractParamValue(sql, paramMap, tableInfo.getKeyProperty());
                }
            }
        } catch (Throwable t) {
            log.debug("从 Wrapper 提取主键异常 (table: {}): {}", tableInfo.getTableName(), t.getMessage(), t);
        }
        return null;
    }

    private boolean isLogicDelete(MappedStatement ms, TableInfo tableInfo, Object parameter) {
        if (tableInfo == null || !tableInfo.isWithLogicDelete()) {
            return false;
        }
        String msId = ms.getId();
        int lastDot = msId.lastIndexOf('.');
        String methodName = lastDot >= 0 ? msId.substring(lastDot + 1) : msId;
        if (methodName.contains("$")) {
            methodName = methodName.substring(0, methodName.indexOf('$'));
        }
        if (methodName.contains("_mpCount")) {
            methodName = methodName.replace("_mpCount", "");
        }
        if (methodName.startsWith("delete")) {
            return true;
        }

        Object entity = extractSingleEntity(parameter, tableInfo.getEntityType());
        return entity != null && isUpdatingToDeletedStatus(entity, tableInfo);
    }

    private boolean isUpdatingToDeletedStatus(Object entity, TableInfo tableInfo) {
        if (entity == null || tableInfo == null || !tableInfo.isWithLogicDelete()) {
            return false;
        }
        TableFieldInfo logicField = tableInfo.getLogicDeleteFieldInfo();
        if (logicField == null) {
            return false;
        }
        Object val = tableInfo.getPropertyValue(entity, logicField.getProperty());
        if (val == null) {
            return false;
        }
        String delVal = logicField.getLogicDeleteValue();
        String notDelVal = logicField.getLogicNotDeleteValue();
        Class<?> propType = logicField.getPropertyType();
        if (matchesLogicValue(val, delVal, propType)) {
            return true;
        }
        return notDelVal != null && !notDelVal.isBlank() && !matchesLogicValue(val, notDelVal, propType);
    }

    private boolean matchesLogicValue(Object val, String expectedStr, Class<?> propertyType) {
        if (val == null || expectedStr == null || expectedStr.isBlank()) {
            return false;
        }
        String clean = expectedStr.trim().replace("'", "").replace("\"", "");
        if ("null".equalsIgnoreCase(clean)) {
            return false;
        }
        if (Integer.class.equals(propertyType) || int.class.equals(propertyType)) {
            try {
                int exp = Integer.parseInt(clean);
                return val instanceof Number num && num.intValue() == exp;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        if (Long.class.equals(propertyType) || long.class.equals(propertyType)) {
            try {
                long exp = Long.parseLong(clean);
                return val instanceof Number num && num.longValue() == exp;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        if (Boolean.class.equals(propertyType) || boolean.class.equals(propertyType)) {
            boolean exp = Boolean.parseBoolean(clean) || "1".equals(clean);
            return Objects.equals(val, exp);
        }
        return Objects.equals(val.toString(), clean);
    }

    private enum AuditMode {
        BATCH_DELETE_DEGRADED,
        BATCH_DELETE,
        SINGLE_DELETE,
        CONDITIONAL_DELETE,
        BATCH_UPDATE_DEGRADED,
        BATCH_UPDATE,
        SINGLE_UPDATE,
        CONDITIONAL_UPDATE
    }

    /**
     * 前置阶段捕获的不可变审计上下文载体，实现前/中/后三段解耦与零重放保证
     */
    private static final class PreAuditPlan {
        final AuditMode mode;
        final TableInfo tableInfo;
        final AuditMeta meta;
        final int maxDiffRows;
        final Object singleId;
        final Object singleEntity;
        final Object beforeEntity;
        final Collection<?> batchItems;
        final Map<Object, Object> beforeSnapshots;

        private PreAuditPlan(AuditMode mode,
                             TableInfo tableInfo,
                             AuditMeta meta,
                             int maxDiffRows,
                             Object singleId,
                             Object singleEntity,
                             Object beforeEntity,
                             Collection<?> batchItems,
                             Map<Object, Object> beforeSnapshots) {
            this.mode = mode;
            this.tableInfo = tableInfo;
            this.meta = meta;
            this.maxDiffRows = maxDiffRows;
            this.singleId = singleId;
            this.singleEntity = singleEntity;
            this.beforeEntity = beforeEntity;
            this.batchItems = batchItems;
            this.beforeSnapshots = beforeSnapshots != null ? beforeSnapshots : Collections.emptyMap();
        }

        static PreAuditPlan batchDeleteDegraded(TableInfo ti, AuditMeta meta, int maxRows) {
            return new PreAuditPlan(AuditMode.BATCH_DELETE_DEGRADED, ti, meta, maxRows, null, null, null, null, null);
        }

        static PreAuditPlan batchDelete(TableInfo ti, AuditMeta meta, int maxRows, Collection<?> ids, Map<Object, Object> snaps) {
            return new PreAuditPlan(AuditMode.BATCH_DELETE, ti, meta, maxRows, null, null, null, ids, snaps);
        }

        static PreAuditPlan singleDelete(TableInfo ti, AuditMeta meta, int maxRows, Object id, Object before) {
            return new PreAuditPlan(AuditMode.SINGLE_DELETE, ti, meta, maxRows, id, null, before, null, null);
        }

        static PreAuditPlan conditionalDelete(TableInfo ti, AuditMeta meta, int maxRows) {
            return new PreAuditPlan(AuditMode.CONDITIONAL_DELETE, ti, meta, maxRows, null, null, null, null, null);
        }

        static PreAuditPlan batchUpdateDegraded(TableInfo ti, AuditMeta meta, int maxRows) {
            return new PreAuditPlan(AuditMode.BATCH_UPDATE_DEGRADED, ti, meta, maxRows, null, null, null, null, null);
        }

        static PreAuditPlan batchUpdate(TableInfo ti, AuditMeta meta, int maxRows, Collection<?> entities, Map<Object, Object> snaps) {
            return new PreAuditPlan(AuditMode.BATCH_UPDATE, ti, meta, maxRows, null, null, null, entities, snaps);
        }

        static PreAuditPlan singleUpdate(TableInfo ti, AuditMeta meta, int maxRows, Object id, Object entity, Object before) {
            return new PreAuditPlan(AuditMode.SINGLE_UPDATE, ti, meta, maxRows, id, entity, before, null, null);
        }

        static PreAuditPlan conditionalUpdate(TableInfo ti, AuditMeta meta, int maxRows, Object wrapperId, Object before) {
            return new PreAuditPlan(AuditMode.CONDITIONAL_UPDATE, ti, meta, maxRows, wrapperId, null, before, null, null);
        }
    }

    /**
     * @AuditChange 反射元数据不可变缓存项
     */
    private static class AuditMeta {
        private static final AuditMeta DISABLED = new AuditMeta(false, null, Collections.emptySet(), Collections.emptySet(), null, null, null);

        private final boolean shouldAudit;
        private final AuditChange annotation;
        private final Set<String> includeFields;
        private final Set<String> excludeFields;
        private final String description;
        private final Class<?> entityClass;
        private final TableInfo tableInfo;

        AuditMeta(boolean shouldAudit,
                  AuditChange annotation,
                  Set<String> includeFields,
                  Set<String> excludeFields,
                  String description,
                  Class<?> entityClass,
                  TableInfo tableInfo) {
            this.shouldAudit = shouldAudit;
            this.annotation = annotation;
            this.includeFields = includeFields;
            this.excludeFields = excludeFields;
            this.description = description;
            this.entityClass = entityClass;
            this.tableInfo = tableInfo;
        }

        public boolean shouldAudit() {
            return shouldAudit;
        }

        public AuditChange getAnnotation() {
            return annotation;
        }

        public Set<String> getIncludeFields() {
            return includeFields;
        }

        public Set<String> getExcludeFields() {
            return excludeFields;
        }

        public boolean isFieldAuditable(TableFieldInfo fieldInfo) {
            if (fieldInfo == null) {
                return false;
            }
            String propLower = fieldInfo.getProperty().toLowerCase(Locale.ROOT);
            String colLower = fieldInfo.getColumn().toLowerCase(Locale.ROOT);
            if (!includeFields.isEmpty() && !includeFields.contains(propLower) && !includeFields.contains(colLower)) {
                return false;
            }
            return !excludeFields.contains(propLower) && !excludeFields.contains(colLower);
        }

        public String getDescription() {
            return description;
        }

        public Class<?> getEntityClass() {
            return entityClass;
        }

        public TableInfo getTableInfo() {
            return tableInfo;
        }
    }
}
