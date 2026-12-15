package io.github.atengk.boot.workflow;

import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.model.PageResult;
import io.github.atengk.boot.workflow.enums.AssigneeType;
import io.github.atengk.boot.workflow.enums.ConditionOperator;
import io.github.atengk.boot.workflow.enums.EmptyAssigneePolicy;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.ProcessDefinitionStatus;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import io.github.atengk.boot.workflow.exception.WorkflowException;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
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
import io.github.atengk.boot.workflow.model.request.SaveProcessDefinitionRequest;
import io.github.atengk.boot.workflow.model.request.StartProcessRequest;
import io.github.atengk.boot.workflow.model.request.WorkflowTaskQuery;
import io.github.atengk.boot.workflow.model.vo.CcRecordVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVO;
import io.github.atengk.boot.workflow.model.vo.ProcessDefinitionVersionVO;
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
import io.github.atengk.boot.workflow.spi.DefaultWorkflowOperatorProvider;
import io.github.atengk.boot.workflow.spi.DefaultWorkflowTenantProvider;
import io.github.atengk.boot.workflow.spi.LocalWorkflowLockProvider;
import io.github.atengk.boot.workflow.spi.WorkflowAssigneeResolver;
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
 * {@link WorkflowTemplate} 基础审批全闭环集成单元测试（内存参考仓储）
 *
 * @author Ateng
 * @since 2026-12-14
 */
class WorkflowTemplateBasicFlowTest {

    private WorkflowTemplate template;
    private List<WorkflowEvent> capturedEvents;

    @BeforeEach
    void setUp() {
        capturedEvents = new ArrayList<>();
        WorkflowProperties props = new WorkflowProperties();
        InMemoryWorkflowStore store = new InMemoryWorkflowStore(1000);
        WorkflowAssigneeResolver orgResolver = ctx -> {
            if (ctx.getAssigneeConfig() != null && ctx.getAssigneeConfig().getType() == AssigneeType.DEPT_LEADER) {
                return List.of("leader_alice", "leader_bob", "leader_alice");
            }
            return Collections.emptyList();
        };

        template = new WorkflowTemplate(
                props,
                new InMemoryProcessDefinitionRepository(store),
                new InMemoryProcessDefinitionVersionRepository(store),
                new InMemoryProcessInstanceRepository(store),
                new InMemoryExecutionTokenRepository(store),
                new InMemoryWorkflowTaskRepository(store),
                new InMemoryTaskHistoryRepository(store),
                new InMemoryCcRecordRepository(store),
                new DefaultWorkflowTenantProvider(),
                new DefaultWorkflowOperatorProvider(),
                List.of(orgResolver),
                null,
                Collections.emptyList(),
                capturedEvents::add,
                new LocalWorkflowLockProvider(),
                Clock.systemDefaultZone()
        );
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        UserContextHolder.clear();
    }

