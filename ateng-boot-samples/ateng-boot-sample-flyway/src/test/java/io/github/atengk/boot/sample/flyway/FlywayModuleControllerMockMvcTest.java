package io.github.atengk.boot.sample.flyway;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * {@link io.github.atengk.boot.sample.flyway.controller.FlywayModuleController} 同库多模块端到端 MockMvc 集成测试
 *
 * @author Ateng
 * @since 2026-12-02
 */
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("FlywayModuleController 同库多模块端到端集成测试")
class FlywayModuleControllerMockMvcTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    @DisplayName("验证同库 workflow/billing 模块全接口、局部回调零广播污染、孤儿 YAML 跳过及 clean 无条件阻断")
    void shouldExposeModuleEndpointsWithExtensionIsolationAndCleanGuard() throws Exception {
        // 1. 单模块与全模块信息探查（全局 JavaMigration 不得污染模块历史脚本）
        mockMvc.perform(get("/sample/flyway/module/info").param("moduleName", "workflow"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.targetKey").value("module:workflow"))
                .andExpect(jsonPath("$.data.currentVersion").value("1"))
                .andExpect(jsonPath("$.data.scripts[*].description").value(not(hasItem("SeedPlatformPresetTenantMigration"))));

        mockMvc.perform(get("/sample/flyway/module/info-all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.allSuccess").value(true))
                .andExpect(jsonPath("$.data.totalTargets").value(2))
                .andExpect(jsonPath("$.data.results['module:workflow'].currentVersion").value("1"))
                .andExpect(jsonPath("$.data.results['module:billing'].currentVersion").value("1"))
                .andExpect(jsonPath("$.data.results['module:billing'].scripts[*].description")
                        .value(not(hasItem("SeedPlatformPresetTenantMigration"))));

        // 2. pending 与 pending-all 预检
        mockMvc.perform(get("/sample/flyway/module/pending").param("moduleName", "workflow"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data").isArray())
                .andExpect(jsonPath("$.data", hasSize(0)));

        mockMvc.perform(get("/sample/flyway/module/pending-all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.allSuccess").value(true))
                .andExpect(jsonPath("$.data.results['module:workflow']", hasSize(0)))
                .andExpect(jsonPath("$.data.results['module:billing']", hasSize(0)));

        // 3. 单模块与全模块 migrate / validate / repair / baseline
        mockMvc.perform(post("/sample/flyway/module/migrate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moduleName\":\"workflow\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.success").value(true))
                .andExpect(jsonPath("$.data.targetKey").value("module:workflow"));

        mockMvc.perform(post("/sample/flyway/module/migrate-all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.allSuccess").value(true))
                .andExpect(jsonPath("$.data.totalTargets").value(2));

        mockMvc.perform(post("/sample/flyway/module/validate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moduleName\":\"billing\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.valid").value(true));

        mockMvc.perform(post("/sample/flyway/module/validate-all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.allSuccess").value(true));

        mockMvc.perform(post("/sample/flyway/module/baseline")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moduleName\":\"workflow\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.targetKey").value("module:workflow"));

        mockMvc.perform(post("/sample/flyway/module/baseline-all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.allSuccess").value(true));

        mockMvc.perform(post("/sample/flyway/module/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moduleName\":\"workflow\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.targetKey").value("module:workflow"));

        mockMvc.perform(post("/sample/flyway/module/repair-all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.allSuccess").value(true));

        // 4. clean 无条件禁令防卫演练 -> blocked=true & 62003
        mockMvc.perform(post("/sample/flyway/module/clean-guard")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moduleName\":\"workflow\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.targetKey").value("module:workflow"))
                .andExpect(jsonPath("$.data.blocked").value(true))
                .andExpect(jsonPath("$.data.errorCode").value(62003));

        // 5. 全量历史表清单（包含 orphan legacy_report）、启用态历史表及局部回调零广播轨迹
        mockMvc.perform(get("/sample/flyway/module/history-tables"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.managedHistoryTables").value(hasItem("flyway_schema_history")))
                .andExpect(jsonPath("$.data.managedHistoryTables").value(hasItem("log_flyway_schema_history")))
                .andExpect(jsonPath("$.data.managedHistoryTables").value(hasItem("flyway_schema_history_workflow")))
                .andExpect(jsonPath("$.data.managedHistoryTables").value(hasItem("flyway_schema_history_billing")))
                .andExpect(jsonPath("$.data.managedHistoryTables").value(hasItem("flyway_schema_history_legacy_report")))
                .andExpect(jsonPath("$.data.enabledHistoryTables").value(hasItem("flyway_schema_history_workflow")))
                .andExpect(jsonPath("$.data.enabledHistoryTables").value(hasItem("flyway_schema_history_billing")))
                .andExpect(jsonPath("$.data.enabledHistoryTables").value(not(hasItem("flyway_schema_history_legacy_report"))))
                .andExpect(jsonPath("$.data.workflowCallbackTables", hasItem("flyway_schema_history_workflow")))
                .andExpect(jsonPath("$.data.workflowCallbackTables", not(hasItem("flyway_schema_history"))))
                .andExpect(jsonPath("$.data.workflowCallbackTables", not(hasItem("flyway_schema_history_billing"))));

        // 6. 业务表 VO 查询与上下文占位符结果验证（Zero-Entity-Leakage）
        mockMvc.perform(get("/sample/flyway/module/workflows"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[0].processCode").value("LEAVE_APPROVAL"))
                .andExpect(jsonPath("$.data[0].hostDsKey").value("master"))
                .andExpect(jsonPath("$.data[0].moduleName").value("workflow"));

        mockMvc.perform(get("/sample/flyway/module/billing-plans"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[0].planCode").value("PRO_MONTHLY"))
                .andExpect(jsonPath("$.data[0].currency").value("CNY"))
                .andExpect(jsonPath("$.data[0].moduleName").value("billing"));

        // 7. Web 边界负向校验：空白 moduleName 触发 JSR-303 参数校验 (400)，未知模块触发 TARGET_NOT_FOUND (62004)
        mockMvc.perform(get("/sample/flyway/module/info").param("moduleName", " "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(post("/sample/flyway/module/migrate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"moduleName\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(get("/sample/flyway/module/info").param("moduleName", "non_existent_module"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(62004));
    }
}
