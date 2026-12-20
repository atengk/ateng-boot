package io.github.atengk.boot.workflow.core;

import io.github.atengk.boot.workflow.enums.ParallelGatewayRole;
import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.domain.TaskHistory;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import io.github.atengk.boot.workflow.model.vo.ReturnableNodeVO;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 流程图只读拓扑分析与同源可退回节点判定模型
 * <p>
 * 负责在运行期安全解析 DAG 拓扑序、Fork-Join 配对作用域栈以及严格的祖先/后代集合，
 * 并为 {@code getReturnableNodes} 与 {@code returnTask} 提供唯一同源的合法目标节点判定。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
public final class ProcessGraphTopology {

    private final String startNodeId;
    private final Map<String, WorkflowNode> nodeMap;
    private final Map<String, List<WorkflowEdge>> outEdges;
    private final Map<String, List<WorkflowEdge>> inEdges;
    private final List<String> topoOrder;
    private final Map<String, Integer> topoIndex;
    private final Map<String, ParallelGatewayRole> parallelRoles;
    private final Map<String, String> forkToJoin;
    private final Map<String, String> joinToFork;
    private final Map<String, List<String>> entryScopeStacks;
    private final Map<String, List<String>> exitScopeStacks;

    private ProcessGraphTopology(String startNodeId,
                                 Map<String, WorkflowNode> nodeMap,
                                 Map<String, List<WorkflowEdge>> outEdges,
                                 Map<String, List<WorkflowEdge>> inEdges,
                                 List<String> topoOrder,
                                 Map<String, Integer> topoIndex,
                                 Map<String, ParallelGatewayRole> parallelRoles,
                                 Map<String, String> forkToJoin,
                                 Map<String, String> joinToFork,
                                 Map<String, List<String>> entryScopeStacks,
                                 Map<String, List<String>> exitScopeStacks) {
        this.startNodeId = startNodeId;
        this.nodeMap = nodeMap;
        this.outEdges = outEdges;
        this.inEdges = inEdges;
        this.topoOrder = topoOrder;
        this.topoIndex = topoIndex;
        this.parallelRoles = parallelRoles;
        this.forkToJoin = forkToJoin;
        this.joinToFork = joinToFork;
        this.entryScopeStacks = entryScopeStacks;
        this.exitScopeStacks = exitScopeStacks;
    }

