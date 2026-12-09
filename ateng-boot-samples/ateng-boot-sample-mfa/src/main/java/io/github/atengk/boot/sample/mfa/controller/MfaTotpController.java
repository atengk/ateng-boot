package io.github.atengk.boot.sample.mfa.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.mfa.core.TotpEngine;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import io.github.atengk.boot.mfa.model.TotpEnrollment;
import io.github.atengk.boot.mfa.model.TotpOptions;
import io.github.atengk.boot.mfa.model.TotpUri;
import io.github.atengk.boot.mfa.model.TotpVerifyResult;
import io.github.atengk.boot.mfa.properties.MfaProperties;
import io.github.atengk.boot.mfa.template.MfaTemplate;
import io.github.atengk.boot.sample.mfa.dto.TotpEnrollRequest;
import io.github.atengk.boot.sample.mfa.dto.TotpGenerateCodeRequest;
import io.github.atengk.boot.sample.mfa.dto.TotpParseUriRequest;
import io.github.atengk.boot.sample.mfa.dto.TotpStatelessVerifyRequest;
import io.github.atengk.boot.sample.mfa.dto.TotpVerifyRequest;
import io.github.atengk.boot.sample.mfa.vo.TotpCodeVO;
import io.github.atengk.boot.sample.mfa.vo.TotpEnrollVO;
import io.github.atengk.boot.sample.mfa.vo.TotpUriVO;
import io.github.atengk.boot.sample.mfa.vo.TotpVerifyVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;

/**
 * 领域一：TOTP 动态口令开户、URI 对称解析与双轨防重放校验控制器
 *
 * @author Ateng
 * @since 2026-12-09
 */
@RestController
@RequestMapping("/sample/mfa/totp")
@RequiredArgsConstructor
public class MfaTotpController {

    private final MfaTemplate mfaTemplate;
    private final MfaProperties mfaProperties;

    /**
     * 为账户生成全新 TOTP 密钥与安全 otpauth://totp/ 绑定链接
     *
     * @param request 开户请求参数
     * @return TOTP 绑定视图
     */
    @PostMapping("/enroll")
    public Result<TotpEnrollVO> enroll(@Valid @RequestBody TotpEnrollRequest request) {
        TotpOptions options = buildOptions(
                request.getAlgorithm(), request.getDigits(), request.getPeriodSeconds(), request.getAllowedSkew());
        TotpEnrollment enrollment = mfaTemplate.createTotpEnrollment(
                request.getIssuer(), request.getAccount(), options);
        return Result.success(TotpEnrollVO.builder()
                .secret(enrollment.secret())
                .otpAuthUri(enrollment.otpAuthUri())
                .issuer(enrollment.issuer())
                .account(enrollment.account())
                .algorithm(enrollment.algorithm())
                .digits(enrollment.digits())
                .periodSeconds(enrollment.period().getSeconds())
                .build());
    }

    /**
     * 对称解析并校验 otpauth://totp/ URI（返回密钥脱敏摘要）
     *
     * @param request URI 解析请求
     * @return 脱敏后的 URI 参数视图
     */
    @PostMapping("/parse-uri")
    public Result<TotpUriVO> parseUri(@Valid @RequestBody TotpParseUriRequest request) {
        TotpUri parsed = mfaTemplate.parseTotpUri(request.getUri());
        return Result.success(TotpUriVO.builder()
                .issuer(parsed.issuer())
                .account(parsed.account())
                .maskedSecret(TotpUri.maskSecret(parsed.secret()))
                .algorithm(parsed.algorithm())
                .digits(parsed.digits())
                .periodSeconds(parsed.period().getSeconds())
                .build());
    }

    /**
     * 计算指定密钥在当前或指定 Unix 时间戳下的动态口令（便于本地联调与自动化测试模拟客户端）
     *
     * @param request 生成请求
     * @return 动态口令及步长信息
     */
    @PostMapping("/generate-code")
    public Result<TotpCodeVO> generateCode(@Valid @RequestBody TotpGenerateCodeRequest request) {
        TotpOptions options = buildOptions(
                request.getAlgorithm(), request.getDigits(), request.getPeriodSeconds(), null);
        TotpOptions resolved = options != null
                ? options.resolveWith(mfaProperties.getTotp())
                : TotpOptions.fromDefaults(mfaProperties.getTotp());
        Instant ts = request.getEpochSeconds() != null
                ? Instant.ofEpochSecond(request.getEpochSeconds())
                : Instant.now();
        String code = mfaTemplate.generateTotpCode(request.getSecret(), ts, options);
        long step = TotpEngine.computeTimeStep(ts, resolved.getPeriod().getSeconds());
        return Result.success(TotpCodeVO.builder()
                .code(code)
                .timeStep(step)
                .periodSeconds(resolved.getPeriod().getSeconds())
                .digits(resolved.getDigits())
                .algorithm(resolved.getAlgorithm())
                .build());
    }

