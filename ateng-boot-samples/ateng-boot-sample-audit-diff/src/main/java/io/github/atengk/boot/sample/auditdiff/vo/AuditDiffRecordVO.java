package io.github.atengk.boot.sample.auditdiff.vo;

import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.AuditDiffRecord;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 审计记录响应视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditDiffRecordVO {

    private String recordId;
    private String traceId;
    private String tenantId;
    private String operatorUserId;
    private String operatorUserName;
    private String originalUserId;
    private boolean runAs;
    private LocalDateTime occurredAt;
    private String bizType;
    private String bizName;
    private String bizId;
    private OperateTypeEnum operateType;
    private boolean hasChanged;
    private int changedCount;
    private int totalChangedCount;
    private boolean truncated;
    private String summary;
    private List<AuditDiffItemVO> items;
    private Map<String, Object> extra;

    /**
     * 将主线程冻结的 {@link AuditDiffRecord} 转换为对外响应 VO（若静默跳过返回空留痕标识对象）
     *
     * @param record 不可变审计记录，允许为 null
     * @return 响应 VO（为 null 时返回占位空记录对象方便客户端观测）
     */
    public static AuditDiffRecordVO from(AuditDiffRecord record) {
        if (record == null) {
            return AuditDiffRecordVO.builder()
                    .hasChanged(false)
                    .changedCount(0)
                    .totalChangedCount(0)
                    .summary("")
                    .items(Collections.emptyList())
                    .extra(Collections.emptyMap())
                    .build();
        }
        List<AuditDiffItem> sourceItems = record.getItems();
        List<AuditDiffItemVO> itemVos = (sourceItems == null || sourceItems.isEmpty())
                ? Collections.emptyList()
                : sourceItems.stream().map(AuditDiffItemVO::from).toList();
        return AuditDiffRecordVO.builder()
                .recordId(record.getRecordId())
                .traceId(record.getTraceId())
                .tenantId(record.getTenantId())
                .operatorUserId(record.getOperatorUserId())
                .operatorUserName(record.getOperatorUserName())
                .originalUserId(record.getOriginalUserId())
                .runAs(record.isRunAs())
                .occurredAt(record.getOccurredAt())
                .bizType(record.getBizType())
                .bizName(record.getBizName())
                .bizId(record.getBizId())
                .operateType(record.getOperateType())
                .hasChanged(record.isHasChanged())
                .changedCount(record.getChangedCount())
                .totalChangedCount(record.getTotalChangedCount())
                .truncated(record.isTruncated())
                .summary(record.getSummary())
                .items(itemVos)
                .extra(record.getExtra() != null ? record.getExtra() : Collections.emptyMap())
                .build();
    }
}
