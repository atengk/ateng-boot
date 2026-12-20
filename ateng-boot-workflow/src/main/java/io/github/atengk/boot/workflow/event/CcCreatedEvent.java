package io.github.atengk.boot.workflow.event;

import io.github.atengk.boot.workflow.model.vo.WorkflowEvent;
import lombok.Builder;
import lombok.Value;

import java.time.Instant;
import java.util.List;

/**
 * 抄送记录生成领域事件
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Value
@Builder
public class CcCreatedEvent implements WorkflowEvent {

    private static final long serialVersionUID = 1L;

    String tenantId;
    Long instanceId;
    String processKey;
    Integer versionNo;
    String businessKey;
    String operatorId;
    Long taskId;
    String nodeId;
    List<String> receiverIds;
    Instant occurredAt;
}
