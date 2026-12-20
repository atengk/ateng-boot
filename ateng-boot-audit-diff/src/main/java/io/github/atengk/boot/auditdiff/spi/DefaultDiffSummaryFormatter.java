package io.github.atengk.boot.auditdiff.spi;

import io.github.atengk.boot.auditdiff.enums.DiffChangeType;
import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.core.audit.OperateTypeEnum;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 默认人类可读中文变更摘要格式化器
 * 对同字段集合增删项自动归并展示（如“角色(新增[审计员], 移除[运维])”），并执行截断护栏与总数提示
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class DefaultDiffSummaryFormatter implements DiffSummaryFormatter {

    private static final String NULL_LABEL = "空";
    private static final String ELLIPSIS = "...";

    @Override
    public String format(AuditDiffResult result, int maxSummaryLength) {
        if (result == null || !result.isHasChanged()) {
            return "";
        }
        List<AuditDiffItem> items = result.getItems();
        if (items == null || items.isEmpty()) {
            return "";
        }

        StringBuilder sb = new StringBuilder(160);
        String actionLabel = resolveOperateLabel(result.getOperateType());
        String targetLabel = hasText(result.getBizName()) ? result.getBizName() : result.getBizType();
        if (hasText(actionLabel)) {
            sb.append(actionLabel);
        }
        if (hasText(targetLabel)) {
            sb.append(targetLabel);
        }
        if (hasText(result.getBizId())) {
            sb.append('[').append(result.getBizId()).append(']');
        }
        if (!sb.isEmpty()) {
            sb.append('：');
        }

        Map<String, List<AuditDiffItem>> groupedByPath = new LinkedHashMap<>();
        for (AuditDiffItem item : items) {
            String groupKey = hasText(item.getFieldPath()) ? item.getFieldPath() : "";
            groupedByPath.computeIfAbsent(groupKey, ignored -> new ArrayList<>()).add(item);
        }

        boolean firstSegment = true;
        for (List<AuditDiffItem> group : groupedByPath.values()) {
            if (group.size() > 1 && isPureAddRemoveGroup(group)) {
                if (!firstSegment) {
                    sb.append('、');
                }
                appendGroupedCollectionSummary(sb, group);
                firstSegment = false;
            } else {
                for (AuditDiffItem item : group) {
                    if (!firstSegment) {
                        sb.append('、');
                    }
                    appendItemSummary(sb, item);
                    firstSegment = false;
                }
            }
        }

        if (result.isTruncated() && result.getTotalChangedCount() > items.size()) {
            sb.append("（共").append(result.getTotalChangedCount())
                    .append("项，展示前").append(items.size()).append("项）");
        }

        return truncate(sb.toString(), maxSummaryLength);
    }

    private static boolean isPureAddRemoveGroup(List<AuditDiffItem> group) {
        for (AuditDiffItem item : group) {
            if (item.getChangeType() == DiffChangeType.MODIFIED) {
                return false;
            }
        }
        return true;
    }

    private void appendGroupedCollectionSummary(StringBuilder sb, List<AuditDiffItem> group) {
        AuditDiffItem first = group.get(0);
        String label = hasText(first.getFieldLabel()) ? first.getFieldLabel() : first.getFieldPath();
        List<String> addedTexts = new ArrayList<>();
        List<String> removedTexts = new ArrayList<>();
        for (AuditDiffItem item : group) {
            if (item.getChangeType() == DiffChangeType.ADDED) {
                addedTexts.add(chooseDisplayText(item.getNewDisplayValue(), item.getNewRawValue()));
            } else if (item.getChangeType() == DiffChangeType.REMOVED) {
                removedTexts.add(chooseDisplayText(item.getOldDisplayValue(), item.getOldRawValue()));
            }
        }

        sb.append(label).append('(');
        boolean hasPart = false;
        if (!addedTexts.isEmpty()) {
            sb.append("新增[").append(String.join(", ", addedTexts)).append(']');
            hasPart = true;
        }
        if (!removedTexts.isEmpty()) {
            if (hasPart) {
                sb.append(", ");
            }
            sb.append("移除[").append(String.join(", ", removedTexts)).append(']');
        }
        sb.append(')');
    }

    private void appendItemSummary(StringBuilder sb, AuditDiffItem item) {
        String label = hasText(item.getFieldLabel()) ? item.getFieldLabel() : item.getFieldPath();
        String oldText = chooseDisplayText(item.getOldDisplayValue(), item.getOldRawValue());
        String newText = chooseDisplayText(item.getNewDisplayValue(), item.getNewRawValue());

        sb.append(label).append('(');
        if (item.getChangeType() == DiffChangeType.ADDED) {
            sb.append("新增: ").append(newText);
        } else if (item.getChangeType() == DiffChangeType.REMOVED) {
            sb.append("移除: ").append(oldText);
        } else {
            sb.append(oldText).append(" -> ").append(newText);
        }
        sb.append(')');
    }

    private static String chooseDisplayText(String displayValue, String rawValue) {
        if (displayValue != null) {
            return displayValue;
        }
        return rawValue != null ? rawValue : NULL_LABEL;
    }

    private static String resolveOperateLabel(OperateTypeEnum operateType) {
        if (operateType == null || operateType == OperateTypeEnum.OTHER) {
            return "变更";
        }
        return operateType.getLabel();
    }

    private static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }

    private static String truncate(String text, int maxSummaryLength) {
        if (maxSummaryLength <= 0 || text.length() <= maxSummaryLength) {
            return text;
        }
        if (maxSummaryLength <= ELLIPSIS.length()) {
            return text.substring(0, maxSummaryLength);
        }
        return text.substring(0, maxSummaryLength - ELLIPSIS.length()) + ELLIPSIS;
    }
}
