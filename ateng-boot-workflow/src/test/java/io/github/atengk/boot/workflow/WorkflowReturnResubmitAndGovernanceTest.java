package io.github.atengk.boot.workflow;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.workflow.enums.AndSignThresholdType;
import io.github.atengk.boot.workflow.enums.AssigneeType;
import io.github.atengk.boot.workflow.enums.ConditionOperator;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.ParallelGatewayRole;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WithdrawPolicy;
import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import io.github.atengk.boot.workflow.event.ProcessResubmittedEvent;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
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
import io.github.atengk.boot.workflow.model.request.ReassignTaskRequest;
import io.github.atengk.boot.workflow.model.request.ResubmitProcessRequest;
import io.github.atengk.boot.workflow.model.request.ReturnTaskRequest;
import io.github.atengk.boot.workflow.model.request.SaveProcessDefinitionRequest;
import io.github.atengk.boot.workflow.model.request.StartProcessRequest;
import io.github.atengk.boot.workflow.model.request.TerminateInstanceRequest;
import io.github.atengk.boot.workflow.model.request.TransferTaskRequest;
import io.github.atengk.boot.workflow.model.request.WithdrawProcessRequest;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;
import io.github.atengk.boot.workflow.model.vo.ProcessInstanceVO;
import io.github.atengk.boot.workflow.model.vo.ReturnableNodeVO;
import io.github.atengk.boot.workflow.model.vo.TaskHistoryVO;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 退回重提状态机、同源可退回节点、转办、撤回三策略与管理员特权运维单元测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
class WorkflowReturnResubmitAndGovernanceTest {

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
                Collections.emptyList(),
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
    void shouldReturnToStartResubmitWithFieldPermissionAndReRouteToNewBranch() {
        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("gw").nodeName("金额网关").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder().nodeId("highTask").nodeName("总裁审批").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("ceo")).build(),
                        WorkflowNode.builder().nodeId("lowTask").nodeName("主管审批").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("mgr")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "gw"),
                        WorkflowEdge.builder().edgeId("e2").sourceNodeId("gw").targetNodeId("highTask").priority(1)
                                .conditionGroup(ConditionGroup.builder().rules(List.of(
                                        ConditionRule.builder().fieldPath("form.amount").operator(ConditionOperator.GT).value(1000).build()
                                )).build()).build(),
                        WorkflowEdge.builder().edgeId("e3").sourceNodeId("gw").targetNodeId("lowTask").defaultEdge(true).build(),
                        edge("e4", "highTask", "end"),
                        edge("e5", "lowTask", "end")
                ))
                .build();

        Map<String, Map<String, FieldPermission>> perms = Map.of(
                "start", Map.of(
                        "amount", FieldPermission.REQUIRED,
                        "fixedTag", FieldPermission.READONLY
                )
        );
        template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("reroute_flow")
                .name("重提路由测试")
                .graph(graph)
                .fieldPermissions(perms)
                .policy(ProcessPolicy.builder().withdrawPolicy(WithdrawPolicy.BEFORE_FIRST_APPROVAL).build())
                .build());
        template.publishDefinition("reroute_flow");

        UserContextHolder.set("starter");
        ProcessInstanceVO inst = template.startProcess(StartProcessRequest.builder()
                .processKey("reroute_flow")
                .formData(Map.of("amount", 5000))
                .build());
        WorkflowTaskVO ceoTask = singleTodo(inst.getId(), "ceo");
        assertThat(template.getReturnableNodes(ceoTask.getId()))
                .extracting(ReturnableNodeVO::getNodeId)
                .containsExactly("start");

        // CEO 退回发起人
        UserContextHolder.set("ceo");
        ProcessInstanceVO returned = template.returnTask(ReturnTaskRequest.builder()
                .taskId(ceoTask.getId())
                .targetNodeId("start")
                .comment("金额过高请缩减")
                .build());
        assertThat(returned.getStatus()).isEqualTo(ProcessInstanceStatus.RETURNED);
        assertThat(returned.getEndTime()).isNull();
        assertThat(taskRepository.listPendingByInstanceId("t1", inst.getId())).isEmpty();

        // 重提修改 READONLY 字段应被守卫拦截
        UserContextHolder.set("starter");
        assertThatThrownBy(() -> template.resubmit(ResubmitProcessRequest.builder()
                .instanceId(inst.getId())
                .formData(Map.of("amount", 200, "fixedTag", "tampered"))
                .build()))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION);

        // 合法修改 amount=200 重提后重走分支进入 lowTask（主管审批），并派发 ProcessResubmittedEvent
        ProcessInstanceVO resubmitted = template.resubmit(ResubmitProcessRequest.builder()
                .instanceId(inst.getId())
                .formData(Map.of("amount", 200))
                .comment("已调整金额")
                .build());
        assertThat(resubmitted.getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
        assertThat(capturedEvents).anySatisfy(e -> assertThat(e).isInstanceOf(ProcessResubmittedEvent.class));

        WorkflowTaskVO mgrTask = singleTodo(inst.getId(), "mgr");
        UserContextHolder.set("mgr");
        assertThat(template.approveTask(ApproveTaskRequest.builder().taskId(mgrTask.getId()).build())
                .getStatus()).isEqualTo(ProcessInstanceStatus.APPROVED);
    }

    @Test
    void shouldEnforceParallelReturnScopeAndDisallowCrossJoinReturnAndFreshAndSignRound() {
        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("pre").nodeName("前置核查").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("uPre")).build(),
                        WorkflowNode.builder().nodeId("fork1").nodeName("分叉1").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.FORK).build(),
                        WorkflowNode.builder().nodeId("uA1").nodeName("分支A1").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("alice")).build(),
                        WorkflowNode.builder().nodeId("uA2").nodeName("分支A2").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("alex")).build(),
                        WorkflowNode.builder().nodeId("uB1").nodeName("分支B1").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("bob")).build(),
                        WorkflowNode.builder().nodeId("join1").nodeName("汇聚1").nodeType(WorkflowNodeType.PARALLEL_GATEWAY)
                                .gatewayRole(ParallelGatewayRole.JOIN).build(),
                        WorkflowNode.builder().nodeId("after").nodeName("汇后复核").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("auditor")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "pre"),
                        edge("e2", "pre", "fork1"),
                        edge("e3", "fork1", "uA1"),
                        edge("e4", "fork1", "uB1"),
                        edge("e5", "uA1", "uA2"),
                        edge("e6", "uA2", "join1"),
                        edge("e7", "uB1", "join1"),
                        edge("e8", "join1", "after"),
                        edge("e9", "after", "end")
                ))
                .build();

        template.saveDraft(SaveProcessDefinitionRequest.builder().processKey("parallel_return").name("并行退回").graph(graph).build());
        template.publishDefinition("parallel_return");

        UserContextHolder.set("starter");
        ProcessInstanceVO inst = template.startProcess(StartProcessRequest.builder().processKey("parallel_return").build());

        UserContextHolder.set("uPre");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst.getId(), "uPre").getId()).build());

        UserContextHolder.set("alice");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst.getId(), "alice").getId()).build());

        // uA2 可退回 start, pre, uA1；退回至同分支 uA1 不影响兄弟分支 uB1(bob)
        WorkflowTaskVO alexTask = singleTodo(inst.getId(), "alex");
        assertThat(template.getReturnableNodes(alexTask.getId()))
                .extracting(ReturnableNodeVO::getNodeId)
                .containsExactly("start", "pre", "uA1");

        UserContextHolder.set("alex");
        template.returnTask(ReturnTaskRequest.builder().taskId(alexTask.getId()).targetNodeId("uA1").build());
        assertThat(taskRepository.listPendingByNodeId("t1", inst.getId(), "uB1")).hasSize(1);
        assertThat(taskRepository.listPendingByNodeId("t1", inst.getId(), "uA1")).hasSize(1);

        // 重过 uA1 -> uA2 后，在 uA2 跨 FORK 退回 pre，必须注销全部分支待办并只生成一个 pre 待办
        UserContextHolder.set("alice");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst.getId(), "alice").getId()).build());
        UserContextHolder.set("alex");
        template.returnTask(ReturnTaskRequest.builder().taskId(singleTodo(inst.getId(), "alex").getId()).targetNodeId("pre").build());
        assertThat(taskRepository.listPendingByInstanceId("t1", inst.getId())).hasSize(1);
        assertThat(taskRepository.listPendingByNodeId("t1", inst.getId(), "uB1")).isEmpty();
        assertThat(tokenRepository.listOpenByInstanceId("t1", inst.getId())).hasSize(1);

        // 重新一路流转至汇聚后 after 节点
        UserContextHolder.set("uPre");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst.getId(), "uPre").getId()).build());
        UserContextHolder.set("alice");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst.getId(), "alice").getId()).build());
        UserContextHolder.set("alex");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst.getId(), "alex").getId()).build());
        UserContextHolder.set("bob");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst.getId(), "bob").getId()).build());

        // 在 after 节点，getReturnableNodes 严禁暴露已闭合并行块内部节点 uA1/uA2/uB1，强退 uA1 必须报错
        WorkflowTaskVO afterTask = singleTodo(inst.getId(), "auditor");
        assertThat(template.getReturnableNodes(afterTask.getId()))
                .extracting(ReturnableNodeVO::getNodeId)
                .containsExactly("start", "pre");

        UserContextHolder.set("auditor");
        assertThatThrownBy(() -> template.returnTask(ReturnTaskRequest.builder()
                .taskId(afterTask.getId())
                .targetNodeId("uA1")
                .build()))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.RETURN_TARGET_INVALID);
    }

    @Test
    void shouldNotContaminateNewRoundAndSignCountAfterReturn() {
        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("s1").nodeName("会签").nodeType(WorkflowNodeType.USER_TASK)
                                .signType(SignType.AND_SIGN)
                                .andSignConfig(AndSignConfig.builder().thresholdType(AndSignThresholdType.COUNT).thresholdValue(2).build())
                                .assigneeConfig(users("u1", "u2", "u3")).build(),
                        WorkflowNode.builder().nodeId("s2").nodeName("复核").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(users("checker")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        edge("e1", "start", "s1"),
                        edge("e2", "s1", "s2"),
                        edge("e3", "s2", "end")
                ))
                .build();

        template.saveDraft(SaveProcessDefinitionRequest.builder().processKey("revisit_sign").name("重访会签").graph(graph).build());
        template.publishDefinition("revisit_sign");

        UserContextHolder.set("starter");
        ProcessInstanceVO inst = template.startProcess(StartProcessRequest.builder().processKey("revisit_sign").build());
        UserContextHolder.set("u1");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst.getId(), "u1").getId()).build());
        UserContextHolder.set("u2");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst.getId(), "u2").getId()).build());

        // s2 退回 s1：新一轮 s1 必须重新满足 2 票，旧轮 u1/u2 同意票不得串票
        UserContextHolder.set("checker");
        template.returnTask(ReturnTaskRequest.builder().taskId(singleTodo(inst.getId(), "checker").getId())
                .targetNodeId("s1").build());

        UserContextHolder.set("u3");
        ProcessInstanceVO after1 = template.approveTask(ApproveTaskRequest.builder()
                .taskId(singleTodo(inst.getId(), "u3").getId()).build());
        assertThat(taskRepository.listPendingByNodeId("t1", inst.getId(), "s2")).isEmpty();
        assertThat(after1.getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);

        UserContextHolder.set("u1");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(inst.getId(), "u1").getId()).build());
        assertThat(taskRepository.listPendingByNodeId("t1", inst.getId(), "s2")).hasSize(1);
    }

    @Test
    void shouldEnforceTransferWithdrawPoliciesAndAdminPrivileges() {
        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("signNode").nodeName("会签").nodeType(WorkflowNodeType.USER_TASK)
                                .signType(SignType.AND_SIGN)
                                .andSignConfig(AndSignConfig.builder().thresholdType(AndSignThresholdType.ALL).build())
                                .assigneeConfig(users("u1", "u2")).build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(edge("e1", "start", "signNode"), edge("e2", "signNode", "end")))
                .build();

        // 1. 转办拦截与合法转办
        template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("gov_before").name("治理测试")
                .policy(ProcessPolicy.builder().withdrawPolicy(WithdrawPolicy.BEFORE_FIRST_APPROVAL).build())
                .graph(graph).build());
        template.publishDefinition("gov_before");

        UserContextHolder.set("starter");
        ProcessInstanceVO inst1 = template.startProcess(StartProcessRequest.builder().processKey("gov_before").build());
        WorkflowTaskVO u1Task = singleTodo(inst1.getId(), "u1");

        // 非受派人转办被拒
        UserContextHolder.set("intruder");
        assertThatThrownBy(() -> template.transferTask(TransferTaskRequest.builder()
                .taskId(u1Task.getId()).targetUserId("u3").build()))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.TASK_OPERATOR_MISMATCH);

        // 转己被拒
        UserContextHolder.set("u1");
        assertThatThrownBy(() -> template.transferTask(TransferTaskRequest.builder()
                .taskId(u1Task.getId()).targetUserId("u1").build()))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.TRANSFER_NOT_ALLOWED);

        // 会签节点转给同节点已持待办同僚 u2 被拒
        assertThatThrownBy(() -> template.transferTask(TransferTaskRequest.builder()
                .taskId(u1Task.getId()).targetUserId("u2").build()))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.TRANSFER_NOT_ALLOWED);

        // 合法就地转办给 u3 并写入 TRANSFER 审计流水
        WorkflowTaskVO transferred = template.transferTask(TransferTaskRequest.builder()
                .taskId(u1Task.getId()).targetUserId("u3").comment("代审").build());
        assertThat(transferred.getAssigneeId()).isEqualTo("u3");
        List<TaskHistoryVO> histories1 = template.listTaskHistories(inst1.getId());
        assertThat(histories1).anySatisfy(h -> {
            assertThat(h.getActionType()).isEqualTo(WorkflowActionType.TRANSFER);
            assertThat(h.getOperatorId()).isEqualTo("u1");
            assertThat(h.getTargetUserId()).isEqualTo("u3");
        });

        // 产生首个人工 APPROVE 后 BEFORE_FIRST_APPROVAL 禁止发起人撤回
        UserContextHolder.set("u3");
        template.approveTask(ApproveTaskRequest.builder().taskId(transferred.getId()).build());
        UserContextHolder.set("starter");
        assertThatThrownBy(() -> template.withdraw(WithdrawProcessRequest.builder().instanceId(inst1.getId()).build()))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.WITHDRAW_NOT_ALLOWED);

        // 管理员特权改派 u2 待办给 u4 并强终实例
        WorkflowTaskVO u2Task = singleTodo(inst1.getId(), "u2");
        UserContextHolder.set("super_admin");
        WorkflowTaskVO reassigned = template.reassignTask(ReassignTaskRequest.builder()
                .taskId(u2Task.getId()).targetUserId("u4").comment("原审批人离职").build());
        assertThat(reassigned.getAssigneeId()).isEqualTo("u4");

        ProcessInstanceVO terminated = template.terminateInstance(TerminateInstanceRequest.builder()
                .instanceId(inst1.getId()).comment("单据异常强终").build());
        assertThat(terminated.getStatus()).isEqualTo(ProcessInstanceStatus.TERMINATED);
        assertThat(taskRepository.listPendingByInstanceId("t1", inst1.getId())).isEmpty();
        assertThat(tokenRepository.listOpenByInstanceId("t1", inst1.getId())).isEmpty();
        assertThat(template.listTaskHistories(inst1.getId())).anySatisfy(h -> {
            assertThat(h.getActionType()).isEqualTo(WorkflowActionType.ADMIN_REASSIGN);
            assertThat(h.getOperatorId()).isEqualTo("super_admin");
            assertThat(h.getTargetUserId()).isEqualTo("u4");
        });
        assertThat(template.listTaskHistories(inst1.getId())).anySatisfy(h -> {
            assertThat(h.getActionType()).isEqualTo(WorkflowActionType.ADMIN_TERMINATE);
            assertThat(h.getOperatorId()).isEqualTo("super_admin");
        });

        // 2. ANYTIME_RUNNING 与 DISABLED 撤回策略及 RETURNED 态允许 BEFORE_FIRST_APPROVAL 撤回
        template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("gov_anytime").name("随时撤回")
                .policy(ProcessPolicy.builder().withdrawPolicy(WithdrawPolicy.ANYTIME_RUNNING).build())
                .graph(graph).build());
        template.publishDefinition("gov_anytime");
        UserContextHolder.set("starter");
        ProcessInstanceVO instAny = template.startProcess(StartProcessRequest.builder().processKey("gov_anytime").build());
        UserContextHolder.set("u1");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(instAny.getId(), "u1").getId()).build());
        UserContextHolder.set("starter");
        assertThat(template.withdraw(WithdrawProcessRequest.builder().instanceId(instAny.getId()).build()).getStatus())
                .isEqualTo(ProcessInstanceStatus.WITHDRAWN);

        template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("gov_disabled").name("禁止撤回")
                .policy(ProcessPolicy.builder().withdrawPolicy(WithdrawPolicy.DISABLED).build())
                .graph(graph).build());
        template.publishDefinition("gov_disabled");
        UserContextHolder.set("starter");
        ProcessInstanceVO instDis = template.startProcess(StartProcessRequest.builder().processKey("gov_disabled").build());
        assertThatThrownBy(() -> template.withdraw(WithdrawProcessRequest.builder().instanceId(instDis.getId()).build()))
                .isInstanceOf(WorkflowException.class)
                .extracting("resultCode").isEqualTo(WorkflowResultCode.WITHDRAW_NOT_ALLOWED);

        // BEFORE_FIRST_APPROVAL 在已审批但退回至 START(RETURNED) 时亦允许撤回
        ProcessInstanceVO instRet = template.startProcess(StartProcessRequest.builder().processKey("gov_before").build());
        UserContextHolder.set("u1");
        template.approveTask(ApproveTaskRequest.builder().taskId(singleTodo(instRet.getId(), "u1").getId()).build());
        UserContextHolder.set("u2");
        template.returnTask(ReturnTaskRequest.builder()
                .taskId(singleTodo(instRet.getId(), "u2").getId()).targetNodeId("start").build());
        UserContextHolder.set("starter");
        assertThat(template.withdraw(WithdrawProcessRequest.builder().instanceId(instRet.getId()).build()).getStatus())
                .isEqualTo(ProcessInstanceStatus.WITHDRAWN);
    }

    private WorkflowTaskVO singleTodo(Long instanceId, String assigneeId) {
        WorkflowTaskQuery query = new WorkflowTaskQuery();
        query.setInstanceId(instanceId);
        query.setAssigneeId(assigneeId);
        List<WorkflowTaskVO> list = template.pageTodoTasks(query).getRecords();
        assertThat(list).hasSize(1);
        return list.get(0);
    }

    private static AssigneeConfig users(String... ids) {
        return AssigneeConfig.builder().type(AssigneeType.USERS).values(List.of(ids)).build();
    }

    private static WorkflowEdge edge(String id, String src, String tgt) {
        return WorkflowEdge.builder().edgeId(id).sourceNodeId(src).targetNodeId(tgt).build();
    }
}
