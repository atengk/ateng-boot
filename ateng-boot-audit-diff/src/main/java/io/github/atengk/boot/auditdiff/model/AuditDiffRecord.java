package io.github.atengk.boot.auditdiff.model;

import io.github.atengk.boot.core.audit.OperateTypeEnum;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 主线程同步冻结的不可变对象变更审计分发记录
 * 供 {@code AuditDiffStorageProvider} 与 {@code AuditDiffRecordedEvent} 异步持久化或外送消费
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@NoArgsConstructor(force = true)
@EqualsAndHashCode
@ToString
public class AuditDiffRecord implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 单条审计记录全局唯一标识
     */
    private final String recordId;

    /**
     * 全链路追踪标识
     */
    private final String traceId;

    /**
     * 租户唯一标识
     */
    private final String tenantId;

    /**
     * 操作人唯一标识
     */
    private final String operatorUserId;

    /**
     * 操作人姓名或账号
     */
    private final String operatorUserName;

    /**
     * 身份模拟态下的真实原始操作人标识
     */
    private final String originalUserId;

    /**
     * 是否处于身份模拟态
     */
    private final boolean runAs;

    /**
     * 变更发生时间（于主业务线程同步固化）
     */
    private final LocalDateTime occurredAt;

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
     * 顶层操作类型
     */
    private final OperateTypeEnum operateType;

    /**
     * 是否存在有效字段变更
     */
    private final boolean hasChanged;

    /**
     * 实际保留变更明细条数
     */
    private final int changedCount;

    /**
     * 截断前真实总变更条数
     */
    private final int totalChangedCount;

    /**
     * 是否触发条目上限截断
     */
    private final boolean truncated;

    /**
     * 人类可读变更摘要
     */
    private final String summary;

    /**
     * 受安全防线与截断护栏约束的不可变变更明细列表
     */
    private final List<AuditDiffItem> items;

    /**
     * 不可变业务扩展元数据字典
     */
    private final Map<String, Object> extra;

    @Builder(toBuilder = true)
    public AuditDiffRecord(String recordId,
                           String traceId,
                           String tenantId,
                           String operatorUserId,
                           String operatorUserName,
                           String originalUserId,
                           boolean runAs,
                           LocalDateTime occurredAt,
                           String bizType,
                           String bizName,
                           String bizId,
                           OperateTypeEnum operateType,
                           boolean hasChanged,
                           int changedCount,
                           int totalChangedCount,
                           boolean truncated,
                           String summary,
                           List<AuditDiffItem> items,
                           Map<String, Object> extra) {
        this.recordId = recordId;
        this.traceId = traceId;
        this.tenantId = tenantId;
        this.operatorUserId = operatorUserId;
        this.operatorUserName = operatorUserName;
        this.originalUserId = originalUserId;
        this.runAs = runAs;
        this.occurredAt = occurredAt;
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
        this.extra = (extra == null || extra.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(extra));
    }
}
