package io.github.atengk.boot.sample.flyway.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.flyway.enums.BatchExecutionPolicy;
import io.github.atengk.boot.flyway.model.BatchMigrationResult;
import io.github.atengk.boot.flyway.model.BatchOperationResult;
import io.github.atengk.boot.flyway.model.MigrationBaselineResult;
import io.github.atengk.boot.flyway.model.MigrationOutcome;
import io.github.atengk.boot.flyway.model.MigrationRepairResult;
import io.github.atengk.boot.flyway.model.MigrationScriptInfo;
import io.github.atengk.boot.flyway.model.MigrationTargetInfo;
import io.github.atengk.boot.flyway.model.MigrationValidationResult;
import io.github.atengk.boot.flyway.template.FlywayTemplate;
import io.github.atengk.boot.sample.flyway.dto.BatchPolicyRequest;
import io.github.atengk.boot.sample.flyway.dto.ModuleBaselineRequest;
import io.github.atengk.boot.sample.flyway.dto.ModuleBatchBaselineRequest;
import io.github.atengk.boot.sample.flyway.dto.ModuleOperationRequest;
import io.github.atengk.boot.sample.flyway.service.FlywayModuleService;
import io.github.atengk.boot.sample.flyway.vo.BillingPlanResponse;
import io.github.atengk.boot.sample.flyway.vo.ModuleCleanGuardResponse;
import io.github.atengk.boot.sample.flyway.vo.ModuleHistoryTablesResponse;
import io.github.atengk.boot.sample.flyway.vo.WorkflowDefinitionResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 同库多可插拔模块（Module）独立迁移运维、历史表审计与安全防卫控制器
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Validated
@RestController
@RequestMapping("/sample/flyway/module")
@RequiredArgsConstructor
public class FlywayModuleController {

    private final FlywayTemplate flywayTemplate;
    private final FlywayModuleService flywayModuleService;

    /**
     * 查询指定同库模块迁移历史与状态视图
     *
     * @param moduleName 模块逻辑名称（无需 module: 前缀）
     * @return 模块迁移历史视图对象
     */
    @GetMapping("/info")
    public Result<MigrationTargetInfo> infoModule(
            @RequestParam @NotBlank(message = "模块名称 (moduleName) 不能为空") String moduleName) {
        return Result.success(flywayTemplate.infoModule(moduleName));
    }

    /**
     * 聚合探查全部已启用同库模块迁移历史与状态
     *
     * @param policy 可选批量容错策略
     * @return 全模块泛型批量状态回执
     */
    @GetMapping("/info-all")
    public Result<BatchOperationResult<MigrationTargetInfo>> infoAllModules(
            @RequestParam(required = false) BatchExecutionPolicy policy) {
        return Result.success(flywayTemplate.infoAllModules(policy));
    }

    /**
     * 预检指定同库模块待执行迁移脚本清单
     *
     * @param moduleName 模块逻辑名称
     * @return 待迁移脚本列表
     */
    @GetMapping("/pending")
    public Result<List<MigrationScriptInfo>> pendingModule(
            @RequestParam @NotBlank(message = "模块名称 (moduleName) 不能为空") String moduleName) {
        return Result.success(flywayTemplate.pendingModule(moduleName));
    }

    /**
     * 批量预检全部已启用同库模块待迁移脚本清单
     *
     * @param policy 可选批量容错策略
     * @return 全模块泛型批量预检回执
     */
    @GetMapping("/pending-all")
    public Result<BatchOperationResult<List<MigrationScriptInfo>>> pendingAllModules(
            @RequestParam(required = false) BatchExecutionPolicy policy) {
        return Result.success(flywayTemplate.pendingAllModules(policy));
    }

    /**
     * 对指定同库模块触发版本化迁移
     *
     * @param request 模块操作请求 DTO
     * @return 单模块迁移执行结果
     */
    @PostMapping("/migrate")
    public Result<MigrationOutcome> migrateModule(@Valid @RequestBody ModuleOperationRequest request) {
        return Result.success(flywayTemplate.migrateModule(request.getModuleName()));
    }

    /**
     * 按配置或指定容错策略顺序迁移全部已启用同库模块
     *
     * @param request 可选批量策略控制 DTO
     * @return 全模块批量迁移聚合回执
     */
    @PostMapping("/migrate-all")
    public Result<BatchMigrationResult> migrateAllModules(
            @Valid @RequestBody(required = false) BatchPolicyRequest request) {
        return Result.success(flywayTemplate.migrateAllModules(request != null ? request.getPolicy() : null));
    }

