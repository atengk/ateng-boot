package io.github.atengk.boot.auditdiff.spi;

import io.github.atengk.boot.auditdiff.enums.DiffChangeType;
import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.core.audit.OperateTypeEnum;

import java.util.List;

/**
 * 默认人类可读中文变更摘要格式化器
 * 生成如“修改用户[1001]：姓名(张三 -&gt; 李四)、状态(禁用 -&gt; 启用)”格式的紧凑摘要并执行长度截断护栏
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

        StringBuilder sb = new StringBuilder(128);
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

        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append('、');
            }
            appendItemSummary(sb, items.get(i));
        }

        return truncate(sb.toString(), maxSummaryLength);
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
