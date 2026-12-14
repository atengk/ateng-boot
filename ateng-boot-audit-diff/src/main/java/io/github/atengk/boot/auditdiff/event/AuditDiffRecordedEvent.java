package io.github.atengk.boot.auditdiff.event;

import io.github.atengk.boot.auditdiff.model.AuditDiffRecord;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 变更审计记录已冻结并进入分发阶段发布的 Spring 领域事件
 * 仅在活跃事务成功提交后（或无事务立即调度时）与存储 SPI 旁路协同触发
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
public class AuditDiffRecordedEvent extends ApplicationEvent {

    private static final long serialVersionUID = 1L;

    /**
     * 主线程冻结并受安全防线保护的不可变审计记录
     */
    private final AuditDiffRecord record;

    /**
     * 审计发生时间戳
     */
    private final LocalDateTime occurredAt;

    /**
     * 构造变更审计领域事件
     *
     * @param source 事件发布源对象
     * @param record 不可变审计记录
     */
    public AuditDiffRecordedEvent(Object source, AuditDiffRecord record) {
        super(source != null ? source : record);
        this.record = Objects.requireNonNull(record, "record 不能为空");
        this.occurredAt = record.getOccurredAt() != null ? record.getOccurredAt() : LocalDateTime.now();
    }
}