    /**
     * 对指定同库模块执行只读一致性校验
     *
     * @param request 模块操作请求 DTO
     * @return 模块校验结果视图对象
     */
    @PostMapping("/validate")
    public Result<MigrationValidationResult> validateModule(@Valid @RequestBody ModuleOperationRequest request) {
        return Result.success(flywayTemplate.validateModule(request.getModuleName()));
    }

    /**
     * 批量校验全部已启用同库模块一致性
     *
     * @param request 可选批量策略控制 DTO
     * @return 全模块批量校验聚合回执
     */
    @PostMapping("/validate-all")
    public Result<BatchMigrationResult> validateAllModules(
            @Valid @RequestBody(required = false) BatchPolicyRequest request) {
        return Result.success(flywayTemplate.validateAllModules(request != null ? request.getPolicy() : null));
    }

    /**
     * 对指定同库模块执行基线初始化
     *
     * @param request 模块基线请求 DTO
     * @return 基线初始化结果
     */
    @PostMapping("/baseline")
    public Result<MigrationBaselineResult> baselineModule(@Valid @RequestBody ModuleBaselineRequest request) {
        return Result.success(flywayTemplate.baselineModule(
                request.getModuleName(), request.getVersion(), request.getDescription()));
    }

    /**
     * 批量对全部已启用同库模块执行基线初始化
     *
     * @param request 可选模块批量基线请求 DTO
     * @return 全模块泛型批量基线回执
     */
    @PostMapping("/baseline-all")
    public Result<BatchOperationResult<MigrationBaselineResult>> baselineAllModules(
            @Valid @RequestBody(required = false) ModuleBatchBaselineRequest request) {
        if (request == null) {
            return Result.success(flywayTemplate.baselineAllModules());
        }
        return Result.success(flywayTemplate.baselineAllModules(
                request.getVersion(), request.getDescription(), request.getPolicy()));
    }

    /**
     * 对指定同库模块执行历史表校验修复
     *
     * @param request 模块操作请求 DTO
     * @return 修复结果
     */
    @PostMapping("/repair")
    public Result<MigrationRepairResult> repairModule(@Valid @RequestBody ModuleOperationRequest request) {
        return Result.success(flywayTemplate.repairModule(request.getModuleName()));
    }

    /**
     * 批量对全部已启用同库模块执行历史表修复
     *
     * @param request 可选批量策略控制 DTO
     * @return 全模块泛型批量修复回执
     */
    @PostMapping("/repair-all")
    public Result<BatchOperationResult<MigrationRepairResult>> repairAllModules(
            @Valid @RequestBody(required = false) BatchPolicyRequest request) {
        return Result.success(flywayTemplate.repairAllModules(request != null ? request.getPolicy() : null));
    }

    /**
     * 演练共享库模块执行 clean 时被无条件拦截（CLEAN_FORBIDDEN / 62003）
     *
     * @param request 模块操作请求 DTO
     * @return 安全拦截演练回执
     */
    @PostMapping("/clean-guard")
    public Result<ModuleCleanGuardResponse> cleanGuard(@Valid @RequestBody ModuleOperationRequest request) {
        return Result.success(flywayModuleService.demonstrateModuleCleanGuard(request.getModuleName()));
    }

    /**
     * 查询受管全量历史表清单、启用态历史表清单与工作流模块局部回调轨迹
     *
     * @return 历史表与回调追踪视图对象
     */
    @GetMapping("/history-tables")
    public Result<ModuleHistoryTablesResponse> historyTables() {
        return Result.success(flywayModuleService.queryHistoryTables());
    }

    /**
     * 查询工作流（workflow）模块独立建表预置的流程定义数据
     *
     * @return 工作流定义视图列表
     */
    @GetMapping("/workflows")
    public Result<List<WorkflowDefinitionResponse>> listWorkflows() {
        return Result.success(flywayModuleService.listWorkflowDefinitions());
    }

    /**
     * 查询计费（billing）模块独立建表预置的套餐配置数据
     *
     * @return 计费套餐视图列表
     */
    @GetMapping("/billing-plans")
    public Result<List<BillingPlanResponse>> listBillingPlans() {
        return Result.success(flywayModuleService.listBillingPlans());
    }
}
