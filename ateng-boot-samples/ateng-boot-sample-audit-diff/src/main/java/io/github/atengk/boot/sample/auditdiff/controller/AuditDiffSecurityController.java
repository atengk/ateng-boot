package io.github.atengk.boot.sample.auditdiff.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.auditdiff.dto.AccountSecurityDiffRequest;
import io.github.atengk.boot.sample.auditdiff.dto.SystemParamDiffRequest;
import io.github.atengk.boot.sample.auditdiff.service.SampleAuditScenarioService;
import io.github.atengk.boot.sample.auditdiff.vo.AuditDiffResultVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 三道 Fail-Safe 安全防线与动态条件敏感遮蔽控制器
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
@RequestMapping("/sample/audit-diff/security")
@RequiredArgsConstructor
public class AuditDiffSecurityController {

    private final SampleAuditScenarioService scenarioService;

    /**
     * 演示账号安全档案变更对照（防线 1 PII 脱敏、防线 2 词尾/显式加密熔断与非敏元数据防误杀）
     *
     * @param request 账号安全变更请求
     * @return 零明文保护差异结果视图
     */
    @PostMapping("/account-update")
    public Result<AuditDiffResultVO> accountUpdate(@Valid @RequestBody AccountSecurityDiffRequest request) {
        return Result.success(scenarioService.diffAccountSecurity(request));
    }

    /**
     * 演示防线 3 动态条件敏感遮蔽（SystemConfigParam 宿主标记与动态 Map 敏感前缀键值）
     *
     * @param request 系统参数变更请求
     * @return 动态遮蔽差异结果视图
     */
    @PostMapping("/system-params")
    public Result<AuditDiffResultVO> systemParams(@Valid @RequestBody SystemParamDiffRequest request) {
        return Result.success(scenarioService.diffSystemParams(request));
    }
}
