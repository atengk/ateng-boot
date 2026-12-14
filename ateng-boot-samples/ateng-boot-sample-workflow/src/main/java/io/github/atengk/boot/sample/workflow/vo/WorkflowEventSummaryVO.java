package io.github.atengk.boot.sample.workflow.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.Instant;

/**
 * 事务提交后工作流领域事件摘要视图
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkflowEventSummaryVO implements Serializable {

    private static final long serialVersionUID = 1L;

    private String eventType;
    private String tenantId;
    private Long instanceId;
    private String processKey;
    private Integer versionNo;
    private String businessKey;
    private String operatorId;
    private Long taskId;
    private String nodeId;
    private String detail;
    private Instant occurredAt;
}
