package io.github.atengk.boot.sample.auditdiff.vo;

import io.github.atengk.boot.auditdiff.model.AuditDiffItem;
import io.github.atengk.boot.auditdiff.model.AuditDiffResult;
import io.github.atengk.boot.core.audit.OperateTypeEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Collections;
import java.util.List;

/**
 * 对象级差异计算结果响应视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AuditDiffResultVO {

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

    /**
     * 将 {@link AuditDiffResult} 转换为对外响应 VO（空集合安全转换）
     *
     * @param result 差异计算结果
     * @return 响应 VO
     */
    public static AuditDiffResultVO from(AuditDiffResult result) {
        if (result == null) {
            return null;
        }
        List<AuditDiffItem> sourceItems = result.getItems();
        List<AuditDiffItemVO> itemVos = (sourceItems == null || sourceItems.isEmpty())
                ? Collections.emptyList()
                : sourceItems.stream().map(AuditDiffItemVO::from).toList();
        return AuditDiffResultVO.builder()
                .bizType(result.getBizType())
                .bizName(result.getBizName())
                .bizId(result.getBizId())
                .operateType(result.getOperateType())
                .hasChanged(result.isHasChanged())
                .changedCount(result.getChangedCount())
                .totalChangedCount(result.getTotalChangedCount())
                .truncated(result.isTruncated())
                .summary(result.getSummary())
                .items(itemVos)
                .build();
    }
}
