package io.github.atengk.boot.sample.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.sample.workflow.config.SampleWorkflowEventRecorder;
import io.github.atengk.boot.sample.workflow.config.WorkflowSampleContextFilter;
import io.github.atengk.boot.sample.workflow.dto.ApproveTaskHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.BatchCcReadHttpRequest;
import io.github.atengk.boot.sample.workflow.dto.StartExpenseInstanceHttpRequest;
import io.github.atengk.boot.sample.workflow.service.ExpenseWorkflowScenarioService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code ateng-boot-sample-workflow} H2 PostgreSQL 兼容模式全链路 MockMvc 端到端集成测试
 * <p>
 * 重点验证 PostgreSQL DDL 迁移（{@code oa_*} 表前缀）、{@code MyBatis-Plus} JSONB/VARCHAR 字段存储
 * 以及全局行级多租户开启下纯数字租户 {@code "10086"} 与字符串租户协同零冲突运行。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-14
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:sample_workflow_pg_db;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
})
class SampleWorkflowPostgreSqlIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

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
    @DisplayName("H2 PostgreSQL 模式：Flyway PG 方言迁移、纯数字租户全流程流转与批量 CC 核销闭环")
    void shouldRunWorkflowLifecycleOnPostgreSqlDialect() throws Exception {
        Integer historyCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM flyway_schema_history_workflow", Integer.class);
        assertThat(historyCount).isGreaterThanOrEqualTo(1);
        Integer instanceTableCheck = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM oa_instance", Integer.class);
        assertThat(instanceTableCheck).isNotNull();

        String numericTenant = "10086";

        mockMvc.perform(post("/sample/workflow/definitions/bootstrap-expense")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, numericTenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "admin_pg"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.publishedVersion.versionNo").value(1))
                .andExpect(jsonPath("$.data.publishedVersion.graph.edges[?(@.edgeId=='e_high_amount')].properties.pointsList.length()").value(2))
                .andExpect(jsonPath("$.data.publishedVersion.graph.edges[?(@.edgeId=='e_high_amount')].properties.labelOffset.dx").value(12));

        // 发起常规金额报销单 (4500 < 10000)，携带明细集合与人工抄送接收人
        StartExpenseInstanceHttpRequest startReq = new StartExpenseInstanceHttpRequest();
        startReq.setProcessKey(ExpenseWorkflowScenarioService.EXPENSE_PROCESS_KEY);
        startReq.setBusinessKey("PG-EXP-001");
        startReq.setTitle("PostgreSQL 方言差旅报销");
        startReq.setFormData(Map.of(
                "amount", 4500,
                "dept", "SALES",
                "reason", "客户巡检差旅",
                "items", List.of(Map.of("itemName", "高铁差旅", "unitPrice", 1500, "amount", 4500))
        ));
        startReq.setCcUserIds(List.of("audit_archiver"));

        MvcResult startRes = mockMvc.perform(post("/sample/workflow/instances/start")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, numericTenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "bob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(startReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"))
                .andExpect(jsonPath("$.data.variables.riskLevel").value("NORMAL"))
                .andReturn();
        String instId = readData(startRes).get("id").asText();

        // SALES 部门 level=1 解析到 mgr_qian，验证任务视角可见表单接口在 PG 模式可用
        String mgrTaskId = querySingleTodoTaskId(numericTenant, "mgr_qian", instId);
        mockMvc.perform(get("/sample/workflow/tasks/" + mgrTaskId + "/visible-form-data")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, numericTenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_qian"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].itemName").value("高铁差旅"));

        mockMvc.perform(post("/sample/workflow/tasks/" + mgrTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, numericTenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "mgr_qian")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"销售主管同意\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("RUNNING"));

        // 进入常规或签 finance_fast_audit，由 fin_wang 批结
        String finTaskId = querySingleTodoTaskId(numericTenant, "fin_wang", instId);
        ApproveTaskHttpRequest finApprove = new ApproveTaskHttpRequest();
        finApprove.setComment("票据核验无误");
        finApprove.setFormData(Map.of("financeRemark", "同意报销"));
        mockMvc.perform(post("/sample/workflow/tasks/" + finTaskId + "/approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, numericTenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "fin_wang")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(finApprove)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));

        // 验证实例视角按 dept_approve 裁剪了 financeRemark（而原始实例保持真明文）
        mockMvc.perform(get("/sample/workflow/instances/" + instId + "/visible-form-data")
                        .param("nodeId", "dept_approve")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, numericTenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "bob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.financeRemark").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].amount").value(4500));

        // audit_archiver 收到 2 条 CC（发起手动 + cc_archive 节点），批量核销已读
        MvcResult ccPage = mockMvc.perform(get("/sample/workflow/cc/page")
                        .param("instanceId", instId)
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, numericTenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "audit_archiver"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andReturn();
        JsonNode ccRecords = readData(ccPage).get("records");
        BatchCcReadHttpRequest batchRead = new BatchCcReadHttpRequest();
        batchRead.setCcIds(List.of(ccRecords.get(0).get("id").asLong(), ccRecords.get(1).get("id").asLong()));

        mockMvc.perform(post("/sample/workflow/cc/read-batch")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, numericTenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "audit_archiver")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(batchRead)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(2));

        MvcResult unreadRes = mockMvc.perform(get("/sample/workflow/cc/unread-count")
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, numericTenant)
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "audit_archiver"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(readData(unreadRes).asLong()).isZero();

        // 另一字符串租户完全隔离
        mockMvc.perform(get("/sample/workflow/instances/" + instId)
                        .header(WorkflowSampleContextFilter.HEADER_TENANT_ID, "tenant-other-pg")
                        .header(WorkflowSampleContextFilter.HEADER_USER_ID, "alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.nullValue()));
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
}
