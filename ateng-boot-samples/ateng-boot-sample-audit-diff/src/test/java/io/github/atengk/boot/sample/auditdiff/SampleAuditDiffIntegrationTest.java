package io.github.atengk.boot.sample.auditdiff;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.atengk.boot.core.context.TenantContextHolder;
import io.github.atengk.boot.core.context.UserContextHolder;
import io.github.atengk.boot.core.util.JsonUtil;
import io.github.atengk.boot.sample.auditdiff.config.SampleAuditRecordStore;
import io.github.atengk.boot.sample.auditdiff.config.SampleDictResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@code ateng-boot-sample-audit-diff} 四大领域控制器 MockMvc 离线端到端集成测试
 *
 * @author Ateng
 * @since 2026-12-14
 */
@SpringBootTest
@AutoConfigureMockMvc
class SampleAuditDiffIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private SampleAuditRecordStore recordStore;

    @Autowired
    private SampleDictResolver dictResolver;

    @AfterEach
    void tearDown() {
        recordStore.clear();
        dictResolver.resetStats();
        MDC.clear();
        TenantContextHolder.clear();
        UserContextHolder.clear();
    }

    @Test
    @DisplayName("基础域：主子表多源聚合、PII 脱敏、字典译文与异步四维上下文透传全绿闭环")
    void shouldAggregateEmployeeAndRolesAndDispatchAsync() throws Exception {
        String requestBody = """
                {
                  "employeeId": "EMP-1001",
                  "newName": "张明（技术总监）",
                  "newDeptCode": "D002",
                  "newMobile": "13987654321",
                  "newSalary": 15000.00,
                  "newCity": "杭州",
                  "newRoleCodes": ["ADMIN", "AUDITOR"],
                  "approvalRemark": "晋升兼任"
                }
                """;

        MvcResult mvcResult = mockMvc.perform(post("/sample/audit-diff/basic/employee-aggregate")
                        .header("X-Trace-Id", "trace-diff-e2e-01")
                        .header("X-Tenant-Id", "tenant-hr-prod")
                        .header("X-User-Id", "u-1001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.bizType").value("EMPLOYEE"))
                .andExpect(jsonPath("$.data.bizName").value("员工档案"))
                .andExpect(jsonPath("$.data.bizId").value("EMP-1001"))
                .andExpect(jsonPath("$.data.operateType").value("UPDATE"))
                .andExpect(jsonPath("$.data.operatorUserId").value("u-1001"))
                .andExpect(jsonPath("$.data.operatorUserName").value("张明"))
                .andExpect(jsonPath("$.data.extra.source").value("HR_PORTAL"))
                .andReturn();

        String json = mvcResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json).doesNotContain("13987654321").doesNotContain("13812345678");
        assertThat(json).doesNotContain("internalNote").doesNotContain("updateTime");
        assertThat(json).doesNotContain("monthlySalary");
        assertThat(json).contains("研发中心").contains("产品设计部");
        assertThat(json).contains("系统管理员").contains("合规审计员");

        assertThat(recordStore.awaitCounts(1, 1, 2000L)).isTrue();

        mockMvc.perform(get("/sample/audit-diff/dispatch/records"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.storedCount").value(1))
                .andExpect(jsonPath("$.data.eventCount").value(1))
                .andExpect(jsonPath("$.data.lastAsyncTraceId").value("trace-diff-e2e-01"))
                .andExpect(jsonPath("$.data.lastAsyncTenantId").value("tenant-hr-prod"))
                .andExpect(jsonPath("$.data.lastAsyncUserId").value("u-1001"));
    }

    @Test
    @DisplayName("基础域：单边新增/删除全字段语义展开、Java Record 扫描与 treatBlankAsNull 覆写")
    void shouldSupportLifecycleAndRecordOptionsPreview() throws Exception {
        // 1. 单边创建
        mockMvc.perform(post("/sample/audit-diff/basic/employee-lifecycle")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeId\":\"EMP-2002\",\"name\":\"王磊\",\"deptCode\":\"D001\",\"mobile\":\"13700008888\",\"deleteMode\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operateType").value("INSERT"))
                .andExpect(jsonPath("$.data.hasChanged").value(true))
                .andExpect(jsonPath("$.data.items[0].changeType").value("ADDED"));

        // 2. 单边删除
        mockMvc.perform(post("/sample/audit-diff/basic/employee-lifecycle")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeId\":\"EMP-2002\",\"name\":\"王磊\",\"deptCode\":\"D001\",\"mobile\":\"13700008888\",\"deleteMode\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.operateType").value("DELETE"))
                .andExpect(jsonPath("$.data.hasChanged").value(true))
                .andExpect(jsonPath("$.data.items[0].changeType").value("REMOVED"));

        // 3. Java Record ANNOTATED_ONLY + treatBlankAsNull=true
        mockMvc.perform(post("/sample/audit-diff/basic/preview-options")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldDisplayName\":\"张明\",\"newDisplayName\":\"张明\",\"oldBio\":null,\"newBio\":\"   \",\"treatBlankAsNull\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bizType").value("EMPLOYEE_BRIEF"))
                .andExpect(jsonPath("$.data.hasChanged").value(false))
                .andExpect(jsonPath("$.data.changedCount").value(0));

        // 4. treatBlankAsNull=false 严格区分 null 与空白串
        mockMvc.perform(post("/sample/audit-diff/basic/preview-options")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"oldDisplayName\":\"张明\",\"newDisplayName\":\"张明\",\"oldBio\":null,\"newBio\":\"   \",\"treatBlankAsNull\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasChanged").value(true))
                .andExpect(jsonPath("$.data.items[0].fieldPath").value("bio"));
    }

    @Test
    @DisplayName("复杂结构域：复合集合 elementKey=skuId 主键对齐、枚举字典批量防 N+1 与防爆截断")
    void shouldAlignOrderItemsBatchResolveDictAndEnforceTruncation() throws Exception {
        MvcResult orderMvcResult = mockMvc.perform(post("/sample/audit-diff/complex/order-items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"SO-20261214-001\",\"newStatusCode\":\"SHIPPED\",\"newOwnerDept\":\"D004\",\"item1NewQty\":5,\"item1NewPrice\":299.00,\"addItem3\":true,\"removeItem2\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.diffResult.bizType").value("SALES_ORDER"))
                .andExpect(jsonPath("$.data.diffResult.hasChanged").value(true))
                .andReturn();

        JsonNode root = JsonUtil.readTree(orderMvcResult.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(root.path("data").path("resolveBatchCalls").asInt()).isLessThanOrEqualTo(2);
        String orderJson = orderMvcResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(orderJson).contains("已支付").contains("已发货");
        assertThat(orderJson).contains("items[skuId=SKU-A01].quantity");
        assertThat(orderJson).contains("items[skuId=SKU-C03]");
        assertThat(orderJson).contains("approvalSteps[0]").contains("主管审核").contains("财务复核");
        assertThat(orderJson).contains("华东履约仓").contains("华南履约仓");

        // 防爆截断验证（含字段级 maxLength = 12 覆写全局 maxValueLength = 24）
        MvcResult truncResult = mockMvc.perform(post("/sample/audit-diff/complex/truncation-preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"maxValueLength\":24,\"maxDiffItems\":4,\"maxSummaryLength\":60,\"textLength\":100,\"mapEntryCount\":8}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.truncated").value(true))
                .andExpect(jsonPath("$.data.changedCount").value(4))
                .andExpect(jsonPath("$.data.totalChangedCount").value(10))
                .andExpect(jsonPath("$.data.items[0].truncated").value(true))
                .andExpect(jsonPath("$.data.items[1].fieldPath").value("shortNote"))
                .andExpect(jsonPath("$.data.items[1].truncated").value(true))
                .andReturn();
        String truncJson = truncResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode shortNoteNode = findItem(JsonUtil.readTree(truncJson).path("data").path("items"), "shortNote");
        assertThat(shortNoteNode.path("newRawValue").asText()).isEqualTo("更新后超长审批备注文案-...(truncated, total=38)");
    }

    @Test
    @DisplayName("安全防线域：三道 Fail-Safe 零明文对照、非敏后缀防误杀与动态敏感键 Fail-Closed 遮蔽")
    void shouldEnforceThreeLineSecurityDefensesWithoutFalsePositives() throws Exception {
        MvcResult accountResult = mockMvc.perform(post("/sample/audit-diff/security/account-update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasChanged").value(true))
                .andReturn();

        String accountJson = accountResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(accountJson)
                .doesNotContain("13911112222")
                .doesNotContain("110101199203084321")
                .doesNotContain("6222021001122334455")
                .doesNotContain("DemoPassword@2026")
                .doesNotContain("demo-api-secret-v2")
                .doesNotContain("demo-wh-key-v2")
                .doesNotContain("ENC_V2_SAMPLE_28000");

        JsonNode itemsNode = JsonUtil.readTree(accountJson).path("data").path("items");
        assertThat(findItem(itemsNode, "mobile").path("protectionMode").asText()).isEqualTo("MASKED");
        assertThat(findItem(itemsNode, "idCard").path("protectionMode").asText()).isEqualTo("MASKED");
        assertThat(findItem(itemsNode, "bankCard").path("protectionMode").asText()).isEqualTo("MASKED");
        assertThat(findItem(itemsNode, "loginPassword").path("protectionMode").asText()).isEqualTo("ENCRYPTED");
        assertThat(findItem(itemsNode, "loginPassword").path("newRawValue").asText()).isEqualTo("***[ENCRYPTED_CHANGED]");
        assertThat(findItem(itemsNode, "apiSecretKey").path("protectionMode").asText()).isEqualTo("ENCRYPTED");
        assertThat(findItem(itemsNode, "webhookKey").path("protectionMode").asText()).isEqualTo("ENCRYPTED");
        assertThat(findItem(itemsNode, "salaryCipher").path("protectionMode").asText()).isEqualTo("ENCRYPTED");
        assertThat(findItem(itemsNode, "passwordRetryCount").path("protectionMode").asText()).isEqualTo("NONE");
        assertThat(findItem(itemsNode, "passwordRetryCount").path("newRawValue").asText()).isEqualTo("2");
        assertThat(findItem(itemsNode, "tokenExpireTime").path("protectionMode").asText()).isEqualTo("NONE");

        // 防线 3：SystemConfigParam + Map 动态敏感前缀键遮蔽
        MvcResult sysParamResult = mockMvc.perform(post("/sample/audit-diff/security/system-params")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk())
                .andReturn();

        String sysJson = sysParamResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(sysJson)
                .doesNotContain("demo-old-param-value")
                .doesNotContain("demo-new-param-value")
                .doesNotContain("hook-v1")
                .doesNotContain("hook-v2");
        JsonNode sysItems = JsonUtil.readTree(sysJson).path("data").path("items");
        assertThat(findItem(sysItems, "paramValue").path("protectionMode").asText()).isEqualTo("REDACTED");
        assertThat(findItem(sysItems, "paramValue").path("newRawValue").asText()).isEqualTo("***[PROTECTED]");
        assertThat(findItem(sysItems, "params.secret.webhookEndpoint").path("protectionMode").asText()).isEqualTo("REDACTED");
        assertThat(findItem(sysItems, "params.app.region").path("protectionMode").asText()).isEqualTo("NONE");
        assertThat(findItem(sysItems, "params.app.region").path("newRawValue").asText()).isEqualTo("cn-hangzhou-b");
    }

    @Test
    @DisplayName("分发控制域：事务提交异步留痕 vs 回滚零幻影记录与无变更开关控制")
    void shouldDispatchAfterCommitSkipOnRollbackAndHandleUnchangedFlag() throws Exception {
        // 1. 事务模拟回滚：不得产生任何异步留痕记录
        mockMvc.perform(post("/sample/audit-diff/dispatch/tx-update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeId\":\"EMP-TX-RB\",\"newName\":\"回滚姓名\",\"newDeptCode\":\"D002\",\"simulateRollback\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.committed").value(false))
                .andExpect(jsonPath("$.data.rolledBack").value(true))
                .andExpect(jsonPath("$.data.storedCountBefore").value(0))
                .andExpect(jsonPath("$.data.storedCountAfter").value(0));

        // 2. 事务正常提交：触发事务提交后异步持久化与领域事件
        mockMvc.perform(post("/sample/audit-diff/dispatch/tx-update")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeId\":\"EMP-TX-OK\",\"newName\":\"已提交姓名\",\"newDeptCode\":\"D002\",\"simulateRollback\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.committed").value(true))
                .andExpect(jsonPath("$.data.rolledBack").value(false))
                .andExpect(jsonPath("$.data.storedCountAfter").value(1));

        // 3. 无变更默认跳过
        MvcResult unchangedSkip = mockMvc.perform(post("/sample/audit-diff/dispatch/unchanged-check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeId\":\"EMP-SAME-01\",\"recordWhenUnchanged\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasChanged").value(false))
                .andReturn();
        assertThat(JsonUtil.readTree(unchangedSkip.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .path("data").path("recordId").isNull()).isTrue();

        // 4. 开启 recordWhenUnchanged=true 强制冻结分发
        mockMvc.perform(post("/sample/audit-diff/dispatch/unchanged-check")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeId\":\"EMP-SAME-02\",\"recordWhenUnchanged\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.hasChanged").value(false))
                .andExpect(jsonPath("$.data.recordId").isNotEmpty());

        assertThat(recordStore.awaitCounts(2, 2, 2000L)).isTrue();

        // 5. 清空内存审计快照
        mockMvc.perform(delete("/sample/audit-diff/dispatch/records"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        mockMvc.perform(get("/sample/audit-diff/dispatch/records"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.storedCount").value(0));
    }

    @Test
    @DisplayName("基础域：AuditDiffBuilder.compareField/compareKeyedCollection/addItem 构建预览与 template.record 留痕闭环")
    void shouldSupportBuilderFieldKeyedAddItemAndExplicitRecord() throws Exception {
        MvcResult result = mockMvc.perform(post("/sample/audit-diff/basic/preview-and-record")
                        .header("X-Trace-Id", "trace-preview-record-01")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"SO-20261214-009\",\"oldRemark\":\"常规发货\",\"newRemark\":\"加急冷链直发\",\"item1NewQty\":3,\"manualConfirmItemLabel\":\"客户加急确认\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.bizType").value("SALES_ORDER"))
                .andExpect(jsonPath("$.data.bizName").value("销售订单"))
                .andExpect(jsonPath("$.data.bizId").value("SO-20261214-009"))
                .andExpect(jsonPath("$.data.extra.source").value("ORDER_PREVIEW_CONFIRM"))
                .andReturn();

        String json = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        JsonNode items = JsonUtil.readTree(json).path("data").path("items");
        assertThat(findItem(items, "remark").path("newDisplayValue").asText()).isEqualTo("加急冷链直发");
        assertThat(findItem(items, "items[skuId=SKU-A01].quantity").path("newDisplayValue").asText()).isEqualTo("3");
        assertThat(findItem(items, "manualReviewFlag").path("newDisplayValue").asText()).isEqualTo("客户加急确认");

        assertThat(recordStore.awaitCounts(1, 1, 2000L)).isTrue();
    }

    private static JsonNode findItem(JsonNode itemsNode, String fieldPath) {
        for (JsonNode item : itemsNode) {
            if (fieldPath.equals(item.path("fieldPath").asText())) {
                return item;
            }
        }
        throw new AssertionError("未找到目标字段变更条目: " + fieldPath);
    }
}
