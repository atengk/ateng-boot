package io.github.atengk.boot.sample.auditdiff.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.auditdiff.dto.TransactionalAuditRequest;
import io.github.atengk.boot.sample.auditdiff.dto.UnchangedAuditRequest;
import io.github.atengk.boot.sample.auditdiff.service.SampleAuditScenarioService;
import io.github.atengk.boot.sample.auditdiff.vo.AuditDiffRecordVO;
import io.github.atengk.boot.sample.auditdiff.vo.AuditDispatchTrailVO;
import io.github.atengk.boot.sample.auditdiff.vo.TransactionalAuditVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 事务提交后异步留痕、无变更跳过控制与内存流水观测控制器
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
@RequestMapping("/sample/audit-diff/dispatch")
@RequiredArgsConstructor
public class AuditDiffDispatchController {

    private final SampleAuditScenarioService scenarioService;

    /**
     * 演示 Spring 事务提交后异步存储/事件留痕与抛异常回滚零幻影记录对照
     *
     * @param request 事务提交或模拟回滚请求
     * @return 事务执行前后的异步落库对照结果
     */
    @PostMapping("/tx-update")
    public Result<TransactionalAuditVO> txUpdate(@Valid @RequestBody TransactionalAuditRequest request) {
        return Result.success(scenarioService.executeTransactionalDiff(request));
    }

    /**
     * 演示无字段变更时的默认静默跳过与强制留痕对照
     *
     * @param request 无变更对照请求
     * @return 审计记录视图
     */
    @PostMapping("/unchanged-check")
    public Result<AuditDiffRecordVO> unchangedCheck(@Valid @RequestBody UnchangedAuditRequest request) {
        return Result.success(scenarioService.checkUnchangedDispatch(request));
    }

    /**
     * 查询内存审计存储累计流水、领域事件数与异步上下文透传快照
     *
     * @return 审计流水总览视图
     */
    @GetMapping("/records")
    public Result<AuditDispatchTrailVO> records() {
        return Result.success(scenarioService.getAuditTrail());
    }

    /**
     * 清空内存审计快照与统计计数器
     *
     * @return 成功响应
     */
    @DeleteMapping("/records")
    public Result<Void> clearRecords() {
        scenarioService.clearAuditTrail();
        return Result.success();
    }
}
