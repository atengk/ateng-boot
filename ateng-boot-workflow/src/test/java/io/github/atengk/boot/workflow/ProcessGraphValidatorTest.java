package io.github.atengk.boot.workflow;

import io.github.atengk.boot.workflow.core.ProcessGraphValidator;
import io.github.atengk.boot.workflow.enums.ConditionOperator;
import io.github.atengk.boot.workflow.enums.ParallelGatewayRole;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.model.graph.ConditionGroup;
import io.github.atengk.boot.workflow.model.graph.ConditionRule;
import io.github.atengk.boot.workflow.model.graph.GraphValidationResult;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 流程图拓扑与嵌套平衡并行网关强校验测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class ProcessGraphValidatorTest {

    private final ProcessGraphValidator validator = new ProcessGraphValidator();

    @Test
    void shouldAcceptValidNestedParallelAndExclusiveGraph() {
        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("gw_ex").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder().nodeId("fork1").nodeType(WorkflowNodeType.PARALLEL_GATEWAY).gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("t1").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("t2").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("join1").nodeType(WorkflowNodeType.PARALLEL_GATEWAY).gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("t_direct").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("end").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "gw_ex"),
                        condEdge("e2", "gw_ex", "fork1", 1, "amount", 1000),
                        defaultEdge("e3", "gw_ex", "t_direct"),
                        edge("e4", "fork1", "t1"),
                        edge("e5", "fork1", "t2"),
                        edge("e6", "t1", "join1"),
                        edge("e7", "t2", "join1"),
                        edge("e8", "join1", "end"),
                        edge("e9", "t_direct", "end")
                ))
                .build();

        GraphValidationResult result = validator.validate(graph);
        assertThat(result.isValid()).isTrue();
    }

    @Test
    void shouldRejectStaticCycle() {
        ProcessGraph cycle = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("t1").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("gw").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder().nodeId("end").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "t1"),
                        edge("e2", "t1", "gw"),
                        condEdge("e3", "gw", "t1", 1, "retry", true),
                        defaultEdge("e4", "gw", "end")
                ))
                .build();

        GraphValidationResult result = validator.validate(cycle);
        assertThat(result.isValid()).isFalse();
        assertThat(result.getIssues()).anyMatch(i -> "GRAPH_CYCLE_DETECTED".equals(i.getCode()));
    }

    @Test
    void shouldRejectUnbalancedParallelEscapeToEnd() {
        ProcessGraph badParallel = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("fork1").nodeType(WorkflowNodeType.PARALLEL_GATEWAY).gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("t1").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("gw").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder().nodeId("t2").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("join1").nodeType(WorkflowNodeType.PARALLEL_GATEWAY).gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("end").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "fork1"),
                        edge("e2", "fork1", "t1"),
                        edge("e3", "fork1", "t2"),
                        edge("e4", "t1", "gw"),
                        condEdge("e5", "gw", "end", 1, "fast", true),
                        defaultEdge("e6", "gw", "join1"),
                        edge("e7", "t2", "join1"),
                        edge("e8", "join1", "end")
                ))
                .build();

        GraphValidationResult result = validator.validate(badParallel);
        assertThat(result.isValid()).isFalse();
    }

    @Test
    void shouldRejectExclusiveGatewayWithoutOrMultipleDefaultEdges() {
        ProcessGraph missingDefault = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("gw").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder().nodeId("t1").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("t2").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("end").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "gw"),
                        condEdge("e2", "gw", "t1", 1, "a", 1),
                        condEdge("e3", "gw", "t2", 2, "a", 2),
                        edge("e4", "t1", "end"),
                        edge("e5", "t2", "end")
                ))
                .build();

        GraphValidationResult result = validator.validate(missingDefault);
        assertThat(result.isValid()).isFalse();
        assertThat(result.getIssues()).anyMatch(i -> "EXCLUSIVE_DEFAULT_EDGE_INVALID".equals(i.getCode()));
    }

    @Test
    void shouldRejectMissingStartAndIsolatedIsland() {
        ProcessGraph broken = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("t1").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("end").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(edge("e1", "t1", "end")))
                .build();

        GraphValidationResult result = validator.validate(broken);
        assertThat(result.isValid()).isFalse();
        assertThat(result.getIssues()).anyMatch(i -> "START_COUNT_INVALID".equals(i.getCode()));
    }

    @Test
    void shouldRejectCrossSiblingParallelDiagonalEdge() {
        ProcessGraph diagonal = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("fork1").nodeType(WorkflowNodeType.PARALLEL_GATEWAY).gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("gwA").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder().nodeId("tA").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("tB").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("join1").nodeType(WorkflowNodeType.PARALLEL_GATEWAY).gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("end").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "fork1"),
                        edge("e2", "fork1", "gwA"),
                        edge("e3", "fork1", "tB"),
                        condEdge("e4", "gwA", "tB", 1, "cross", true),
                        defaultEdge("e5", "gwA", "tA"),
                        edge("e6", "tA", "join1"),
                        edge("e7", "tB", "join1"),
                        edge("e8", "join1", "end")
                ))
                .build();

        GraphValidationResult result = validator.validate(diagonal);
        assertThat(result.isValid()).isFalse();
        assertThat(result.getIssues()).anyMatch(i -> "PARALLEL_SCOPE_MISMATCH".equals(i.getCode()));
    }

    @Test
    void shouldAcceptExclusiveBranchAndReconvergeInsideSameParallelBranch() {
        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("fork1").nodeType(WorkflowNodeType.PARALLEL_GATEWAY).gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("gwA").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder().nodeId("tA1").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("tA2").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("tAMerge").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("tB").nodeType(WorkflowNodeType.USER_TASK).build(),
                        WorkflowNode.builder().nodeId("join1").nodeType(WorkflowNodeType.PARALLEL_GATEWAY).gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("end").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "fork1"),
                        edge("e2", "fork1", "gwA"),
                        edge("e3", "fork1", "tB"),
                        condEdge("e4", "gwA", "tA1", 1, "fast", true),
                        defaultEdge("e5", "gwA", "tA2"),
                        edge("e6", "tA1", "tAMerge"),
                        edge("e7", "tA2", "tAMerge"),
                        edge("e8", "tAMerge", "join1"),
                        edge("e9", "tB", "join1"),
                        edge("e10", "join1", "end")
                ))
                .build();

        GraphValidationResult result = validator.validate(graph);
        assertThat(result.isValid()).isTrue();
    }

    private static WorkflowEdge edge(String id, String src, String dst) {
        return WorkflowEdge.builder().edgeId(id).sourceNodeId(src).targetNodeId(dst).build();
    }

    private static WorkflowEdge condEdge(String id, String src, String dst, int priority, String field, Object val) {
        return WorkflowEdge.builder()
                .edgeId(id)
                .sourceNodeId(src)
                .targetNodeId(dst)
                .priority(priority)
                .conditionGroup(ConditionGroup.builder()
                        .rules(List.of(ConditionRule.builder()
                                .fieldPath(field)
                                .operator(ConditionOperator.EQ)
                                .value(val)
                                .build()))
                        .build())
                .build();
    }

    private static WorkflowEdge defaultEdge(String id, String src, String dst) {
        return WorkflowEdge.builder().edgeId(id).sourceNodeId(src).targetNodeId(dst).defaultEdge(true).build();
    }
}
