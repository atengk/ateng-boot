package io.github.atengk.boot.mfa.model;

import io.github.atengk.boot.core.exception.BusinessException;
import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import io.github.atengk.boot.mfa.exception.MfaResultCode;
import io.github.atengk.boot.mfa.properties.MfaProperties;
import lombok.Builder;
import lombok.Value;

import java.time.Duration;

/**
 * 单次 TOTP 签发、绑定与校验的可选参数覆写值对象
 * <p>
 * 未显式指定的字段（为 {@code null}）将在执行期回退至 {@link MfaProperties.TotpProperties} 全局基线配置。
 * </p>
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Value
@Builder
public class TotpOptions {

    /**
     * TOTP 摘要算法（为空时回退全局配置）
     */
    TotpAlgorithm algorithm;

    /**
     * 动态验证码位数（范围 6 ~ 8，为空时回退全局配置）
     */
    Integer digits;

    /**
     * 时间步长周期（整秒粒度，范围 1s ~ 300s，为空时回退全局配置）
     */
    Duration period;

    /**
     * 允许的前后时钟漂移步数（范围 0 ~ 5，为空时回退全局配置）
     */
    Integer allowedSkew;

    /**
     * 从全局 TOTP 配置构建完整已解析的参数选项
     *
     * @param defaults 全局 TOTP 配置属性
     * @return 校验通过且全字段非空的 {@link TotpOptions}
     */
    public static TotpOptions fromDefaults(MfaProperties.TotpProperties defaults) {
        if (defaults == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "全局 TOTP 配置 defaults 不能为空");
        }
        defaults.validate();
        return TotpOptions.builder()
                .algorithm(defaults.getAlgorithm())
                .digits(defaults.getDigits())
                .period(defaults.getPeriod())
                .allowedSkew(defaults.getAllowedSkew())
                .build();
    }

    /**
     * 将当前覆盖选项与全局默认配置合并并完成全量边界校验
     *
     * @param defaults 全局 TOTP 默认配置（不能为空）
     * @return 全字段均已填充且校验通过的不可变 {@link TotpOptions}
     */
    public TotpOptions resolveWith(MfaProperties.TotpProperties defaults) {
        if (defaults == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "全局 TOTP 配置 defaults 不能为空");
        }
        defaults.validate();
        TotpAlgorithm resolvedAlg = this.algorithm != null ? this.algorithm : defaults.getAlgorithm();
        int resolvedDigits = this.digits != null ? this.digits : defaults.getDigits();
        Duration resolvedPeriod = this.period != null ? this.period : defaults.getPeriod();
        int resolvedSkew = this.allowedSkew != null ? this.allowedSkew : defaults.getAllowedSkew();

        TotpOptions resolved = TotpOptions.builder()
                .algorithm(resolvedAlg)
                .digits(resolvedDigits)
                .period(resolvedPeriod)
                .allowedSkew(resolvedSkew)
                .build();
        resolved.validateResolved();
        return resolved;
    }

    /**
     * 校验已填充完毕的选项参数合法性
     */
    public void validateResolved() {
        if (algorithm == null) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "TOTP algorithm 不能为空");
        }
        if (digits == null
                || digits < MfaProperties.TotpProperties.MIN_DIGITS
                || digits > MfaProperties.TotpProperties.MAX_DIGITS) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                    "TOTP digits 必须在 [" + MfaProperties.TotpProperties.MIN_DIGITS + ", "
                            + MfaProperties.TotpProperties.MAX_DIGITS + "] 范围内，实际值: " + digits);
        }
        if (period == null || period.isNegative() || period.isZero()) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID, "TOTP period 必须为正数");
        }
        if (period.getNano() != 0) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                    "TOTP period 必须为整秒粒度，实际值: " + period);
        }
        long seconds = period.getSeconds();
        if (seconds < MfaProperties.TotpProperties.MIN_PERIOD_SECONDS
                || seconds > MfaProperties.TotpProperties.MAX_PERIOD_SECONDS) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                    "TOTP period 秒数必须在 [" + MfaProperties.TotpProperties.MIN_PERIOD_SECONDS + ", "
                            + MfaProperties.TotpProperties.MAX_PERIOD_SECONDS + "] 范围内，实际值: " + seconds + "s");
        }
        if (allowedSkew == null
                || allowedSkew < 0
                || allowedSkew > MfaProperties.TotpProperties.MAX_ALLOWED_SKEW) {
            throw new BusinessException(MfaResultCode.MFA_CONFIG_INVALID,
                    "TOTP allowedSkew 必须在 [0, " + MfaProperties.TotpProperties.MAX_ALLOWED_SKEW
                            + "] 范围内，实际值: " + allowedSkew);
        }
    }
}
