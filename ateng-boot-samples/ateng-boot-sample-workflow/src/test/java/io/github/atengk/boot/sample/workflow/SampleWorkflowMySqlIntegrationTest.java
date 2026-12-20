package io.github.atengk.boot.sample.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.sample.workflow.config.SampleWorkflowEventRecorder;
import io.github.atengk.boot.sample.workflow.config.WorkflowSampleContextFilter;
import io.github.atengk.boot.sample.workflow.dto.ApproveTaskHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.AssignUserHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.CommentActionHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.ResubmitInstanceHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.ReturnTaskHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.SaveDefinitionHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.SendCcHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.StartExpenseInstanceHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.StripHiddenFieldsHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.ValidateGraphHttpRequest;
import io.github.atengk.boot.sample.workflow.service.ExpenseWorkflowScenarioService;
import io.github.atengk.boot.workflow.enums.AssigneeType;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import io.github.atengk.boot.workflow.exception.WorkflowResultCode;
import io.github.atengk.boot.workflow.model.graph.AssigneeConfig;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.WorkflowEdge;
import io.github.atengk.boot.workflow.model.graph.WorkflowNode;
import io.github.atengk.boot.workflow.persistence.repository.MybatisPlusProcessDefinitionRepository;
import io.github.atengk.boot.workflow.spi.repository.ProcessDefinitionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code ateng-boot-sample-workflow} H2 MySQL 兼容模式全链路 MockMvc 端到端集成测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
@SpringBootTest
@AutoConfigureMockMvc
class SampleWorkflowMySqlIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ProcessDefinitionRepository definitionRepository;

    @Autowired
    private SampleWorkflowEventRecorder eventRecorder;

    @AfterEach
    void tearDown() {
        eventRecorder.clear();
        MDC.clear();
        UserContextHolder.clear();
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("基础设施与定义域：oa_ 表前缀 Flyway 建表、拓扑干跑、挂起恢复与在途删防卫闭环")
    void shouldVerifyFlywayPrefixTablesAndDefinitionLifecycle() throws Exception {
        assertThat(definitionRepository).isInstanceOf(MybatisPlusProcessDefinitionRepository.class);
        Integer migratedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history_workflow", Integer.class);
        assertThat(migratedCount).isGreaterThanOrEqualTo(1);
        Integer oaDefCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM oa_process_def", Integer.class);
        assertThat(oaDefCount).isNotNull();

        String tenant = "tenant-def-mysql";

        // 1. 合法图拓扑干跑预检通过
        ValidateGraphHttpRequest validReq = new ValidateGraphHttpRequest();
        validReq.setGraph(buildSimpleSealGraph(false));
        mockMvc.perform(post("/sample/workflow/definitions/validate")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.valid").value(true));

        // 2. 含环图干跑预检返回具体违规项
        ValidateGraphHttpRequest cyclicReq = new ValidateGraphHttpRequest();
        cyclicReq.setGraph(buildSimpleSealGraph(true));
        mockMvc.perform(post("/sample/workflow/definitions/validate")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cyclicReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.valid").value(false))
                .andExpect(jsonPath("$.data.issues[?(@.code=='GRAPH_CYCLE_DETECTED')]").isNotEmpty());

        // 3. 保存草稿 -> 发布 -> 挂起(拦截发起 65008) -> 恢复 -> 发起(在途禁删 65009) -> 审批完结 -> 删除
        SaveDefinitionHttpRequest draftReq = new SaveDefinitionHttpRequest();
        draftReq.setProcessKey("seal_apply");
        draftReq.setName("用印申请流程");
        draftReq.setCategory("OFFICE");
        draftReq.setGraph(buildSimpleSealGraph(false));

        mockMvc.perform(post("/sample/workflow/definitions/draft")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draftReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DRAFT"));

        mockMvc.perform(post("/sample/workflow/definitions/seal_apply/publish")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.versionNo").value(1));

        mockMvc.perform(post("/sample/workflow/definitions/seal_apply/suspend")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUSPENDED"));

        StartExpenseInstanceHttpRequest startSuspended = new StartExpenseInstanceHttpRequest();
        startSuspended.setProcessKey("seal_apply");
        startSuspended.setBusinessKey("SEAL-SUSPEND-1");
        startSuspended.setFormData(Map.of("sealType", "CONTRACT"));
        mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(startSuspended)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.PROCESS_DEF_STATE_INVALID.getCode()));

        mockMvc.perform(post("/sample/workflow/definitions/seal_apply/resume")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PUBLISHED"));

        MvcResult started = mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(startSuspended)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"))
                .andReturn();
        String instId = readData(started).get("id").asText();

        mockMvc.perform(delete("/sample/workflow/definitions/seal_apply")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.PROCESS_DEF_HAS_ACTIVE_INSTANCES.getCode()));

        String taskId = querySingleTodoTaskId(tenant, "mgr_zhang", instId);
        mockMvc.perform(post("/sample/workflow/tasks/" + taskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_zhang")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));

        mockMvc.perform(delete("/sample/workflow/definitions/seal_apply")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @DisplayName("高额报销全链路：SERVICE_TASK 变量注入、字段权限守卫、并行 Fork-Join、会签短路与 CC/指标闭环")
    void shouldExecuteHighValueExpenseParallelForkJoinAndSignShortCircuit() throws Exception {
        String tenant = "tenant-high-mysql";
        bootstrapExpense(tenant);

        // 1. 发起高额报销单 (18000 >= 10000)，自动触发 budgetComplianceCheck -> 停留 dept_approve
        StartExpenseInstanceHttpRequest startReq = new StartExpenseInstanceHttpRequest();
        startReq.setProcessKey(ExpenseWorkflowScenarioService.EXPENSE_PROCESS_KEY);
        startReq.setBusinessKey("EXP-2026-001");
        startReq.setTitle("研发服务器采购报销");
        startReq.setFormData(Map.of("amount", 18000, "dept", "RD", "reason", "GPU 服务器扩容"));
        MvcResult startRes = mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(startReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.status").value("RUNNING"))
                .andExpect(jsonPath("$.data.variables.riskLevel").value("HIGH"))
                .andExpect(jsonPath("$.data.variables.auditChannel").value("PARALLEL_FINANCE_LEGAL"))
                .andReturn();
        String instanceId = readData(startRes).get("id").asText();

        // 重复活跃业务单号拦截 (65014)
        mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(startReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.DUPLICATE_ACTIVE_BUSINESS_KEY.getCode()));

        // 2. 部门主管 mgr_zhang 越权篡改只读字段 amount 被拒 (65022)，合法提交后触发 parallel_fork
        String deptTaskId = querySingleTodoTaskId(tenant, "mgr_zhang", instanceId);
        ApproveTaskHttpRequest tamperReq = new ApproveTaskHttpRequest();
        tamperReq.setFormData(Map.of("amount", 99999));
        mockMvc.perform(post("/sample/workflow/tasks/" + deptTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_zhang")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(tamperReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode()));

        ApproveTaskHttpRequest deptApprove = new ApproveTaskHttpRequest();
        deptApprove.setComment("部门确认采购真实有效");
        deptApprove.setFormData(Map.of("deptRemark", "同意"));
        mockMvc.perform(post("/sample/workflow/tasks/" + deptTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_zhang")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(deptApprove)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"));

        // 3. 并行分支：财务 fin_li（漏填必填 financeRemark -> 65023）与法务 legal_zhao 同步收到待办
        String finTaskId = querySingleTodoTaskId(tenant, "fin_li", instanceId);
        String legalTaskId = querySingleTodoTaskId(tenant, "legal_zhao", instanceId);

        mockMvc.perform(post("/sample/workflow/tasks/" + finTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "fin_li")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode()));

        ApproveTaskHttpRequest finApprove = new ApproveTaskHttpRequest();
        finApprove.setComment("预算口径合规");
        finApprove.setFormData(Map.of("financeRemark", "预算科目匹配"));
        mockMvc.perform(post("/sample/workflow/tasks/" + finTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "fin_li")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(finApprove)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"));

        ApproveTaskHttpRequest legalApprove = new ApproveTaskHttpRequest();
        legalApprove.setComment("合同条款合规");
        legalApprove.setFormData(Map.of("legalRemark", "无连带违约条款"));
        mockMvc.perform(post("/sample/workflow/tasks/" + legalTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "legal_zhao")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(legalApprove)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"));

        // 4. 汇聚后进入 3 人会签 committee_sign（COUNT=2 短路推进）
        String vpTaskId = querySingleTodoTaskId(tenant, "vp_chen", instanceId);
        String cfoTaskId = querySingleTodoTaskId(tenant, "cfo_wu", instanceId);
        String ceoTaskId = querySingleTodoTaskId(tenant, "ceo_sun", instanceId);

        mockMvc.perform(post("/sample/workflow/tasks/" + vpTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "vp_chen")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"VP同意\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"));

        mockMvc.perform(post("/sample/workflow/tasks/" + cfoTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "cfo_wu")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"CFO同意，达2票阈值短路放行\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));

        // 剩余会签待办已自动 CANCELLED
        mockMvc.perform(get("/sample/workflow/tasks/" + ceoTaskId)
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "ceo_sun"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CANCELLED"));

        // 5. 审计历史、afterCommit 事件、自动抄送已读核销及低基数指标快照
        mockMvc.perform(get("/sample/workflow/instances/" + instanceId + "/histories")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(org.hamcrest.Matchers.greaterThanOrEqualTo(6)));

        mockMvc.perform(get("/sample/workflow/instances/" + instanceId + "/events")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.eventType=='ProcessCompletedEvent')]").isNotEmpty());

        MvcResult ccPage = mockMvc.perform(get("/sample/workflow/cc/page")
                        .param("instanceId", instanceId)
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "audit_archiver"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andReturn();
        String ccId = readData(ccPage).get("records").get(0).get("id").asText();

        mockMvc.perform(post("/sample/workflow/cc/" + ccId + "/read")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "audit_archiver"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        MvcResult unreadRes = mockMvc.perform(get("/sample/workflow/cc/unread-count")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "audit_archiver"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(readData(unreadRes).asLong()).isZero();

        mockMvc.perform(get("/sample/workflow/cc/metrics")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.meterRegistryPresent").value(true))
                .andExpect(jsonPath("$.data.instancesStarted").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1.0)));
    }

    @Test
    @DisplayName("退回重提重路由、自转办拦截、撤回与管理员改派强终及数字/字符串多租户隔离")
    void shouldHandleReturnResubmitTransferGovernanceAndMultiTenantIsolation() throws Exception {
        String tenantReturn = "tenant-ret-mysql";
        bootstrapExpense(tenantReturn);

        // 1. 发起高额单 -> 主管通过进入并行分支 -> 法务退回 START（注销兄弟财务待办）
        StartExpenseInstanceHttpRequest startReq = new StartExpenseInstanceHttpRequest();
        startReq.setProcessKey(ExpenseWorkflowScenarioService.EXPENSE_PROCESS_KEY);
        startReq.setBusinessKey("EXP-RET-001");
        startReq.setFormData(Map.of("amount", 15000, "dept", "RD", "reason", "设备采买"));
        MvcResult startRes = mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(startReq)))
                .andReturn();
        String instId = readData(startRes).get("id").asText();

        String deptTaskId = querySingleTodoTaskId(tenantReturn, "mgr_zhang", instId);
        mockMvc.perform(post("/sample/workflow/tasks/" + deptTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_zhang")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());

        String legalTaskId = querySingleTodoTaskId(tenantReturn, "legal_zhao", instId);
        mockMvc.perform(get("/sample/workflow/tasks/" + legalTaskId + "/returnable-nodes")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "legal_zhao"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.nodeId=='start')]").isNotEmpty());

        ReturnTaskHttpRequest returnReq = new ReturnTaskHttpRequest();
        returnReq.setTargetNodeId("start");
        returnReq.setComment("金额可拆单降档，退回重报");
        mockMvc.perform(post("/sample/workflow/tasks/" + legalTaskId + "/return")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "legal_zhao")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(returnReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RETURNED"));

        // 2. alice 重提并将金额降至 3000 -> 重算变量为 NORMAL -> 走常规或签通道
        ResubmitInstanceHttpRequest resubmitReq = new ResubmitInstanceHttpRequest();
        resubmitReq.setFormData(Map.of("amount", 3000));
        resubmitReq.setComment("调减至3000元");
        mockMvc.perform(post("/sample/workflow/instances/" + instId + "/resubmit")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(resubmitReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"))
                .andExpect(jsonPath("$.data.variables.riskLevel").value("NORMAL"));

        String deptTask2 = querySingleTodoTaskId(tenantReturn, "mgr_zhang", instId);
        mockMvc.perform(post("/sample/workflow/tasks/" + deptTask2 + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_zhang")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());

        // 3. 常规财务或签：演练禁止自转办(65029) 与 合法转办给 fin_proxy 并批结
        String fastFinTask = querySingleTodoTaskId(tenantReturn, "fin_li", instId);
        AssignUserHttpRequest selfTransfer = new AssignUserHttpRequest();
        selfTransfer.setTargetUserId("fin_li");
        mockMvc.perform(post("/sample/workflow/tasks/" + fastFinTask + "/transfer")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "fin_li")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(selfTransfer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.TRANSFER_NOT_ALLOWED.getCode()));

        AssignUserHttpRequest validTransfer = new AssignUserHttpRequest();
        validTransfer.setTargetUserId("fin_proxy");
        validTransfer.setComment("休假代办");
        mockMvc.perform(post("/sample/workflow/tasks/" + fastFinTask + "/transfer")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "fin_li")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validTransfer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assigneeId").value("fin_proxy"));

        ApproveTaskHttpRequest proxyApprove = new ApproveTaskHttpRequest();
        proxyApprove.setFormData(Map.of("financeRemark", "代理复核放行"));
        mockMvc.perform(post("/sample/workflow/tasks/" + fastFinTask + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "fin_proxy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(proxyApprove)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));

        // 4. 发起另一实例演练人工 CC + 撤回 + 管理员改派强终 + 纯数字租户 "10086" 隔离
        startReq.setBusinessKey("EXP-GOV-001");
        MvcResult govRes = mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(startReq)))
                .andReturn();
        String govInstId = readData(govRes).get("id").asText();

        SendCcHttpRequest ccReq = new SendCcHttpRequest();
        ccReq.setInstanceId(Long.valueOf(govInstId));
        ccReq.setTargetUserIds(List.of("boss_liu"));
        ccReq.setComment("请知悉");
        mockMvc.perform(post("/sample/workflow/cc/send")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(ccReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        CommentActionHttpRequest withdrawReq = new CommentActionHttpRequest();
        withdrawReq.setComment("填错报销单主动撤回");
        mockMvc.perform(post("/sample/workflow/instances/" + govInstId + "/withdraw")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(withdrawReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("WITHDRAWN"));

        startReq.setBusinessKey("EXP-GOV-002");
        MvcResult adminTarget = mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(startReq)))
                .andReturn();
        String adminInstId = readData(adminTarget).get("id").asText();
        String adminTaskId = querySingleTodoTaskId(tenantReturn, "mgr_zhang", adminInstId);

        AssignUserHttpRequest reassignReq = new AssignUserHttpRequest();
        reassignReq.setTargetUserId("backup_mgr");
        reassignReq.setComment("原审批人离职管理员改派");
        mockMvc.perform(post("/sample/workflow/tasks/" + adminTaskId + "/reassign")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "ops_admin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reassignReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.assigneeId").value("backup_mgr"));

        mockMvc.perform(post("/sample/workflow/instances/" + adminInstId + "/terminate")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantReturn)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "ops_admin")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"项目取消强终\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("TERMINATED"));

        // 5. 纯数字租户 "10086" 下不可见 tenantReturn 的流程定义，且可独立建流跑通
        mockMvc.perform(get("/sample/workflow/definitions/" + ExpenseWorkflowScenarioService.EXPENSE_PROCESS_KEY)
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, "10086")
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));
        bootstrapExpense("10086");
        mockMvc.perform(get("/sample/workflow/definitions/page")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, "10086")
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
    }

    @Test
    @DisplayName("连线扩展属性、明细集合二级列权限与读取侧 HIDDEN 裁剪闭环")
    void shouldVerifyEdgePropertiesCollectionFieldPermissionsAndVisibleFormData() throws Exception {
        String tenant = "tenant-col-mysql";
        bootstrapExpense(tenant);

        // 1. 验证 WorkflowEdge.properties 在 MyBatis-Plus 持久化后经 HTTP 检索无损保留
        MvcResult versionRes = mockMvc.perform(get("/sample/workflow/definitions/"
                        + ExpenseWorkflowScenarioService.EXPENSE_PROCESS_KEY + "/versions/1")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.graph.edges[?(@.edgeId=='e_high_amount')].properties.pointsList.length()").value(2))
                .andExpect(jsonPath("$.data.graph.edges[?(@.edgeId=='e_high_amount')].properties.labelOffset.dx").value(12))
                .andReturn();
        assertThat(readData(versionRes).get("graph").get("edges").isArray()).isTrue();

        // 2. 发起时携带 HIDDEN 子列 internalCostNote 触发 65022；缺 items.amount 触发 65023
        StartExpenseInstanceHttpRequest badHiddenStart = new StartExpenseInstanceHttpRequest();
        badHiddenStart.setProcessKey(ExpenseWorkflowScenarioService.EXPENSE_PROCESS_KEY);
        badHiddenStart.setBusinessKey("EXP-COL-BAD-1");
        badHiddenStart.setFormData(Map.of(
                "amount", 15000,
                "dept", "RD",
                "reason", "设备采购",
                "items", List.of(Map.of("itemName", "机票", "unitPrice", 2000, "amount", 2000, "internalCostNote", "非法注入"))
        ));
        mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(badHiddenStart)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode()));

        StartExpenseInstanceHttpRequest missingAmountStart = new StartExpenseInstanceHttpRequest();
        missingAmountStart.setProcessKey(ExpenseWorkflowScenarioService.EXPENSE_PROCESS_KEY);
        missingAmountStart.setBusinessKey("EXP-COL-BAD-2");
        missingAmountStart.setFormData(Map.of(
                "amount", 15000,
                "dept", "RD",
                "reason", "设备采购",
                "items", List.of(Map.of("itemName", "机票", "unitPrice", 2000))
        ));
        mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(missingAmountStart)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode()));

        // 3. 合法发起带两行明细的高额报销
        StartExpenseInstanceHttpRequest validStart = new StartExpenseInstanceHttpRequest();
        validStart.setProcessKey(ExpenseWorkflowScenarioService.EXPENSE_PROCESS_KEY);
        validStart.setBusinessKey("EXP-COL-OK-1");
        validStart.setTitle("明细权限全链路报销单");
        validStart.setFormData(Map.of(
                "amount", 15000,
                "dept", "RD",
                "reason", "差旅与硬件采购",
                "items", List.of(
                        Map.of("itemName", "机票", "unitPrice", 2000, "amount", 2000),
                        Map.of("itemName", "酒店", "unitPrice", 500, "amount", 1000)
                )
        ));
        MvcResult startRes = mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validStart)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        String instId = readData(startRes).get("id").asText();

        // 4. 部门主管审批：篡改 items[0].unitPrice 触发 65022；漏 items[0].amount 触发 65023
        String deptTaskId = querySingleTodoTaskId(tenant, "mgr_zhang", instId);

        ApproveTaskHttpRequest tamperUnitPrice = new ApproveTaskHttpRequest();
        tamperUnitPrice.setFormData(Map.of("items", List.of(
                Map.of("itemName", "机票", "unitPrice", 1, "amount", 2000),
                Map.of("itemName", "酒店", "unitPrice", 500, "amount", 1000)
        )));
        mockMvc.perform(post("/sample/workflow/tasks/" + deptTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_zhang")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(tamperUnitPrice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode()));

        ApproveTaskHttpRequest missingRowAmount = new ApproveTaskHttpRequest();
        missingRowAmount.setFormData(Map.of("items", List.of(
                Map.of("itemName", "机票", "unitPrice", 2000),
                Map.of("itemName", "酒店", "unitPrice", 500, "amount", 1000)
        )));
        mockMvc.perform(post("/sample/workflow/tasks/" + deptTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_zhang")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(missingRowAmount)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.FIELD_REQUIRED_MISSING.getCode()));

        // 原值浮点回传 (2000.00) 并省略第 2 行 unitPrice（自动回填）+ 写入 auditMemo
        ApproveTaskHttpRequest validDeptApprove = new ApproveTaskHttpRequest();
        validDeptApprove.setComment("明细合规");
        validDeptApprove.setFormData(Map.of(
                "deptRemark", "部门主管核实通过",
                "items", List.of(
                        Map.of("itemName", "机票", "unitPrice", 2000.00, "amount", 2000, "auditMemo", "航旅核验一致"),
                        Map.of("itemName", "酒店", "amount", 1000)
                )
        ));
        mockMvc.perform(post("/sample/workflow/tasks/" + deptTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_zhang")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(validDeptApprove)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 5. 并行流转：法务通过，财务 fin_li 填写顶层 financeRemark 与行内 internalCostNote
        String legalTaskId = querySingleTodoTaskId(tenant, "legal_zhao", instId);
        ApproveTaskHttpRequest legalApprove = new ApproveTaskHttpRequest();
        legalApprove.setFormData(Map.of("legalRemark", "条款无异议"));
        mockMvc.perform(post("/sample/workflow/tasks/" + legalTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "legal_zhao")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(legalApprove)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        String finTaskId = querySingleTodoTaskId(tenant, "fin_li", instId);
        ApproveTaskHttpRequest finApprove = new ApproveTaskHttpRequest();
        finApprove.setFormData(Map.of(
                "financeRemark", "税前核算匹配",
                "items", List.of(
                        Map.of("itemName", "机票", "unitPrice", 2000, "amount", 2000, "internalCostNote", "航司协议底价1650"),
                        Map.of("itemName", "酒店", "unitPrice", 500, "amount", 1000, "internalCostNote", "协议价420")
                )
        ));
        mockMvc.perform(post("/sample/workflow/tasks/" + finTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "fin_li")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(finApprove)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        // 6. 汇聚后进入 committee_sign（vp_chen）：校验任务视角裁剪、实例节点视角裁剪、防猜值侧信道及内存真明文
        String vpTaskId = querySingleTodoTaskId(tenant, "vp_chen", instId);

        mockMvc.perform(get("/sample/workflow/tasks/" + vpTaskId + "/visible-form-data")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "vp_chen"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deptRemark").value("部门主管核实通过"))
                .andExpect(jsonPath("$.data.financeRemark").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].internalCostNote").doesNotExist())
                .andExpect(jsonPath("$.data.items[1].internalCostNote").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].unitPrice").value(2000));

        mockMvc.perform(get("/sample/workflow/instances/" + instId + "/visible-form-data")
                        .param("nodeId", "dept_approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_zhang"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.financeRemark").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].internalCostNote").doesNotExist());

        // 防猜值侧信道：高管虽猜中完全相同的 internalCostNote 原值，仍被 REJECT 拦截 (65022)
        ApproveTaskHttpRequest guessHiddenReq = new ApproveTaskHttpRequest();
        guessHiddenReq.setFormData(Map.of("items", List.of(
                Map.of("itemName", "机票", "unitPrice", 2000, "amount", 2000, "internalCostNote", "航司协议底价1650"),
                Map.of("itemName", "酒店", "unitPrice", 500, "amount", 1000)
        )));
        mockMvc.perform(post("/sample/workflow/tasks/" + vpTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "vp_chen")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(guessHiddenReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(WorkflowResultCode.FIELD_PERMISSION_VIOLATION.getCode()));

        // 外置定义端 strip-hidden-fields 接口非破坏性裁剪验证
        StripHiddenFieldsHttpRequest stripReq = new StripHiddenFieldsHttpRequest();
        Map<String, Object> rawForm = new LinkedHashMap<>();
        rawForm.put("amount", 15000);
        rawForm.put("financeRemark", "保密预算备注");
        rawForm.put("items", List.of(Map.of("itemName", "机票", "amount", 2000, "internalCostNote", "底价秘密")));
        stripReq.setFormData(rawForm);
        mockMvc.perform(post("/sample/workflow/definitions/"
                        + ExpenseWorkflowScenarioService.EXPENSE_PROCESS_KEY + "/versions/1/nodes/dept_approve/strip-hidden-fields")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(stripReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.amount").value(15000))
                .andExpect(jsonPath("$.data.financeRemark").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].internalCostNote").doesNotExist());

        // 原实例详情接口保持完整内存真明文
        mockMvc.perform(get("/sample/workflow/instances/" + instId)
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.formData.financeRemark").value("税前核算匹配"))
                .andExpect(jsonPath("$.data.formData.items[0].internalCostNote").value("航司协议底价1650"))
                .andExpect(jsonPath("$.data.formData.items[1].internalCostNote").value("协议价420"));
    }

    private void bootstrapExpense(String tenantId) throws Exception {
        mockMvc.perform(post("/sample/workflow/definitions/bootstrap-expense")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantId)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.definition.status").value("PUBLISHED"));
    }

    private String querySingleTodoTaskId(String tenantId, String userId, String instanceId) throws Exception {
        MvcResult result = mockMvc.perform(get("/sample/workflow/tasks/todo")
                        .param("instanceId", instanceId)
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, tenantId)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, userId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andReturn();
        JsonNode records = readData(result).get("records");
        assertThat(records).isNotNull();
        assertThat(records.size()).isGreaterThanOrEqualTo(1);
        return records.get(0).get("id").asText();
    }

    private JsonNode readData(MvcResult result) throws Exception {
        JsonNode root = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(root.get("code").asInt()).isEqualTo(200);
        return root.get("data");
    }

    private static ProcessGraph buildSimpleSealGraph(boolean withCycle) {
        WorkflowNode start = WorkflowNode.builder()
                .nodeId("start")
                .nodeName("发起")
                .nodeType(WorkflowNodeType.START)
                .build();
        WorkflowNode approve = WorkflowNode.builder()
                .nodeId("approve")
                .nodeName("用印主管审批")
                .nodeType(WorkflowNodeType.USER_TASK)
                .assigneeConfig(AssigneeConfig.builder()
                        .type(AssigneeType.USERS)
                        .values(List.of("mgr_zhang"))
                        .build())
                .build();
        WorkflowNode end = WorkflowNode.builder()
                .nodeId("end")
                .nodeName("结束")
                .nodeType(WorkflowNodeType.END)
                .build();

        List<WorkflowEdge> edges = withCycle
                ? List.of(
                        WorkflowEdge.builder().edgeId("e1").sourceNodeId("start").targetNodeId("approve").build(),
                        WorkflowEdge.builder().edgeId("e2").sourceNodeId("approve").targetNodeId("end").build(),
                        WorkflowEdge.builder().edgeId("e_cycle").sourceNodeId("approve").targetNodeId("start").build())
                : List.of(
                        WorkflowEdge.builder().edgeId("e1").sourceNodeId("start").targetNodeId("approve").build(),
                        WorkflowEdge.builder().edgeId("e2").sourceNodeId("approve").targetNodeId("end").build());

        return ProcessGraph.builder()
                .nodes(List.of(start, approve, end))
                .edges(edges)
                .build();
    }
}
