package io.github.atengk.boot.auditdiff.core;

import io.github.atengk.boot.auditdiff.enums.DiffScanMode;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.AuditDiffOptions;
import io.github.atengk.boot.auditdiff.model.AuditDiffRecord;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.DefaultAuditDiffStorageProvider;
import io.github.atengk.boot.core.audit.OperateTypeEnum;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 显式多表及多来源对象变更聚合构建器
 * 用于在单次业务操作内将主实体自动比对与手动追加的关联字段、集合或 Map 差集自然聚合成单条不可变 {@link AuditDiffResult} 或直接分发留痕
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class AuditDiffBuilder {

    private final AuditDiffEngine engine;
    private final AuditDiffDispatcher dispatcher;
    private final List<PendingOperation> operations = new ArrayList<>();
    private final Map<String, Object> extra = new LinkedHashMap<>();

    private String bizType;
    private String bizName;
    private String bizId;
    private OperateTypeEnum operateType;
    private AuditDiffOptions options;

    /**
     * 构造变更聚合构建器（仅计算模式）
     *
     * @param engine 对象比对计算引擎
     */
    public AuditDiffBuilder(AuditDiffEngine engine) {
        this(engine, null);
    }

    /**
     * 构造变更聚合构建器（支持直接分发留痕）
     *
     * @param engine     对象比对计算引擎
     * @param dispatcher 变更审计分发协调器（可为 null，调用分发时回退默认单机日志实现）
     */
    public AuditDiffBuilder(AuditDiffEngine engine, AuditDiffDispatcher dispatcher) {
        this.engine = Objects.requireNonNull(engine, "engine 不能为空");
        this.dispatcher = dispatcher;
    }

    /**
     * 设置业务对象类型编码
     *
     * @param bizType 业务对象类型编码
     * @return 当前构建器
     */
    public AuditDiffBuilder bizType(String bizType) {
        this.bizType = bizType;
        return this;
    }

    /**
     * 设置业务对象可读名称
     *
     * @param bizName 业务对象可读名称
     * @return 当前构建器
     */
    public AuditDiffBuilder bizName(String bizName) {
        this.bizName = bizName;
        return this;
    }

    /**
     * 设置业务主键标识
     *
     * @param bizId 业务主键标识
     * @return 当前构建器
     */
    public AuditDiffBuilder bizId(String bizId) {
        this.bizId = bizId;
        return this;
    }

    /**
     * 设置顶层操作类型
     *
     * @param operateType 操作类型
     * @return 当前构建器
     */
    public AuditDiffBuilder operateType(OperateTypeEnum operateType) {
        this.operateType = operateType;
        return this;
    }

    /**
     * 设置单次参数覆写选项
     *
     * @param options 参数覆写选项
     * @return 当前构建器
     */
    public AuditDiffBuilder options(AuditDiffOptions options) {
        this.options = options;
        return this;
    }

    /**
     * 追加业务扩展元数据键值对
     *
     * @param key   扩展键
     * @param value 扩展值
     * @return 当前构建器
     */
    public AuditDiffBuilder extra(String key, Object value) {
        if (key == null || key.isBlank()) {
            throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER, "extra key 不能为空");
        }
        this.extra.put(key.trim(), value);
        return this;
    }

    /**
     * 批量追加业务扩展元数据键值对
     *
     * @param extraMap 扩展字典
     * @return 当前构建器
     */
    public AuditDiffBuilder extra(Map<String, ?> extraMap) {
        if (extraMap != null) {
            for (Map.Entry<String, ?> entry : extraMap.entrySet()) {
                extra(entry.getKey(), entry.getValue());
            }
        }
        return this;
    }

    /**
     * 自动比对并合入主对象或关联子对象的差异
     *
     * @param oldObj 变更前对象
     * @param newObj 变更后对象
     * @return 当前构建器
     */
    public AuditDiffBuilder compareObject(Object oldObj, Object newObj) {
        return compareObject(oldObj, newObj, null);
    }

    /**
     * 使用指定选项自动比对并合入主对象差异
     *
     * @param oldObj     变更前对象
     * @param newObj     变更后对象
     * @param objOptions 对象专属覆写选项
     * @return 当前构建器
     */
    public AuditDiffBuilder compareObject(Object oldObj, Object newObj, AuditDiffOptions objOptions) {
        operations.add(new ObjectCompareOp(oldObj, newObj, objOptions));
        return this;
    }

    /**
     * 手动比对并追加单字段差异
     *
     * @param fieldPath  字段路径
     * @param fieldLabel 字段展示标签
     * @param oldVal     旧值
     * @param newVal     新值
     * @return 当前构建器
     */
    public AuditDiffBuilder compareField(String fieldPath, String fieldLabel, Object oldVal, Object newVal) {
        return compareField(fieldPath, fieldLabel, oldVal, newVal, "", 0);
    }

    /**
     * 手动比对并追加单字段差异（支持字典译文与排序权重）
     *
     * @param fieldPath  字段路径
     * @param fieldLabel 字段展示标签
     * @param oldVal     旧值
     * @param newVal     新值
     * @param dictType   字典类型编码
     * @param order      排序权重
     * @return 当前构建器
     */
    public AuditDiffBuilder compareField(String fieldPath,
                                         String fieldLabel,
                                         Object oldVal,
                                         Object newVal,
                                         String dictType,
                                         int order) {
        requireFieldPath(fieldPath);
        operations.add(new FieldCompareOp(fieldPath.trim(), fieldLabel, oldVal, newVal, dictType, order));
        return this;
    }

    /**
     * 手动比对并追加无序简单集合差异（按元素拆条产出 ADDED / REMOVED）
     *
     * @param fieldPath  字段路径
     * @param fieldLabel 字段展示标签
     * @param oldCol     旧集合
     * @param newCol     新集合
     * @return 当前构建器
     */
    public AuditDiffBuilder compareCollection(String fieldPath,
                                              String fieldLabel,
                                              Collection<?> oldCol,
                                              Collection<?> newCol) {
        return compareCollection(fieldPath, fieldLabel, oldCol, newCol, "", false, 0);
    }

    /**
     * 手动比对并追加集合差异（支持字典译文、有序模式与排序权重）
     *
     * @param fieldPath  字段路径
     * @param fieldLabel 字段展示标签
     * @param oldCol     旧集合
     * @param newCol     新集合
     * @param dictType   字典类型编码
     * @param ordered    是否按索引有序对比
     * @param order      排序权重
     * @return 当前构建器
     */
    public AuditDiffBuilder compareCollection(String fieldPath,
                                              String fieldLabel,
                                              Collection<?> oldCol,
                                              Collection<?> newCol,
                                              String dictType,
                                              boolean ordered,
                                              int order) {
        requireFieldPath(fieldPath);
        operations.add(new CollectionCompareOp(fieldPath.trim(), fieldLabel, oldCol, newCol, dictType, ordered, order));
        return this;
    }

    /**
     * 手动比对并追加复合对象集合（按 elementKey 主键对齐并下钻子字段）
     *
     * @param fieldPath  字段路径
     * @param fieldLabel 字段展示标签
     * @param oldCol     旧集合
     * @param newCol     新集合
     * @param elementKey 元素主键属性名
     * @return 当前构建器
     */
    public AuditDiffBuilder compareKeyedCollection(String fieldPath,
                                                   String fieldLabel,
                                                   Collection<?> oldCol,
                                                   Collection<?> newCol,
                                                   String elementKey) {
        return compareKeyedCollection(fieldPath, fieldLabel, oldCol, newCol, elementKey, 0);
    }

    /**
     * 手动比对并追加复合对象集合（带排序权重）
     *
     * @param fieldPath  字段路径
     * @param fieldLabel 字段展示标签
     * @param oldCol     旧集合
     * @param newCol     新集合
     * @param elementKey 元素主键属性名
     * @param order      排序权重
     * @return 当前构建器
     */
    public AuditDiffBuilder compareKeyedCollection(String fieldPath,
                                                   String fieldLabel,
                                                   Collection<?> oldCol,
                                                   Collection<?> newCol,
                                                   String elementKey,
                                                   int order) {
        requireFieldPath(fieldPath);
        if (elementKey == null || elementKey.isBlank()) {
            throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER, "elementKey 不能为空");
        }
        operations.add(new KeyedCollectionCompareOp(fieldPath.trim(), fieldLabel, oldCol, newCol, elementKey.trim(), order));
        return this;
    }

    /**
     * 手动比对并追加 Map 按键展开差异
     *
     * @param fieldPath  字段路径
     * @param fieldLabel 字段展示标签
     * @param oldMap     旧 Map
     * @param newMap     新 Map
     * @return 当前构建器
     */
    public AuditDiffBuilder compareMap(String fieldPath,
                                       String fieldLabel,
                                       Map<?, ?> oldMap,
                                       Map<?, ?> newMap) {
        return compareMap(fieldPath, fieldLabel, oldMap, newMap, 0);
    }

    /**
     * 手动比对并追加 Map 按键展开差异（带排序权重）
     *
     * @param fieldPath  字段路径
     * @param fieldLabel 字段展示标签
     * @param oldMap     旧 Map
     * @param newMap     新 Map
     * @param order      排序权重
     * @return 当前构建器
     */
    public AuditDiffBuilder compareMap(String fieldPath,
                                       String fieldLabel,
                                       Map<?, ?> oldMap,
                                       Map<?, ?> newMap,
                                       int order) {
        requireFieldPath(fieldPath);
        operations.add(new MapCompareOp(fieldPath.trim(), fieldLabel, oldMap, newMap, order));
        return this;
    }

    /**
     * 手动追加一条已构建的变更明细项
     *
     * @param item 变更明细项
     * @return 当前构建器
     */
    public AuditDiffBuilder addItem(AuditDiffItem item) {
        if (item == null || item.getFieldPath() == null || item.getFieldPath().isBlank()) {
            throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER, "手动追加的 AuditDiffItem 及其 fieldPath 不能为空");
        }
        operations.add(new ManualItemOp(item));
        return this;
    }

    /**
     * 获取合入构建器属性与 extra 后的有效单次选项
     *
     * @return 不可变选项载体
     */
    public AuditDiffOptions resolveOptions() {
        AuditDiffOptions base = options != null ? options : AuditDiffOptions.defaults();
        AuditDiffOptions.AuditDiffOptionsBuilder builder = base.toBuilder();
        if (hasText(bizType)) {
            builder.bizType(bizType.trim());
        }
        if (hasText(bizName)) {
            builder.bizName(bizName.trim());
        }
        if (hasText(bizId)) {
            builder.bizId(bizId.trim());
        }
        if (operateType != null) {
            builder.operateType(operateType);
        }
        if (!extra.isEmpty()) {
            Map<String, Object> mergedExtra = new LinkedHashMap<>();
            if (base.getExtra() != null) {
                mergedExtra.putAll(base.getExtra());
            }
            mergedExtra.putAll(extra);
            builder.extra(Collections.unmodifiableMap(mergedExtra));
        }
        return builder.build();
    }

    /**
     * 聚合全部比对操作并执行统一收口（排序、安全防线、批量字典、截断与摘要）
     *
     * @return 不可变汇总变更结果
     */
    public AuditDiffResult build() {
        AuditDiffOptions effectiveOptions = resolveOptions();
        AuditDiffEngine.TraversalSession session = engine.createSession(effectiveOptions);

        String resolvedBizType = trimOrNull(effectiveOptions.getBizType());
        String resolvedBizName = trimOrNull(effectiveOptions.getBizName());
        String resolvedBizId = trimOrNull(effectiveOptions.getBizId());
        OperateTypeEnum resolvedOperateType = effectiveOptions.getOperateType();

        for (PendingOperation op : operations) {
            if (op instanceof ObjectCompareOp objOp) {
                AuditDiffOptions opOptions = objOp.objOptions() != null
                        ? mergeOptions(effectiveOptions, objOp.objOptions())
                        : effectiveOptions;
                AuditDiffEngine.TraversalSession opSession = objOp.objOptions() != null
                        ? engine.forkSession(session, opOptions)
                        : session;
                AuditDiffEngine.ParsedTargetMeta parsed = engine.inspectAndCollect(
                        objOp.oldObj(), objOp.newObj(), opOptions, opSession);
                if (!hasText(resolvedBizType)) {
                    resolvedBizType = parsed.bizType();
                }
                if (!hasText(resolvedBizName)) {
                    resolvedBizName = parsed.bizName();
                }
                if (!hasText(resolvedBizId)) {
                    resolvedBizId = parsed.bizId();
                }
                if (resolvedOperateType == null) {
                    resolvedOperateType = parsed.operateType();
                }
                session.bindContext(resolvedBizType, resolvedBizId);
                opSession.bindContext(resolvedBizType, resolvedBizId);
            } else if (op instanceof FieldCompareOp fieldOp) {
                engine.collectFieldComparison(fieldOp.fieldPath(), fieldOp.fieldLabel(),
                        fieldOp.oldVal(), fieldOp.newVal(), fieldOp.dictType(), fieldOp.order(), -1, session);
            } else if (op instanceof CollectionCompareOp colOp) {
                engine.collectCollectionComparison(colOp.fieldPath(), colOp.fieldLabel(),
                        colOp.oldCol(), colOp.newCol(), colOp.dictType(), colOp.ordered(), colOp.order(), -1, session);
            } else if (op instanceof KeyedCollectionCompareOp keyedOp) {
                engine.collectKeyedCollectionComparison(keyedOp.fieldPath(), keyedOp.fieldLabel(),
                        keyedOp.oldCol(), keyedOp.newCol(), keyedOp.elementKey(), keyedOp.order(), session);
            } else if (op instanceof MapCompareOp mapOp) {
                engine.collectMapComparison(mapOp.fieldPath(), mapOp.fieldLabel(),
                        mapOp.oldMap(), mapOp.newMap(), "", mapOp.order(), -1, session);
            } else if (op instanceof ManualItemOp manualOp) {
                engine.collectManualItem(manualOp.item(), session);
            }
        }

        if (!hasText(resolvedBizName)) {
            resolvedBizName = resolvedBizType;
        }
        if (resolvedOperateType == null) {
            resolvedOperateType = OperateTypeEnum.UPDATE;
        }

        return engine.finalizeEntries(resolvedBizType, resolvedBizName, resolvedBizId,
                resolvedOperateType, session.entries, effectiveOptions);
    }

    /**
     * 聚合计算差异并在主线程冻结上下文，随后经事务同步与异步管道分发留痕
     *
     * @return 主线程冻结的不可变审计记录；若无变更且未开启强制留痕返回 null
     */
    public AuditDiffRecord buildAndRecord() {
        AuditDiffResult result = build();
        AuditDiffOptions effectiveOptions = resolveOptions();
        AuditDiffDispatcher effectiveDispatcher = dispatcher != null
                ? dispatcher
                : new AuditDiffDispatcher(new AuditDiffProperties(), new DefaultAuditDiffStorageProvider(), () -> null, null, null);
        return effectiveDispatcher.dispatch(result, effectiveOptions);
    }

    /**
     * {@link #buildAndRecord()} 语义别名
     *
     * @return 主线程冻结的不可变审计记录，或无变更返回 null
     */
    public AuditDiffRecord record() {
        return buildAndRecord();
    }

    private static AuditDiffOptions mergeOptions(AuditDiffOptions base, AuditDiffOptions override) {
        AuditDiffOptions.AuditDiffOptionsBuilder builder = base.toBuilder();
        if (hasText(override.getBizType())) {
            builder.bizType(override.getBizType().trim());
        }
        if (hasText(override.getBizName())) {
            builder.bizName(override.getBizName().trim());
        }
        if (hasText(override.getBizId())) {
            builder.bizId(override.getBizId().trim());
        }
        if (override.getOperateType() != null) {
            builder.operateType(override.getOperateType());
        }
        if (override.getScanMode() != null && override.getScanMode() != DiffScanMode.DEFAULT) {
            builder.scanMode(override.getScanMode());
        }
        if (override.getTreatBlankAsNull() != null) {
            builder.treatBlankAsNull(override.getTreatBlankAsNull());
        }
        if (override.getAutoNested() != null) {
            builder.autoNested(override.getAutoNested());
        }
        if (override.getMaxDepth() != null) {
            builder.maxDepth(override.getMaxDepth());
        }
        if (override.getMaxValueLength() != null) {
            builder.maxValueLength(override.getMaxValueLength());
        }
        if (override.getMaxDiffItems() != null) {
            builder.maxDiffItems(override.getMaxDiffItems());
        }
        if (override.getMaxSummaryLength() != null) {
            builder.maxSummaryLength(override.getMaxSummaryLength());
        }
        if (override.getRecordWhenUnchanged() != null) {
            builder.recordWhenUnchanged(override.getRecordWhenUnchanged());
        }
        if (hasText(override.getOperatorUserId())) {
            builder.operatorUserId(override.getOperatorUserId().trim());
        }
        if (hasText(override.getOperatorUserName())) {
            builder.operatorUserName(override.getOperatorUserName().trim());
        }
        if (override.getExtra() != null && !override.getExtra().isEmpty()) {
            Map<String, Object> mergedExtra = new LinkedHashMap<>();
            if (base.getExtra() != null) {
                mergedExtra.putAll(base.getExtra());
            }
            mergedExtra.putAll(override.getExtra());
            builder.extra(Collections.unmodifiableMap(mergedExtra));
        }
        return builder.build();
    }

    private static void requireFieldPath(String fieldPath) {
        if (fieldPath == null || fieldPath.isBlank()) {
            throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER, "fieldPath 不能为空");
        }
    }

    private static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }

    private static String trimOrNull(String text) {
        return hasText(text) ? text.trim() : null;
    }

    private sealed interface PendingOperation permits ObjectCompareOp, FieldCompareOp, CollectionCompareOp,
            KeyedCollectionCompareOp, MapCompareOp, ManualItemOp {
    }

    private record ObjectCompareOp(Object oldObj, Object newObj, AuditDiffOptions objOptions) implements PendingOperation {
    }

    private record FieldCompareOp(String fieldPath, String fieldLabel, Object oldVal, Object newVal,
                                  String dictType, int order) implements PendingOperation {
    }

    private record CollectionCompareOp(String fieldPath, String fieldLabel, Collection<?> oldCol, Collection<?> newCol,
                                       String dictType, boolean ordered, int order) implements PendingOperation {
    }

    private record KeyedCollectionCompareOp(String fieldPath, String fieldLabel, Collection<?> oldCol, Collection<?> newCol,
                                            String elementKey, int order) implements PendingOperation {
    }

    private record MapCompareOp(String fieldPath, String fieldLabel, Map<?, ?> oldMap, Map<?, ?> newMap,
                                int order) implements PendingOperation {
    }

    private record ManualItemOp(AuditDiffItem item) implements PendingOperation {
    }
}
