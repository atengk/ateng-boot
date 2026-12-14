package io.github.atengk.boot.workflow.event;

import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import io.github.atengk.boot.workflow.model.vo.WorkflowEvent;
import lombok.Builder;
import lombok.Value;

import java.time.Instant;

/**
 * 人工待办任务处理完成领域事件
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Value
@Builder
public class TaskCompletedEvent implements WorkflowEvent {

    private static final long serialVersionUID = 1L;

    String tenantId;
    Long instanceId;
    String processKey;
    Integer versionNo;
    String businessKey;
    String operatorId;
    Long taskId;
    String nodeId;
    String nodeName;
    WorkflowActionType actionType;
    Instant occurredAt;
}
