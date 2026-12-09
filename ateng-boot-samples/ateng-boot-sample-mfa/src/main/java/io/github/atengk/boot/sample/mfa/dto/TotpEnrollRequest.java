package io.github.atengk.boot.sample.mfa.dto;

import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 账户 TOTP 多因素认证开户请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class TotpEnrollRequest {

    /**
     * 可选签发方名称（为空时使用全局配置默认签发方）
     */
    private String issuer;

    /**
     * 账户标识（如企业邮箱或登录账号）
     */
    @NotBlank(message = "账户标识 account 不能为空")
    private String account;

    /**
     * 可选 HMAC 摘要算法（SHA1 / SHA256 / SHA512）
     */
    private TotpAlgorithm algorithm;

    /**
     * 可选动态验证码位数（6 ~ 8）
     */
    @Min(value = 6, message = "digits 最小为 6")
    @Max(value = 8, message = "digits 最大为 8")
    private Integer digits;

    /**
     * 可选时间步长周期秒数（1 ~ 300）
     */
    @Min(value = 1, message = "periodSeconds 最小为 1 秒")
    @Max(value = 300, message = "periodSeconds 最大为 300 秒")
    private Long periodSeconds;

    /**
     * 可选允许前后时间漂移步数（0 ~ 5）
     */
    @Min(value = 0, message = "allowedSkew 不能小于 0")
    @Max(value = 5, message = "allowedSkew 最大为 5")
    private Integer allowedSkew;
}
