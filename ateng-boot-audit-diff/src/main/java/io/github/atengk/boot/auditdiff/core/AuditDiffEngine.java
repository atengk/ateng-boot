package io.github.atengk.boot.auditdiff.core;

import io.github.atengk.boot.auditdiff.enums.DiffChangeType;
import io.github.atengk.boot.auditdiff.enums.DiffProtectionMode;
import io.github.atengk.boot.auditdiff.enums.DiffScanMode;
import io.github.atengk.boot.auditdiff.exception.AuditDiffException;
import io.github.atengk.boot.auditdiff.exception.AuditDiffResultCode;
import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.AuditDiffOptions;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.auditdiff.properties.AuditDiffProperties;
import io.github.atengk.boot.auditdiff.spi.DefaultDiffSummaryFormatter;
import io.github.atengk.boot.auditdiff.spi.DiffDictResolver;
import io.github.atengk.boot.auditdiff.spi.DiffFieldRedactor;
import io.github.atengk.boot.auditdiff.spi.DiffSummaryFormatter;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;

import java.io.Serializable;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URL;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Currency;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.UUID;

/**
 * 纯无状态对象级字段比对计算引擎
 * 负责类元数据缓存解析、精准判等、集合/Map/嵌套深度与环引用保护、三道安全防线仲裁、批量字典防 N+1 译文双存及防爆截断护栏
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Slf4j
public class AuditDiffEngine {

    private static final int INHERIT_MAX_LENGTH = -1;
    private static final int ELEMENT_SUMMARY_MAX_FIELDS = 8;

    private final AuditDiffProperties properties;
    private final DiffSummaryFormatter summaryFormatter;
    private final DiffDictResolver dictResolver;
    private final DiffSecurityGuard securityGuard;

    /**
     * 构造无状态对象变更比对引擎（无外部字典与动态遮蔽 SPI）
     *
     * @param properties       全局审计配置属性
     * @param summaryFormatter 摘要格式化器（缺省回退默认中文实现）
     */
    public AuditDiffEngine(AuditDiffProperties properties, DiffSummaryFormatter summaryFormatter) {
        this(properties, summaryFormatter, null, Collections.emptyList());
    }

    /**
     * 构造无状态对象变更比对引擎（支持批量字典译文 SPI）
     *
     * @param properties       全局审计配置属性
     * @param summaryFormatter 摘要格式化器（缺省回退默认中文实现）
     * @param dictResolver     动态字典解析器（可为 null）
     */
    public AuditDiffEngine(AuditDiffProperties properties,
                           DiffSummaryFormatter summaryFormatter,
                           DiffDictResolver dictResolver) {
        this(properties, summaryFormatter, dictResolver, Collections.emptyList());
    }

    /**
     * 构造无状态对象变更比对引擎（全量注入批量字典与有序动态遮蔽 SPI 链）
     *
     * @param properties       全局审计配置属性
     * @param summaryFormatter 摘要格式化器（缺省回退默认中文实现）
     * @param dictResolver     动态字典解析器（可为 null）
     * @param fieldRedactors   防线 3 动态条件遮蔽钩子列表（自动按 Order 排序）
     */
    public AuditDiffEngine(AuditDiffProperties properties,
                           DiffSummaryFormatter summaryFormatter,
                           DiffDictResolver dictResolver,
                           List<DiffFieldRedactor> fieldRedactors) {
        this.properties = properties != null ? properties : new AuditDiffProperties();
        this.summaryFormatter = summaryFormatter != null ? summaryFormatter : new DefaultDiffSummaryFormatter();
        this.dictResolver = dictResolver;
        List<DiffFieldRedactor> orderedRedactors = sortRedactors(fieldRedactors);
        this.securityGuard = new DiffSecurityGuard(this.properties.getSecurity(), orderedRedactors);
    }

    /**
     * 基于默认配置执行双对象字段级比对
     *
     * @param oldObj 变更前对象（可为 null 表示新增）
     * @param newObj 变更后对象（可为 null 表示删除）
     * @return 不可变差异计算结果
     */
    public AuditDiffResult diff(Object oldObj, Object newObj) {
        return diff(oldObj, newObj, AuditDiffOptions.defaults());
    }

    /**
     * 基于单次选项覆写执行双对象字段级比对
     *
     * @param oldObj  变更前对象（可为 null 表示新增）
     * @param newObj  变更后对象（可为 null 表示删除）
     * @param options 单次参数覆写选项（可为 null）
     * @return 不可变差异计算结果
     */
    public AuditDiffResult diff(Object oldObj, Object newObj, AuditDiffOptions options) {
        AuditDiffOptions effectiveOptions = options != null ? options : AuditDiffOptions.defaults();
        validateOptions(effectiveOptions);

        TraversalSession session = createSession(effectiveOptions);
        ParsedTargetMeta meta = inspectAndCollect(oldObj, newObj, effectiveOptions, session);
        return finalizeEntries(meta.bizType(), meta.bizName(), meta.bizId(),
                meta.operateType(), session.entries, effectiveOptions);
    }

    /**
     * 创建一次遍历上下文会话（供内部与 {@link AuditDiffBuilder} 复用）
     *
     * @param options 有效比对选项
     * @return 遍历会话实例
     */
    TraversalSession createSession(AuditDiffOptions options) {
        AuditDiffOptions effectiveOptions = options != null ? options : AuditDiffOptions.defaults();
        validateOptions(effectiveOptions);
        boolean treatBlankAsNull = effectiveOptions.getTreatBlankAsNull() != null
                ? effectiveOptions.getTreatBlankAsNull()
                : properties.isTreatBlankAsNull();
        boolean autoNested = effectiveOptions.getAutoNested() != null
                ? effectiveOptions.getAutoNested()
                : properties.isAutoNested();
        int maxDepth = effectiveOptions.getMaxDepth() != null
                ? effectiveOptions.getMaxDepth()
                : properties.getMaxDepth();
        return new TraversalSession(
                effectiveOptions,
                treatBlankAsNull,
                autoNested,
                maxDepth,
                properties.resolveZoneId(),
                properties.effectiveIgnoredFields(),
                new ArrayList<>(),
                new SequenceCounter(),
                new IdentityHashMap<>(),
                trimOrNull(effectiveOptions.getBizType()),
                trimOrNull(effectiveOptions.getBizId())
        );
    }

    /**
     * 基于父遍历会话派生共享结果队列与序号器的局部选项会话（供 {@link AuditDiffBuilder} 局部覆写）
     *
     * @param parent       父遍历会话
     * @param childOptions 局部覆盖选项
     * @return 局部遍历会话
     */
    TraversalSession forkSession(TraversalSession parent, AuditDiffOptions childOptions) {
        AuditDiffOptions effectiveOptions = childOptions != null ? childOptions : AuditDiffOptions.defaults();
        validateOptions(effectiveOptions);
        boolean treatBlankAsNull = effectiveOptions.getTreatBlankAsNull() != null
                ? effectiveOptions.getTreatBlankAsNull()
                : properties.isTreatBlankAsNull();
        boolean autoNested = effectiveOptions.getAutoNested() != null
                ? effectiveOptions.getAutoNested()
                : properties.isAutoNested();
        int maxDepth = effectiveOptions.getMaxDepth() != null
                ? effectiveOptions.getMaxDepth()
                : properties.getMaxDepth();
        String bizType = hasText(effectiveOptions.getBizType())
                ? effectiveOptions.getBizType().trim()
                : parent.bizType;
        String bizId = hasText(effectiveOptions.getBizId())
                ? effectiveOptions.getBizId().trim()
                : parent.bizId;
        return new TraversalSession(
                effectiveOptions,
                treatBlankAsNull,
                autoNested,
                maxDepth,
                properties.resolveZoneId(),
                properties.effectiveIgnoredFields(),
                parent.entries,
                parent.sequenceCounter,
                parent.activeSummaryRefs,
                bizType,
                bizId
        );
    }

    /**
     * 校验并收集单对顶层对象（POJO / Record / Map）的全部候选差异条目
     */
    ParsedTargetMeta inspectAndCollect(Object oldObj,
                                     Object newObj,
                                     AuditDiffOptions options,
                                     TraversalSession session) {
        OperateTypeEnum operateType = resolveOperateType(oldObj, newObj, options);
        if (oldObj == null && newObj == null) {
            String bizType = trimOrNull(options.getBizType());
            String bizName = hasText(options.getBizName()) ? options.getBizName().trim() : bizType;
            return new ParsedTargetMeta(bizType, bizName, trimOrNull(options.getBizId()), operateType);
        }

        validateComparableObjects(oldObj, newObj);

        if (oldObj instanceof Map<?, ?> || newObj instanceof Map<?, ?>) {
            String bizType = hasText(options.getBizType()) ? options.getBizType().trim() : "Map";
            String bizName = hasText(options.getBizName()) ? options.getBizName().trim() : bizType;
            String bizId = trimOrNull(options.getBizId());
            session.bindContext(bizType, bizId);
            Map<?, ?> oldMap = oldObj != null ? (Map<?, ?>) oldObj : Collections.emptyMap();
            Map<?, ?> newMap = newObj != null ? (Map<?, ?>) newObj : Collections.emptyMap();
            diffMap("", "", oldMap, newMap, "", 0, INHERIT_MAX_LENGTH, 0, session);
            return new ParsedTargetMeta(bizType, bizName, bizId, operateType);
        }

        Object anchorObj = newObj != null ? newObj : oldObj;
        DiffClassMetadata classMeta = DiffClassMetadata.resolve(anchorObj.getClass());
        String bizType = hasText(options.getBizType()) ? options.getBizType().trim() : classMeta.getBizType();
        String bizName;
        if (hasText(options.getBizName())) {
            bizName = options.getBizName().trim();
        } else if (!hasText(options.getBizType())
                || (classMeta.isExplicitBizName() && bizType.equals(classMeta.getBizType()))) {
            bizName = classMeta.getBizName();
        } else {
            bizName = bizType;
        }
        String bizId = resolveBizId(options, classMeta, oldObj, newObj);
        session.bindContext(bizType, bizId);

        if (!classMeta.isClassIgnored()) {
            DiffScanMode scanMode = resolveScanMode(options, classMeta);
            diffObjectFields("", "", oldObj, newObj, classMeta, scanMode, 0, 0, session);
        }

        return new ParsedTargetMeta(bizType, bizName, bizId, operateType);
    }

    /**
     * 收集指定路径下的自定义字段对比（供 {@link AuditDiffBuilder} 复用，全程受安全防线守护）
     */
    void collectFieldComparison(String fieldPath,
                                String fieldLabel,
                                Object oldVal,
                                Object newVal,
                                String dictType,
                                int order,
                                int maxLength,
                                TraversalSession session) {
        Object oldNorm = normalizeBlank(oldVal, session.treatBlankAsNull);
        Object newNorm = normalizeBlank(newVal, session.treatBlankAsNull);
        if (areValuesEqual(oldNorm, newNorm)) {
            return;
        }
        String label = hasText(fieldLabel) ? fieldLabel.trim() : fieldPath;
        String safeDict = dictType != null ? dictType.trim() : "";

        if (isCollectionOrNonBinaryArray(oldNorm) || isCollectionOrNonBinaryArray(newNorm)) {
            diffSimpleCollection(fieldPath, extractShortName(fieldPath), label,
                    toElementList(oldNorm, session.treatBlankAsNull),
                    toElementList(newNorm, session.treatBlankAsNull),
                    false, safeDict, null, null, "", order, maxLength, null, null, session);
            return;
        }
        if (oldNorm instanceof Map<?, ?> || newNorm instanceof Map<?, ?>) {
            Map<?, ?> oldMap = oldNorm instanceof Map<?, ?> om ? om : Collections.emptyMap();
            Map<?, ?> newMap = newNorm instanceof Map<?, ?> nm ? nm : Collections.emptyMap();
            diffMap(fieldPath, label, oldMap, newMap, safeDict, order, maxLength, 1, session);
            return;
        }

        DiffChangeType changeType = resolveChangeType(oldNorm, newNorm);
        FormattedPair oldPair = formatValuePair(oldNorm, null, "", session.zoneId, session);
        FormattedPair newPair = formatValuePair(newNorm, null, "", session.zoneId, session);
        AuditDiffItem rawItem = AuditDiffItem.builder()
                .fieldPath(fieldPath)
                .fieldName(extractShortName(fieldPath))
                .fieldLabel(label)
                .changeType(changeType)
                .oldRawValue(oldPair.rawValue())
                .newRawValue(newPair.rawValue())
                .oldDisplayValue(oldPair.displayValue())
                .newDisplayValue(newPair.displayValue())
                .protectionMode(DiffProtectionMode.NONE)
                .truncated(false)
                .order(order)
                .build();
        AuditDiffItem guarded = securityGuard.protect(rawItem, null, safeDict,
                session.bizType, session.bizId, null, null, oldNorm, newNorm);
        session.addEntry(guarded, safeDict, maxLength);
    }

    /**
     * 收集指定路径下的集合对比（供 {@link AuditDiffBuilder} 复用）
     */
    void collectCollectionComparison(String fieldPath,
                                     String fieldLabel,
                                     Collection<?> oldCol,
                                     Collection<?> newCol,
                                     String dictType,
                                     boolean ordered,
                                     int order,
                                     int maxLength,
                                     TraversalSession session) {
        String label = hasText(fieldLabel) ? fieldLabel.trim() : fieldPath;
        String safeDict = dictType != null ? dictType.trim() : "";
        diffSimpleCollection(fieldPath, extractShortName(fieldPath), label,
                toElementList(oldCol, session.treatBlankAsNull),
                toElementList(newCol, session.treatBlankAsNull),
                ordered, safeDict, null, null, "", order, maxLength, null, null, session);
    }

    /**
     * 收集指定路径下按主键对齐的复合对象集合对比（供 {@link AuditDiffBuilder} 复用）
     */
    void collectKeyedCollectionComparison(String fieldPath,
                                          String fieldLabel,
                                          Collection<?> oldCol,
                                          Collection<?> newCol,
                                          String elementKey,
                                          int order,
                                          TraversalSession session) {
        String label = hasText(fieldLabel) ? fieldLabel.trim() : fieldPath;
        diffKeyedCollection(fieldPath, label,
                toRawElementList(oldCol), toRawElementList(newCol),
                elementKey, null, order, INHERIT_MAX_LENGTH, 0, session);
    }

    /**
     * 收集指定路径下的 Map 对比（供 {@link AuditDiffBuilder} 复用）
     */
    void collectMapComparison(String fieldPath,
                              String fieldLabel,
                              Map<?, ?> oldMap,
                              Map<?, ?> newMap,
                              String dictType,
                              int order,
                              int maxLength,
                              TraversalSession session) {
        String label = hasText(fieldLabel) ? fieldLabel.trim() : fieldPath;
        Map<?, ?> safeOld = oldMap != null ? oldMap : Collections.emptyMap();
        Map<?, ?> safeNew = newMap != null ? newMap : Collections.emptyMap();
        diffMap(fieldPath, label, safeOld, safeNew, dictType != null ? dictType.trim() : "", order, maxLength, 1, session);
    }

    /**
     * 对手动直传条目应用安全防线并加入遍历会话
     */
    void collectManualItem(AuditDiffItem item, TraversalSession session) {
        AuditDiffItem target = item;
        if (item.getProtectionMode() == null || item.getProtectionMode() == DiffProtectionMode.NONE) {
            target = securityGuard.protect(item, null, "", session.bizType, session.bizId,
                    null, null, item.getOldRawValue(), item.getNewRawValue());
        }
        session.addEntry(target, "", INHERIT_MAX_LENGTH);
    }

    /**
     * 统一 7 阶段结果收口管线：排序 → 条目上限截断 → 批量防 N+1 字典译文 → 单值截断 → 组装结果 → 摘要渲染
     */
    AuditDiffResult finalizeEntries(String bizType,
                                    String bizName,
                                    String bizId,
                                    OperateTypeEnum operateType,
                                    List<PendingDiffEntry> rawEntries,
                                    AuditDiffOptions options) {
        AuditDiffOptions effectiveOptions = options != null ? options : AuditDiffOptions.defaults();
        validateOptions(effectiveOptions);

        int totalChangedCount = rawEntries != null ? rawEntries.size() : 0;
        if (totalChangedCount == 0) {
            return AuditDiffResult.empty(bizType, bizName, bizId, operateType);
        }

        // 阶段 1 & 2: 按 (order, encounterIndex) 确定性稳定排序
        List<PendingDiffEntry> sorted = new ArrayList<>(rawEntries);
        sorted.sort(Comparator.comparingInt((PendingDiffEntry e) -> e.item().getOrder())
                .thenComparingInt(PendingDiffEntry::encounterIndex));

        // 阶段 3: 单次变更明细上限截断
        int maxDiffItems = effectiveOptions.getMaxDiffItems() != null
                ? effectiveOptions.getMaxDiffItems()
                : properties.getMaxDiffItems();
        boolean resultTruncated = sorted.size() > maxDiffItems;
        List<PendingDiffEntry> retained = resultTruncated
                ? new ArrayList<>(sorted.subList(0, maxDiffItems))
                : sorted;

        // 阶段 4: 按 dictType 聚合批量调用 DiffDictResolver（已命中安全防线的条目严禁送往外部字典）
        Map<String, Map<String, String>> dictTranslations = resolveDictTranslationsBatch(retained);

        // 阶段 5: 译文回填与单值超长截断保护
        int defaultMaxValueLength = effectiveOptions.getMaxValueLength() != null
                ? effectiveOptions.getMaxValueLength()
                : properties.getMaxValueLength();
        List<AuditDiffItem> finalItems = new ArrayList<>(retained.size());
        for (PendingDiffEntry entry : retained) {
            finalItems.add(applyDictAndValueLengthLimit(entry, dictTranslations, defaultMaxValueLength));
        }

        // 阶段 6 & 7: 构建不可变结果并生成摘要
        int maxSummaryLength = effectiveOptions.getMaxSummaryLength() != null
                ? effectiveOptions.getMaxSummaryLength()
                : properties.getMaxSummaryLength();

        AuditDiffResult preliminary = AuditDiffResult.builder()
                .bizType(bizType)
                .bizName(bizName)
                .bizId(bizId)
                .operateType(operateType)
                .hasChanged(true)
                .changedCount(finalItems.size())
                .totalChangedCount(totalChangedCount)
                .truncated(resultTruncated)
                .summary("")
                .items(finalItems)
                .build();

        String summary = summaryFormatter.format(preliminary, maxSummaryLength);
        return preliminary.toBuilder().summary(summary != null ? summary : "").build();
    }

    private void diffObjectFields(String basePath,
                                  String baseLabel,
                                  Object oldObj,
                                  Object newObj,
                                  DiffClassMetadata classMeta,
                                  DiffScanMode scanMode,
                                  int baseOrder,
                                  int depth,
                                  TraversalSession session) {
        if (oldObj != null && oldObj == newObj) {
            return;
        }
        if (!enterTraversal(oldObj, newObj, session)) {
            return;
        }
        try {
            for (DiffClassMetadata.DiffFieldMeta fieldMeta : classMeta.getFields()) {
                if (!shouldInspectField(fieldMeta, scanMode, session.ignoredFields)) {
                    continue;
                }
                String fieldPath = basePath.isEmpty()
                        ? fieldMeta.getFieldName()
                        : basePath + "." + fieldMeta.getFieldName();
                String fieldLabel = baseLabel.isEmpty()
                        ? fieldMeta.getFieldLabel()
                        : baseLabel + "." + fieldMeta.getFieldLabel();
                int effectiveOrder = depth > 0 ? baseOrder : fieldMeta.getOrder();

                Object oldRaw = normalizeBlank(fieldMeta.readValue(oldObj), session.treatBlankAsNull);
                Object newRaw = normalizeBlank(fieldMeta.readValue(newObj), session.treatBlankAsNull);

                inspectFieldPair(fieldPath, fieldLabel, fieldMeta, oldObj, newObj,
                        oldRaw, newRaw, effectiveOrder, depth, session);
            }
        } finally {
            leaveTraversal(oldObj, newObj, session);
        }
    }

    private void inspectFieldPair(String fieldPath,
                                  String fieldLabel,
                                  DiffClassMetadata.DiffFieldMeta fieldMeta,
                                  Object oldOwner,
                                  Object newOwner,
                                  Object oldRaw,
                                  Object newRaw,
                                  int effectiveOrder,
                                  int depth,
                                  TraversalSession session) {
        if (oldRaw == newRaw) {
            return;
        }

        // 1. 复合对象集合（显式指定 elementKey 主键对齐）
        if (hasText(fieldMeta.getElementKey())) {
            if ((oldRaw == null || isCollectionOrNonBinaryArray(oldRaw))
                    && (newRaw == null || isCollectionOrNonBinaryArray(newRaw))) {
                diffKeyedCollection(fieldPath, fieldLabel,
                        toRawElementList(oldRaw), toRawElementList(newRaw),
                        fieldMeta.getElementKey(), fieldMeta, effectiveOrder, fieldMeta.getMaxLength(), depth, session);
                return;
            }
        }

        // 2. 简单集合与非 byte[] 数组
        if (isCollectionOrNonBinaryArray(oldRaw) || isCollectionOrNonBinaryArray(newRaw)) {
            diffSimpleCollection(fieldPath, fieldMeta.getFieldName(), fieldLabel,
                    toElementList(oldRaw, session.treatBlankAsNull),
                    toElementList(newRaw, session.treatBlankAsNull),
                    fieldMeta.isOrdered(), fieldMeta.getDictType(), fieldMeta,
                    fieldMeta.getEnumClass(), fieldMeta.getDatePattern(),
                    effectiveOrder, fieldMeta.getMaxLength(), oldOwner, newOwner, session);
            return;
        }

        // 3. Map 按键扁平展开
        if (oldRaw instanceof Map<?, ?> || newRaw instanceof Map<?, ?>) {
            if (depth >= session.maxDepth) {
                return;
            }
            Map<?, ?> oldMap = oldRaw instanceof Map<?, ?> om ? om : Collections.emptyMap();
            Map<?, ?> newMap = newRaw instanceof Map<?, ?> nm ? nm : Collections.emptyMap();
            diffMap(fieldPath, fieldLabel, oldMap, newMap, fieldMeta.getDictType(),
                    effectiveOrder, fieldMeta.getMaxLength(), depth + 1, session);
            return;
        }

        // 4. 嵌套自定义 POJO / record 显式或自动下钻
        Object anchor = newRaw != null ? newRaw : oldRaw;
        if (anchor != null && !isSimpleValueType(anchor.getClass())
                && (fieldMeta.isNested() || session.autoNested)) {
            if (depth >= session.maxDepth) {
                return;
            }
            if (oldRaw != null && newRaw != null && !oldRaw.getClass().equals(newRaw.getClass())) {
                throw new AuditDiffException(AuditDiffResultCode.UNSUPPORTED_TYPE,
                        "嵌套字段 [" + fieldPath + "] 新旧类型不一致: old="
                                + oldRaw.getClass().getName() + ", new=" + newRaw.getClass().getName());
            }
            DiffClassMetadata nestedMeta = DiffClassMetadata.resolve(anchor.getClass());
            if (!nestedMeta.isClassIgnored()) {
                DiffScanMode nestedScanMode = resolveScanMode(session.options, nestedMeta);
                diffObjectFields(fieldPath, fieldLabel, oldRaw, newRaw, nestedMeta,
                        nestedScanMode, effectiveOrder, depth + 1, session);
            }
            return;
        }

        // 5. 常规标量或未开启下钻的浅层对象对比（受三道安全防线保护）
        if (areValuesEqual(oldRaw, newRaw)) {
            return;
        }
        DiffChangeType changeType = resolveChangeType(oldRaw, newRaw);
        FormattedPair oldPair = formatValuePair(oldRaw, fieldMeta.getEnumClass(), fieldMeta.getDatePattern(), session.zoneId, session);
        FormattedPair newPair = formatValuePair(newRaw, fieldMeta.getEnumClass(), fieldMeta.getDatePattern(), session.zoneId, session);

        AuditDiffItem rawItem = AuditDiffItem.builder()
                .fieldPath(fieldPath)
                .fieldName(fieldMeta.getFieldName())
                .fieldLabel(fieldLabel)
                .changeType(changeType)
                .oldRawValue(oldPair.rawValue())
                .newRawValue(newPair.rawValue())
                .oldDisplayValue(oldPair.displayValue())
                .newDisplayValue(newPair.displayValue())
                .protectionMode(DiffProtectionMode.NONE)
                .truncated(false)
                .order(effectiveOrder)
                .build();
        AuditDiffItem guarded = securityGuard.protect(rawItem, fieldMeta, fieldMeta.getDictType(),
                session.bizType, session.bizId, oldOwner, newOwner, oldRaw, newRaw);
        session.addEntry(guarded, fieldMeta.getDictType(), fieldMeta.getMaxLength());
    }

    private void diffSimpleCollection(String fieldPath,
                                      String fieldName,
                                      String fieldLabel,
                                      List<Object> oldList,
                                      List<Object> newList,
                                      boolean ordered,
                                      String dictType,
                                      DiffClassMetadata.DiffFieldMeta fieldMeta,
                                      Class<?> enumClass,
                                      String datePattern,
                                      int order,
                                      int maxLength,
                                      Object oldOwner,
                                      Object newOwner,
                                      TraversalSession session) {
        if (oldList.isEmpty() && newList.isEmpty()) {
            return;
        }
        if (ordered) {
            int maxSize = Math.max(oldList.size(), newList.size());
            for (int i = 0; i < maxSize; i++) {
                Object oldElem = i < oldList.size() ? oldList.get(i) : null;
                Object newElem = i < newList.size() ? newList.get(i) : null;
                if (areValuesEqual(oldElem, newElem)) {
                    continue;
                }
                DiffChangeType changeType = resolveChangeType(oldElem, newElem);
                FormattedPair oldPair = formatValuePair(oldElem, enumClass, datePattern, session.zoneId, session);
                FormattedPair newPair = formatValuePair(newElem, enumClass, datePattern, session.zoneId, session);
                AuditDiffItem rawItem = AuditDiffItem.builder()
                        .fieldPath(fieldPath + "[" + i + "]")
                        .fieldName(fieldName)
                        .fieldLabel(fieldLabel + "[" + i + "]")
                        .changeType(changeType)
                        .oldRawValue(oldPair.rawValue())
                        .newRawValue(newPair.rawValue())
                        .oldDisplayValue(oldPair.displayValue())
                        .newDisplayValue(newPair.displayValue())
                        .protectionMode(DiffProtectionMode.NONE)
                        .truncated(false)
                        .order(order)
                        .build();
                AuditDiffItem guarded = securityGuard.protect(rawItem, fieldMeta, dictType,
                        session.bizType, session.bizId, oldOwner, newOwner, oldElem, newElem);
                session.addEntry(guarded, dictType, maxLength);
            }
            return;
        }

        // 无序集合按规范化相等语义执行多重集差集
        List<Object> removedElements = computeMultisetDiff(oldList, newList);
        List<Object> addedElements = computeMultisetDiff(newList, oldList);

        for (Object removed : removedElements) {
            FormattedPair oldPair = formatValuePair(removed, enumClass, datePattern, session.zoneId, session);
            AuditDiffItem rawItem = AuditDiffItem.builder()
                    .fieldPath(fieldPath)
                    .fieldName(fieldName)
                    .fieldLabel(fieldLabel)
                    .changeType(DiffChangeType.REMOVED)
                    .oldRawValue(oldPair.rawValue())
                    .newRawValue(null)
                    .oldDisplayValue(oldPair.displayValue())
                    .newDisplayValue(null)
                    .protectionMode(DiffProtectionMode.NONE)
                    .truncated(false)
                    .order(order)
                    .build();
            AuditDiffItem guarded = securityGuard.protect(rawItem, fieldMeta, dictType,
                    session.bizType, session.bizId, oldOwner, newOwner, removed, null);
            session.addEntry(guarded, dictType, maxLength);
        }
        for (Object added : addedElements) {
            FormattedPair newPair = formatValuePair(added, enumClass, datePattern, session.zoneId, session);
            AuditDiffItem rawItem = AuditDiffItem.builder()
                    .fieldPath(fieldPath)
                    .fieldName(fieldName)
                    .fieldLabel(fieldLabel)
                    .changeType(DiffChangeType.ADDED)
                    .oldRawValue(null)
                    .newRawValue(newPair.rawValue())
                    .oldDisplayValue(null)
                    .newDisplayValue(newPair.displayValue())
                    .protectionMode(DiffProtectionMode.NONE)
                    .truncated(false)
                    .order(order)
                    .build();
            AuditDiffItem guarded = securityGuard.protect(rawItem, fieldMeta, dictType,
                    session.bizType, session.bizId, oldOwner, newOwner, null, added);
            session.addEntry(guarded, dictType, maxLength);
        }
    }

    private static List<Object> computeMultisetDiff(List<Object> source, List<Object> subtract) {
        Map<Object, Integer> subtractCounts = new LinkedHashMap<>();
        for (Object elem : subtract) {
            subtractCounts.merge(canonicalEqualityKey(elem), 1, Integer::sum);
        }
        List<Object> diff = new ArrayList<>();
        for (Object elem : source) {
            Object eqKey = canonicalEqualityKey(elem);
            Integer remain = subtractCounts.get(eqKey);
            if (remain != null && remain > 0) {
                if (remain == 1) {
                    subtractCounts.remove(eqKey);
                } else {
                    subtractCounts.put(eqKey, remain - 1);
                }
            } else {
                diff.add(elem);
            }
        }
        return diff;
    }

    private void diffKeyedCollection(String fieldPath,
                                     String fieldLabel,
                                     List<Object> oldList,
                                     List<Object> newList,
                                     String elementKey,
                                     DiffClassMetadata.DiffFieldMeta fieldMeta,
                                     int order,
                                     int maxLength,
                                     int depth,
                                     TraversalSession session) {
        if (!hasText(elementKey)) {
            throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER, "elementKey 不能为空");
        }
        if (oldList.isEmpty() && newList.isEmpty()) {
            return;
        }
        String trimmedKey = elementKey.trim();

        Map<String, Object> oldByKey = indexElementsByKey(oldList, trimmedKey, session.zoneId);
        Map<String, Object> newByKey = indexElementsByKey(newList, trimmedKey, session.zoneId);

        for (Map.Entry<String, Object> entry : oldByKey.entrySet()) {
            String keyVal = entry.getKey();
            Object oldElem = entry.getValue();
            String elemPath = fieldPath + "[" + trimmedKey + "=" + keyVal + "]";
            String elemLabel = fieldLabel + "[" + keyVal + "]";

            if (!newByKey.containsKey(keyVal)) {
                AuditDiffItem removedItem = buildKeyedElementItem(fieldPath, elemPath, elemLabel,
                        DiffChangeType.REMOVED, oldElem, fieldMeta, order, depth, session);
                session.addEntry(removedItem, "", maxLength);
            } else {
                Object newElem = newByKey.get(keyVal);
                if (oldElem == newElem || depth >= session.maxDepth) {
                    continue;
                }
                if (oldElem instanceof Map<?, ?> oldMap && newElem instanceof Map<?, ?> newMap) {
                    diffMap(elemPath, elemLabel, oldMap, newMap, "", order, maxLength, depth + 1, session);
                } else {
                    if (!oldElem.getClass().equals(newElem.getClass())) {
                        throw new AuditDiffException(AuditDiffResultCode.UNSUPPORTED_TYPE,
                                "复合集合 [" + fieldPath + "] 元素类型不一致: old="
                                        + oldElem.getClass().getName() + ", new=" + newElem.getClass().getName());
                    }
                    DiffClassMetadata elemMeta = DiffClassMetadata.resolve(newElem.getClass());
                    if (!elemMeta.isClassIgnored()) {
                        DiffScanMode elemScanMode = resolveScanMode(session.options, elemMeta);
                        diffObjectFields(elemPath, elemLabel, oldElem, newElem, elemMeta,
                                elemScanMode, order, depth + 1, session);
                    }
                }
            }
        }

        for (Map.Entry<String, Object> entry : newByKey.entrySet()) {
            String keyVal = entry.getKey();
            if (oldByKey.containsKey(keyVal)) {
                continue;
            }
            Object newElem = entry.getValue();
            String elemPath = fieldPath + "[" + trimmedKey + "=" + keyVal + "]";
            String elemLabel = fieldLabel + "[" + keyVal + "]";
            AuditDiffItem addedItem = buildKeyedElementItem(fieldPath, elemPath, elemLabel,
                    DiffChangeType.ADDED, newElem, fieldMeta, order, depth, session);
            session.addEntry(addedItem, "", maxLength);
        }
    }

    private AuditDiffItem buildKeyedElementItem(String fieldPath,
                                                String elemPath,
                                                String elemLabel,
                                                DiffChangeType changeType,
                                                Object elem,
                                                DiffClassMetadata.DiffFieldMeta fieldMeta,
                                                int order,
                                                int depth,
                                                TraversalSession session) {
        boolean removed = changeType == DiffChangeType.REMOVED;
        String fieldName = extractShortName(fieldPath);
        DiffSecurityGuard.ProtectedSummary collectionGuard = securityGuard.protectCollectionElementSummary(
                elemPath, fieldName, fieldMeta, session.bizType, session.bizId, elem, removed);
        DiffSecurityGuard.ProtectedSummary summary = collectionGuard != null
                ? collectionGuard
                : formatElementSummary(elem, elemPath, session, removed, Math.max(1, session.maxDepth - depth));
        return AuditDiffItem.builder()
                .fieldPath(elemPath)
                .fieldName(fieldName)
                .fieldLabel(elemLabel)
                .changeType(changeType)
                .oldRawValue(removed ? summary.text() : null)
                .newRawValue(removed ? null : summary.text())
                .oldDisplayValue(removed ? summary.text() : null)
                .newDisplayValue(removed ? null : summary.text())
                .protectionMode(summary.protectionMode())
                .truncated(false)
                .order(order)
                .build();
    }

    private void diffMap(String basePath,
                         String baseLabel,
                         Map<?, ?> oldMap,
                         Map<?, ?> newMap,
                         String dictType,
                         int order,
                         int maxLength,
                         int depth,
                         TraversalSession session) {
        if (oldMap == newMap) {
            return;
        }
        if (oldMap.isEmpty() && newMap.isEmpty()) {
            return;
        }
        if (!enterTraversal(oldMap.isEmpty() ? null : oldMap, newMap.isEmpty() ? null : newMap, session)) {
            return;
        }
        try {
            List<Object> allKeys = collectOrderedMapKeys(oldMap, newMap);

            for (Object rawKey : allKeys) {
                String keyName = String.valueOf(rawKey);
                String entryPath = basePath.isEmpty() ? keyName : basePath + "." + keyName;
                String entryLabel = baseLabel.isEmpty() ? keyName : baseLabel + "." + keyName;

                Object oldVal = normalizeBlank(oldMap.get(rawKey), session.treatBlankAsNull);
                Object newVal = normalizeBlank(newMap.get(rawKey), session.treatBlankAsNull);

                if (oldVal instanceof Map<?, ?> || newVal instanceof Map<?, ?>) {
                    if (depth >= session.maxDepth) {
                        continue;
                    }
                    Map<?, ?> subOld = oldVal instanceof Map<?, ?> om ? om : Collections.emptyMap();
                    Map<?, ?> subNew = newVal instanceof Map<?, ?> nm ? nm : Collections.emptyMap();
                    diffMap(entryPath, entryLabel, subOld, subNew, dictType, order, maxLength, depth + 1, session);
                    continue;
                }

                if (areValuesEqual(oldVal, newVal)) {
                    continue;
                }
                DiffChangeType changeType = resolveChangeType(oldVal, newVal);
                FormattedPair oldPair = formatValuePair(oldVal, null, "", session.zoneId, session);
                FormattedPair newPair = formatValuePair(newVal, null, "", session.zoneId, session);
                AuditDiffItem rawItem = AuditDiffItem.builder()
                        .fieldPath(entryPath)
                        .fieldName(keyName)
                        .fieldLabel(entryLabel)
                        .changeType(changeType)
                        .oldRawValue(oldPair.rawValue())
                        .newRawValue(newPair.rawValue())
                        .oldDisplayValue(oldPair.displayValue())
                        .newDisplayValue(newPair.displayValue())
                        .protectionMode(DiffProtectionMode.NONE)
                        .truncated(false)
                        .order(order)
                        .build();
                AuditDiffItem guarded = securityGuard.protect(rawItem, null, dictType,
                        session.bizType, session.bizId, oldMap, newMap, oldVal, newVal);
                session.addEntry(guarded, dictType, maxLength);
            }
        } finally {
            leaveTraversal(oldMap.isEmpty() ? null : oldMap, newMap.isEmpty() ? null : newMap, session);
        }
    }

    private Map<String, Object> indexElementsByKey(List<Object> elements, String elementKey, ZoneId zoneId) {
        Map<String, Object> indexed = new LinkedHashMap<>();
        for (Object elem : elements) {
            if (elem == null) {
                continue;
            }
            Object rawKeyVal;
            if (elem instanceof Map<?, ?> mapElem) {
                if (!mapElem.containsKey(elementKey)) {
                    throw new AuditDiffException(AuditDiffResultCode.ELEMENT_KEY_NOT_FOUND,
                            "Map 元素缺少指定主键: " + elementKey);
                }
                rawKeyVal = mapElem.get(elementKey);
            } else {
                if (isSimpleValueType(elem.getClass())) {
                    throw new AuditDiffException(AuditDiffResultCode.ELEMENT_KEY_NOT_FOUND,
                            "简单标量元素 [" + elem.getClass().getSimpleName() + "] 不支持 elementKey=" + elementKey);
                }
                DiffClassMetadata elemMeta = DiffClassMetadata.resolve(elem.getClass());
                DiffClassMetadata.DiffFieldMeta keyField = elemMeta.findField(elementKey);
                if (keyField == null) {
                    throw new AuditDiffException(AuditDiffResultCode.ELEMENT_KEY_NOT_FOUND,
                            "元素类型 [" + elem.getClass().getSimpleName() + "] 不存在 elementKey 属性: " + elementKey);
                }
                rawKeyVal = keyField.readValue(elem);
            }
            if (rawKeyVal == null) {
                throw new AuditDiffException(AuditDiffResultCode.ELEMENT_KEY_NOT_FOUND,
                        "集合元素主键 [" + elementKey + "] 值不能为空");
            }
            String keyStr = formatScalarValue(rawKeyVal, "", zoneId, null);
            if (indexed.containsKey(keyStr)) {
                throw new AuditDiffException(AuditDiffResultCode.INVALID_PARAMETER,
                        "集合中存在重复的 elementKey 主键值 [" + elementKey + "=" + keyStr + "]");
            }
            indexed.put(keyStr, elem);
        }
        return indexed;
    }

    private Map<String, Map<String, String>> resolveDictTranslationsBatch(List<PendingDiffEntry> retained) {
        if (dictResolver == null || retained.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Set<String>> dictRawMap = new LinkedHashMap<>();
        for (PendingDiffEntry entry : retained) {
            AuditDiffItem item = entry.item();
            // 已命中安全防线保护的条目严禁送入外部字典服务或覆写保护占位符
            if (item.getProtectionMode() != null && item.getProtectionMode() != DiffProtectionMode.NONE) {
                continue;
            }
            String dictType = entry.dictType();
            if (!hasText(dictType)) {
                continue;
            }
            Set<String> values = dictRawMap.computeIfAbsent(dictType, ignored -> new LinkedHashSet<>());
            if (item.getOldRawValue() != null) {
                values.add(item.getOldRawValue());
            }
            if (item.getNewRawValue() != null) {
                values.add(item.getNewRawValue());
            }
        }
        if (dictRawMap.isEmpty()) {
            return Collections.emptyMap();
        }

        Map<String, Map<String, String>> resolvedAll = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> req : dictRawMap.entrySet()) {
            String dictType = req.getKey();
            Set<String> rawValues = req.getValue();
            if (rawValues.isEmpty()) {
                continue;
            }
            try {
                Map<String, String> batchResult = dictResolver.resolveBatch(dictType, rawValues);
                if (batchResult != null && !batchResult.isEmpty()) {
                    resolvedAll.put(dictType, batchResult);
                }
            } catch (Throwable ex) {
                log.warn("批量解析字典 [{}] 译文失败，已降级回退原始编码值: {}", dictType, ex.getMessage(), ex);
            }
        }
        return resolvedAll;
    }

    private AuditDiffItem applyDictAndValueLengthLimit(PendingDiffEntry entry,
                                                       Map<String, Map<String, String>> dictTranslations,
                                                       int defaultMaxValueLength) {
        AuditDiffItem item = entry.item();
        String oldRaw = item.getOldRawValue();
        String newRaw = item.getNewRawValue();
        String oldDisplay = item.getOldDisplayValue();
        String newDisplay = item.getNewDisplayValue();

        boolean unprotected = item.getProtectionMode() == null || item.getProtectionMode() == DiffProtectionMode.NONE;
        if (unprotected && hasText(entry.dictType())) {
            Map<String, String> dictMap = dictTranslations.get(entry.dictType());
            if (dictMap != null) {
                if (oldRaw != null && hasText(dictMap.get(oldRaw))) {
                    oldDisplay = dictMap.get(oldRaw);
                }
                if (newRaw != null && hasText(dictMap.get(newRaw))) {
                    newDisplay = dictMap.get(newRaw);
                }
            }
        }

        int limit = entry.maxLength() > 0 ? entry.maxLength() : defaultMaxValueLength;
        TruncatedText tOldRaw = truncateValue(oldRaw, limit);
        TruncatedText tNewRaw = truncateValue(newRaw, limit);
        TruncatedText tOldDisplay = truncateValue(oldDisplay, limit);
        TruncatedText tNewDisplay = truncateValue(newDisplay, limit);

        boolean valueTruncated = item.isTruncated()
                || tOldRaw.truncated()
                || tNewRaw.truncated()
                || tOldDisplay.truncated()
                || tNewDisplay.truncated();

        return item.toBuilder()
                .oldRawValue(tOldRaw.text())
                .newRawValue(tNewRaw.text())
                .oldDisplayValue(tOldDisplay.text())
                .newDisplayValue(tNewDisplay.text())
                .truncated(valueTruncated)
                .build();
    }

    private static TruncatedText truncateValue(String value, int maxLength) {
        if (value == null || maxLength <= 0 || value.length() <= maxLength) {
            return new TruncatedText(value, false);
        }
        String truncated = value.substring(0, maxLength) + "...(truncated, total=" + value.length() + ")";
        return new TruncatedText(truncated, true);
    }

    private static List<DiffFieldRedactor> sortRedactors(List<DiffFieldRedactor> redactors) {
        if (redactors == null || redactors.isEmpty()) {
            return Collections.emptyList();
        }
        List<DiffFieldRedactor> list = new ArrayList<>();
        for (DiffFieldRedactor redactor : redactors) {
            if (redactor != null) {
                list.add(redactor);
            }
        }
        AnnotationAwareOrderComparator.sort(list);
        return Collections.unmodifiableList(list);
    }

    private static boolean enterTraversal(Object oldObj, Object newObj, TraversalSession session) {
        if (oldObj != null && session.activeOldRefs.containsKey(oldObj)) {
            return false;
        }
        if (newObj != null && session.activeNewRefs.containsKey(newObj)) {
            return false;
        }
        if (oldObj != null) {
            session.activeOldRefs.put(oldObj, Boolean.TRUE);
        }
        if (newObj != null) {
            session.activeNewRefs.put(newObj, Boolean.TRUE);
        }
        return true;
    }

    private static void leaveTraversal(Object oldObj, Object newObj, TraversalSession session) {
        if (oldObj != null) {
            session.activeOldRefs.remove(oldObj);
        }
        if (newObj != null) {
            session.activeNewRefs.remove(newObj);
        }
    }

    private void validateOptions(AuditDiffOptions options) {
        if (options.getMaxDepth() != null && (options.getMaxDepth() < 1 || options.getMaxDepth() > AuditDiffProperties.MAX_ALLOWED_DEPTH)) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "options.maxDepth 必须在 [1, " + AuditDiffProperties.MAX_ALLOWED_DEPTH + "] 范围内，实际值: " + options.getMaxDepth());
        }
        if (options.getMaxValueLength() != null && options.getMaxValueLength() < 1) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "options.maxValueLength 必须大于等于 1，实际值: " + options.getMaxValueLength());
        }
        if (options.getMaxDiffItems() != null && options.getMaxDiffItems() < 1) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "options.maxDiffItems 必须大于等于 1，实际值: " + options.getMaxDiffItems());
        }
        if (options.getMaxSummaryLength() != null && options.getMaxSummaryLength() < 1) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "options.maxSummaryLength 必须大于等于 1，实际值: " + options.getMaxSummaryLength());
        }
    }

    private static void validateComparableObjects(Object oldObj, Object newObj) {
        if (oldObj != null && isUnsupportedTopLevelType(oldObj.getClass())) {
            throw new AuditDiffException(AuditDiffResultCode.UNSUPPORTED_TYPE,
                    "不支持对标量或集合数组类型直接执行顶层对象 Diff: " + oldObj.getClass().getName());
        }
        if (newObj != null && isUnsupportedTopLevelType(newObj.getClass())) {
            throw new AuditDiffException(AuditDiffResultCode.UNSUPPORTED_TYPE,
                    "不支持对标量或集合数组类型直接执行顶层对象 Diff: " + newObj.getClass().getName());
        }
        if (oldObj != null && newObj != null) {
            boolean bothMaps = oldObj instanceof Map<?, ?> && newObj instanceof Map<?, ?>;
            if (!bothMaps && !oldObj.getClass().equals(newObj.getClass())) {
                throw new AuditDiffException(AuditDiffResultCode.UNSUPPORTED_TYPE,
                        "新旧比对对象类型不一致: old=" + oldObj.getClass().getName() + ", new=" + newObj.getClass().getName());
            }
        }
    }

    private static boolean isUnsupportedTopLevelType(Class<?> clazz) {
        return isSimpleValueType(clazz) || Collection.class.isAssignableFrom(clazz) || clazz.isArray();
    }

    static boolean isSimpleValueType(Class<?> clazz) {
        return clazz.isPrimitive()
                || clazz.isEnum()
                || byte[].class.equals(clazz)
                || CharSequence.class.isAssignableFrom(clazz)
                || Number.class.isAssignableFrom(clazz)
                || Boolean.class.isAssignableFrom(clazz)
                || Character.class.isAssignableFrom(clazz)
                || Temporal.class.isAssignableFrom(clazz)
                || Date.class.isAssignableFrom(clazz)
                || UUID.class.isAssignableFrom(clazz)
                || URI.class.isAssignableFrom(clazz)
                || URL.class.isAssignableFrom(clazz)
                || Class.class.isAssignableFrom(clazz)
                || Locale.class.isAssignableFrom(clazz)
                || Currency.class.isAssignableFrom(clazz);
    }

    private static boolean isCollectionOrNonBinaryArray(Object val) {
        if (val == null) {
            return false;
        }
        return val instanceof Collection<?> || (val.getClass().isArray() && !(val instanceof byte[]));
    }

    private static List<Object> toElementList(Object val, boolean treatBlankAsNull) {
        List<Object> raw = toRawElementList(val);
        if (!treatBlankAsNull || raw.isEmpty()) {
            return raw;
        }
        List<Object> normalized = new ArrayList<>(raw.size());
        for (Object elem : raw) {
            normalized.add(normalizeBlank(elem, true));
        }
        return normalized;
    }

    private static List<Object> toRawElementList(Object val) {
        if (val == null) {
            return Collections.emptyList();
        }
        if (val instanceof Collection<?> col) {
            return new ArrayList<>(col);
        }
        if (val.getClass().isArray()) {
            int len = Array.getLength(val);
            List<Object> list = new ArrayList<>(len);
            for (int i = 0; i < len; i++) {
                list.add(Array.get(val, i));
            }
            return list;
        }
        return Collections.emptyList();
    }

    private static OperateTypeEnum resolveOperateType(Object oldObj, Object newObj, AuditDiffOptions options) {
        if (options.getOperateType() != null) {
            return options.getOperateType();
        }
        if (oldObj == null && newObj != null) {
            return OperateTypeEnum.INSERT;
        }
        if (oldObj != null && newObj == null) {
            return OperateTypeEnum.DELETE;
        }
        return OperateTypeEnum.UPDATE;
    }

    private static String resolveBizId(AuditDiffOptions options,
                                       DiffClassMetadata classMeta,
                                       Object oldObj,
                                       Object newObj) {
        if (hasText(options.getBizId())) {
            return options.getBizId().trim();
        }
        DiffClassMetadata.DiffFieldMeta idField = classMeta.getIdField();
        if (idField == null) {
            return null;
        }
        Object idVal = newObj != null ? idField.readValue(newObj) : null;
        if (idVal == null && oldObj != null) {
            idVal = idField.readValue(oldObj);
        }
        return idVal != null ? String.valueOf(idVal) : null;
    }

    private DiffScanMode resolveScanMode(AuditDiffOptions options, DiffClassMetadata classMeta) {
        if (options.getScanMode() != null && options.getScanMode() != DiffScanMode.DEFAULT) {
            return options.getScanMode();
        }
        if (classMeta.getScanMode() != null && classMeta.getScanMode() != DiffScanMode.DEFAULT) {
            return classMeta.getScanMode();
        }
        return properties.getDefaultScanMode();
    }

    private static boolean shouldInspectField(DiffClassMetadata.DiffFieldMeta fieldMeta,
                                              DiffScanMode scanMode,
                                              Set<String> ignoredFields) {
        if (fieldMeta.isIgnored()) {
            return false;
        }
        if (scanMode == DiffScanMode.ANNOTATED_ONLY) {
            return fieldMeta.isAnnotated();
        }
        if (!fieldMeta.isAnnotated() && ignoredFields.contains(fieldMeta.getFieldName())) {
            return false;
        }
        return true;
    }

    private static Object normalizeBlank(Object value, boolean treatBlankAsNull) {
        if (treatBlankAsNull && value instanceof String str && str.isBlank()) {
            return null;
        }
        return value;
    }

    private static DiffChangeType resolveChangeType(Object oldVal, Object newVal) {
        if (oldVal == null) {
            return DiffChangeType.ADDED;
        }
        if (newVal == null) {
            return DiffChangeType.REMOVED;
        }
        return DiffChangeType.MODIFIED;
    }

    private static Object canonicalEqualityKey(Object val) {
        if (val == null) {
            return NULL_KEY_SENTINEL;
        }
        if (val instanceof BigDecimal bd) {
            return new BigDecimalKey(bd);
        }
        if (val instanceof java.sql.Date sqlDate) {
            return new SqlDateKey(sqlDate.toLocalDate());
        }
        if (val instanceof java.sql.Time sqlTime) {
            return new SqlTimeKey(sqlTime.toLocalTime());
        }
        if (isInstantTemporal(val)) {
            return new InstantKey(toInstant(val));
        }
        if (val instanceof byte[] bytes) {
            return new ByteArrayKey(bytes);
        }
        return val;
    }

    private static boolean areValuesEqual(Object oldVal, Object newVal) {
        if (oldVal == newVal) {
            return true;
        }
        if (oldVal == null || newVal == null) {
            return false;
        }
        if (oldVal instanceof BigDecimal oldBd && newVal instanceof BigDecimal newBd) {
            return oldBd.compareTo(newBd) == 0;
        }
        if (oldVal instanceof byte[] oldBytes && newVal instanceof byte[] newBytes) {
            return Arrays.equals(oldBytes, newBytes);
        }
        if (oldVal instanceof java.sql.Date oldSqlDate && newVal instanceof java.sql.Date newSqlDate) {
            return oldSqlDate.toLocalDate().equals(newSqlDate.toLocalDate());
        }
        if (oldVal instanceof java.sql.Time oldSqlTime && newVal instanceof java.sql.Time newSqlTime) {
            return oldSqlTime.toLocalTime().equals(newSqlTime.toLocalTime());
        }
        if (isInstantTemporal(oldVal) && isInstantTemporal(newVal)) {
            return toInstant(oldVal).equals(toInstant(newVal));
        }
        return Objects.equals(oldVal, newVal);
    }

    private FormattedPair formatValuePair(Object val,
                                          Class<?> enumClass,
                                          String datePattern,
                                          ZoneId zoneId,
                                          TraversalSession session) {
        if (val == null) {
            return new FormattedPair(null, null);
        }
        if (val instanceof IBaseEnum<?> baseEnum) {
            String code = baseEnum.getCode() != null
                    ? String.valueOf(baseEnum.getCode())
                    : ((Enum<?>) val).name();
            String label = hasText(baseEnum.getLabel()) ? baseEnum.getLabel() : code;
            return new FormattedPair(code, label);
        }
        if (val instanceof Enum<?> enumVal) {
            return new FormattedPair(enumVal.name(), enumVal.name());
        }

        String rawText = formatScalarValue(val, datePattern, zoneId, session);
        if (enumClass != null && val instanceof Serializable serializableCode) {
            String label = resolveEnumLabel(enumClass, serializableCode);
            return new FormattedPair(rawText, hasText(label) ? label : rawText);
        }
        return new FormattedPair(rawText, rawText);
    }

    private String formatScalarValue(Object val, String datePattern, ZoneId zoneId, TraversalSession session) {
        if (val instanceof BigDecimal bd) {
            return bd.compareTo(BigDecimal.ZERO) == 0 ? "0" : bd.stripTrailingZeros().toPlainString();
        }
        if (val instanceof byte[] bytes) {
            return "[binary:" + bytes.length + "B]";
        }
        if (val instanceof LocalDateTime ldt) {
            String pattern = hasText(datePattern) ? datePattern : properties.getDateTimePattern();
            return ldt.format(resolveFormatter(pattern));
        }
        if (val instanceof LocalDate ld) {
            String pattern = hasText(datePattern) ? datePattern : properties.getDatePattern();
            return ld.format(resolveFormatter(pattern));
        }
        if (val instanceof LocalTime lt) {
            String pattern = hasText(datePattern) ? datePattern : properties.getTimePattern();
            return lt.format(resolveFormatter(pattern));
        }
        if (val instanceof java.sql.Date sqlDate) {
            String pattern = hasText(datePattern) ? datePattern : properties.getDatePattern();
            return sqlDate.toLocalDate().format(resolveFormatter(pattern));
        }
        if (val instanceof java.sql.Time sqlTime) {
            String pattern = hasText(datePattern) ? datePattern : properties.getTimePattern();
            return sqlTime.toLocalTime().format(resolveFormatter(pattern));
        }
        if (isInstantTemporal(val)) {
            String pattern = hasText(datePattern) ? datePattern : properties.getDateTimePattern();
            ZonedDateTime zdt = ZonedDateTime.ofInstant(toInstant(val), zoneId);
            return zdt.format(resolveFormatter(pattern));
        }
        if (!isSimpleValueType(val.getClass()) && !(val instanceof Collection<?>) && !(val instanceof Map<?, ?>) && !val.getClass().isArray()) {
            TraversalSession effectiveSession = session != null ? session : createSession(AuditDiffOptions.defaults());
            return formatElementSummary(val, "", effectiveSession, false, effectiveSession.maxDepth).text();
        }
        return String.valueOf(val);
    }

    private DiffSecurityGuard.ProtectedSummary formatElementSummary(Object elem,
                                                                     String elemPathPrefix,
                                                                     TraversalSession session,
                                                                     boolean removed,
                                                                     int remainingDepth) {
        if (elem == null) {
            return new DiffSecurityGuard.ProtectedSummary(null, DiffProtectionMode.NONE);
        }
        if (isSimpleValueType(elem.getClass())) {
            return new DiffSecurityGuard.ProtectedSummary(
                    formatScalarValue(elem, "", session.zoneId, session), DiffProtectionMode.NONE);
        }
        if (remainingDepth <= 0 || session.activeSummaryRefs.containsKey(elem)) {
            return new DiffSecurityGuard.ProtectedSummary("[nested]", DiffProtectionMode.NONE);
        }
        session.activeSummaryRefs.put(elem, Boolean.TRUE);
        try {
            if (elem instanceof Map<?, ?> map) {
                return formatMapSummary(map, elemPathPrefix, session, removed, remainingDepth);
            }
            if (isCollectionOrNonBinaryArray(elem)) {
                return formatCollectionSummary(elem, elemPathPrefix, session, removed, remainingDepth);
            }
            DiffClassMetadata meta = DiffClassMetadata.resolve(elem.getClass());
            if (meta.isClassIgnored()) {
                return new DiffSecurityGuard.ProtectedSummary("[ignored]", DiffProtectionMode.NONE);
            }
            DiffScanMode scanMode = resolveScanMode(session.options, meta);
            DiffProtectionMode maxMode = DiffProtectionMode.NONE;
            StringBuilder sb = new StringBuilder("{");
            int count = 0;
            for (DiffClassMetadata.DiffFieldMeta fieldMeta : meta.getFields()) {
                if (!shouldInspectField(fieldMeta, scanMode, session.ignoredFields)) {
                    continue;
                }
                Object val = fieldMeta.readValue(elem);
                if (val == null) {
                    continue;
                }
                if (count > 0) {
                    sb.append(", ");
                }
                String path = hasText(elemPathPrefix)
                        ? elemPathPrefix + "." + fieldMeta.getFieldName()
                        : fieldMeta.getFieldName();
                DiffSecurityGuard.ProtectedSummary safeField = formatSummaryChildValue(
                        path, fieldMeta.getFieldName(), val, fieldMeta, fieldMeta.getDatePattern(),
                        elem, session, removed, remainingDepth - 1);
                maxMode = DiffSecurityGuard.higherProtection(maxMode, safeField.protectionMode());
                sb.append(fieldMeta.getFieldName()).append('=').append(safeField.text());
                count++;
                if (count >= ELEMENT_SUMMARY_MAX_FIELDS) {
                    break;
                }
            }
            sb.append('}');
            return new DiffSecurityGuard.ProtectedSummary(sb.toString(), maxMode);
        } finally {
            session.activeSummaryRefs.remove(elem);
        }
    }

    private DiffSecurityGuard.ProtectedSummary formatMapSummary(Map<?, ?> map,
                                                                 String elemPathPrefix,
                                                                 TraversalSession session,
                                                                 boolean removed,
                                                                 int remainingDepth) {
        List<Object> orderedKeys = collectOrderedMapKeys(map, Collections.emptyMap());
        DiffProtectionMode maxMode = DiffProtectionMode.NONE;
        StringBuilder sb = new StringBuilder("{");
        int count = 0;
        for (Object rawKey : orderedKeys) {
            if (count > 0) {
                sb.append(", ");
            }
            String key = String.valueOf(rawKey);
            String path = hasText(elemPathPrefix) ? elemPathPrefix + "." + key : key;
            Object val = map.get(rawKey);
            DiffSecurityGuard.ProtectedSummary safeField = formatSummaryChildValue(
                    path, key, val, null, "", map, session, removed, remainingDepth - 1);
            maxMode = DiffSecurityGuard.higherProtection(maxMode, safeField.protectionMode());
            sb.append(key).append('=').append(safeField.text());
            count++;
            if (count >= ELEMENT_SUMMARY_MAX_FIELDS) {
                if (orderedKeys.size() > count) {
                    sb.append(", ...");
                }
                break;
            }
        }
        sb.append('}');
        return new DiffSecurityGuard.ProtectedSummary(sb.toString(), maxMode);
    }

    private DiffSecurityGuard.ProtectedSummary formatCollectionSummary(Object colOrArray,
                                                                        String elemPathPrefix,
                                                                        TraversalSession session,
                                                                        boolean removed,
                                                                        int remainingDepth) {
        List<Object> list = toRawElementList(colOrArray);
        DiffProtectionMode maxMode = DiffProtectionMode.NONE;
        StringBuilder sb = new StringBuilder("[");
        int count = 0;
        String shortName = extractShortName(elemPathPrefix);
        for (Object item : list) {
            if (count > 0) {
                sb.append(", ");
            }
            String itemPath = elemPathPrefix + "[" + count + "]";
            DiffSecurityGuard.ProtectedSummary safeItem = formatSummaryChildValue(
                    itemPath, shortName, item, null, "", colOrArray, session, removed, remainingDepth - 1);
            maxMode = DiffSecurityGuard.higherProtection(maxMode, safeItem.protectionMode());
            sb.append(safeItem.text());
            count++;
            if (count >= ELEMENT_SUMMARY_MAX_FIELDS) {
                if (list.size() > count) {
                    sb.append(", ...");
                }
                break;
            }
        }
        sb.append(']');
        return new DiffSecurityGuard.ProtectedSummary(sb.toString(), maxMode);
    }

    private DiffSecurityGuard.ProtectedSummary formatSummaryChildValue(String path,
                                                                        String fieldName,
                                                                        Object val,
                                                                        DiffClassMetadata.DiffFieldMeta fieldMeta,
                                                                        String datePattern,
                                                                        Object ownerObj,
                                                                        TraversalSession session,
                                                                        boolean removed,
                                                                        int remainingDepth) {
        if (val == null) {
            return new DiffSecurityGuard.ProtectedSummary("null", DiffProtectionMode.NONE);
        }
        if (isSimpleValueType(val.getClass())) {
            Class<?> enumClass = fieldMeta != null ? fieldMeta.getEnumClass() : null;
            String rawText = formatValuePair(val, enumClass, datePattern, session.zoneId, session).displayValue();
            return securityGuard.protectSummaryValue(
                    path, fieldName, rawText, fieldMeta, session.bizType, session.bizId, ownerObj, val, removed);
        }
        DiffSecurityGuard.ProtectedSummary containerGuard = securityGuard.protectSummaryValue(
                path, fieldName, "[nested]", fieldMeta, session.bizType, session.bizId, ownerObj, val, removed);
        if (containerGuard.protectionMode() != DiffProtectionMode.NONE) {
            return containerGuard;
        }
        return formatElementSummary(val, path, session, removed, remainingDepth);
    }

    private static List<Object> collectOrderedMapKeys(Map<?, ?> primary, Map<?, ?> secondary) {
        Set<Object> combined = new LinkedHashSet<>();
        if (primary != null) {
            combined.addAll(primary.keySet());
        }
        if (secondary != null) {
            combined.addAll(secondary.keySet());
        }
        List<Object> keys = new ArrayList<>(combined);
        if (!(isOrderedMap(primary) && isOrderedMap(secondary))) {
            keys.sort(Comparator.comparing(k -> k == null ? "" : String.valueOf(k)));
        }
        return keys;
    }

    private static boolean isOrderedMap(Map<?, ?> map) {
        return map == null || map.size() <= 1 || map instanceof LinkedHashMap<?, ?> || map instanceof SortedMap<?, ?>;
    }

    private static DateTimeFormatter resolveFormatter(String pattern) {
        try {
            return DateTimeFormatter.ofPattern(pattern);
        } catch (IllegalArgumentException ex) {
            throw new AuditDiffException(AuditDiffResultCode.CONFIG_INVALID,
                    "日期时间格式模板非法: " + pattern, ex);
        }
    }

    private static boolean isInstantTemporal(Object val) {
        return val instanceof Instant
                || val instanceof OffsetDateTime
                || val instanceof ZonedDateTime
                || (val instanceof Date && !(val instanceof java.sql.Date) && !(val instanceof java.sql.Time));
    }

    private static Instant toInstant(Object val) {
        if (val instanceof Instant instant) {
            return instant;
        }
        if (val instanceof OffsetDateTime odt) {
            return odt.toInstant();
        }
        if (val instanceof ZonedDateTime zdt) {
            return zdt.toInstant();
        }
        if (val instanceof java.sql.Timestamp ts) {
            return ts.toInstant();
        }
        if (val instanceof Date date) {
            return Instant.ofEpochMilli(date.getTime());
        }
        throw new AuditDiffException(AuditDiffResultCode.UNSUPPORTED_TYPE, "不支持的时间类型: " + val.getClass().getName());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static String resolveEnumLabel(Class<?> enumClass, Serializable code) {
        if (enumClass == null || !enumClass.isEnum() || !IBaseEnum.class.isAssignableFrom(enumClass)) {
            return null;
        }
        Optional<?> matched = EnumUtil.fromCode((Class) enumClass, code);
        return matched
                .map(item -> ((IBaseEnum<?>) item).getLabel())
                .orElse(null);
    }

    private static String extractShortName(String fieldPath) {
        if (!hasText(fieldPath)) {
            return "";
        }
        int dotIdx = fieldPath.lastIndexOf('.');
        String leaf = dotIdx >= 0 ? fieldPath.substring(dotIdx + 1) : fieldPath;
        int bracketIdx = leaf.indexOf('[');
        return bracketIdx > 0 ? leaf.substring(0, bracketIdx) : leaf;
    }

    private static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }

    private static String trimOrNull(String text) {
        return hasText(text) ? text.trim() : null;
    }

    private static final Object NULL_KEY_SENTINEL = new Object();

    private record FormattedPair(String rawValue, String displayValue) {
    }

    private record TruncatedText(String text, boolean truncated) {
    }

    record PendingDiffEntry(AuditDiffItem item, String dictType, int maxLength, int encounterIndex) {
    }

    record ParsedTargetMeta(String bizType, String bizName, String bizId, OperateTypeEnum operateType) {
    }

    private record BigDecimalKey(BigDecimal normalized) {
        private BigDecimalKey {
            normalized = normalized.compareTo(BigDecimal.ZERO) == 0
                    ? BigDecimal.ZERO
                    : normalized.stripTrailingZeros();
        }
    }

    private record InstantKey(Instant instant) {
    }

    private record SqlDateKey(LocalDate date) {
    }

    private record SqlTimeKey(LocalTime time) {
    }

    private static final class ByteArrayKey {
        private final byte[] bytes;
        private final int hash;

        private ByteArrayKey(byte[] bytes) {
            this.bytes = bytes;
            this.hash = Arrays.hashCode(bytes);
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof ByteArrayKey other && Arrays.equals(this.bytes, other.bytes);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private static final class SequenceCounter {
        private int value = 0;

        private int next() {
            return value++;
        }
    }

    static final class TraversalSession {
        final AuditDiffOptions options;
        final boolean treatBlankAsNull;
        final boolean autoNested;
        final int maxDepth;
        final ZoneId zoneId;
        final Set<String> ignoredFields;
        final IdentityHashMap<Object, Boolean> activeOldRefs = new IdentityHashMap<>();
        final IdentityHashMap<Object, Boolean> activeNewRefs = new IdentityHashMap<>();
        final IdentityHashMap<Object, Boolean> activeSummaryRefs;
        final List<PendingDiffEntry> entries;
        final SequenceCounter sequenceCounter;
        String bizType;
        String bizId;

        TraversalSession(AuditDiffOptions options,
                         boolean treatBlankAsNull,
                         boolean autoNested,
                         int maxDepth,
                         ZoneId zoneId,
                         Set<String> ignoredFields,
                         List<PendingDiffEntry> entries,
                         SequenceCounter sequenceCounter,
                         IdentityHashMap<Object, Boolean> activeSummaryRefs,
                         String bizType,
                         String bizId) {
            this.options = options;
            this.treatBlankAsNull = treatBlankAsNull;
            this.autoNested = autoNested;
            this.maxDepth = maxDepth;
            this.zoneId = zoneId;
            this.ignoredFields = ignoredFields;
            this.entries = entries;
            this.sequenceCounter = sequenceCounter;
            this.activeSummaryRefs = activeSummaryRefs;
            this.bizType = bizType;
            this.bizId = bizId;
        }

        void bindContext(String bizType, String bizId) {
            if (!hasText(this.bizType) && hasText(bizType)) {
                this.bizType = bizType.trim();
            }
            if (!hasText(this.bizId) && hasText(bizId)) {
                this.bizId = bizId.trim();
            }
        }

        void addEntry(AuditDiffItem item, String dictType, int maxLength) {
            entries.add(new PendingDiffEntry(item, dictType, maxLength, sequenceCounter.next()));
        }
    }
}
