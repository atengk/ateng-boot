package io.github.atengk.boot.sample.auditdiff.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.auditdiff.dto.DiffOptionsPreviewRequest;
import io.github.atengk.boot.sample.auditdiff.dto.EmployeeAggregateRequest;
import io.github.atengk.boot.sample.auditdiff.dto.EmployeeLifecycleRequest;
import io.github.atengk.boot.sample.auditdiff.dto.OrderPreviewRecordRequest;
import io.github.atengk.boot.sample.auditdiff.service.SampleAuditScenarioService;
import io.github.atengk.boot.sample.auditdiff.vo.AuditDiffRecordVO;
import io.github.atengk.boot.sample.auditdiff.vo.AuditDiffResultVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 基础对象比对、多源聚合与单次选项覆写控制器
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
@RequestMapping("/sample/audit-diff/basic")
@RequiredArgsConstructor
public class AuditDiffBasicController {

    private final SampleAuditScenarioService scenarioService;

    /**
     * 演示主子表多源聚合比对与立即分发留痕（员工主档案 + 角色集合 + extra 元数据）
     *
     * @param request 员工聚合变更请求
     * @return 冻结后的审计记录视图
     */
    @PostMapping("/employee-aggregate")
    public Result<AuditDiffRecordVO> employeeAggregate(@Valid @RequestBody EmployeeAggregateRequest request) {
        return Result.success(scenarioService.diffAndRecordEmployeeAggregate(request));
    }

    /**
     * 演示单边创建（oldObj=null）或单边删除（newObj=null）全字段语义展开
     *
     * @param request 单边生命周期请求
     * @return 差异计算结果视图
     */
    @PostMapping("/employee-lifecycle")
    public Result<AuditDiffResultVO> employeeLifecycle(@Valid @RequestBody EmployeeLifecycleRequest request) {
        return Result.success(scenarioService.diffEmployeeLifecycle(request));
    }

    /**
     * 演示 Java Record 扫描、ANNOTATED_ONLY 模式与单次 treatBlankAsNull 参数覆写
     *
     * @param request 选项预览请求
     * @return 差异计算结果视图
     */
    @PostMapping("/preview-options")
    public Result<AuditDiffResultVO> previewOptions(@Valid @RequestBody DiffOptionsPreviewRequest request) {
        return Result.success(scenarioService.previewRecordAndOptions(request));
    }

    /**
     * 演示 AuditDiffBuilder 显式组合字段/主键集合/手工条目先构建预览再通过 record 投递留痕
     *
     * @param request 预览并投递留痕请求
     * @return 冻结后的审计记录视图
     */
    @PostMapping("/preview-and-record")
    public Result<AuditDiffRecordVO> previewAndRecord(@Valid @RequestBody OrderPreviewRecordRequest request) {
        return Result.success(scenarioService.previewAndRecordOrder(request));
    }
}
