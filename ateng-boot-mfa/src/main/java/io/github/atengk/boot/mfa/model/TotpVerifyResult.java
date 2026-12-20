package io.github.atengk.boot.mfa.model;

import io.github.atengk.boot.mfa.enums.MfaVerifyFailureReason;

/**
 * TOTP 校验结构化不可变结果模型
 *
 * @param valid         是否校验通过
 * @param failureReason 结果原因枚举（通过时为 {@link MfaVerifyFailureReason#NONE}）
 * @param matchedStep   命中的服务端时间步长（未命中或格式错误时为 {@code null}）
 * @param stepDrift     命中步长相对当前时间步的偏移量（如 {@code -1 / 0 / +1}，未命中时为 {@code null}）
 * @author Ateng
 * @since 2026-12-09
 */
public record TotpVerifyResult(
        boolean valid,
        MfaVerifyFailureReason failureReason,
        Long matchedStep,
        Integer stepDrift
) {

    /**
     * 构造校验通过结果
     *
     * @param matchedStep 命中的时间步长
     * @param stepDrift   相对当前步长的偏移值
     * @return 成功结果实例
     */
    public static TotpVerifyResult success(long matchedStep, int stepDrift) {
        return new TotpVerifyResult(true, MfaVerifyFailureReason.NONE, matchedStep, stepDrift);
    }

    /**
     * 构造校验失败结果
     *
     * @param reason 失败原因枚举（非 {@link MfaVerifyFailureReason#NONE}）
     * @return 失败结果实例
     */
    public static TotpVerifyResult failure(MfaVerifyFailureReason reason) {
        MfaVerifyFailureReason effective = (reason == null || reason == MfaVerifyFailureReason.NONE)
                ? MfaVerifyFailureReason.MISMATCH
                : reason;
        return new TotpVerifyResult(false, effective, null, null);
    }
}
