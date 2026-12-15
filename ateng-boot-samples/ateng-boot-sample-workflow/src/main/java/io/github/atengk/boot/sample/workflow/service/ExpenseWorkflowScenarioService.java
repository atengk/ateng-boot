package io.github.atengk.boot.sample.workflow.service;

import io.github.atengk.boot.sample.workflow.config.BudgetComplianceServiceTaskHandler;
import io.github.atengk.boot.sample.workflow.vo.ExpenseFlowBootstrapVO;
import io.github.atengk.boot.sample.workflow.vo.WorkflowMetricsSnapshotVO;
import io.github.atengk.boot.workflow.enums.AndSignRejectPolicy;
import io.github.atengk.boot.workflow.enums.AndSignThresholdType;
import io.github.atengk.boot.workflow.enums.AssigneeType;
import io.github.atengk.boot.workflow.enums.ConditionLogic;
import io.github.atengk.boot.workflow.enums.ConditionOperator;
import io.github.atengk.boot.workflow.enums.EmptyAssigneePolicy;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.ParallelGatewayRole;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WithdrawPolicy;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.metrics.WorkflowMetrics;
import io.github.atengk.boot.workflow.model.graph.AndSignConfig;
import io.github.atengk.boot.workflow.model.graph.AssigneeConfig;
import io.github.atengk.boot.workflow.model.graph.ConditionGroup;
import io.github.atengk.boot.workflow.model.graph.ConditionRule;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.ProcessPolicy;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import io.github.atengk.boot.workflow.model.request.SaveProcessDefinitionRequest;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVersionVO;
import io.github.atengk.boot.workflow.template.WorkflowTemplate;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 企业费用报销审批业务场景服务
 * <p>
 * 负责构建兼具自动预算检查、排他条件网关、并行财务/法务会签、多级阈值表决、
 * 节点字段权限矩阵及抄送归档的完整费用报销审批模板，并聚合低基数监控指标视图。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Service
@RequiredArgsConstructor
public class ExpenseWorkflowScenarioService {

    /**
     * 示例预设费用报销流程唯一编码
     */
    public static final String EXPENSE_PROCESS_KEY = "expense_reimbursement";

    private final WorkflowTemplate workflowTemplate;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    /**
     * 一键保存费用报销审批草稿并发布为不可变版本快照
     *
     * @return 主模板与最新版本快照视图
     */
    public ExpenseFlowBootstrapVO bootstrapExpenseDefinition() {
        SaveProcessDefinitionRequest draftRequest = buildExpenseDefinitionRequest();
        workflowTemplate.saveDraft(draftRequest);
        ProcessDefinitionVersionVO publishedVersion = workflowTemplate.publishDefinition(EXPENSE_PROCESS_KEY);
        ProcessDefinitionVO definition = workflowTemplate.getDefinitionByKey(EXPENSE_PROCESS_KEY);
        return ExpenseFlowBootstrapVO.builder()
                .definition(definition)
                .publishedVersion(publishedVersion)
                .build();
    }

    /**
     * 构建完整企业费用报销审批流定义模型
     *
     * @return 保存草稿请求对象
     */
    public SaveProcessDefinitionRequest buildExpenseDefinitionRequest() {
        ProcessGraph graph = buildExpenseProcessGraph();
        Map<String, Object> formSchema = buildExpenseFormSchema();
        Map<String, Map<String, FieldPermission>> fieldPermissions = buildExpenseFieldPermissions();
        ProcessPolicy policy = ProcessPolicy.builder()
                .withdrawPolicy(WithdrawPolicy.BEFORE_FIRST_APPROVAL)
                .preventDuplicateActiveBusinessKey(Boolean.TRUE)
                .build();

        return SaveProcessDefinitionRequest.builder()
                .processKey(EXPENSE_PROCESS_KEY)
                .name("企业费用报销审批流")
                .category("FINANCE_EXPENSE")
                .graph(graph)
                .formSchema(formSchema)
                .fieldPermissions(fieldPermissions)
                .policy(policy)
                .build();
    }

