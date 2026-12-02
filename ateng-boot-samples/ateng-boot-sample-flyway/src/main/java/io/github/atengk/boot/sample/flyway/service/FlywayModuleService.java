package io.github.atengk.boot.sample.flyway.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import io.github.atengk.boot.core.util.BusinessAssert;
import io.github.atengk.boot.flyway.enums.FlywayResultCode;
import io.github.atengk.boot.flyway.exception.FlywayException;
import io.github.atengk.boot.flyway.model.MigrationTarget;
import io.github.atengk.boot.flyway.template.FlywayTemplate;
import io.github.atengk.boot.sample.flyway.config.SampleModuleCallbackTracker;
import io.github.atengk.boot.sample.flyway.entity.BillingPlanEntity;
import io.github.atengk.boot.sample.flyway.entity.WorkflowDefinitionEntity;
import io.github.atengk.boot.sample.flyway.mapper.BillingPlanMapper;
import io.github.atengk.boot.sample.flyway.mapper.WorkflowDefinitionMapper;
import io.github.atengk.boot.sample.flyway.vo.BillingPlanResponse;
import io.github.atengk.boot.sample.flyway.vo.ModuleCleanGuardResponse;
import io.github.atengk.boot.sample.flyway.vo.ModuleHistoryTablesResponse;
import io.github.atengk.boot.sample.flyway.vo.WorkflowDefinitionResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;

/**
 * 同库可插拔模块业务表查询、历史表清单审计与安全防卫演练服务
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Service
@RequiredArgsConstructor
public class FlywayModuleService {

    private final WorkflowDefinitionMapper workflowDefinitionMapper;
    private final BillingPlanMapper billingPlanMapper;
    private final FlywayTemplate flywayTemplate;
    private final SampleModuleCallbackTracker callbackTracker;

    /**
     * 查询由 workflow SPI 模块独立迁移并预置的工作流定义清单
     *
     * @return 工作流定义视图列表（永不为 null）
     */
    public List<WorkflowDefinitionResponse> listWorkflowDefinitions() {
        List<WorkflowDefinitionEntity> entities = workflowDefinitionMapper.selectList(
                new LambdaQueryWrapper<WorkflowDefinitionEntity>().orderByAsc(WorkflowDefinitionEntity::getId));
        if (entities == null || entities.isEmpty()) {
            return Collections.emptyList();
        }
        return entities.stream()
                .map(entity -> WorkflowDefinitionResponse.builder()
                        .id(entity.getId())
                        .processCode(entity.getProcessCode())
                        .processName(entity.getProcessName())
                        .hostDsKey(entity.getHostDsKey())
                        .moduleName(entity.getModuleName())
                        .status(entity.getStatus())
                        .build())
                .toList();
    }

    /**
     * 查询由 billing 模块独立迁移并预置的计费套餐清单
     *
     * @return 计费套餐视图列表（永不为 null）
     */
    public List<BillingPlanResponse> listBillingPlans() {
        List<BillingPlanEntity> entities = billingPlanMapper.selectList(
                new LambdaQueryWrapper<BillingPlanEntity>().orderByAsc(BillingPlanEntity::getId));
        if (entities == null || entities.isEmpty()) {
            return Collections.emptyList();
        }
        return entities.stream()
                .map(entity -> BillingPlanResponse.builder()
                        .id(entity.getId())
                        .planCode(entity.getPlanCode())
                        .planName(entity.getPlanName())
                        .currency(entity.getCurrency())
                        .monthlyPrice(entity.getMonthlyPrice())
                        .moduleName(entity.getModuleName())
                        .status(entity.getStatus())
                        .build())
                .toList();
    }

    /**
     * 查询受管全量历史表、启用态历史表及工作流模块局部回调触发轨迹
     *
     * @return 历史表与回调追踪视图对象
     */
    public ModuleHistoryTablesResponse queryHistoryTables() {
        return ModuleHistoryTablesResponse.builder()
                .managedHistoryTables(flywayTemplate.getManagedHistoryTables())
                .enabledHistoryTables(flywayTemplate.getEnabledHistoryTables())
                .workflowCallbackTables(callbackTracker.getTriggeredTables())
                .build();
    }

    /**
     * 演练针对同库共享模块执行 {@code clean} 时的无条件 {@code CLEAN_FORBIDDEN(62003)} 拦截机制
     *
     * @param moduleName 模块逻辑名称
     * @return 安全拦截演练回执
     */
    public ModuleCleanGuardResponse demonstrateModuleCleanGuard(String moduleName) {
        BusinessAssert.hasText(moduleName, "模块名称 (moduleName) 不能为空");
        String targetKey = MigrationTarget.moduleTargetKey(moduleName);
        try {
            flywayTemplate.clean(targetKey);
            return ModuleCleanGuardResponse.builder()
                    .targetKey(targetKey)
                    .blocked(false)
                    .errorCode(0)
                    .message("未触发模块 clean 拦截")
                    .build();
        } catch (FlywayException ex) {
            return ModuleCleanGuardResponse.builder()
                    .targetKey(targetKey)
                    .blocked(ex.getCode() == FlywayResultCode.CLEAN_FORBIDDEN.getCode())
                    .errorCode(ex.getCode())
                    .message(ex.getMessage())
                    .build();
        }
    }
}