    /**
     * 非异常探测模式验证 TOTP 动态口令（同步触发防重放高水位检查与 MfaTotpVerifiedEvent）
     *
     * @param request 校验请求
     * @return 校验结构化视图
     */
    @PostMapping("/verify")
    public Result<TotpVerifyVO> verify(@Valid @RequestBody TotpVerifyRequest request) {
        TotpOptions options = buildOptions(
                request.getAlgorithm(), request.getDigits(), request.getPeriodSeconds(), request.getAllowedSkew());
        Instant ts = request.getEpochSeconds() != null
                ? Instant.ofEpochSecond(request.getEpochSeconds())
                : Instant.now();
        TotpVerifyResult result = mfaTemplate.verifyTotp(
                request.getSubjectKey(), request.getSecret(), request.getCode(), ts, options);
        return Result.success(toVerifyVO(result, mfaTemplate.getLastAcceptedStep(request.getSubjectKey())));
    }

    /**
     * 严苛快速失败模式验证 TOTP 动态口令（格式错误 63002、重放拦截 63003、口令失效 63001）
     *
     * @param request 校验请求
     * @return 通过时返回校验视图；失败直接由全局异常处理器转译为 Result 错误码
     */
    @PostMapping("/verify-strict")
    public Result<TotpVerifyVO> verifyStrict(@Valid @RequestBody TotpVerifyRequest request) {
        TotpOptions options = buildOptions(
                request.getAlgorithm(), request.getDigits(), request.getPeriodSeconds(), request.getAllowedSkew());
        Instant ts = request.getEpochSeconds() != null
                ? Instant.ofEpochSecond(request.getEpochSeconds())
                : Instant.now();
        TotpVerifyResult result = mfaTemplate.verifyTotpOrThrow(
                request.getSubjectKey(), request.getSecret(), request.getCode(), ts, options);
        return Result.success(toVerifyVO(result, mfaTemplate.getLastAcceptedStep(request.getSubjectKey())));
    }

    /**
     * 无状态纯算校验 TOTP 动态口令（不检查也不更新防重放高水位，适合绑定试算场景）
     *
     * @param request 无状态校验请求
     * @return 校验结果视图
     */
    @PostMapping("/verify-stateless")
    public Result<TotpVerifyVO> verifyStateless(@Valid @RequestBody TotpStatelessVerifyRequest request) {
        TotpOptions options = buildOptions(
                request.getAlgorithm(), request.getDigits(), request.getPeriodSeconds(), request.getAllowedSkew());
        Instant ts = request.getEpochSeconds() != null
                ? Instant.ofEpochSecond(request.getEpochSeconds())
                : Instant.now();
        TotpVerifyResult result = mfaTemplate.verifyTotpStateless(
                request.getSecret(), request.getCode(), ts, options);
        return Result.success(toVerifyVO(result, null));
    }

    /**
     * 对称清理指定主体的防重放高水位记录（用于 MFA 解绑或密钥轮换重建）
     *
     * @param subjectKey 主体标识
     * @return 空成功响应
     */
    @DeleteMapping("/replay/{subjectKey}")
    public Result<Void> clearReplay(@PathVariable("subjectKey") String subjectKey) {
        mfaTemplate.clearReplayState(subjectKey);
        return Result.success();
    }

    public static TotpOptions buildOptions(TotpAlgorithm algorithm,
                                           Integer digits,
                                           Long periodSeconds,
                                           Integer allowedSkew) {
        if (algorithm == null && digits == null && periodSeconds == null && allowedSkew == null) {
            return null;
        }
        return TotpOptions.builder()
                .algorithm(algorithm)
                .digits(digits)
                .period(periodSeconds != null ? Duration.ofSeconds(periodSeconds) : null)
                .allowedSkew(allowedSkew)
                .build();
    }

    private static TotpVerifyVO toVerifyVO(TotpVerifyResult result, Long lastAcceptedStep) {
        return TotpVerifyVO.builder()
                .valid(result.valid())
                .failureReason(result.failureReason())
                .matchedStep(result.matchedStep())
                .stepDrift(result.stepDrift())
                .lastAcceptedStep(lastAcceptedStep)
                .build();
    }
}