    /**
     * 读取容器内低基数 Micrometer 工作流指标快照
     *
     * @return 工作流指标摘要视图
     */
    public WorkflowMetricsSnapshotVO buildMetricsSnapshot() {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return WorkflowMetricsSnapshotVO.builder()
                    .meterRegistryPresent(false)
                    .build();
        }

        double started = sumCounters(registry.find(WorkflowMetrics.INSTANCES_STARTED_METRIC).counters());
        double lockConflicts = sumCounters(registry.find(WorkflowMetrics.LOCK_CONFLICTS_METRIC).counters());

        Map<String, Double> completedByStatus = new LinkedHashMap<>();
        for (Counter counter : registry.find(WorkflowMetrics.INSTANCES_COMPLETED_METRIC).counters()) {
            String status = counter.getId().getTag(WorkflowMetrics.TAG_STATUS);
            if (status != null) {
                completedByStatus.merge(status, counter.count(), Double::sum);
            }
        }

        Map<String, Double> actionsByType = new LinkedHashMap<>();
        for (Counter counter : registry.find(WorkflowMetrics.TASK_ACTIONS_METRIC).counters()) {
            String action = counter.getId().getTag(WorkflowMetrics.TAG_ACTION);
            if (action != null) {
                actionsByType.merge(action, counter.count(), Double::sum);
            }
        }

