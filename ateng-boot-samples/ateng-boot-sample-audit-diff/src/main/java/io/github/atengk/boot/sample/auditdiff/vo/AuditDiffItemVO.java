package io.github.atengk.boot.sample.auditdiff.vo;

import io.github.atengk.boot.auditdiff.enums.DiffChangeType;
import io.github.atengk.boot.auditdiff.enums.DiffProtectionMode;
import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 单字段变更明细响应视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditDiffItemVO {

    private String fieldPath;
    private String fieldName;
    private String fieldLabel;
    private DiffChangeType changeType;
    private String oldRawValue;
    private String newRawValue;
    private String oldDisplayValue;
    private String newDisplayValue;
    private DiffProtectionMode protectionMode;
    private boolean truncated;
    private int order;

    /**
     * 将引擎产出的不可变变更条目转换为对外响应 VO
     *
     * @param item 变更条目
     * @return 响应 VO
     */
    public static AuditDiffItemVO from(AuditDiffItem item) {
        if (item == null) {
            return null;
        }
        return AuditDiffItemVO.builder()
                .fieldPath(item.getFieldPath())
                .fieldName(item.getFieldName())
                .fieldLabel(item.getFieldLabel())
                .changeType(item.getChangeType())
                .oldRawValue(item.getOldRawValue())
                .newRawValue(item.getNewRawValue())
                .oldDisplayValue(item.getOldDisplayValue())
                .newDisplayValue(item.getNewDisplayValue())
                .protectionMode(item.getProtectionMode())
                .truncated(item.isTruncated())
                .order(item.getOrder())
                .build();
    }
}
