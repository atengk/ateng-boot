package io.github.atengk.boot.mybatisplus.service.impl;

import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableFieldInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfo;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import io.github.atengk.boot.core.code.CommonResultCode;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.core.spi.CurrentUserProvider;
import io.github.atengk.boot.core.util.CollectionUtil;
import io.github.atengk.boot.mybatisplus.context.LogicDeleteContextHolder;
import io.github.atengk.boot.mybatisplus.dynamicquery.DynamicQueryTemplate;
import io.github.atengk.boot.mybatisplus.enums.LockMode;
import io.github.atengk.boot.mybatisplus.mapper.AtengBaseMapper;
import io.github.atengk.boot.mybatisplus.properties.MybatisPlusProperties;
import io.github.atengk.boot.mybatisplus.service.AtengBaseService;
import io.github.atengk.boot.mybatisplus.util.BatchUtil;
import io.github.atengk.boot.mybatisplus.util.OptimisticLockTemplate;
import io.github.atengk.boot.mybatisplus.util.PessimisticLockUtil;
import io.github.atengk.boot.mybatisplus.util.StreamingQueryTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serializable;
import java.lang.reflect.Field;
import java.sql.SQLIntegrityConstraintViolationException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 增强型通用业务 Service 实现基类
 * <p>
 * 继承 MyBatis-Plus {@link ServiceImpl} 并实现 {@link AtengBaseService}，提供：
 * <ul>
 *   <li>声明式事务守护的原生分批批量插入、多方言 Upsert 与防死锁 CASE WHEN 批量更新（含别名方法完整事务覆盖）；</li>
 *   <li>受管游标流式查询与动态查询直出；</li>
 *   <li>乐观锁高并发自旋重试与无侵入悲观行锁门面（自动保护调用方 Wrapper 状态不污染、支持单行限锁）；</li>
 *   <li>逻辑删除误删安全恢复（仅恢复已删行、防唯一约束冲突转译为 {@link BusinessException}、防参数占位符冲突与调用方 Wrapper 保护）与分批物理硬删除。</li>
 * </ul>
 * </p>
 *
 * @param <M> 扩展了 AtengBaseMapper 的持久层 Mapper 类型
 * @param <T> 实体类型
 * @author Ateng
 * @since 2026-10-16
 */
public class AtengServiceImpl<M extends AtengBaseMapper<T>, T> extends ServiceImpl<M, T> implements AtengBaseService<T> {

    private static final Logger log = LoggerFactory.getLogger(AtengServiceImpl.class);

    private static final Pattern MPGENVAL_SEQ_PATTERN = Pattern.compile("(?i)MPGENVAL(\\d+)");

    private static final Field PARAM_NAME_SEQ_FIELD;

    static {
        Field field = null;
        try {
            field = AbstractWrapper.class.getDeclaredField("paramNameSeq");
            field.setAccessible(true);
        } catch (Exception e) {
            log.debug("缓存 AbstractWrapper.paramNameSeq 字段句柄失败: {}", e.getMessage());
        }
        PARAM_NAME_SEQ_FIELD = field;
    }

    private MybatisPlusProperties properties;
    private DynamicQueryTemplate dynamicQueryTemplate;
    private StreamingQueryTemplate streamingQueryTemplate;
    private ObjectProvider<CurrentUserProvider> currentUserProviderProvider;

    /**
     * 注入当前用户提供者 SPI 对象提供器
     *
     * @param currentUserProviderProvider 当前用户 SPI
     */
    @Autowired(required = false)
    public void setCurrentUserProviderProvider(ObjectProvider<CurrentUserProvider> currentUserProviderProvider) {
        this.currentUserProviderProvider = currentUserProviderProvider;
    }

    /**
     * 注入持久层配置属性（Setter 注入规避字段反射注入）
     *
     * @param properties 配置属性
     */
    @Autowired(required = false)
    public void setProperties(MybatisPlusProperties properties) {
        this.properties = properties;
    }

