package io.github.atengk.boot.workflow.spi;

import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import lombok.Builder;
import lombok.Value;

import java.util.Map;

/**
 * SERVICE_TASK 自动节点执行上下文
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Value
@Builder
public class ServiceTaskContext {

    String tenantId;
    Long instanceId;
    String processKey;
    Integer versionNo;
    String businessKey;
    String starterId;
    WorkflowNode node;
    Map<String, Object> formData;
    Map<String, Object> variables;
}
