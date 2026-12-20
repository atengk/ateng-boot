package io.github.atengk.boot.workflow.core;

import io.github.atengk.boot.workflow.enums.AndSignThresholdType;
import io.github.atengk.boot.workflow.enums.ParallelGatewayRole;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.graph.AndSignConfig;
import io.github.atengk.boot.workflow.model.graph.GraphValidationIssue;
import io.github.atengk.boot.workflow.model.graph.GraphValidationResult;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 流程图拓扑结构与规则配置强校验器
 * <p>
 * 无副作用执行唯一 START / 至少 1 END、连通性（无孤岛与死端）、严格无环 DAG、
 * 排他网关唯一默认边以及嵌套平衡 Fork-Join 并行网关作用域配对校验。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public class ProcessGraphValidator {

    /**
     * 对流程图执行全量非破坏性干跑校验
     *
     * @param graph 待校验流程图
     * @return 结构化诊断结果
     */
    public GraphValidationResult validate(ProcessGraph graph) {
        List<GraphValidationIssue> issues = new ArrayList<>();
        if (graph == null || CollectionUtils.isEmpty(graph.getNodes())) {
            issues.add(issue("GRAPH_EMPTY", null, null, "流程图节点列表不能为空"));
            return GraphValidationResult.of(issues);
        }

        Map<String, WorkflowNode> nodeMap = collectAndValidateNodes(graph.getNodes(), issues);
        List<WorkflowEdge> edges = graph.getEdges() == null ? Collections.emptyList() : graph.getEdges();

        Map<String, List<WorkflowEdge>> outEdges = new LinkedHashMap<>();
        Map<String, List<WorkflowEdge>> inEdges = new LinkedHashMap<>();
        for (String nodeId : nodeMap.keySet()) {
            outEdges.put(nodeId, new ArrayList<>());
            inEdges.put(nodeId, new ArrayList<>());
        }
        collectAndValidateEdges(edges, nodeMap, outEdges, inEdges, issues);

        if (!issues.isEmpty()) {
            return GraphValidationResult.of(issues);
        }

        Map<String, ParallelGatewayRole> parallelRoles = new LinkedHashMap<>();
        validateNodeDegreesAndConfigs(nodeMap, outEdges, inEdges, parallelRoles, issues);

        List<WorkflowNode> starts = nodeMap.values().stream()
                .filter(n -> n.getNodeType() == WorkflowNodeType.START)
                .toList();
        List<WorkflowNode> ends = nodeMap.values().stream()
                .filter(n -> n.getNodeType() == WorkflowNodeType.END)
                .toList();

        if (starts.size() != 1) {
            issues.add(issue("START_COUNT_INVALID", null, null,
                    "流程图必须且仅允许 1 个 START 节点，当前数量: " + starts.size()));
        }
        if (ends.isEmpty()) {
            issues.add(issue("END_MISSING", null, null, "流程图至少需要 1 个 END 节点"));
        }

        if (!starts.isEmpty() && !ends.isEmpty()) {
            validateConnectivity(nodeMap, starts.get(0).getNodeId(), ends, outEdges, inEdges, issues);
            List<String> topoOrder = validateDagAndTopologicalSort(nodeMap, outEdges, inEdges, issues);
            if (topoOrder != null && issues.isEmpty()) {
                validateBalancedForkJoinScopes(nodeMap, topoOrder, outEdges, inEdges, parallelRoles, issues);
            }
        }

        return GraphValidationResult.of(issues);
    }

    /**
     * 校验流程图，若存在任何不合法项则立即抛出受控异常
     *
     * @param graph 待校验流程图
     */
    public void validateOrThrow(ProcessGraph graph) {
        GraphValidationResult result = validate(graph);
        if (!result.isValid()) {
            String summary = result.getIssues().stream()
                    .map(GraphValidationIssue::getMessage)
                    .collect(Collectors.joining("; "));
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                    "流程图校验未通过: " + summary);
        }
    }

    private Map<String, WorkflowNode> collectAndValidateNodes(List<WorkflowNode> nodes,
                                                              List<GraphValidationIssue> issues) {
        Map<String, WorkflowNode> nodeMap = new LinkedHashMap<>();
        for (WorkflowNode node : nodes) {
            if (node == null) {
                issues.add(issue("NODE_NULL", null, null, "流程图包含 null 节点"));
                continue;
            }
            if (!StringUtils.hasText(node.getNodeId())) {
                issues.add(issue("NODE_ID_BLANK", null, null, "节点 nodeId 不能为空"));
                continue;
            }
            String nodeId = node.getNodeId().trim();
            if (nodeMap.containsKey(nodeId)) {
                issues.add(issue("NODE_ID_DUPLICATE", nodeId, null, "存在重复的节点 nodeId: " + nodeId));
                continue;
            }
            if (node.getNodeType() == null) {
                issues.add(issue("NODE_TYPE_NULL", nodeId, null, "节点缺少 nodeType: " + nodeId));
                continue;
            }
            nodeMap.put(nodeId, node);
        }
        return nodeMap;
    }

    private void collectAndValidateEdges(List<WorkflowEdge> edges,
                                         Map<String, WorkflowNode> nodeMap,
                                         Map<String, List<WorkflowEdge>> outEdges,
                                         Map<String, List<WorkflowEdge>> inEdges,
                                         List<GraphValidationIssue> issues) {
        Set<String> edgeIds = new HashSet<>();
        Set<String> nodePairs = new HashSet<>();
        for (WorkflowEdge edge : edges) {
            if (edge == null) {
                issues.add(issue("EDGE_NULL", null, null, "流程图包含 null 连线"));
                continue;
            }
            String edgeId = StringUtils.hasText(edge.getEdgeId()) ? edge.getEdgeId().trim() : null;
            if (edgeId != null && !edgeIds.add(edgeId)) {
                issues.add(issue("EDGE_ID_DUPLICATE", null, edgeId, "存在重复连线 edgeId: " + edgeId));
                continue;
            }
            String source = StringUtils.hasText(edge.getSourceNodeId()) ? edge.getSourceNodeId().trim() : null;
            String target = StringUtils.hasText(edge.getTargetNodeId()) ? edge.getTargetNodeId().trim() : null;
            if (source == null || target == null) {
                issues.add(issue("EDGE_ENDPOINT_BLANK", null, edgeId, "连线起止节点不能为空"));
                continue;
            }
            if (!nodeMap.containsKey(source)) {
                issues.add(issue("EDGE_SOURCE_NOT_FOUND", source, edgeId, "连线源节点不存在: " + source));
                continue;
            }
            if (!nodeMap.containsKey(target)) {
                issues.add(issue("EDGE_TARGET_NOT_FOUND", target, edgeId, "连线目标节点不存在: " + target));
                continue;
            }
            if (Objects.equals(source, target)) {
                issues.add(issue("EDGE_SELF_LOOP", source, edgeId, "严禁存在自环连线: " + source + " -> " + target));
                continue;
            }
            String pairKey = source + "->" + target;
            if (!nodePairs.add(pairKey)) {
                issues.add(issue("EDGE_DUPLICATE_PAIR", source, edgeId, "存在重复平行有向边: " + pairKey));
                continue;
            }
            outEdges.get(source).add(edge);
            inEdges.get(target).add(edge);
        }
    }

    private void validateNodeDegreesAndConfigs(Map<String, WorkflowNode> nodeMap,
                                               Map<String, List<WorkflowEdge>> outEdges,
                                               Map<String, List<WorkflowEdge>> inEdges,
                                               Map<String, ParallelGatewayRole> parallelRoles,
                                               List<GraphValidationIssue> issues) {
        for (WorkflowNode node : nodeMap.values()) {
            String nodeId = node.getNodeId().trim();
            int inDeg = inEdges.get(nodeId).size();
            int outDeg = outEdges.get(nodeId).size();

            switch (node.getNodeType()) {
                case START -> {
                    if (inDeg != 0) {
                        issues.add(issue("START_IN_DEGREE_INVALID", nodeId, null,
                                "START 节点入度必须为 0，当前入度: " + inDeg));
                    }
                    if (outDeg != 1) {
                        issues.add(issue("START_OUT_DEGREE_INVALID", nodeId, null,
                                "START 节点出度必须为 1，当前出度: " + outDeg));
                    }
                }
                case END -> {
                    if (inDeg < 1) {
                        issues.add(issue("END_IN_DEGREE_INVALID", nodeId, null,
                                "END 节点入度至少为 1"));
                    }
                    if (outDeg != 0) {
                        issues.add(issue("END_OUT_DEGREE_INVALID", nodeId, null,
                                "END 节点出度必须为 0，当前出度: " + outDeg));
                    }
                }
                case USER_TASK, CC_TASK, SERVICE_TASK -> {
                    if (inDeg < 1) {
                        issues.add(issue("NODE_UNREACHABLE", nodeId, null,
                                "节点 [" + nodeId + "] 缺少前驱连线"));
                    }
                    if (outDeg != 1) {
                        issues.add(issue("TASK_OUT_DEGREE_INVALID", nodeId, null,
                                "任务/服务节点 [" + nodeId + "] 出度必须为 1，当前出度: " + outDeg));
                    }
                    validateSpecificTaskNode(node, nodeId, issues);
                }
                case EXCLUSIVE_GATEWAY -> validateExclusiveGateway(nodeId, inDeg, outEdges.get(nodeId), issues);
                case PARALLEL_GATEWAY -> validateParallelGateway(node, nodeId, inDeg, outDeg, parallelRoles, issues);
            }
        }
    }

    private void validateSpecificTaskNode(WorkflowNode node, String nodeId, List<GraphValidationIssue> issues) {
        if (node.getNodeType() == WorkflowNodeType.USER_TASK && node.getSignType() == SignType.AND_SIGN) {
            AndSignConfig config = node.getAndSignConfig();
            if (config != null && config.getThresholdType() == AndSignThresholdType.PERCENTAGE) {
                Integer val = config.getThresholdValue();
                if (val == null || val < 1 || val > 100) {
                    issues.add(issue("AND_SIGN_THRESHOLD_INVALID", nodeId, null,
                            "会签比例阈值必须位于 [1, 100]: " + val));
                }
            } else if (config != null && config.getThresholdType() == AndSignThresholdType.COUNT) {
                Integer val = config.getThresholdValue();
                if (val == null || val < 1) {
                    issues.add(issue("AND_SIGN_THRESHOLD_INVALID", nodeId, null,
                            "会签固定票数阈值必须大于或等于 1: " + val));
                }
            }
        }
        if (node.getNodeType() == WorkflowNodeType.SERVICE_TASK && !StringUtils.hasText(node.getHandlerKey())) {
            issues.add(issue("SERVICE_TASK_HANDLER_KEY_BLANK", nodeId, null,
                    "SERVICE_TASK 节点 [" + nodeId + "] 必须指定 handlerKey"));
        }
    }

    private void validateExclusiveGateway(String nodeId,
                                          int inDeg,
                                          List<WorkflowEdge> outs,
                                          List<GraphValidationIssue> issues) {
        if (inDeg < 1) {
            issues.add(issue("GATEWAY_UNREACHABLE", nodeId, null,
                    "排他网关 [" + nodeId + "] 缺少前驱连线"));
        }
        if (outs.size() < 2) {
            issues.add(issue("EXCLUSIVE_OUT_DEGREE_INVALID", nodeId, null,
                    "排他网关 [" + nodeId + "] 至少需要 2 条出边，当前出边数: " + outs.size()));
            return;
        }
        int defaultCount = 0;
        for (WorkflowEdge edge : outs) {
            boolean isDefault = Boolean.TRUE.equals(edge.getDefaultEdge());
            if (isDefault) {
                defaultCount++;
            } else if (edge.getConditionGroup() == null && !StringUtils.hasText(edge.getSpelExpression())) {
                issues.add(issue("EXCLUSIVE_EDGE_NO_CONDITION", nodeId, edge.getEdgeId(),
                        "排他网关 [" + nodeId + "] 非默认出边必须配置条件表达式"));
            }
        }
        if (defaultCount != 1) {
            issues.add(issue("EXCLUSIVE_DEFAULT_EDGE_INVALID", nodeId, null,
                    "排他网关 [" + nodeId + "] 必须且仅允许 1 条默认兜底边，当前数量: " + defaultCount));
        }
    }

    private void validateParallelGateway(WorkflowNode node,
                                         String nodeId,
                                         int inDeg,
                                         int outDeg,
                                         Map<String, ParallelGatewayRole> parallelRoles,
                                         List<GraphValidationIssue> issues) {
        if (inDeg < 1) {
            issues.add(issue("PARALLEL_UNREACHABLE", nodeId, null,
                    "并行网关 [" + nodeId + "] 缺少前驱连线"));
        }
        ParallelGatewayRole role = node.getGatewayRole();
        if (role == null) {
            if (inDeg >= 1 && outDeg >= 2 && inDeg == 1) {
                role = ParallelGatewayRole.FORK;
            } else if (inDeg >= 2 && outDeg == 1) {
                role = ParallelGatewayRole.JOIN;
            } else {
                issues.add(issue("PARALLEL_ROLE_AMBIGUOUS", nodeId, null,
                        "并行网关 [" + nodeId + "] 出入度无法唯一推断 FORK/JOIN，请显式指定 gatewayRole 并保持分支成对闭合"));
                return;
            }
        }
        if (role == ParallelGatewayRole.FORK && outDeg < 2) {
            issues.add(issue("PARALLEL_FORK_INVALID", nodeId, null,
                    "并行分叉网关 [" + nodeId + "] 出度至少为 2，当前出度: " + outDeg));
        } else if (role == ParallelGatewayRole.JOIN && (inDeg < 2 || outDeg != 1)) {
            issues.add(issue("PARALLEL_JOIN_INVALID", nodeId, null,
                    "并行汇聚网关 [" + nodeId + "] 入度至少为 2 且出度必须为 1，当前入度=" + inDeg + ", 出度=" + outDeg));
        } else {
            parallelRoles.put(nodeId, role);
        }
    }

    private void validateConnectivity(Map<String, WorkflowNode> nodeMap,
                                      String startId,
                                      List<WorkflowNode> ends,
                                      Map<String, List<WorkflowEdge>> outEdges,
                                      Map<String, List<WorkflowEdge>> inEdges,
                                      List<GraphValidationIssue> issues) {
        Set<String> reachableFromStart = bfsForward(startId, outEdges);
        for (String nodeId : nodeMap.keySet()) {
            if (!reachableFromStart.contains(nodeId)) {
                issues.add(issue("NODE_ISOLATED_UNREACHABLE", nodeId, null,
                        "节点 [" + nodeId + "] 从 START 不可达（存在孤岛或断开路径）"));
            }
        }

        Set<String> canReachEnd = bfsBackward(ends, inEdges);
        for (String nodeId : nodeMap.keySet()) {
            if (!canReachEnd.contains(nodeId)) {
                issues.add(issue("NODE_DEAD_END", nodeId, null,
                        "节点 [" + nodeId + "] 无法抵达任何 END 节点（存在死端）"));
            }
        }
    }

    private Set<String> bfsForward(String startId, Map<String, List<WorkflowEdge>> outEdges) {
        Set<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        visited.add(startId);
        queue.add(startId);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (WorkflowEdge edge : outEdges.getOrDefault(cur, Collections.emptyList())) {
                String next = edge.getTargetNodeId().trim();
                if (visited.add(next)) {
                    queue.add(next);
                }
            }
        }
        return visited;
    }

    private Set<String> bfsBackward(List<WorkflowNode> ends, Map<String, List<WorkflowEdge>> inEdges) {
        Set<String> visited = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        for (WorkflowNode end : ends) {
            String endId = end.getNodeId().trim();
            if (visited.add(endId)) {
                queue.add(endId);
            }
        }
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (WorkflowEdge edge : inEdges.getOrDefault(cur, Collections.emptyList())) {
                String prev = edge.getSourceNodeId().trim();
                if (visited.add(prev)) {
                    queue.add(prev);
                }
            }
        }
        return visited;
    }

    private List<String> validateDagAndTopologicalSort(Map<String, WorkflowNode> nodeMap,
                                                     Map<String, List<WorkflowEdge>> outEdges,
                                                     Map<String, List<WorkflowEdge>> inEdges,
                                                     List<GraphValidationIssue> issues) {
        Map<String, Integer> inDegree = new HashMap<>();
        Deque<String> queue = new ArrayDeque<>();
        for (String nodeId : nodeMap.keySet()) {
            int deg = inEdges.get(nodeId).size();
            inDegree.put(nodeId, deg);
            if (deg == 0) {
                queue.add(nodeId);
            }
        }

        List<String> topoOrder = new ArrayList<>(nodeMap.size());
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            topoOrder.add(cur);
            for (WorkflowEdge edge : outEdges.get(cur)) {
                String next = edge.getTargetNodeId().trim();
                int remain = inDegree.get(next) - 1;
                inDegree.put(next, remain);
                if (remain == 0) {
                    queue.add(next);
                }
            }
        }

        if (topoOrder.size() != nodeMap.size()) {
            issues.add(issue("GRAPH_CYCLE_DETECTED", null, null,
                    "流程图存在静态环路，严格要求为无环有向图（DAG）"));
            return null;
        }
        return topoOrder;
    }

    private void validateBalancedForkJoinScopes(Map<String, WorkflowNode> nodeMap,
                                                List<String> topoOrder,
                                                Map<String, List<WorkflowEdge>> outEdges,
                                                Map<String, List<WorkflowEdge>> inEdges,
                                                Map<String, ParallelGatewayRole> parallelRoles,
                                                List<GraphValidationIssue> issues) {
        Map<WorkflowEdge, List<ScopeFrame>> edgeScopeStacks = new IdentityHashMap<>();
        Map<String, String> forkToJoinBinding = new HashMap<>();
        Set<String> allForks = new LinkedHashSet<>();

        for (String nodeId : topoOrder) {
            WorkflowNode node = nodeMap.get(nodeId);
            List<WorkflowEdge> incoming = inEdges.get(nodeId);

            if (node.getNodeType() == WorkflowNodeType.PARALLEL_GATEWAY
                    && parallelRoles.get(nodeId) == ParallelGatewayRole.JOIN) {
                if (incoming.isEmpty()) {
                    issues.add(issue("PARALLEL_JOIN_WITHOUT_FORK", nodeId, null,
                            "并行汇聚网关 [" + nodeId + "] 缺少匹配的 FORK 网关"));
                    return;
                }
                List<ScopeFrame> firstStack = edgeScopeStacks.get(incoming.get(0));
                if (firstStack == null || firstStack.isEmpty()) {
                    issues.add(issue("PARALLEL_JOIN_WITHOUT_FORK", nodeId, null,
                            "并行汇聚网关 [" + nodeId + "] 缺少匹配的 FORK 网关"));
                    return;
                }
                ScopeFrame firstTop = firstStack.get(firstStack.size() - 1);
                String topFork = firstTop.forkNodeId();
                List<ScopeFrame> prefix = firstStack.subList(0, firstStack.size() - 1);
                Set<Integer> seenBranches = new HashSet<>();

                for (WorkflowEdge edge : incoming) {
                    List<ScopeFrame> stack = edgeScopeStacks.get(edge);
                    if (stack == null || stack.isEmpty()) {
                        issues.add(issue("PARALLEL_JOIN_WITHOUT_FORK", nodeId, null,
                                "并行汇聚网关 [" + nodeId + "] 缺少匹配的 FORK 网关"));
                        return;
                    }
                    ScopeFrame top = stack.get(stack.size() - 1);
                    List<ScopeFrame> edgePrefix = stack.subList(0, stack.size() - 1);
                    if (!Objects.equals(topFork, top.forkNodeId()) || !Objects.equals(prefix, edgePrefix)) {
                        issues.add(issue("PARALLEL_SCOPE_MISMATCH", nodeId, null,
                                "节点 [" + nodeId + "] 存在跨并行分支合并或未闭合并行域直连外部路径"));
                        return;
                    }
                    seenBranches.add(top.branchIndex());
                }

                if (seenBranches.size() != outEdges.get(topFork).size()) {
                    issues.add(issue("PARALLEL_SCOPE_MISMATCH", nodeId, null,
                            "并行汇聚网关 [" + nodeId + "] 未覆盖分叉网关 [" + topFork + "] 的全部分支"));
                    return;
                }

                String existingJoin = forkToJoinBinding.putIfAbsent(topFork, nodeId);
                if (existingJoin != null && !Objects.equals(existingJoin, nodeId)) {
                    issues.add(issue("PARALLEL_FORK_MULTIPLE_JOINS", nodeId, null,
                            "并行分叉网关 [" + topFork + "] 关联了多个不同的汇聚网关: " + existingJoin + " / " + nodeId));
                    return;
                }

                List<ScopeFrame> exitStack = Collections.unmodifiableList(new ArrayList<>(prefix));
                for (WorkflowEdge outEdge : outEdges.get(nodeId)) {
                    edgeScopeStacks.put(outEdge, exitStack);
                }
                continue;
            }

            List<ScopeFrame> entryStack = resolveUniformEntryStack(nodeId, incoming, edgeScopeStacks, issues);
            if (entryStack == null) {
                return;
            }

            if (node.getNodeType() == WorkflowNodeType.END) {
                if (!entryStack.isEmpty()) {
                    String scopeDesc = entryStack.stream()
                            .map(ScopeFrame::forkNodeId)
                            .collect(Collectors.joining(" -> "));
                    issues.add(issue("PARALLEL_UNCLOSED_TO_END", nodeId, null,
                            "并行分叉作用域 [" + scopeDesc + "] 未经 JOIN 汇聚即直连 END 节点 [" + nodeId + "]"));
                    return;
                }
                continue;
            }

            if (node.getNodeType() == WorkflowNodeType.PARALLEL_GATEWAY) {
                allForks.add(nodeId);
                List<WorkflowEdge> outgoing = outEdges.get(nodeId);
                for (int i = 0; i < outgoing.size(); i++) {
                    List<ScopeFrame> pushed = new ArrayList<>(entryStack.size() + 1);
                    pushed.addAll(entryStack);
                    pushed.add(new ScopeFrame(nodeId, i));
                    edgeScopeStacks.put(outgoing.get(i), Collections.unmodifiableList(pushed));
                }
                continue;
            }

            for (WorkflowEdge outEdge : outEdges.get(nodeId)) {
                edgeScopeStacks.put(outEdge, entryStack);
            }
        }

        for (String forkId : allForks) {
            if (!forkToJoinBinding.containsKey(forkId)) {
                issues.add(issue("PARALLEL_FORK_UNCLOSED", forkId, null,
                        "并行分叉网关 [" + forkId + "] 缺少成对闭合的 JOIN 网关"));
            }
        }
    }

    private List<ScopeFrame> resolveUniformEntryStack(String nodeId,
                                                      List<WorkflowEdge> incoming,
                                                      Map<WorkflowEdge, List<ScopeFrame>> edgeScopeStacks,
                                                      List<GraphValidationIssue> issues) {
        if (incoming.isEmpty()) {
            return Collections.emptyList();
        }
        List<ScopeFrame> expected = edgeScopeStacks.get(incoming.get(0));
        for (int i = 1; i < incoming.size(); i++) {
            List<ScopeFrame> candidate = edgeScopeStacks.get(incoming.get(i));
            if (!Objects.equals(expected, candidate)) {
                issues.add(issue("PARALLEL_SCOPE_MISMATCH", nodeId, null,
                        "节点 [" + nodeId + "] 存在跨并行分支合并或未闭合并行域直连外部路径"));
                return null;
            }
        }
        return expected != null ? expected : Collections.emptyList();
    }

    private record ScopeFrame(String forkNodeId, int branchIndex) {
    }

    private static GraphValidationIssue issue(String code, String nodeId, String edgeId, String message) {
        return GraphValidationIssue.builder()
                .code(code)
                .nodeId(nodeId)
                .edgeId(edgeId)
                .message(message)
                .build();
    }
}
