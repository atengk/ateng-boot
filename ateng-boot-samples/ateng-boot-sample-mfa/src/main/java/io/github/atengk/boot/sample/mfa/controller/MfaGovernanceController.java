package io.github.atengk.boot.sample.mfa.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.mfa.model.TotpEnrollment;
import io.github.atengk.boot.mfa.model.TotpOptions;
import io.github.atengk.boot.mfa.model.TotpUri;
import io.github.atengk.boot.mfa.model.TotpVerifyResult;
import io.github.atengk.boot.mfa.properties.MfaProperties;
import io.github.atengk.boot.mfa.replay.MfaReplayGuard;
import io.github.atengk.boot.mfa.template.MfaTemplate;
import io.github.atengk.boot.sample.mfa.dto.CustomOptionsDemoRequest;
import io.github.atengk.boot.sample.mfa.service.AccountMfaDemoService;
import io.github.atengk.boot.sample.mfa.vo.CustomOptionsDemoVO;
import io.github.atengk.boot.sample.mfa.vo.MfaAuditEventVO;
import io.github.atengk.boot.sample.mfa.vo.MfaGovernanceStatusVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * 领域三：MFA 运行时配置状态、按次高阶策略覆写闭环与安全审计治理控制器
 *
 * @author Ateng
 * @since 2026-12-09
 */
@RestController
@RequestMapping("/sample/mfa/governance")
@RequiredArgsConstructor
public class MfaGovernanceController {

    private final MfaTemplate mfaTemplate;
    private final MfaProperties mfaProperties;
    private final MfaReplayGuard replayGuard;
    private final AccountMfaDemoService accountMfaDemoService;

    /**
     * 查看当前激活的 MFA 基线配置、防重放守卫实现类型（单机内存 / Redis）与主体最新水位
     *
     * @param subjectKey 可选受保护主体标识
     * @return 运行态治理巡检视图
     */
    @GetMapping("/status")
    public Result<MfaGovernanceStatusVO> status(
            @RequestParam(value = "subjectKey", required = false) String subjectKey) {
        Long lastStep = (subjectKey != null && !subjectKey.isBlank())
                ? mfaTemplate.getLastAcceptedStep(subjectKey)
                : null;
        return Result.success(MfaGovernanceStatusVO.builder()
                .enabled(mfaProperties.isEnabled())
                .defaultIssuer(mfaProperties.getTotp().getIssuer())
                .defaultAlgorithm(mfaProperties.getTotp().getAlgorithm())
                .defaultDigits(mfaProperties.getTotp().getDigits())
                .defaultPeriodSeconds(mfaProperties.getTotp().getPeriod().getSeconds())
                .defaultAllowedSkew(mfaProperties.getTotp().getAllowedSkew())
                .replayGuardType(replayGuard.getClass().getSimpleName())
                .replayFailurePolicy(mfaProperties.getReplay().getFailurePolicy())
                .replayKeyPrefix(mfaProperties.getReplay().getKeyPrefix())
                .replayExtraTtlSeconds(mfaProperties.getReplay().getExtraTtl().getSeconds())
                .subjectLastAcceptedStep(lastStep)
                .build());
    }

    /**
     * 演示为高敏管理员或特殊租户按次覆写算法（如 SHA256/8位/60秒）并完成首次验码与同窗重放拦截闭环
     *
     * @param request 自定义策略演示请求
     * @return 脱敏后的闭环校验报告视图
     */
    @PostMapping("/custom-options-demo")
    public Result<CustomOptionsDemoVO> customOptionsDemo(@Valid @RequestBody CustomOptionsDemoRequest request) {
        TotpOptions customOptions = MfaTotpController.buildOptions(
                request.getAlgorithm(),
                request.getDigits(),
                request.getPeriodSeconds(),
                request.getAllowedSkew()
        );
        TotpEnrollment enrollment = mfaTemplate.createTotpEnrollment(
                mfaProperties.getTotp().getIssuer(), request.getAccount(), customOptions);
        Instant ts = request.getEpochSeconds() != null
                ? Instant.ofEpochSecond(request.getEpochSeconds())
                : Instant.now();

        String otp = mfaTemplate.generateTotpCode(enrollment.secret(), ts, customOptions);
        TotpVerifyResult first = mfaTemplate.verifyTotp(
                request.getSubjectKey(), enrollment.secret(), otp, ts, customOptions);
        TotpVerifyResult replay = mfaTemplate.verifyTotp(
                request.getSubjectKey(), enrollment.secret(), otp, ts, customOptions);

        String maskedSecret = TotpUri.maskSecret(enrollment.secret());
        String maskedUri = enrollment.otpAuthUri().replaceAll("(secret=)[^&]+", "$1" + maskedSecret);
        return Result.success(CustomOptionsDemoVO.builder()
                .subjectKey(request.getSubjectKey())
                .maskedSecret(maskedSecret)
                .otpAuthUriMasked(maskedUri)
                .algorithm(enrollment.algorithm())
                .digits(enrollment.digits())
                .periodSeconds(enrollment.period().getSeconds())
                .allowedSkew(customOptions.getAllowedSkew() != null
                        ? customOptions.getAllowedSkew()
                        : mfaProperties.getTotp().getAllowedSkew())
                .firstVerifyValid(first.valid())
                .replayBlocked(!replay.valid())
                .build());
    }

    /**
     * 查询经 {@code MfaTotpVerifiedEvent} 监听器采集的零凭据安全审计事件日志（按时间倒序）
     *
     * @return 安全审计事件列表
     */
    @GetMapping("/audit-events")
    public Result<List<MfaAuditEventVO>> auditEvents() {
        return Result.success(accountMfaDemoService.listAuditEvents());
    }
}
