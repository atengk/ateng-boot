package io.github.atengk.boot.workflow.spi;

import io.github.atengk.boot.workflow.model.graph.AssigneeConfig;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import lombok.Builder;
import lombok.Value;

import java.util.List;
import java.util.Map;

/**
 * 节点审批人/抄送人解析上下文
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Value
@Builder
public class AssigneeResolveContext {

    String tenantId;
    Long instanceId;
    String processKey;
    Integer versionNo;
    String businessKey;
    String starterId;
    WorkflowNode node;
    AssigneeConfig assigneeConfig;
    Map<String, Object> formData;
    Map<String, Object> variables;
    Map<String, List<String>> starterSelectedAssignees;
}
