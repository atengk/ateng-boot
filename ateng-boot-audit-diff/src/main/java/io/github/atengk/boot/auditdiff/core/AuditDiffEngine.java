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
import io.github.atengk.boot.auditdiff.spi.DiffSummaryFormatter;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;

import java.io.Serializable;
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
import java.util.Currency;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 纯无状态对象级字段比对计算引擎
 * 负责类元数据缓存解析、类型精确判等、内置枚举译文双存与结构化结果生成
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class AuditDiffEngine {

    private final AuditDiffProperties properties;
    private final DiffSummaryFormatter summaryFormatter;

    /**
     * 构造无状态对象变更比对引擎
     *
     * @param properties       全局审计配置属性
     * @param summaryFormatter 摘要格式化器（缺省回退默认中文实现）
     */
    public AuditDiffEngine(AuditDiffProperties properties, DiffSummaryFormatter summaryFormatter) {
        this.properties = properties != null ? properties : new AuditDiffProperties();
        this.summaryFormatter = summaryFormatter != null ? summaryFormatter : new DefaultDiffSummaryFormatter();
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

        OperateTypeEnum resolvedOperateType = resolveOperateType(oldObj, newObj, effectiveOptions);
        if (oldObj == null && newObj == null) {
            return AuditDiffResult.empty(
                    trimOrNull(effectiveOptions.getBizType()),
                    hasText(effectiveOptions.getBizName()) ? effectiveOptions.getBizName().trim() : trimOrNull(effectiveOptions.getBizType()),
                    trimOrNull(effectiveOptions.getBizId()),
                    resolvedOperateType
            );
        }

        validateComparableObjects(oldObj, newObj);

        Object anchorObj = newObj != null ? newObj : oldObj;
        DiffClassMetadata classMeta = DiffClassMetadata.resolve(anchorObj.getClass());
        String bizType = hasText(effectiveOptions.getBizType()) ? effectiveOptions.getBizType().trim() : classMeta.getBizType();
        String bizName = hasText(effectiveOptions.getBizName()) ? effectiveOptions.getBizName().trim()
                : (hasText(effectiveOptions.getBizType()) ? bizType : classMeta.getBizName());
        String bizId = resolveBizId(effectiveOptions, classMeta, oldObj, newObj);

        if (classMeta.isClassIgnored()) {
            return AuditDiffResult.empty(bizType, bizName, bizId, resolvedOperateType);
        }

        DiffScanMode effectiveScanMode = resolveScanMode(effectiveOptions, classMeta);
        boolean treatBlankAsNull = effectiveOptions.getTreatBlankAsNull() != null
                ? effectiveOptions.getTreatBlankAsNull()
                : properties.isTreatBlankAsNull();
        ZoneId zoneId = properties.resolveZoneId();
        Set<String> ignoredFields = properties.effectiveIgnoredFields();
        int maxSummaryLength = effectiveOptions.getMaxSummaryLength() != null
                ? effectiveOptions.getMaxSummaryLength()
                : properties.getMaxSummaryLength();

        List<AuditDiffItem> items = new ArrayList<>();
        for (DiffClassMetadata.DiffFieldMeta fieldMeta : classMeta.getFields()) {
            if (!shouldInspectField(fieldMeta, effectiveScanMode, ignoredFields)) {
                continue;
            }
            Object oldRaw = normalizeBlank(fieldMeta.readValue(oldObj), treatBlankAsNull);
            Object newRaw = normalizeBlank(fieldMeta.readValue(newObj), treatBlankAsNull);

            if (areValuesEqual(oldRaw, newRaw)) {
                continue;
            }

            DiffChangeType changeType = resolveChangeType(oldRaw, newRaw);
            FormattedPair oldPair = formatValuePair(oldRaw, fieldMeta, zoneId);
            FormattedPair newPair = formatValuePair(newRaw, fieldMeta, zoneId);

            items.add(AuditDiffItem.builder()
                    .fieldPath(fieldMeta.getFieldName())
                    .fieldName(fieldMeta.getFieldName())
                    .fieldLabel(fieldMeta.getFieldLabel())
                    .changeType(changeType)
                    .oldRawValue(oldPair.rawValue())
                    .newRawValue(newPair.rawValue())
                    .oldDisplayValue(oldPair.displayValue())
                    .newDisplayValue(newPair.displayValue())
                    .protectionMode(DiffProtectionMode.NONE)
                    .truncated(false)
                    .order(fieldMeta.getOrder())
                    .build());
        }

        if (items.isEmpty()) {
            return AuditDiffResult.empty(bizType, bizName, bizId, resolvedOperateType);
        }

        AuditDiffResult preliminary = AuditDiffResult.builder()
                .bizType(bizType)
                .bizName(bizName)
                .bizId(bizId)
                .operateType(resolvedOperateType)
                .hasChanged(true)
                .changedCount(items.size())
                .totalChangedCount(items.size())
                .truncated(false)
                .summary("")
                .items(items)
                .build();

        String summary = summaryFormatter.format(preliminary, maxSummaryLength);
        return preliminary.toBuilder().summary(summary != null ? summary : "").build();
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
                    "不支持对标量或容器类型直接执行顶层对象 Diff: " + oldObj.getClass().getName());
        }
        if (newObj != null && isUnsupportedTopLevelType(newObj.getClass())) {
            throw new AuditDiffException(AuditDiffResultCode.UNSUPPORTED_TYPE,
                    "不支持对标量或容器类型直接执行顶层对象 Diff: " + newObj.getClass().getName());
        }
        if (oldObj != null && newObj != null && !oldObj.getClass().equals(newObj.getClass())) {
            throw new AuditDiffException(AuditDiffResultCode.UNSUPPORTED_TYPE,
                    "新旧比对对象类型不一致: old=" + oldObj.getClass().getName() + ", new=" + newObj.getClass().getName());
        }
    }

    private static boolean isUnsupportedTopLevelType(Class<?> clazz) {
        return clazz.isPrimitive()
                || clazz.isArray()
                || clazz.isEnum()
                || CharSequence.class.isAssignableFrom(clazz)
                || Number.class.isAssignableFrom(clazz)
                || Boolean.class.isAssignableFrom(clazz)
                || Character.class.isAssignableFrom(clazz)
                || Temporal.class.isAssignableFrom(clazz)
                || Date.class.isAssignableFrom(clazz)
                || Collection.class.isAssignableFrom(clazz)
                || Map.class.isAssignableFrom(clazz)
                || UUID.class.isAssignableFrom(clazz)
                || URI.class.isAssignableFrom(clazz)
                || URL.class.isAssignableFrom(clazz)
                || Class.class.isAssignableFrom(clazz)
                || Locale.class.isAssignableFrom(clazz)
                || Currency.class.isAssignableFrom(clazz);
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
        // ALL_FIELDS 模式：显式标注 @DiffField 的字段强制纳入，其余受噪音/忽略名单过滤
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

    private FormattedPair formatValuePair(Object val, DiffClassMetadata.DiffFieldMeta fieldMeta, ZoneId zoneId) {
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

        String rawText = formatScalarValue(val, fieldMeta, zoneId);
        if (fieldMeta.getEnumClass() != null && val instanceof Serializable serializableCode) {
            String label = resolveEnumLabel(fieldMeta.getEnumClass(), serializableCode);
            return new FormattedPair(rawText, hasText(label) ? label : rawText);
        }
        return new FormattedPair(rawText, rawText);
    }

    private String formatScalarValue(Object val, DiffClassMetadata.DiffFieldMeta fieldMeta, ZoneId zoneId) {
        if (val instanceof BigDecimal bd) {
            return bd.compareTo(BigDecimal.ZERO) == 0 ? "0" : bd.stripTrailingZeros().toPlainString();
        }
        if (val instanceof byte[] bytes) {
            return "[binary:" + bytes.length + "B]";
        }
        if (val instanceof LocalDateTime ldt) {
            String pattern = hasText(fieldMeta.getDatePattern()) ? fieldMeta.getDatePattern() : properties.getDateTimePattern();
            return ldt.format(resolveFormatter(pattern));
        }
        if (val instanceof LocalDate ld) {
            String pattern = hasText(fieldMeta.getDatePattern()) ? fieldMeta.getDatePattern() : properties.getDatePattern();
            return ld.format(resolveFormatter(pattern));
        }
        if (val instanceof LocalTime lt) {
            String pattern = hasText(fieldMeta.getDatePattern()) ? fieldMeta.getDatePattern() : properties.getTimePattern();
            return lt.format(resolveFormatter(pattern));
        }
        if (isInstantTemporal(val)) {
            String pattern = hasText(fieldMeta.getDatePattern()) ? fieldMeta.getDatePattern() : properties.getDateTimePattern();
            ZonedDateTime zdt = ZonedDateTime.ofInstant(toInstant(val), zoneId);
            return zdt.format(resolveFormatter(pattern));
        }
        return String.valueOf(val);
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

    private static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }

    private static String trimOrNull(String text) {
        return hasText(text) ? text.trim() : null;
    }

    private record FormattedPair(String rawValue, String displayValue) {
    }
}
