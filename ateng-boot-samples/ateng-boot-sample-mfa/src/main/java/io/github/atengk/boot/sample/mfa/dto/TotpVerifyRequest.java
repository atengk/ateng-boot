package io.github.atengk.boot.sample.mfa.dto;

import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 正式 TOTP 口令核验与同时间窗防重放请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class TotpVerifyRequest {

    /**
     * 受保护主体标识（如 user:1001 或 tenantA:user:1001）
     */
    @NotBlank(message = "subjectKey 不能为空")
    private String subjectKey;

    /**
     * Base32 密钥
     */
    @NotBlank(message = "secret 不能为空")
    private String secret;

    /**
     * 待校验的动态验证码
     */
    @NotBlank(message = "code 不能为空")
    private String code;

    /**
     * 可选测试基准时间戳（秒，为空时采用系统当前时间）
     */
    @Min(value = 0, message = "epochSeconds 不能为负数")
    private Long epochSeconds;

    /**
     * 可选 HMAC 摘要算法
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
