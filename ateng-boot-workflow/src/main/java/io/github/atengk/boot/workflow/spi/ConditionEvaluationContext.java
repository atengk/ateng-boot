package io.github.atengk.boot.workflow.spi;

import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import lombok.Builder;
import lombok.Value;

import java.util.Map;

/**
 * 排他网关条件分支求值上下文
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Value
@Builder
public class ConditionEvaluationContext {

    String tenantId;
    String starterId;
    WorkflowEdge edge;
    Map<String, Object> formData;
    Map<String, Object> variables;
}
