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
                trimOrNull(effectiveOptions.getBizType()),
                trimOrNull(effectiveOptions.getBizId())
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
            diffMap("", "", oldMap, newMap, "", 0, -1, 0, session);
            return new ParsedTargetMeta(bizType, bizName, bizId, operateType);
        }

        Object anchorObj = newObj != null ? newObj : oldObj;
        DiffClassMetadata classMeta = DiffClassMetadata.resolve(anchorObj.getClass());
        String bizType = hasText(options.getBizType()) ? options.getBizType().trim() : classMeta.getBizType();
        String bizName = hasText(options.getBizName()) ? options.getBizName().trim()
                : (hasText(options.getBizType()) ? bizType : classMeta.getBizName());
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
        FormattedPair oldPair = formatValuePair(oldNorm, null, "", session.zoneId);
        FormattedPair newPair = formatValuePair(newNorm, null, "", session.zoneId);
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
                elementKey, order, 0, session);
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
        session.addEntry(target, "", -1);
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
                int effectiveOrder = baseOrder != 0 ? baseOrder : fieldMeta.getOrder();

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
                        fieldMeta.getElementKey(), effectiveOrder, depth, session);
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
        FormattedPair oldPair = formatValuePair(oldRaw, fieldMeta.getEnumClass(), fieldMeta.getDatePattern(), session.zoneId);
        FormattedPair newPair = formatValuePair(newRaw, fieldMeta.getEnumClass(), fieldMeta.getDatePattern(), session.zoneId);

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
                FormattedPair oldPair = formatValuePair(oldElem, enumClass, datePattern, session.zoneId);
                FormattedPair newPair = formatValuePair(newElem, enumClass, datePattern, session.zoneId);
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
        Map<Object, Integer> newCounts = new LinkedHashMap<>();
        for (Object elem : newList) {
            newCounts.merge(canonicalEqualityKey(elem), 1, Integer::sum);
        }

        List<Object> removedElements = new ArrayList<>();
        for (Object elem : oldList) {
            Object eqKey = canonicalEqualityKey(elem);
            Integer remain = newCounts.get(eqKey);
            if (remain != null && remain > 0) {
                if (remain == 1) {
                    newCounts.remove(eqKey);
                } else {
                    newCounts.put(eqKey, remain - 1);
                }
            } else {
                removedElements.add(elem);
            }
        }

        Map<Object, Integer> oldCounts = new LinkedHashMap<>();
        for (Object elem : oldList) {
            oldCounts.merge(canonicalEqualityKey(elem), 1, Integer::sum);
        }
        List<Object> addedElements = new ArrayList<>();
        for (Object elem : newList) {
            Object eqKey = canonicalEqualityKey(elem);
            Integer remain = oldCounts.get(eqKey);
            if (remain != null && remain > 0) {
                if (remain == 1) {
                    oldCounts.remove(eqKey);
                } else {
                    oldCounts.put(eqKey, remain - 1);
                }
            } else {
                addedElements.add(elem);
            }
        }

        for (Object removed : removedElements) {
            FormattedPair oldPair = formatValuePair(removed, enumClass, datePattern, session.zoneId);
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
            FormattedPair newPair = formatValuePair(added, enumClass, datePattern, session.zoneId);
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

    private void diffKeyedCollection(String fieldPath,
                                     String fieldLabel,
                                     List<Object> oldList,
                                     List<Object> newList,
                                     String elementKey,
                                     int order,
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
                String summaryText = formatElementSummary(oldElem, elemPath, session.zoneId);
                session.addEntry(AuditDiffItem.builder()
                        .fieldPath(elemPath)
                        .fieldName(extractShortName(fieldPath))
                        .fieldLabel(elemLabel)
                        .changeType(DiffChangeType.REMOVED)
                        .oldRawValue(summaryText)
                        .newRawValue(null)
                        .oldDisplayValue(summaryText)
                        .newDisplayValue(null)
                        .protectionMode(DiffProtectionMode.NONE)
                        .truncated(false)
                        .order(order)
                        .build(), "", -1);
            } else {
                Object newElem = newByKey.get(keyVal);
                if (oldElem == newElem || depth >= session.maxDepth) {
                    continue;
                }
                if (oldElem instanceof Map<?, ?> oldMap && newElem instanceof Map<?, ?> newMap) {
                    diffMap(elemPath, elemLabel, oldMap, newMap, "", order, -1, depth + 1, session);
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
            String summaryText = formatElementSummary(newElem, elemPath, session.zoneId);
            session.addEntry(AuditDiffItem.builder()
                    .fieldPath(elemPath)
                    .fieldName(extractShortName(fieldPath))
                    .fieldLabel(elemLabel)
                    .changeType(DiffChangeType.ADDED)
                    .oldRawValue(null)
                    .newRawValue(summaryText)
                    .oldDisplayValue(null)
                    .newDisplayValue(summaryText)
                    .protectionMode(DiffProtectionMode.NONE)
                    .truncated(false)
                    .order(order)
                    .build(), "", -1);
        }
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
            Set<Object> allKeys = new LinkedHashSet<>(oldMap.keySet());
            allKeys.addAll(newMap.keySet());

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
                FormattedPair oldPair = formatValuePair(oldVal, null, "", session.zoneId);
                FormattedPair newPair = formatValuePair(newVal, null, "", session.zoneId);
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
            String keyStr = formatScalarValue(rawKeyVal, "", zoneId);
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
            return "BD:" + (bd.compareTo(BigDecimal.ZERO) == 0 ? "0" : bd.stripTrailingZeros().toPlainString());
        }
        if (isInstantTemporal(val)) {
            Instant ins = toInstant(val);
            return "INS:" + ins.getEpochSecond() + ":" + ins.getNano();
        }
        if (val instanceof byte[] bytes) {
            return "BIN:" + Arrays.hashCode(bytes) + ":" + bytes.length;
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
        if (isInstantTemporal(oldVal) && isInstantTemporal(newVal)) {
            return toInstant(oldVal).equals(toInstant(newVal));
        }
        return Objects.equals(oldVal, newVal);
    }

    private FormattedPair formatValuePair(Object val, Class<?> enumClass, String datePattern, ZoneId zoneId) {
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

        String rawText = formatScalarValue(val, datePattern, zoneId);
        if (enumClass != null && val instanceof Serializable serializableCode) {
            String label = resolveEnumLabel(enumClass, serializableCode);
            return new FormattedPair(rawText, hasText(label) ? label : rawText);
        }
        return new FormattedPair(rawText, rawText);
    }

    private String formatScalarValue(Object val, String datePattern, ZoneId zoneId) {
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
        if (isInstantTemporal(val)) {
            String pattern = hasText(datePattern) ? datePattern : properties.getDateTimePattern();
            ZonedDateTime zdt = ZonedDateTime.ofInstant(toInstant(val), zoneId);
            return zdt.format(resolveFormatter(pattern));
        }
        if (!isSimpleValueType(val.getClass()) && !(val instanceof Collection<?>) && !(val instanceof Map<?, ?>) && !val.getClass().isArray()) {
            return formatElementSummary(val, "", zoneId);
        }
        return String.valueOf(val);
    }

    private String formatElementSummary(Object elem, String elemPathPrefix, ZoneId zoneId) {
        if (elem == null) {
            return null;
        }
        if (elem instanceof Map<?, ?> map) {
            StringBuilder sb = new StringBuilder("{");
            int count = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (count > 0) {
                    sb.append(", ");
                }
                String key = String.valueOf(entry.getKey());
                String path = hasText(elemPathPrefix) ? elemPathPrefix + "." + key : key;
                String rawText = formatNestedDisplayValue(entry.getValue(), zoneId);
                String safeText = securityGuard.protectSummaryValue(path, key, rawText, null, elem);
                sb.append(key).append('=').append(safeText);
                count++;
                if (count >= 8) {
                    if (map.size() > count) {
                        sb.append(", ...");
                    }
                    break;
                }
            }
            sb.append('}');
            return sb.toString();
        }
        if (isSimpleValueType(elem.getClass())) {
            return formatScalarValue(elem, "", zoneId);
        }
        DiffClassMetadata meta = DiffClassMetadata.resolve(elem.getClass());
        Set<String> ignored = properties.effectiveIgnoredFields();
        StringBuilder sb = new StringBuilder("{");
        int count = 0;
        for (DiffClassMetadata.DiffFieldMeta fieldMeta : meta.getFields()) {
            if (fieldMeta.isIgnored() || (!fieldMeta.isAnnotated() && ignored.contains(fieldMeta.getFieldName()))) {
                continue;
            }
            Object val = fieldMeta.readValue(elem);
            if (val == null) {
                continue;
            }
            if (count > 0) {
                sb.append(", ");
            }
            String path = hasText(elemPathPrefix) ? elemPathPrefix + "." + fieldMeta.getFieldName() : fieldMeta.getFieldName();
            String rawText = formatValuePair(val, fieldMeta.getEnumClass(), fieldMeta.getDatePattern(), zoneId).displayValue();
            String safeText = securityGuard.protectSummaryValue(path, fieldMeta.getFieldName(), rawText, fieldMeta, elem);
            sb.append(fieldMeta.getFieldName()).append('=').append(safeText);
            count++;
            if (count >= 8) {
                break;
            }
        }
        sb.append('}');
        return sb.toString();
    }

    private String formatNestedDisplayValue(Object value, ZoneId zoneId) {
        if (value == null) {
            return "null";
        }
        if (isSimpleValueType(value.getClass())) {
            return formatScalarValue(value, "", zoneId);
        }
        return String.valueOf(value);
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

    static final class TraversalSession {
        final AuditDiffOptions options;
        final boolean treatBlankAsNull;
        final boolean autoNested;
        final int maxDepth;
        final ZoneId zoneId;
        final Set<String> ignoredFields;
        final IdentityHashMap<Object, Boolean> activeOldRefs = new IdentityHashMap<>();
        final IdentityHashMap<Object, Boolean> activeNewRefs = new IdentityHashMap<>();
        final List<PendingDiffEntry> entries = new ArrayList<>();
        String bizType;
        String bizId;
        private int sequence = 0;

        TraversalSession(AuditDiffOptions options,
                         boolean treatBlankAsNull,
                         boolean autoNested,
                         int maxDepth,
                         ZoneId zoneId,
                         Set<String> ignoredFields,
                         String bizType,
                         String bizId) {
            this.options = options;
            this.treatBlankAsNull = treatBlankAsNull;
            this.autoNested = autoNested;
            this.maxDepth = maxDepth;
            this.zoneId = zoneId;
            this.ignoredFields = ignoredFields;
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
            entries.add(new PendingDiffEntry(item, dictType, maxLength, sequence++));
        }
    }
}