    /**
     * 注入动态查询模板组件
     *
     * @param dynamicQueryTemplate 动态查询模板
     */
    @Autowired(required = false)
    public void setDynamicQueryTemplate(DynamicQueryTemplate dynamicQueryTemplate) {
        this.dynamicQueryTemplate = dynamicQueryTemplate;
    }

    @Override
    public DynamicQueryTemplate getDynamicQueryTemplate() {
        return this.dynamicQueryTemplate;
    }

    /**
     * 注入受管游标流式查询模板组件
     *
     * @param streamingQueryTemplate 流式查询模板
     */
    @Autowired(required = false)
    public void setStreamingQueryTemplate(StreamingQueryTemplate streamingQueryTemplate) {
        this.streamingQueryTemplate = streamingQueryTemplate;
    }

    @Override
    public StreamingQueryTemplate getStreamingQueryTemplate() {
        return this.streamingQueryTemplate;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int insertBatchSomeColumn(Collection<T> entityList) {
        return insertBatchSomeColumn(entityList, getDefaultBatchSize());
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int insertBatchSomeColumn(Collection<T> entityList, int batchSize) {
        int effectiveSize = batchSize > 0 ? batchSize : getDefaultBatchSize();
        return BatchUtil.insertBatch(baseMapper, entityList, effectiveSize);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int insertBatch(Collection<T> entityList) {
        return insertBatchSomeColumn(entityList);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int insertBatch(Collection<T> entityList, int batchSize) {
        return insertBatchSomeColumn(entityList, batchSize);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int upsertBatch(Collection<T> entityList) {
        return upsertBatch(entityList, getDefaultBatchSize());
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int upsertBatch(Collection<T> entityList, int batchSize) {
        int effectiveSize = batchSize > 0 ? batchSize : getDefaultBatchSize();
        return BatchUtil.upsertBatch(baseMapper, entityList, effectiveSize);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int upsertBatchSomeColumn(Collection<T> entityList) {
        return upsertBatch(entityList, getDefaultBatchSize());
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int upsertBatchSomeColumn(Collection<T> entityList, int batchSize) {
        return upsertBatch(entityList, batchSize);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int updateBatch(Collection<T> entityList) {
        return updateBatch(entityList, getDefaultBatchSize());
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int updateBatch(Collection<T> entityList, int batchSize) {
        int effectiveSize = batchSize > 0 ? batchSize : getDefaultBatchSize();
        return BatchUtil.updateBatch(baseMapper, entityList, effectiveSize);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int updateBatchSomeColumn(Collection<T> entityList) {
        return updateBatch(entityList, getDefaultBatchSize());
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int updateBatchSomeColumn(Collection<T> entityList, int batchSize) {
        return updateBatch(entityList, batchSize);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean upsert(T entity) {
        if (entity == null) {
            return false;
        }
        return upsertBatch(Collections.singletonList(entity), 1) > 0;
    }

    /**
     * 获取全局默认批量切片大小
     * 优先读取 ateng.boot.mybatis-plus.batch.default-size 配置，未配置时缺省为 1000
     *
     * @return 默认切片批次大小
     */
    protected int getDefaultBatchSize() {
        if (properties != null && properties.getBatch() != null && properties.getBatch().getDefaultSize() > 0) {
            return properties.getBatch().getDefaultSize();
        }
        return BatchUtil.getDefaultBatchSize();
    }

    @Override
    public void stream(Wrapper<T> queryWrapper, Consumer<T> consumer) {
        StreamingQueryTemplate template = getRequiredStreamingQueryTemplate();
        template.forEach(() -> baseMapper.selectCursor(queryWrapper), consumer);
    }

    @Override
    public void streamBatch(Wrapper<T> queryWrapper, int batchSize, Consumer<List<T>> batchConsumer) {
        StreamingQueryTemplate template = getRequiredStreamingQueryTemplate();
        int effectiveBatchSize = batchSize > 0 ? batchSize : getDefaultBatchSize();
        template.forEachBatch(() -> baseMapper.selectCursor(queryWrapper), effectiveBatchSize, batchConsumer);
    }

    @Override
    public void streamWhile(Wrapper<T> queryWrapper, Predicate<T> predicate) {
        StreamingQueryTemplate template = getRequiredStreamingQueryTemplate();
        template.forEachWhile(() -> baseMapper.selectCursor(queryWrapper), predicate);
    }

    /**
     * 获取必需的受管游标流式查询模板组件，未注入时快速失败抛出 IllegalStateException
     *
     * @return 流式查询模板实例
     */
    protected StreamingQueryTemplate getRequiredStreamingQueryTemplate() {
        if (this.streamingQueryTemplate == null) {
            throw new IllegalStateException("当前 Service 未注入 StreamingQueryTemplate 组件，无法执行流式游标查询");
        }
        return this.streamingQueryTemplate;
    }

    @Override
    public T updateWithOptimisticRetry(Serializable id, Consumer<T> updater) {
        return updateWithOptimisticRetry(
                id,
                updater,
                OptimisticLockTemplate.getDefaultMaxAttempts(),
                OptimisticLockTemplate.getDefaultInitialDelay()
        );
    }

    @Override
    public T updateWithOptimisticRetry(Serializable id, Consumer<T> updater, int maxAttempts, Duration delay) {
        Objects.requireNonNull(id, "实体主键 id 不能为 null");
        Objects.requireNonNull(updater, "实体修改函数 updater 不能为 null");
        return OptimisticLockTemplate.execute(
                () -> getById(id),
                entity -> {
                    updater.accept(entity);
                    return updateById(entity);
                },
                maxAttempts,
                delay
        );
    }

    @Override
    public T getByIdForUpdate(Serializable id, LockMode lockMode) {
        if (id == null) {
            return null;
        }
        Objects.requireNonNull(lockMode, "lockMode 不能为 null");
        PessimisticLockUtil.validateTransactionContext("getByIdForUpdate");
        TableInfo tableInfo = TableInfoHelper.getTableInfo(getEntityClass());
        String keyColumn = (tableInfo != null && tableInfo.getKeyColumn() != null)
                ? tableInfo.getKeyColumn()
                : "id";
        QueryWrapper<T> wrapper = new QueryWrapper<>();
        wrapper.eq(keyColumn, id);
        PessimisticLockUtil.apply(wrapper, lockMode);
        return getOne(wrapper, false);
    }

    @Override
    public List<T> listForUpdate(Wrapper<T> queryWrapper, LockMode lockMode) {
        Objects.requireNonNull(lockMode, "lockMode 不能为 null");
        PessimisticLockUtil.validateTransactionContext("listForUpdate");
        if (queryWrapper == null) {
            QueryWrapper<T> wrapper = new QueryWrapper<>();
            PessimisticLockUtil.apply(wrapper, lockMode);
            List<T> list = list(wrapper);
            return list != null ? list : Collections.emptyList();
        }
        if (!(queryWrapper instanceof AbstractWrapper<?, ?, ?> abstractWrapper)) {
            throw new IllegalArgumentException("queryWrapper 必须为 AbstractWrapper 的子类以支持悲观锁追加");
        }
        String originalLastSql = PessimisticLockUtil.getExistingLastSql(abstractWrapper);
        try {
            PessimisticLockUtil.apply(abstractWrapper, lockMode);
            List<T> list = list(queryWrapper);
            return list != null ? list : Collections.emptyList();
        } finally {
            // 确定性还原调用方传入的 Wrapper.lastSql，避免同一 Wrapper 在后续普通查询中被锁语句污染
            PessimisticLockUtil.restoreLastSql(abstractWrapper, originalLastSql);
        }
    }

    @Override
    public T getOneForUpdate(Wrapper<T> queryWrapper, LockMode lockMode) {
        return getOneForUpdate(queryWrapper, lockMode, false);
    }

    @Override
    public T getOneForUpdate(Wrapper<T> queryWrapper, LockMode lockMode, boolean throwEx) {
        Objects.requireNonNull(lockMode, "lockMode 不能为 null");
        PessimisticLockUtil.validateTransactionContext("getOneForUpdate");
        if (queryWrapper == null) {
            QueryWrapper<T> wrapper = new QueryWrapper<>();
            if (!throwEx) {
                PessimisticLockUtil.applySingleRowLimitIfAbsent(wrapper);
            }
            PessimisticLockUtil.apply(wrapper, lockMode);
            return getOne(wrapper, throwEx);
        }
        if (!(queryWrapper instanceof AbstractWrapper<?, ?, ?> abstractWrapper)) {
            throw new IllegalArgumentException("queryWrapper 必须为 AbstractWrapper 的子类以支持悲观锁追加");
        }
        String originalLastSql = PessimisticLockUtil.getExistingLastSql(abstractWrapper);
        try {
            if (!throwEx) {
                PessimisticLockUtil.applySingleRowLimitIfAbsent(abstractWrapper);
            }
            PessimisticLockUtil.apply(abstractWrapper, lockMode);
            return getOne(queryWrapper, throwEx);
        } finally {
            PessimisticLockUtil.restoreLastSql(abstractWrapper, originalLastSql);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean restoreById(Serializable id) {
        if (id == null) {
            return false;
        }
        TableInfo tableInfo = resolveLogicDeleteTableInfo("restoreById");

        String keyColumn = tableInfo.getKeyColumn();
        TableFieldInfo logicField = tableInfo.getLogicDeleteFieldInfo();
        Object notDeleteValue = parseLogicValue(logicField.getLogicNotDeleteValue(), logicField.getPropertyType());

        UpdateWrapper<T> updateWrapper = new UpdateWrapper<>();
        updateWrapper.eq(keyColumn, id);
        // 仅作用于已逻辑删除记录，避免重复覆盖活跃数据的审计时间或虚增影响行数
        appendOnlyDeletedPredicate(updateWrapper, logicField.getColumn(), notDeleteValue);
        updateWrapper.set(logicField.getColumn(), notDeleteValue);
        applyAuditFieldsOnRestore(updateWrapper, tableInfo);

        return executeRestoreUpdate(updateWrapper) > 0;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean restoreByIds(Collection<? extends Serializable> idList) {
        if (idList == null || idList.isEmpty()) {
            return false;
        }
        List<Serializable> validIds = idList.stream()
                .filter(Objects::nonNull)
                .distinct()
                .map(Serializable.class::cast)
                .toList();
        if (validIds.isEmpty()) {
            return false;
        }

        TableInfo tableInfo = resolveLogicDeleteTableInfo("restoreByIds");
        String keyColumn = tableInfo.getKeyColumn();
        TableFieldInfo logicField = tableInfo.getLogicDeleteFieldInfo();
        Object notDeleteValue = parseLogicValue(logicField.getLogicNotDeleteValue(), logicField.getPropertyType());
        int batchSize = getDefaultBatchSize();

        int totalRestored = 0;
        for (List<Serializable> batchIds : CollectionUtil.partition(validIds, batchSize)) {
            UpdateWrapper<T> updateWrapper = new UpdateWrapper<>();
            updateWrapper.in(keyColumn, batchIds);
            appendOnlyDeletedPredicate(updateWrapper, logicField.getColumn(), notDeleteValue);
            updateWrapper.set(logicField.getColumn(), notDeleteValue);
            applyAuditFieldsOnRestore(updateWrapper, tableInfo);
            totalRestored += executeRestoreUpdate(updateWrapper);
        }
        return totalRestored > 0;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public int restore(Wrapper<T> queryWrapper) {
        if (queryWrapper == null) {
            throw new IllegalArgumentException("恢复条件 queryWrapper 不能为 null，防御全表误删恢复");
        }
        if (queryWrapper.isEmptyOfWhere()) {
            throw new IllegalArgumentException("恢复条件 queryWrapper 必须包含有效 WHERE 条件，防御全表误删恢复");
        }
        TableInfo tableInfo = resolveLogicDeleteTableInfo("restore");

        TableFieldInfo logicField = tableInfo.getLogicDeleteFieldInfo();
        Object notDeleteValue = parseLogicValue(logicField.getLogicNotDeleteValue(), logicField.getPropertyType());

        // 始终克隆到独立的 UpdateWrapper，严禁原地篡改调用方传入的 Wrapper（哪怕它本身是 UpdateWrapper）
        UpdateWrapper<T> updateWrapper = cloneRestoreConditionsToUpdateWrapper(queryWrapper, tableInfo);
        appendOnlyDeletedPredicate(updateWrapper, logicField.getColumn(), notDeleteValue);
        updateWrapper.set(logicField.getColumn(), notDeleteValue);
        applyAuditFieldsOnRestore(updateWrapper, tableInfo);

        return executeRestoreUpdate(updateWrapper);
    }

    /**
     * 执行逻辑删除恢复更新，拦截底层唯一约束冲突（如“主键占位逻辑删除”恢复时与后续新建记录撞键）并转译为 409 CONFLICT 业务异常
     */
    private int executeRestoreUpdate(UpdateWrapper<T> updateWrapper) {
        try {
            return LogicDeleteContextHolder.callWithDeleted(() -> baseMapper.update(null, updateWrapper));
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(
                    CommonResultCode.CONFLICT,
                    "逻辑删除记录恢复失败：与现有活跃记录存在唯一约束冲突",
                    ex
            );
        } catch (RuntimeException ex) {
            if (containsConstraintViolationCause(ex)) {
                throw new BusinessException(
                        CommonResultCode.CONFLICT,
                        "逻辑删除记录恢复失败：与现有活跃记录存在唯一约束冲突",
                        ex
                );
            }
            throw ex;
        }
    }

    private static boolean containsConstraintViolationCause(Throwable ex) {
        Throwable cursor = ex;
        int depth = 0;
        while (cursor != null && depth++ < 12) {
            if (cursor instanceof DuplicateKeyException
                    || cursor instanceof SQLIntegrityConstraintViolationException) {
                return true;
            }
            if (cursor instanceof java.sql.SQLException sqlEx && "23505".equals(sqlEx.getSQLState())) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private static void appendOnlyDeletedPredicate(UpdateWrapper<?> updateWrapper, String logicColumn, Object notDeleteValue) {
        if (notDeleteValue == null) {
            updateWrapper.isNotNull(logicColumn);
        } else {
            updateWrapper.ne(logicColumn, notDeleteValue);
        }
    }

    /**
     * 将调用方传入的任意 {@link AbstractWrapper} 克隆为全新的 {@link UpdateWrapper}，
     * 完整承接实体条件（{@code queryWrapper.getEntity()}）、SQL 片段条件、参数字典并动态推进参数序号避免键名冲突。
     */
    private UpdateWrapper<T> cloneRestoreConditionsToUpdateWrapper(Wrapper<T> queryWrapper, TableInfo tableInfo) {
        if (!(queryWrapper instanceof AbstractWrapper<?, ?, ?> abstractWrapper)) {
            throw new IllegalArgumentException("queryWrapper 必须为 AbstractWrapper 的子类以支持恢复条件解析");
        }
        UpdateWrapper<T> updateWrapper = new UpdateWrapper<>();

        // 1. 若调用方使用了 new QueryWrapper<>(entity) 实体条件构造器，将非空实体字段安全转译为 eq 谓词，防止静默丢弃条件酿成全表恢复
        Object conditionEntity = abstractWrapper.getEntity();
        boolean hasEntityPredicate = false;
        if (conditionEntity != null) {
            if (tableInfo.havePK()) {
                Object pkVal = tableInfo.getPropertyValue(conditionEntity, tableInfo.getKeyProperty());
                if (pkVal != null) {
                    updateWrapper.eq(tableInfo.getKeyColumn(), pkVal);
                    hasEntityPredicate = true;
                }
            }
            for (TableFieldInfo field : tableInfo.getFieldList()) {
                if (field.isLogicDelete()) {
                    continue;
                }
                Object val = tableInfo.getPropertyValue(conditionEntity, field.getProperty());
                if (val != null) {
                    updateWrapper.eq(field.getColumn(), val);
                    hasEntityPredicate = true;
                }
            }
        }

        // 2. 复制原 Wrapper 的参数字典，并动态将新 Wrapper 的 paramNameSeq 推进至最大已有序号 + 1，杜绝占位符覆盖
        Map<String, Object> params = abstractWrapper.getParamNameValuePairs();
        int maxSeq = 0;
        if (params != null && !params.isEmpty()) {
            for (String key : params.keySet()) {
                Matcher matcher = MPGENVAL_SEQ_PATTERN.matcher(key);
                if (matcher.matches()) {
                    try {
                        maxSeq = Math.max(maxSeq, Integer.parseInt(matcher.group(1)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        String customSql = abstractWrapper.getCustomSqlSegment();
        boolean hasSqlSegment = false;
        if (customSql != null && !customSql.isBlank()) {
            String whereSql = customSql.replaceFirst("^(?i)\\s*WHERE\\s+", "").trim();
            if (!whereSql.isEmpty()) {
                // 使用括号包裹原自定义条件，避免原条件含 OR 时与外层 AND deleted <> 0 发生运算符优先级篡改
                updateWrapper.apply("(" + whereSql + ")");
                hasSqlSegment = true;
            }
        }

        if (!hasEntityPredicate && !hasSqlSegment) {
            throw new IllegalArgumentException("恢复条件 queryWrapper 未提取到任何有效过滤条件，已阻断全表误删恢复");
        }

        if (params != null && !params.isEmpty()) {
            updateWrapper.getParamNameValuePairs().putAll(params);
            advanceParamNameSeq(updateWrapper, Math.max(maxSeq + 1, params.size() + 10));
        }

        return updateWrapper;
    }

    private static void advanceParamNameSeq(UpdateWrapper<?> updateWrapper, int minNextSeq) {
        if (PARAM_NAME_SEQ_FIELD == null) {
            return;
        }
        try {
            AtomicInteger seq = (AtomicInteger) PARAM_NAME_SEQ_FIELD.get(updateWrapper);
            if (seq != null && seq.get() < minNextSeq) {
                seq.set(minNextSeq);
            }
        } catch (Exception e) {
            log.debug("推进 UpdateWrapper paramNameSeq 异常: {}", e.getMessage());
        }
    }

    /**
     * 解析并校验实体的 @TableLogic 逻辑删除元数据以及逻辑删除穿透插件启用状态
     *
     * @param operation 调用方方法名（用于构造明确错误诊断信息）
     * @return 已开启 @TableLogic 的实体元数据
     */
    private TableInfo resolveLogicDeleteTableInfo(String operation) {
        if (properties != null && properties.getLogicDelete() != null && !properties.getLogicDelete().isEnabled()) {
            throw new IllegalStateException(
                    "已关闭 ateng.boot.mybatis-plus.logic-delete.enabled 逻辑删除穿透拦截器，无法执行 " + operation + " 恢复操作");
        }
        TableInfo tableInfo = TableInfoHelper.getTableInfo(getEntityClass());
        if (tableInfo == null) {
            throw new IllegalStateException("未能解析到实体 [" + getEntityClass().getName() + "] 的 TableInfo 元数据");
        }
        if (!tableInfo.isWithLogicDelete()) {
            throw new UnsupportedOperationException(
                    "实体 [" + getEntityClass().getName() + "] 未配置 @TableLogic 逻辑删除，无法执行 " + operation + " 操作"
            );
        }
        return tableInfo;
    }

    private void applyAuditFieldsOnRestore(UpdateWrapper<T> updateWrapper, TableInfo tableInfo) {
        boolean auditEnabled = (properties != null && properties.getAudit() != null)
                ? properties.getAudit().isEnabled()
                : BatchUtil.isAuditEnabled();
        if (!auditEnabled) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        for (TableFieldInfo fieldInfo : tableInfo.getFieldList()) {
            String prop = fieldInfo.getProperty();
            if ("updateTime".equals(prop)) {
                updateWrapper.set(fieldInfo.getColumn(), now);
            } else if ("updateBy".equals(prop)) {
                String operator = resolveCurrentOperator();
                updateWrapper.set(fieldInfo.getColumn(), operator);
            }
        }
    }

    private Object parseLogicValue(String valueStr, Class<?> propertyType) {
        if (valueStr == null || valueStr.isBlank() || "null".equalsIgnoreCase(valueStr.trim())) {
            return null;
        }
        String clean = valueStr.trim().replace("'", "").replace("\"", "");
        if (Integer.class.equals(propertyType) || int.class.equals(propertyType)) {
            return Integer.parseInt(clean);
        }
        if (Long.class.equals(propertyType) || long.class.equals(propertyType)) {
            return Long.parseLong(clean);
        }
        if (Boolean.class.equals(propertyType) || boolean.class.equals(propertyType)) {
            return Boolean.parseBoolean(clean) || "1".equals(clean);
        }
        return clean;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean removePhysicallyById(Serializable id) {
        if (id == null) {
            throw new IllegalArgumentException("物理删除主键 id 不能为 null");
        }
        return baseMapper.deletePhysicallyById(id) > 0;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean removePhysicallyByIds(Collection<?> idList) {
        if (idList == null || idList.isEmpty()) {
            throw new IllegalArgumentException("物理删除主键集合 idList 不能为空");
        }
        List<Object> validIds = idList.stream()
                .filter(Objects::nonNull)
                .distinct()
                .map(Object.class::cast)
                .toList();
        if (validIds.isEmpty()) {
            throw new IllegalArgumentException("物理删除主键集合 idList 不能全部为 null");
        }
        int batchSize = getDefaultBatchSize();
        int totalDeleted = 0;
        for (List<Object> batchIds : CollectionUtil.partition(validIds, batchSize)) {
            totalDeleted += baseMapper.deletePhysicallyBatchByIds(batchIds);
        }
        return totalDeleted > 0;
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean removePhysicallyBatchByIds(Collection<?> idList) {
        return removePhysicallyByIds(idList);
    }

    @Transactional(rollbackFor = Exception.class)
    @Override
    public boolean removePhysically(Wrapper<T> queryWrapper) {
        if (queryWrapper == null) {
            throw new IllegalArgumentException("物理删除条件 queryWrapper 不能为 null，防御全表误删物理擦除");
        }
        if (queryWrapper.isEmptyOfWhere()) {
            throw new IllegalArgumentException("物理删除条件 queryWrapper 必须包含有效 WHERE 条件，防御全表误删物理擦除");
        }
        return baseMapper.deletePhysically(queryWrapper) > 0;
    }

    private String resolveCurrentOperator() {
        String user = null;
        if (currentUserProviderProvider != null) {
            CurrentUserProvider provider = currentUserProviderProvider.getIfAvailable();
            if (provider != null) {
                try {
                    user = provider.getCurrentUser();
                } catch (Exception ignored) {
                    // 防御 SPI 接入实现抛出异常导致业务事务中断
                }
            }
        }
        if (user == null || user.isBlank()) {
            user = UserContextHolder.get();
        }
        if (user != null && !user.isBlank()) {
            return user;
        }
        if (properties != null && properties.getAudit() != null && properties.getAudit().getDefaultOperator() != null) {
            return properties.getAudit().getDefaultOperator();
        }
        return BatchUtil.getDefaultOperator();
    }
}
