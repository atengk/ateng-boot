package io.github.atengk.boot.workflow.model.graph;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 原生 JSON 表达的审批流程图模型（严格无环 DAG 与嵌套平衡并行图）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcessGraph implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 流程节点列表
     */
    @Builder.Default
    private List<WorkflowNode> nodes = new ArrayList<>();

    /**
     * 流程有向边列表
     */
    @Builder.Default
    private List<WorkflowEdge> edges = new ArrayList<>();
}