        return WorkflowMetricsSnapshotVO.builder()
                .meterRegistryPresent(true)
                .instancesStarted(started)
                .lockConflicts(lockConflicts)
                .completedByStatus(completedByStatus)
                .actionsByType(actionsByType)
                .build();
    }

    private static double sumCounters(Collection<Counter> counters) {
        double total = 0D;
        for (Counter counter : counters) {
            total += counter.count();
        }
        return total;
    }

    private ProcessGraph buildExpenseProcessGraph() {
        List<WorkflowNode> nodes = List.of(
                WorkflowNode.builder()
                        .nodeId("start")
                        .nodeName("发起报销申请")
                        .nodeType(WorkflowNodeType.START)
                        .build(),
                WorkflowNode.builder()
                        .nodeId("budget_check")
                        .nodeName("预算与风控自动核验")
                        .nodeType(WorkflowNodeType.SERVICE_TASK)
                        .handlerKey(BudgetComplianceServiceTaskHandler.HANDLER_KEY)
                        .build(),
                WorkflowNode.builder()
                        .nodeId("dept_approve")
                        .nodeName("部门主管审批")
                        .nodeType(WorkflowNodeType.USER_TASK)
                        .signType(SignType.SINGLE)
                        .assigneeConfig(AssigneeConfig.builder()
                                .type(AssigneeType.DEPT_LEADER)
                                .level(1)
                                .build())
                        .emptyAssigneePolicy(EmptyAssigneePolicy.FALLBACK_ASSIGNEE)
                        .fallbackAssignees(List.of("mgr_zhang"))
                        .build(),
                WorkflowNode.builder()
                        .nodeId("amount_gateway")
                        .nodeName("报销金额分流网关")
                        .nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY)
                        .build(),
                WorkflowNode.builder()
                        .nodeId("parallel_fork")
                        .nodeName("高额并审分叉")
                        .nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                        .gatewayRole(ParallelGatewayRole.FORK)
                        .build(),
                WorkflowNode.builder()
                        .nodeId("finance_review")
                        .nodeName("财务专员复核")
                        .nodeType(WorkflowNodeType.USER_TASK)
                        .signType(SignType.SINGLE)
                        .assigneeConfig(AssigneeConfig.builder()
                                .type(AssigneeType.USERS)
                                .values(List.of("fin_li"))
                                .build())
                        .build(),
                WorkflowNode.builder()
                        .nodeId("legal_review")
                        .nodeName("法务合规审核")
                        .nodeType(WorkflowNodeType.USER_TASK)
                        .signType(SignType.SINGLE)
                        .assigneeConfig(AssigneeConfig.builder()
                                .type(AssigneeType.ROLES)
                                .values(List.of("LEGAL_COUNSEL"))
                                .build())
                        .build(),
                WorkflowNode.builder()
                        .nodeId("parallel_join")
                        .nodeName("高额并审汇聚")
                        .nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                        .gatewayRole(ParallelGatewayRole.JOIN)
                        .build(),
                WorkflowNode.builder()
                        .nodeId("committee_sign")
                        .nodeName("高管委员会会签（3人过2票短路）")
                        .nodeType(WorkflowNodeType.USER_TASK)
                        .signType(SignType.AND_SIGN)
                        .andSignConfig(AndSignConfig.builder()
                                .thresholdType(AndSignThresholdType.COUNT)
                                .thresholdValue(2)
                                .rejectPolicy(AndSignRejectPolicy.IMPOSSIBLE_TO_PASS)
                                .build())
                        .assigneeConfig(AssigneeConfig.builder()
                                .type(AssigneeType.ROLES)
                                .values(List.of("EXEC_COMMITTEE"))
                                .build())
                        .build(),
                WorkflowNode.builder()
                        .nodeId("finance_fast_audit")
                        .nodeName("常规财务或签快审")
                        .nodeType(WorkflowNodeType.USER_TASK)
                        .signType(SignType.OR_SIGN)
                        .assigneeConfig(AssigneeConfig.builder()
                                .type(AssigneeType.ROLES)
                                .values(List.of("FINANCE_AUDIT"))
                                .build())
                        .build(),
                WorkflowNode.builder()
                        .nodeId("cc_archive")
                        .nodeName("审计归档知会")
                        .nodeType(WorkflowNodeType.CC_TASK)
                        .assigneeConfig(AssigneeConfig.builder()
                                .type(AssigneeType.USERS)
                                .values(List.of("audit_archiver"))
                                .build())
                        .build(),
                WorkflowNode.builder()
                        .nodeId("end_approved")
                        .nodeName("报销审批通过归档")
                        .nodeType(WorkflowNodeType.END)
                        .endStatus(ProcessInstanceStatus.APPROVED)
                        .build()
        );

        ConditionGroup highAmountCondition = ConditionGroup.builder()
                .logic(ConditionLogic.AND)
                .rules(List.of(
                        ConditionRule.builder()
                                .fieldPath("form.amount")
                                .operator(ConditionOperator.GE)
                                .value(10000)
                                .build(),
                        ConditionRule.builder()
                                .fieldPath("vars.riskLevel")
                                .operator(ConditionOperator.EQ)
                                .value("HIGH")
                                .build()
                ))
                .build();

        List<WorkflowEdge> edges = List.of(
                edge("e1", "start", "budget_check"),
                edge("e2", "budget_check", "dept_approve"),
                edge("e3", "dept_approve", "amount_gateway"),
                WorkflowEdge.builder()
                        .edgeId("e_high_amount")
                        .edgeName("高额费用 (>=10000)")
                        .sourceNodeId("amount_gateway")
                        .targetNodeId("parallel_fork")
                        .priority(10)
                        .defaultEdge(Boolean.FALSE)
                        .conditionGroup(highAmountCondition)
                        .properties(Map.of(
                                "pointsList", List.of(Map.of("x", 320, "y", 180), Map.of("x", 480, "y", 120)),
                                "labelOffset", Map.of("dx", 12, "dy", -8)
                        ))
                        .build(),
                WorkflowEdge.builder()
                        .edgeId("e_normal_default")
                        .edgeName("常规费用默认快审通道")
                        .sourceNodeId("amount_gateway")
                        .targetNodeId("finance_fast_audit")
                        .priority(100)
                        .defaultEdge(Boolean.TRUE)
                        .properties(Map.of(
                                "pointsList", List.of(Map.of("x", 320, "y", 180), Map.of("x", 480, "y", 260)),
                                "labelOffset", Map.of("dx", 12, "dy", 10)
                        ))
                        .build(),
                edge("e_fork_fin", "parallel_fork", "finance_review"),
                edge("e_fork_legal", "parallel_fork", "legal_review"),
                edge("e_fin_join", "finance_review", "parallel_join"),
                edge("e_legal_join", "legal_review", "parallel_join"),
                edge("e_join_comm", "parallel_join", "committee_sign"),
                edge("e_comm_cc", "committee_sign", "cc_archive"),
                edge("e_fast_cc", "finance_fast_audit", "cc_archive"),
                edge("e_cc_end", "cc_archive", "end_approved")
        );

        return ProcessGraph.builder()
                .nodes(nodes)
                .edges(edges)
                .build();
    }

    private static WorkflowEdge edge(String edgeId, String source, String target) {
        return WorkflowEdge.builder()
                .edgeId(edgeId)
                .sourceNodeId(source)
                .targetNodeId(target)
                .build();
    }

    private static Map<String, Object> buildExpenseFormSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("amount", Map.of("type", "number", "title", "报销金额(元)"));
        props.put("dept", Map.of("type", "string", "title", "申请部门"));
        props.put("reason", Map.of("type", "string", "title", "报销事由"));
        props.put("deptRemark", Map.of("type", "string", "title", "部门主管意见"));
        props.put("financeRemark", Map.of("type", "string", "title", "财务审核意见"));
        props.put("legalRemark", Map.of("type", "string", "title", "法务审核意见"));
        props.put("committeeRemark", Map.of("type", "string", "title", "高管会签意见"));
        props.put("items", Map.of(
                "type", "array",
                "title", "报销费用明细表",
                "items", Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "itemName", Map.of("type", "string", "title", "费用项名称"),
                                "unitPrice", Map.of("type", "number", "title", "单价(元)"),
                                "amount", Map.of("type", "number", "title", "小计金额(元)"),
                                "internalCostNote", Map.of("type", "string", "title", "财务内部成本注记"),
                                "auditMemo", Map.of("type", "string", "title", "审批核实备注")
                        )
                )
        ));

        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        return schema;
    }

    private static Map<String, Map<String, FieldPermission>> buildExpenseFieldPermissions() {
        Map<String, Map<String, FieldPermission>> matrix = new LinkedHashMap<>();
        matrix.put("start", Map.of(
                "amount", FieldPermission.REQUIRED,
                "dept", FieldPermission.REQUIRED,
                "reason", FieldPermission.REQUIRED,
                "financeRemark", FieldPermission.HIDDEN,
                "items.amount", FieldPermission.REQUIRED,
                "items.internalCostNote", FieldPermission.HIDDEN
        ));
        matrix.put("dept_approve", Map.of(
                "amount", FieldPermission.READONLY,
                "dept", FieldPermission.READONLY,
                "reason", FieldPermission.READONLY,
                "deptRemark", FieldPermission.EDITABLE,
                "financeRemark", FieldPermission.HIDDEN,
                "items.unitPrice", FieldPermission.READONLY,
                "items.amount", FieldPermission.REQUIRED,
                "items.internalCostNote", FieldPermission.HIDDEN,
                "items.auditMemo", FieldPermission.EDITABLE
        ));
        matrix.put("finance_review", Map.of(
                "amount", FieldPermission.READONLY,
                "financeRemark", FieldPermission.REQUIRED,
                "items.unitPrice", FieldPermission.READONLY,
                "items.amount", FieldPermission.REQUIRED,
                "items.internalCostNote", FieldPermission.EDITABLE
        ));
        matrix.put("finance_fast_audit", Map.of(
                "amount", FieldPermission.READONLY,
                "financeRemark", FieldPermission.REQUIRED,
                "items.unitPrice", FieldPermission.READONLY,
                "items.amount", FieldPermission.REQUIRED,
                "items.internalCostNote", FieldPermission.EDITABLE
        ));
        matrix.put("legal_review", Map.of(
                "amount", FieldPermission.READONLY,
                "legalRemark", FieldPermission.EDITABLE,
                "items.unitPrice", FieldPermission.READONLY,
                "items.internalCostNote", FieldPermission.HIDDEN
        ));
        matrix.put("committee_sign", Map.of(
                "amount", FieldPermission.READONLY,
                "committeeRemark", FieldPermission.EDITABLE,
                "financeRemark", FieldPermission.HIDDEN,
                "items.unitPrice", FieldPermission.READONLY,
                "items.internalCostNote", FieldPermission.HIDDEN
        ));
        return matrix;
    }
}
