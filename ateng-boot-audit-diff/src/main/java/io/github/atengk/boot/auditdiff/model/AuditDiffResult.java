package io.github.atengk.boot.auditdiff.model;

import io.github.atengk.boot.core.audit.OperateTypeEnum;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 对象级变更计算结果不可变载体
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@NoArgsConstructor(force = true)
@EqualsAndHashCode
@ToString
public class AuditDiffResult implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 业务对象类型编码
     */
    private final String bizType;

    /**
     * 业务对象可读名称
     */
    private final String bizName;

    /**
     * 业务主键标识
     */
    private final String bizId;

    /**
     * 顶层操作类型（复用 Core OperateTypeEnum）
     */
    private final OperateTypeEnum operateType;

    /**
     * 是否检测到至少一项有效变更
     */
    private final boolean hasChanged;

    /**
     * 实际保留的变更明细条目数
     */
    private final int changedCount;

    /**
     * 截断前的真实变更总条目数
     */
    private final int totalChangedCount;

    /**
     * 条目列表是否触发 maxDiffItems 截断护栏
     */
    private final boolean truncated;

    /**
     * 人类可读变更摘要
     */
    private final String summary;

    /**
     * 不可变变更明细列表
     */
    private final List<AuditDiffItem> items;

    /**
     * 构造不可变对象变更结果
     *
     * @param bizType           业务对象类型编码
     * @param bizName           业务对象可读名称
     * @param bizId             业务主键标识
     * @param operateType       顶层操作类型
     * @param hasChanged        是否存在有效变更
     * @param changedCount      实际保留明细条数
     * @param totalChangedCount 截断前真实总条数
     * @param truncated         是否触发条目上限截断
     * @param summary           可读变更摘要
     * @param items             变更明细列表
     */
    @Builder(toBuilder = true)
    public AuditDiffResult(String bizType,
                           String bizName,
                           String bizId,
                           OperateTypeEnum operateType,
                           boolean hasChanged,
                           int changedCount,
                           int totalChangedCount,
                           boolean truncated,
                           String summary,
                           List<AuditDiffItem> items) {
        this.bizType = bizType;
        this.bizName = bizName;
        this.bizId = bizId;
        this.operateType = operateType != null ? operateType : OperateTypeEnum.OTHER;
        List<AuditDiffItem> safeItems = (items == null || items.isEmpty())
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(items));
        this.items = safeItems;
        this.changedCount = changedCount > 0 ? changedCount : safeItems.size();
        this.totalChangedCount = Math.max(totalChangedCount, this.changedCount);
        this.truncated = truncated;
        this.hasChanged = hasChanged || !safeItems.isEmpty() || this.totalChangedCount > 0;
        this.summary = summary != null ? summary : "";
    }

    /**
     * 构造空无变更结果
     *
     * @param bizType     业务类型编码
     * @param bizName     业务名称
     * @param bizId       业务主键
     * @param operateType 操作类型
     * @return 空变更结果实例
     */
    public static AuditDiffResult empty(String bizType, String bizName, String bizId, OperateTypeEnum operateType) {
        return AuditDiffResult.builder()
                .bizType(bizType)
                .bizName(bizName)
                .bizId(bizId)
                .operateType(operateType)
                .hasChanged(false)
                .changedCount(0)
                .totalChangedCount(0)
                .truncated(false)
                .summary("")
                .items(Collections.emptyList())
                .build();
    }
}