    /**
     * 解析并分析指定流程图的只读运行态拓扑模型
     *
     * @param graph 流程图定义
     * @return 只读拓扑分析结果
     */
    public static ProcessGraphTopology analyze(ProcessGraph graph) {
        if (graph == null || CollectionUtils.isEmpty(graph.getNodes())) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "流程图为空");
        }

        Map<String, WorkflowNode> nodeMap = new LinkedHashMap<>();
        Map<String, List<WorkflowEdge>> outEdges = new LinkedHashMap<>();
        Map<String, List<WorkflowEdge>> inEdges = new LinkedHashMap<>();
        String foundStartId = null;

        for (WorkflowNode node : graph.getNodes()) {
            if (node == null || !StringUtils.hasText(node.getNodeId()) || node.getNodeType() == null) {
                throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "流程图包含无效节点");
            }
            String nodeId = node.getNodeId().trim();
            if (nodeMap.putIfAbsent(nodeId, node) != null) {
                throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "流程图存在重复节点: " + nodeId);
            }
            outEdges.put(nodeId, new ArrayList<>());
            inEdges.put(nodeId, new ArrayList<>());
            if (node.getNodeType() == WorkflowNodeType.START) {
                if (foundStartId != null) {
                    throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "流程图存在多个 START 节点");
                }
                foundStartId = nodeId;
            }
        }
        if (foundStartId == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "流程图缺少 START 节点");
        }

        if (graph.getEdges() != null) {
            for (WorkflowEdge edge : graph.getEdges()) {
                if (edge == null || !StringUtils.hasText(edge.getSourceNodeId()) || !StringUtils.hasText(edge.getTargetNodeId())) {
                    continue;
                }
                String source = edge.getSourceNodeId().trim();
                String target = edge.getTargetNodeId().trim();
                if (!nodeMap.containsKey(source) || !nodeMap.containsKey(target)) {
                    throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                            "连线端点不存在: " + source + " -> " + target);
                }
                outEdges.get(source).add(edge);
                inEdges.get(target).add(edge);
            }
        }

        // 1. 推导并行网关 FORK/JOIN 角色
        Map<String, ParallelGatewayRole> parallelRoles = new LinkedHashMap<>();
        for (Map.Entry<String, WorkflowNode> entry : nodeMap.entrySet()) {
            String nodeId = entry.getKey();
            WorkflowNode node = entry.getValue();
            if (node.getNodeType() == WorkflowNodeType.PARALLEL_GATEWAY) {
                int inDeg = inEdges.get(nodeId).size();
                int outDeg = outEdges.get(nodeId).size();
                ParallelGatewayRole role = node.getGatewayRole();
                if (role == null) {
                    if (inDeg == 1 && outDeg >= 2) {
                        role = ParallelGatewayRole.FORK;
                    } else if (inDeg >= 2 && outDeg == 1) {
                        role = ParallelGatewayRole.JOIN;
                    } else {
                        throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                                "并行网关 [" + nodeId + "] 角色无法确定");
                    }
                }
                parallelRoles.put(nodeId, role);
            }
        }

        // 2. Kahn 拓扑排序并生成拓扑序索引
        Map<String, Integer> inDegree = new HashMap<>(nodeMap.size());
        Deque<String> queue = new ArrayDeque<>();
        for (String nodeId : nodeMap.keySet()) {
            int deg = inEdges.get(nodeId).size();
            inDegree.put(nodeId, deg);
            if (deg == 0) {
                queue.add(nodeId);
            }
        }
        List<String> topoOrder = new ArrayList<>(nodeMap.size());
        Map<String, Integer> topoIndex = new HashMap<>(nodeMap.size());
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            topoIndex.put(cur, topoOrder.size());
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
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "流程图存在静态环路，无法构建 DAG 拓扑");
        }

        // 3. 沿拓扑序计算各节点进/出并行作用域栈及 FORK-JOIN 双向配对关系
        Map<String, List<String>> entryScopeStacks = new HashMap<>(nodeMap.size());
        Map<String, List<String>> exitScopeStacks = new HashMap<>(nodeMap.size());
        Map<String, String> forkToJoin = new LinkedHashMap<>();
        Map<String, String> joinToFork = new LinkedHashMap<>();

        for (String nodeId : topoOrder) {
            List<WorkflowEdge> incoming = inEdges.get(nodeId);
            List<String> entryStack;
            if (incoming.isEmpty()) {
                entryStack = Collections.emptyList();
            } else {
                List<String> first = exitScopeStacks.get(incoming.get(0).getSourceNodeId().trim());
                for (int i = 1; i < incoming.size(); i++) {
                    List<String> candidate = exitScopeStacks.get(incoming.get(i).getSourceNodeId().trim());
                    if (!Objects.equals(first, candidate)) {
                        throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                                "节点 [" + nodeId + "] 并行作用域栈不匹配");
                    }
                }
                entryStack = first != null ? first : Collections.emptyList();
            }
            entryScopeStacks.put(nodeId, entryStack);

            WorkflowNode node = nodeMap.get(nodeId);
            if (node.getNodeType() == WorkflowNodeType.PARALLEL_GATEWAY) {
                ParallelGatewayRole role = parallelRoles.get(nodeId);
                if (role == ParallelGatewayRole.FORK) {
                    List<String> pushed = new ArrayList<>(entryStack.size() + 1);
                    pushed.addAll(entryStack);
                    pushed.add(nodeId);
                    exitScopeStacks.put(nodeId, Collections.unmodifiableList(pushed));
                } else {
                    if (entryStack.isEmpty()) {
                        throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                                "汇聚网关 [" + nodeId + "] 缺少匹配的 FORK 网关");
                    }
                    String topFork = entryStack.get(entryStack.size() - 1);
                    String existingJoin = forkToJoin.putIfAbsent(topFork, nodeId);
                    if (existingJoin != null && !Objects.equals(existingJoin, nodeId)) {
                        throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID,
                                "并行分叉网关 [" + topFork + "] 关联多个汇聚网关");
                    }
                    joinToFork.put(nodeId, topFork);
                    exitScopeStacks.put(nodeId, Collections.unmodifiableList(entryStack.subList(0, entryStack.size() - 1)));
                }
            } else {
                exitScopeStacks.put(nodeId, entryStack);
            }
        }

        Map<String, List<WorkflowEdge>> frozenOut = new LinkedHashMap<>(outEdges.size());
        outEdges.forEach((k, v) -> frozenOut.put(k, Collections.unmodifiableList(v)));
        Map<String, List<WorkflowEdge>> frozenIn = new LinkedHashMap<>(inEdges.size());
        inEdges.forEach((k, v) -> frozenIn.put(k, Collections.unmodifiableList(v)));

        return new ProcessGraphTopology(
                foundStartId,
                Collections.unmodifiableMap(nodeMap),
                Collections.unmodifiableMap(frozenOut),
                Collections.unmodifiableMap(frozenIn),
                Collections.unmodifiableList(topoOrder),
                Collections.unmodifiableMap(topoIndex),
                Collections.unmodifiableMap(parallelRoles),
                Collections.unmodifiableMap(forkToJoin),
                Collections.unmodifiableMap(joinToFork),
                Collections.unmodifiableMap(entryScopeStacks),
                Collections.unmodifiableMap(exitScopeStacks)
        );
    }

    /**
     * 获取当前流程图唯一 START 节点标识
     *
     * @return START 节点标识
     */
    public String getStartNodeId() {
        return startNodeId;
    }

    /**
     * 查找节点定义，不存在时抛出受控异常
     *
     * @param nodeId 节点标识
     * @return 节点定义
     */
    public WorkflowNode requireNode(String nodeId) {
        if (!StringUtils.hasText(nodeId)) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "未找到节点: " + nodeId);
        }
        WorkflowNode node = nodeMap.get(nodeId.trim());
        if (node == null) {
            throw new WorkflowException(WorkflowResultCode.PROCESS_GRAPH_INVALID, "节点不存在: " + nodeId);
        }
        return node;
    }

    /**
     * 获取指定节点的所有出边
     *
     * @param nodeId 节点标识
     * @return 只读出边列表
     */
    public List<WorkflowEdge> getOutEdges(String nodeId) {
        if (!StringUtils.hasText(nodeId)) {
            return Collections.emptyList();
        }
        return outEdges.getOrDefault(nodeId.trim(), Collections.emptyList());
    }

    /**
     * 获取并行网关推导角色
     *
     * @param nodeId 节点标识
     * @return FORK / JOIN，非并行网关返回 null
     */
    public ParallelGatewayRole getParallelRole(String nodeId) {
        if (!StringUtils.hasText(nodeId)) {
            return null;
        }
        return parallelRoles.get(nodeId.trim());
    }

    /**
     * 根据 FORK 节点标识获取配对闭合的 JOIN 节点标识
     *
     * @param forkNodeId 分叉网关标识
     * @return 配对 JOIN 节点标识
     */
    public String getMatchingJoinNodeId(String forkNodeId) {
        if (!StringUtils.hasText(forkNodeId)) {
            return null;
        }
        return forkToJoin.get(forkNodeId.trim());
    }

    /**
     * 根据 JOIN 节点标识获取配对闭合的 FORK 节点标识
     *
     * @param joinNodeId 汇聚网关标识
     * @return 配对 FORK 节点标识
     */
    public String getMatchingForkNodeId(String joinNodeId) {
        if (!StringUtils.hasText(joinNodeId)) {
            return null;
        }
        return joinToFork.get(joinNodeId.trim());
    }

    /**
     * 获取进入指定节点时的外层并行作用域栈（由外到内的 FORK 节点标识列表）
     *
     * @param nodeId 节点标识
     * @return 只读作用域栈
     */
    public List<String> getEntryScopeStack(String nodeId) {
        if (!StringUtils.hasText(nodeId)) {
            return Collections.emptyList();
        }
        return entryScopeStacks.getOrDefault(nodeId.trim(), Collections.emptyList());
    }

    /**
     * 获取指定节点在静态拓扑序中的下标
     *
     * @param nodeId 节点标识
     * @return 拓扑序索引，不存在返回 -1
     */
    public int getTopoIndex(String nodeId) {
        if (!StringUtils.hasText(nodeId)) {
            return -1;
        }
        return topoIndex.getOrDefault(nodeId.trim(), -1);
    }

    /**
     * 计算指定节点的严格拓扑祖先集合（反向 BFS，不含节点自身）
     *
     * @param nodeId 目标节点标识
     * @return 祖先节点标识集合
     */
    public Set<String> getAncestors(String nodeId) {
        if (!StringUtils.hasText(nodeId) || !nodeMap.containsKey(nodeId.trim())) {
            return Collections.emptySet();
        }
        String origin = nodeId.trim();
        Set<String> ancestors = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(origin);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (WorkflowEdge edge : inEdges.getOrDefault(cur, Collections.emptyList())) {
                String prev = edge.getSourceNodeId().trim();
                if (!Objects.equals(prev, origin) && ancestors.add(prev)) {
                    queue.add(prev);
                }
            }
        }
        return Collections.unmodifiableSet(ancestors);
    }

    /**
     * 计算指定节点的严格拓扑后代集合（正向 BFS，不含节点自身）
     *
     * @param nodeId 源节点标识
     * @return 后代节点标识集合
     */
    public Set<String> getDescendants(String nodeId) {
        if (!StringUtils.hasText(nodeId) || !nodeMap.containsKey(nodeId.trim())) {
            return Collections.emptySet();
        }
        String origin = nodeId.trim();
        Set<String> descendants = new LinkedHashSet<>();
        Deque<String> queue = new ArrayDeque<>();
        queue.add(origin);
        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (WorkflowEdge edge : outEdges.getOrDefault(cur, Collections.emptyList())) {
                String next = edge.getTargetNodeId().trim();
                if (!Objects.equals(next, origin) && descendants.add(next)) {
                    queue.add(next);
                }
            }
        }
        return Collections.unmodifiableSet(descendants);
    }

    /**
     * 判断候选作用域栈是否为完整作用域栈的前缀
     *
     * @param prefix 候选前缀栈（如目标可退回节点的进栈）
     * @param full   当前作用域栈（如当前任务节点的进栈）
     * @return true 表示合法嵌套或同级作用域
     */
    public static boolean isPrefix(List<String> prefix, List<String> full) {
        List<String> safePrefix = prefix == null ? Collections.emptyList() : prefix;
        List<String> safeFull = full == null ? Collections.emptyList() : full;
        if (safePrefix.size() > safeFull.size()) {
            return false;
        }
        for (int i = 0; i < safePrefix.size(); i++) {
            if (!Objects.equals(safePrefix.get(i), safeFull.get(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 基于同源拓扑与审批历史状态，精确计算当前任务节点可退回的合法前置节点清单（按拓扑序升序）
     *
     * @param currentNodeId 当前任务所在节点标识
     * @param histories     流程实例历史轨迹
     * @return 合法可退回节点清单（保证与 {@code returnTask} 校验规则 100% 一致）
     */
    public List<ReturnableNodeVO> computeReturnableNodes(String currentNodeId, List<TaskHistory> histories) {
        if (!StringUtils.hasText(currentNodeId) || !nodeMap.containsKey(currentNodeId.trim())) {
            return Collections.emptyList();
        }
        String safeCurrentId = currentNodeId.trim();
        Set<String> activeVisitedNodes = rebuildActiveVisitedNodes(histories);
        Set<String> ancestors = getAncestors(safeCurrentId);
        List<String> currentStack = getEntryScopeStack(safeCurrentId);

        List<ReturnableNodeVO> result = new ArrayList<>();
        for (String candidateId : topoOrder) {
            WorkflowNode candidate = nodeMap.get(candidateId);
            if (candidate.getNodeType() != WorkflowNodeType.START
                    && candidate.getNodeType() != WorkflowNodeType.USER_TASK) {
                continue;
            }
            if (!ancestors.contains(candidateId)) {
                continue;
            }
            if (!activeVisitedNodes.contains(candidateId)) {
                continue;
            }
            // 数学等价约束：仅允许同并行分支内前置节点，或跨越当前 FORK 离开至外层前置节点/START；严禁跨 JOIN 反向退入已闭合并行块内部
            if (!isPrefix(getEntryScopeStack(candidateId), currentStack)) {
                continue;
            }
            result.add(ReturnableNodeVO.builder()
                    .nodeId(candidateId)
                    .nodeName(candidate.getNodeName())
                    .nodeType(candidate.getNodeType())
                    .build());
        }
        return result;
    }

    private Set<String> rebuildActiveVisitedNodes(List<TaskHistory> histories) {
        Set<String> activeVisited = new LinkedHashSet<>();
        activeVisited.add(startNodeId);
        if (CollectionUtils.isEmpty(histories)) {
            return activeVisited;
        }

        List<TaskHistory> ordered = histories.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(TaskHistory::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();

        for (TaskHistory history : ordered) {
            WorkflowActionType action = history.getActionType();
            if (action == null) {
                continue;
            }
            switch (action) {
                case START, RESUBMIT -> {
                    activeVisited.clear();
                    activeVisited.add(startNodeId);
                }
                case APPROVE, AUTO_PASS -> {
                    if (StringUtils.hasText(history.getNodeId())) {
                        String nodeId = history.getNodeId().trim();
                        if (nodeMap.containsKey(nodeId)) {
                            activeVisited.add(nodeId);
                        }
                    }
                }
                case RETURN -> {
                    String target = StringUtils.hasText(history.getTargetNodeId())
                            ? history.getTargetNodeId().trim()
                            : null;
                    if (target == null || Objects.equals(target, startNodeId)) {
                        activeVisited.clear();
                        activeVisited.add(startNodeId);
                    } else if (nodeMap.containsKey(target)) {
                        // 移除被退回的目标节点及其所有拓扑后代，确保局部退回不影响无关兄弟分支且屏蔽旧轮次已失效分支
                        activeVisited.remove(target);
                        activeVisited.removeAll(getDescendants(target));
                    }
                }
                default -> {
                    // 转办、改派、抄送等不改变已审批节点可达历史集合
                }
            }
        }
        return activeVisited;
    }
}