    @Test
    void shouldCompleteConditionalOrSignCcAndVersionIsolation() {
        TenantContextHolder.setTenantId("tenant_a");
        UserContextHolder.set("admin");

        ProcessGraph v1Graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("gw_amt").nodeName("金额网关").nodeType(WorkflowNodeType.EXCLUSIVE_GATEWAY).build(),
                        WorkflowNode.builder()
                                .nodeId("dept_or_sign")
                                .nodeName("部门主管或签")
                                .nodeType(WorkflowNodeType.USER_TASK)
                                .signType(SignType.OR_SIGN)
                                .assigneeConfig(AssigneeConfig.builder().type(AssigneeType.DEPT_LEADER).build())
                                .build(),
                        WorkflowNode.builder()
                                .nodeId("small_auto")
                                .nodeName("小额直审")
                                .nodeType(WorkflowNodeType.USER_TASK)
                                .signType(SignType.SINGLE)
                                .assigneeConfig(AssigneeConfig.builder().type(AssigneeType.STARTER).build())
                                .build(),
                        WorkflowNode.builder()
                                .nodeId("cc_finance")
                                .nodeName("抄送财务")
                                .nodeType(WorkflowNodeType.CC_TASK)
                                .assigneeConfig(AssigneeConfig.builder().type(AssigneeType.USERS).values(List.of("finance_1")).build())
                                .build(),
                        WorkflowNode.builder().nodeId("end").nodeName("归档").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        WorkflowEdge.builder().edgeId("e1").sourceNodeId("start").targetNodeId("gw_amt").build(),
                        WorkflowEdge.builder()
                                .edgeId("e2")
                                .sourceNodeId("gw_amt")
                                .targetNodeId("dept_or_sign")
                                .priority(1)
                                .conditionGroup(ConditionGroup.builder()
                                        .rules(List.of(ConditionRule.builder()
                                                .fieldPath("form.amount")
                                                .operator(ConditionOperator.GE)
                                                .value(1000)
                                                .build()))
                                        .build())
                                .build(),
                        WorkflowEdge.builder().edgeId("e3").sourceNodeId("gw_amt").targetNodeId("small_auto").defaultEdge(true).build(),
                        WorkflowEdge.builder().edgeId("e4").sourceNodeId("dept_or_sign").targetNodeId("cc_finance").build(),
                        WorkflowEdge.builder().edgeId("e5").sourceNodeId("small_auto").targetNodeId("cc_finance").build(),
                        WorkflowEdge.builder().edgeId("e6").sourceNodeId("cc_finance").targetNodeId("end").build()
                ))
                .build();

        ProcessDefinitionVO def = template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("expense_approve")
                .name("费用报销审批")
                .graph(v1Graph)
                .fieldPermissions(Map.of(
                        "start", Map.of("amount", FieldPermission.REQUIRED),
                        "dept_or_sign", Map.of("amount", FieldPermission.READONLY, "auditNote", FieldPermission.REQUIRED)
                ))
                .policy(ProcessPolicy.builder().preventDuplicateActiveBusinessKey(true).build())
                .build());
        assertThat(def.getStatus()).isEqualTo(ProcessDefinitionStatus.DRAFT);

        ProcessDefinitionVersionVO v1 = template.publishDefinition("expense_approve");
        assertThat(v1.getVersionNo()).isEqualTo(1);

        UserContextHolder.set("starter_01");
        ProcessInstanceVO inst = template.startProcess(StartProcessRequest.builder()
                .processKey("expense_approve")
                .businessKey("EXP-001")
                .formData(Map.of("amount", 2500))
                .variables(Map.of("internalFlag", "SAFE"))
                .build());
        assertThat(inst.getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);
        assertThat(inst.getVersionNo()).isEqualTo(1);

        // 单据在途防重验证
        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder()
                .processKey("expense_approve")
                .businessKey("EXP-001")
                .formData(Map.of("amount", 2500))
                .build())).isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.DUPLICATE_ACTIVE_BUSINESS_KEY.getCode());

        // 存在在途实例禁止删除主模板
        UserContextHolder.set("admin");
        assertThatThrownBy(() -> template.deleteDefinition("expense_approve"))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.PROCESS_DEF_HAS_ACTIVE_INSTANCES.getCode());

        // 或签节点去重后生成 2 条待办（leader_alice 与 leader_bob）
        UserContextHolder.set("leader_alice");
        PageResult<WorkflowTaskVO> aliceTodos = template.pageTodoTasks(new WorkflowTaskQuery());
        assertThat(aliceTodos.getTotal()).isEqualTo(1);
        Long aliceTaskId = aliceTodos.getRecords().get(0).getId();

        // leader_alice 同意审批后自动取消 leader_bob 待办、执行 CC_TASK 抄送并归档
        ProcessInstanceVO finished = template.approveTask(ApproveTaskRequest.builder()
                .taskId(aliceTaskId)
                .formData(Map.of("auditNote", "核实无误"))
                .comment("同意报销")
                .build());
        assertThat(finished.getStatus()).isEqualTo(ProcessInstanceStatus.APPROVED);
        assertThat(finished.getVariables()).containsEntry("internalFlag", "SAFE");

        UserContextHolder.set("leader_bob");
        assertThat(template.pageTodoTasks(new WorkflowTaskQuery()).getTotal()).isZero();
        WorkflowTaskVO bobTask = template.pageDoneTasks(new WorkflowTaskQuery()).getRecords().get(0);
        assertThat(bobTask.getStatus()).isEqualTo(WorkflowTaskStatus.CANCELLED);

        // 验证抄送收件箱与已读标记
        UserContextHolder.set("finance_1");
        assertThat(template.countUnreadCc()).isEqualTo(1L);
        PageResult<CcRecordVO> ccPage = template.pageCcRecords(new CcRecordQuery());
        template.markCcRead(ccPage.getRecords().get(0).getId());
        assertThat(template.countUnreadCc()).isZero();

        // 验证流水与领域事件均非空
        assertThat(template.listTaskHistories(inst.getId())).hasSizeGreaterThanOrEqualTo(3);
        assertThat(capturedEvents).isNotEmpty();

        // 挂起后禁发新单，恢复后正常，结束后允许软删除
        UserContextHolder.set("admin");
        template.suspendDefinition("expense_approve");
        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder()
                .processKey("expense_approve")
                .formData(Map.of("amount", 100))
                .build())).isInstanceOf(WorkflowException.class);
        template.resumeDefinition("expense_approve");
        template.deleteDefinition("expense_approve");
        assertThat(template.getDefinitionByKey("expense_approve")).isNull();
    }

    @Test
    void shouldSupportEmptyAssigneePoliciesAndRejectFlow() {
        UserContextHolder.set("admin");
        ProcessGraph autoPassGraph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder()
                                .nodeId("auto_node")
                                .nodeType(WorkflowNodeType.USER_TASK)
                                .emptyAssigneePolicy(EmptyAssigneePolicy.AUTO_PASS)
                                .assigneeConfig(AssigneeConfig.builder().type(AssigneeType.FORM_FIELD).formField("missingUser").build())
                                .build(),
                        WorkflowNode.builder()
                                .nodeId("final_approve")
                                .nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(AssigneeConfig.builder().type(AssigneeType.USERS).values(List.of("boss")).build())
                                .build(),
                        WorkflowNode.builder().nodeId("end").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        WorkflowEdge.builder().edgeId("e1").sourceNodeId("start").targetNodeId("auto_node").build(),
                        WorkflowEdge.builder().edgeId("e2").sourceNodeId("auto_node").targetNodeId("final_approve").build(),
                        WorkflowEdge.builder().edgeId("e3").sourceNodeId("final_approve").targetNodeId("end").build()
                ))
                .build();

        template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("auto_pass_demo")
                .name("空审批人自动通过演示")
                .graph(autoPassGraph)
                .build());
        template.publishDefinition("auto_pass_demo");

        UserContextHolder.set("starter_x");
        ProcessInstanceVO inst = template.startProcess(StartProcessRequest.builder()
                .processKey("auto_pass_demo")
                .build());
        assertThat(inst.getStatus()).isEqualTo(ProcessInstanceStatus.RUNNING);

        UserContextHolder.set("boss");
        Long bossTaskId = template.pageTodoTasks(new WorkflowTaskQuery()).getRecords().get(0).getId();
        ProcessInstanceVO rejected = template.rejectTask(RejectTaskRequest.builder()
                .taskId(bossTaskId)
                .comment("不符合规范")
                .build());
        assertThat(rejected.getStatus()).isEqualTo(ProcessInstanceStatus.REJECTED);
    }

    @Test
    @SuppressWarnings("unchecked")
    void shouldEnforceCollectionPermissionsAndStripHiddenFieldsInTemplate() {
        TenantContextHolder.setTenantId("tenant_perm");
        UserContextHolder.set("admin");

        ProcessGraph graph = ProcessGraph.builder()
                .nodes(List.of(
                        WorkflowNode.builder().nodeId("start").nodeName("发起").nodeType(WorkflowNodeType.START).build(),
                        WorkflowNode.builder().nodeId("dept_approve").nodeName("主管审批").nodeType(WorkflowNodeType.USER_TASK)
                                .assigneeConfig(AssigneeConfig.builder().type(AssigneeType.USERS).values(List.of("mgr_a")).build())
                                .build(),
                        WorkflowNode.builder().nodeId("end").nodeName("结束").nodeType(WorkflowNodeType.END).build()
                ))
                .edges(List.of(
                        WorkflowEdge.builder().edgeId("e1").sourceNodeId("start").targetNodeId("dept_approve").build(),
                        WorkflowEdge.builder().edgeId("e2").sourceNodeId("dept_approve").targetNodeId("end").build()
                ))
                .build();

        template.saveDraft(SaveProcessDefinitionRequest.builder()
                .processKey("item_perm_flow")
                .name("明细权限流")
                .graph(graph)
                .fieldPermissions(Map.of(
                        "start", Map.of(
                                "items.amount", FieldPermission.REQUIRED,
                                "items.secretCost", FieldPermission.HIDDEN
                        ),
                        "dept_approve", Map.of(
                                "financeSecret", FieldPermission.HIDDEN,
                                "items.unitPrice", FieldPermission.READONLY,
                                "items.secretCost", FieldPermission.HIDDEN,
                                "items.amount", FieldPermission.REQUIRED,
                                "items.auditMemo", FieldPermission.EDITABLE
                        )
                ))
                .build());
        ProcessDefinitionVersionVO v1 = template.publishDefinition("item_perm_flow");

        // 1. 发起时携带 HIDDEN 子列被拒绝 (65022)
        UserContextHolder.set("starter_1");
        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder()
                .processKey("item_perm_flow")
                .formData(Map.of("items", List.of(Map.of("name", "电脑", "unitPrice", 5000, "amount", 5000, "secretCost", 4200))))
                .build()))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode());

        // 2. 发起缺 items.amount 被拒 (65023)
        assertThatThrownBy(() -> template.startProcess(StartProcessRequest.builder()
                .processKey("item_perm_flow")
                .formData(Map.of("items", List.of(Map.of("name", "电脑", "unitPrice", 5000))))
                .build()))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode());

        // 3. 合法发起（保留顶级隐藏字段 financeSecret 在内存中以验证裁剪）
        ProcessInstanceVO inst = template.startProcess(StartProcessRequest.builder()
                .processKey("item_perm_flow")
                .formData(Map.of(
                        "financeSecret", "INTERNAL_KEY",
                        "items", List.of(Map.of("name", "电脑", "unitPrice", 5000, "amount", 5000))
                ))
                .build());

        // 验证 getInstance 保留完整真明文
        ProcessInstanceVO fullInst = template.getInstance(inst.getId());
        assertThat(fullInst.getFormData()).containsEntry("financeSecret", "INTERNAL_KEY");

        // 验证 getTaskVisibleFormData / getInstanceVisibleFormData / stripHiddenFields 正常裁剪且异常边界准确
        assertThat(template.getTaskVisibleFormData(null)).isEmpty();
        assertThat(template.getInstanceVisibleFormData(null, "dept_approve")).isEmpty();
        assertThatThrownBy(() -> template.getTaskVisibleFormData(999999L))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.TASK_NOT_FOUND.getCode());
        assertThatThrownBy(() -> template.getInstanceVisibleFormData(999999L, "dept_approve"))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.INSTANCE_NOT_FOUND.getCode());

        UserContextHolder.set("mgr_a");
        Long taskId = template.pageTodoTasks(new WorkflowTaskQuery()).getRecords().get(0).getId();

        Map<String, Object> taskVisible = template.getTaskVisibleFormData(taskId);
        assertThat(taskVisible).doesNotContainKey("financeSecret").containsKey("items");

        Map<String, Object> instVisibleAtDept = template.getInstanceVisibleFormData(inst.getId(), "dept_approve");
        assertThat(instVisibleAtDept).doesNotContainKey("financeSecret");

        Map<String, Object> instFullCopy = template.getInstanceVisibleFormData(inst.getId(), null);
        assertThat(instFullCopy).containsEntry("financeSecret", "INTERNAL_KEY");

        Map<String, Object> strippedManual = template.stripHiddenFields(
                "item_perm_flow", v1.getVersionNo(), "dept_approve",
                Map.of("financeSecret", "SECRET", "items", List.of(Map.of("name", "电脑", "secretCost", 4200, "amount", 5000))));
        assertThat(strippedManual).doesNotContainKey("financeSecret");
        assertThat(((List<Map<String, Object>>) strippedManual.get("items")).get(0)).doesNotContainKey("secretCost");

        // 跨租户不可见任务与实例
        TenantContextHolder.setTenantId("tenant_other");
        assertThatThrownBy(() -> template.getTaskVisibleFormData(taskId))
                .isInstanceOf(WorkflowException.class)
                .extracting(ex -> ((WorkflowException) ex).getCode())
                .isEqualTo(WorkflowResultCode.TASK_NOT_FOUND.getCode());

        // 切回原租户：不传 formData 审批（存量行已满 REQUIRED 且 READONLY 未改）应通过
        TenantContextHolder.setTenantId("tenant_perm");
        ProcessInstanceVO approved = template.approveTask(ApproveTaskRequest.builder()
                .taskId(taskId)
                .comment("核验通过")
                .build());
        assertThat(approved.getStatus()).isEqualTo(ProcessInstanceStatus.APPROVED);
        assertThat(approved.getFormData()).containsEntry("financeSecret", "INTERNAL_KEY");
    }
}
