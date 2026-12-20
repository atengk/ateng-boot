package io.github.atengk.boot.workflow;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.workflow.enums.AndSignRejectPolicy;
import io.github.atengk.boot.workflow.enums.AndSignThresholdType;
import io.github.atengk.boot.workflow.enums.AssigneeType;
import io.github.atengk.boot.workflow.enums.ConditionOperator;
import io.github.atengk.boot.workflow.enums.ExecutionTokenStatus;
import io.github.atengk.boot.workflow.enums.ParallelGatewayRole;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WithdrawPolicy;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import io.github.atengk.boot.workflow.model.domain.ExecutionToken;
import io.github.atengk.boot.workflow.model.domain.WorkflowTask;
import io.github.atengk.boot.workflow.model.graph.AndSignConfig;
import io.github.atengk.boot.workflow.model.graph.AssigneeConfig;
import io.github.atengk.boot.workflow.model.graph.ConditionGroup;
import io.github.atengk.boot.workflow.model.graph.ConditionRule;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.ProcessPolicy;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import io.github.atengk.boot.workflow.model.request.ApproveTaskRequest;
import io.github.atengk.boot.workflow.model.request.CcRecordQuery;
import io.github.atengk.boot.workflow.model.request.RejectTaskRequest;
import io.github.atengk.boot.workflow.model.request.ReturnTaskRequest;
import io.github.atengk.boot.workflow.model.request.SaveProcessDefinitionRequest;
import io.github.atengk.boot.workflow.model.request.StartProcessRequest;
import io.github.atengk.boot.workflow.model.request.WithdrawProcessRequest;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;
import io.github.atengk.boot.workflow.model.vo.ProcessInstanceVO;
import io.github.atengk.boot.workflow.model.vo.WorkflowEvent;
import io.github.atengk.boot.workflow.model.vo.WorkflowTaskVO;
import io.github.atengk.boot.workflow.properties.WorkflowProperties;
import io.github.atengk.boot.workflow.repository.memory.InMemoryCcRecordRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryExecutionTokenRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessDefinitionVersionRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryProcessInstanceRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryTaskHistoryRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowStore;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowTaskRepository;
import io.github.atengk.boot.workflow.repository.memory.InMemoryWorkflowTransactionExecutor;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowOperatorProvider;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowTenantProvider;
import io.github.atengk.boot.workflow.spi.LocalWorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.WorkflowServiceTaskHandler;
import io.github.atengk.boot.workflow.template.WorkflowTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 并行网关（单层与嵌套 Fork-Join）及会签（AND_SIGN）阈值与否决策略单元测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class WorkflowParallelAndAndSignTest {

    private InMemoryExecutionTokenRepository tokenRepository;
    private InMemoryWorkflowTaskRepository taskRepository;
    private WorkflowTemplate template;
    private List<WorkflowEvent> capturedEvents;

    @BeforeEach
    void setUp() {
        capturedEvents = new ArrayList<>();
        WorkflowProperties props = new WorkflowProperties();
        InMemoryWorkflowStore store = new InMemoryWorkflowStore(2000);
        this.tokenRepository = new InMemoryExecutionTokenRepository(store);
        this.taskRepository = new InMemoryWorkflowTaskRepository(store);

        WorkflowServiceTaskHandler auditVarHandler = new WorkflowServiceTaskHandler() {
            @Override
            public String getHandlerKey() {
                return "markBranchPassed";
            }

            @Override
            public Map<String, Object> execute(io.github.atengk.boot.workflow.spi.ServiceTaskContext context) {
                return Map.of("branchServiceDone", true);
            }
        };

        template = new WorkflowTemplate(
                props,
                new InMemoryProcessDefinitionRepository(store),
                new InMemoryProcessDefinitionVersionRepository(store),
                new InMemoryProcessInstanceRepository(store),
                tokenRepository,
                taskRepository,
                new InMemoryTaskHistoryRepository(store),
                new InMemoryCcRecordRepository(store),
                new DefaultWorkflowTenantProvider(),
                new DefaultWorkflowOperatorProvider(),
                Collections.emptyList(),
                null,
                List.of(auditVarHandler),
                capturedEvents::add,
                new LocalWorkflowLockProvider(),
                new InMemoryWorkflowTransactionExecutor(store),
                null,
                Clock.systemDefaultZone()
        );

        TenantContextHolder.setTenantId("t1");
        UserContextHolder.set("admin");
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        UserContextHolder.clear();
    }

    @Test
    void shouldCoordinateSingleLayerAndNestedParallelForkJoinWithoutDuplicates() {
        ProcessGraph nestedGraph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("fork1").nodeName("主分叉").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("fork2").nodeName("子分叉").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("innerA1").nodeName("内分支A1").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("uA1")).build(),
                        WorkflowNode.builder().nodeId("innerA2").nodeName("内分支A2").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("uA2")).build(),
                        WorkflowNode.builder().nodeId("join2").nodeName("子汇聚").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("branchB_gw").nodeName("B条件路由").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder().nodeId("branchB_task").nodeName("B人工").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("uB1")).build(),
                        WorkflowNode.builder().nodeId("branchB_cc").nodeName("B自动抄送").nodeType(WorkflowNodeType.CC_TASK)
                                .assigneeConfig(users("cc_user")).build(),
                        WorkflowNode.builder().nodeId("branchB_svc").nodeName("B自动节点").nodeType(WorkflowNodeType.SERVICE_TASK)
                                .handlerKey("markBranchPassed").build(),
                        WorkflowNode.builder().nodeId("join1").nodeName("主汇聚").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("finalUser").nodeName("终审").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("boss")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "fork1"),
                        edge("e2", "fork1", "fork2"),
                        edge("e3", "fork1", "branchB_gw"),
                        edge("e4", "fork2", "innerA1"),
                        edge("e5", "fork2", "innerA2"),
                        edge("e6", "innerA1", "join2"),
                        edge("e7", "innerA2", "join2"),
                        edge("e8", "join2", "join1"),
                        WorkflowEdge.builder().edgeId("e9").sourceNodeId("branchB_gw").targetNodeId("branchB_task")
                                .priority(1)
                                .conditionGroup(ConditionGroup.builder().rules(List.of(
                                        ConditionRule.builder().fieldPath("form.needB").operator(ConditionOperator.EQ).value(true).build()
                                )).build()).build(),
                        WorkflowEdge.builder().edgeId("e10").sourceNodeId("branchB_gw").targetNodeId("branchB_cc")
                                .defaultEdge(true).build(),
                        edge("e11", "branchB_task", "join1"),
                        edge("e12", "branchB_cc", "branchB_svc"),
                        edge("e13", "branchB_svc", "join1"),
                        edge("e14", "join1", "finalUser"),
                        edge("e15", "finalUser", "end")
                ))
                .build();

        template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("nested_parallel")
                .name("嵌套并行审批")
                .graph(nestedGraph)
                .build());
        template.publishDefinition("nested_parallel");

        // B 支走默认分支（CC_TASK -> SERVICE_TASK -> JOIN1 自动到达主汇聚等待），A 支进入 innerA1 & innerA2
        UserContextHolder.set("starter");
        ProcessInstanceVO instance = template.startProcess(StartProcessRequest.builder()
                .processKey("nested_parallel")
                .formData(Map.of("needB", false))
                .build());
        assertThat(instance.getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
        assertThat(instance.getVariables()).containsEntry("branchServiceDone", true);
        CcRecordQuery ccQuery = new CcRecordQuery();
        ccQuery.setReceiverId("cc_user");
        assertThat(template.pageCcRecords(ccQuery).getTotal()).isEqualTo(1L);

        // innerA1 与 innerA2 待办同时生成，终审 boss 尚未生成
        WorkflowTaskVO innerA1Task = singleTodo(instance.getId(), "uA1");
        WorkflowTaskVO innerA2Task = singleTodo(instance.getId(), "uA2");
        assertThat(taskRepository.listPendingByInstanceId("t1", instance.getId())).hasSize(2);

        // innerA1 批准后到达 join2 等待 innerA2，主汇聚与终审仍未触发
        UserContextHolder.set("uA1");
        template.approveTask(ApproveTaskRequest.builder().taskId(innerA1Task.getId()).build());
        assertThat(taskRepository.listPendingByNodeId("t1", instance.getId(), "finalUser")).isEmpty();

        // innerA2 批准后触发 join2 收敛，随后触发 join1 收敛并唯一派发 finalUser
        UserContextHolder.set("uA2");
        template.approveTask(ApproveTaskRequest.builder().taskId(innerA2Task.getId()).build());
        List<WorkflowTask> pendingAfterJoin = taskRepository.listPendingByInstanceId("t1", instance.getId());
        assertThat(pendingAfterJoin).hasSize(1);
        assertThat(pendingAfterJoin.get(0).getNodeId()).isEqualTo("finalUser");

        // 终审通过，全部令牌关闭
        UserContextHolder.set("boss");
        ProcessInstanceVO finished = template.approveTask(ApproveTaskRequest.builder().taskId(pendingAfterJoin.get(0).getId()).build());
        assertThat(finished.getStatus()).isEqualTo(ProcessInstanceStatus.APPROVED);
        assertThat(tokenRepository.listOpenByInstanceId("t1", instance.getId())).isEmpty();
    }

    @Test
    void shouldCancelAllSiblingTokensAndTasksWhenParallelBranchRejectedOrWithdrawn() {
        ProcessGraph parallelGraph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("fork").nodeName("分叉").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("taskA").nodeName("A审").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("uA")).build(),
                        WorkflowNode.builder().nodeId("taskB").nodeName("B审").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("uB")).build(),
                        WorkflowNode.builder().nodeId("join").nodeName("汇聚").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "fork"),
                        edge("e2", "fork", "taskA"),
                        edge("e3", "fork", "taskB"),
                        edge("e4", "taskA", "join"),
                        edge("e5", "taskB", "join"),
                        edge("e6", "join", "end")
                ))
                .build();

        template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("parallel_cancel")
                .name("并行中止测试")
                .policy(ProcessPolicy.builder().withdrawPolicy(WithdrawPolicy.BEFORE_FIRST_APPROVAL).build())
                .graph(parallelGraph)
                .build());
        template.publishDefinition("parallel_cancel");

        UserContextHolder.set("starter");
        ProcessInstanceVO inst1 = template.startProcess(StartProcessRequest.builder().processKey("parallel_cancel").build());
        WorkflowTaskVO taskA1 = singleTodo(inst1.getId(), "uA");

        UserContextHolder.set("uA");
        ProcessInstanceVO rejected = template.rejectTask(RejectTaskRequest.builder().taskId(taskA1.getId()).comment("不通过").build());
        assertThat(rejected.getStatus()).isEqualTo(ProcessInstanceStatus.REJECTED);
        assertThat(taskRepository.listPendingByInstanceId("t1", inst1.getId())).isEmpty();
        assertThat(tokenRepository.listOpenByInstanceId("t1", inst1.getId())).isEmpty();
        assertThat(taskRepository.listByInstanceId("t1", inst1.getId()))
                .anySatisfy(t -> assertThat(t.getStatus()).isEqualTo(WorkflowTaskStatus.CANCELLED));

        UserContextHolder.set("starter");
        ProcessInstanceVO inst2 = template.startProcess(StartProcessRequest.builder().processKey("parallel_cancel").build());
        ProcessInstanceVO withdrawn = template.withdraw(WithdrawProcessRequest.builder().instanceId(inst2.getId()).comment("撤回").build());
        assertThat(withdrawn.getStatus()).isEqualTo(ProcessInstanceStatus.WITHDRAWN);
        assertThat(taskRepository.listPendingByInstanceId("t1", inst2.getId())).isEmpty();
        assertThat(tokenRepository.listOpenByInstanceId("t1", inst2.getId())).isEmpty();
    }

    @Test
    void shouldSupportAndSignThresholdsAllPercentageAndCountClamping() {
        // 1. ALL 全票通过
        publishSingleAndSign("and_all", List.of("u1", "u2", "u3"),
                AndSignConfig.builder().thresholdType(AndSignThresholdType.ALL).build());
        UserContextHolder.set("starter");
        ProcessInstanceVO allInst = template.startProcess(StartProcessRequest.builder().processKey("and_all").build());
        for (String u : List.of("u1", "u2")) {
            UserContextHolder.set(u);
            assertThat(template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(allInst.getId(), u).getId()).build())
                    .getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
        }
        UserContextHolder.set("u3");
        assertThat(template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(allInst.getId(), "u3").getId()).build())
                .getStatus()).isEqualTo(ProcessInstanceStatus.APPROVED);

        // 2. PERCENTAGE 向上取整（5人 50% -> ceil(2.5) = 3票短路并取消其余2人）
        publishSingleAndSign("and_pct", List.of("u1", "u2", "u3", "u4", "u5"),
                AndSignConfig.builder().thresholdType(AndSignThresholdType.PERCENTAGE).thresholdValue(50).build());
        UserContextHolder.set("starter");
        ProcessInstanceVO pctInst = template.startProcess(StartProcessRequest.builder().processKey("and_pct").build());
        for (String u : List.of("u1", "u2")) {
            UserContextHolder.set(u);
            assertThat(template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(pctInst.getId(), u).getId()).build())
                    .getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
        }
        UserContextHolder.set("u3");
        ProcessInstanceVO pctDone = template.approveTask(ApproveTaskRequest.builder()
                .taskId(singleTodo(pctInst.getId(), "u3").getId()).build());
        assertThat(pctDone.getStatus()).isEqualTo(ProcessInstanceStatus.APPROVED);
        assertThat(taskRepository.listByInstanceId("t1", pctInst.getId()).stream()
                .filter(t -> t.getStatus() == WorkflowTaskStatus.CANCELLED)).hasSize(2);

        // 3. COUNT 阈值大于实际人数时钳位为实际人数（2人 COUNT=5 -> 需要2票）
        publishSingleAndSign("and_clamp", List.of("u1", "u2"),
                AndSignConfig.builder().thresholdType(AndSignThresholdType.COUNT).thresholdValue(5).build());
        UserContextHolder.set("starter");
        ProcessInstanceVO clampInst = template.startProcess(StartProcessRequest.builder().processKey("and_clamp").build());
        UserContextHolder.set("u1");
        assertThat(template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(clampInst.getId(), "u1").getId()).build())
                .getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
        UserContextHolder.set("u2");
        assertThat(template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(clampInst.getId(), "u2").getId()).build())
                .getStatus()).isEqualTo(ProcessInstanceStatus.APPROVED);
    }

    @Test
    void shouldApplyImpossibleToPassAndAnyRejectAndCancelSiblingsOnReturn() {
        // 1. IMPOSSIBLE_TO_PASS（3人需2票）
        publishSingleAndSign("and_imp", List.of("u1", "u2", "u3"),
                AndSignConfig.builder()
                        .thresholdType(AndSignThresholdType.COUNT)
                        .thresholdValue(2)
                        .rejectPolicy(AndSignRejectPolicy.IMPOSSIBLE_TO_PASS)
                        .build());

        // 1人否决尚余2待办（0+2 >= 2），流程继续保持 RUNNING；第2人否决后（0+1 < 2）立即终止并取消第3人待办
        UserContextHolder.set("starter");
        ProcessInstanceVO inst1 = template.startProcess(StartProcessRequest.builder().processKey("and_imp").build());
        UserContextHolder.set("u1");
        assertThat(template.rejectTask(RejectTaskRequest.builder().taskId(singleTodo(inst1.getId(), "u1").getId()).build())
                .getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
        UserContextHolder.set("u2");
        assertThat(template.rejectTask(RejectTaskRequest.builder().taskId(singleTodo(inst1.getId(), "u2").getId()).build())
                .getStatus()).isEqualTo(ProcessInstanceStatus.REJECTED);
        assertThat(taskRepository.listByInstanceId("t1", inst1.getId()).stream()
                .filter(t -> t.getStatus() == WorkflowTaskStatus.CANCELLED)).hasSize(1);

        // 若 u1 拒绝、u2 同意、u3 同意，则仍可通过
        UserContextHolder.set("starter");
        ProcessInstanceVO inst2 = template.startProcess(StartProcessRequest.builder().processKey("and_imp").build());
        UserContextHolder.set("u1");
        assertThat(template.rejectTask(RejectTaskRequest.builder().taskId(singleTodo(inst2.getId(), "u1").getId()).build())
                .getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
        UserContextHolder.set("u2");
        assertThat(template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst2.getId(), "u2").getId()).build())
                .getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
        UserContextHolder.set("u3");
        assertThat(template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst2.getId(), "u3").getId()).build())
                .getStatus()).isEqualTo(ProcessInstanceStatus.APPROVED);

        // 2. ANY_REJECT 首张驳回即终止并取消剩余待办
        publishSingleAndSign("and_any", List.of("u1", "u2", "u3"),
                AndSignConfig.builder()
                        .thresholdType(AndSignThresholdType.COUNT)
                        .thresholdValue(2)
                        .rejectPolicy(AndSignRejectPolicy.ANY_REJECT)
                        .build());
        UserContextHolder.set("starter");
        ProcessInstanceVO inst3 = template.startProcess(StartProcessRequest.builder().processKey("and_any").build());
        UserContextHolder.set("u1");
        assertThat(template.rejectTask(RejectTaskRequest.builder().taskId(singleTodo(inst3.getId(), "u1").getId()).build())
                .getStatus()).isEqualTo(ProcessInstanceStatus.REJECTED);
        assertThat(taskRepository.listByInstanceId("t1", inst3.getId()).stream()
                .filter(t -> t.getStatus() == WorkflowTaskStatus.CANCELLED)).hasSize(2);

        // 3. 会签单人退回取消本节点其余待办
        UserContextHolder.set("starter");
        ProcessInstanceVO inst4 = template.startProcess(StartProcessRequest.builder().processKey("and_imp").build());
        UserContextHolder.set("u2");
        ProcessInstanceVO returned = template.returnTask(ReturnTaskRequest.builder()
                .taskId(singleTodo(inst4.getId(), "u2").getId())
                .targetNodeId("start")
                .comment("退回修改")
                .build());
        assertThat(returned.getStatus()).isEqualTo(ProcessInstanceStatus.RETURNED);
        assertThat(taskRepository.listPendingByInstanceId("t1", inst4.getId())).isEmpty();
        assertThat(tokenRepository.listOpenByInstanceId("t1", inst4.getId()).stream()
                .map(ExecutionToken::getStatus)).isEmpty();
    }

    private void publishSingleAndSign(String key, List<String> assignees, AndSignConfig config) {
        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("signNode").nodeName("会签审批").nodeType(WorkflowNodeType.USER_TASK)
                                .signType(SignType.AND_SIGN)
                                .andSignConfig(config)
                                .assigneeConfig(AssigneeConfig.builder().type(AssigneeType.USERS).values(assignees).build())
                                .build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "signNode"),
                        edge("e2", "signNode", "end")
                ))
                .build();
        template.saveDraft(SaveProcessDefinitionRequest.builder().processKey(key).name(key).graph(graph).build());
        template.publishDefinition(key);
    }

    private WorkflowTaskVO singleTodo(Long instanceId, String assigneeId) {
        WorkflowTaskQuery query = new WorkflowTaskQuery();
        query.setInstanceId(instanceId);
        query.setAssigneeId(assigneeId);
        PageResult<WorkflowTaskVO> page = template.pageTodoTasks(query);
        assertThat(page.getRecords()).hasSize(1);
        return page.getRecords().get(0);
    }

    private static AssigneeConfig users(String... ids) {
        return AssigneeConfig.builder().type(AssigneeType.USERS).values(List.of(ids)).build();
    }

    private static WorkflowEdge edge(String id, String src, String tgt) {
        return WorkflowEdge.builder().edgeId(id).sourceNodeId(src).targetNodeId(tgt).build();
    }
}
