package io.github.atengk.boot.sample.mfa.dto;

import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 动态口令生成演示请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class TotpGenerateCodeRequest {

    /**
     * Base32 密钥
     */
    @NotBlank(message = "secret 不能为空")
    private String secret;

    /**
     * 可选 Unix 秒级时间戳（为空时采用当前系统时间）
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
}
