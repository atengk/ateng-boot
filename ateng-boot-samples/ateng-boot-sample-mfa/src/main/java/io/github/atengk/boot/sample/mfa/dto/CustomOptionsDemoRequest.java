package io.github.atengk.boot.sample.mfa.dto;

import io.github.atengk.boot.mfa.enums.TotpAlgorithm;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 自定义租户/高敏策略按次参数覆写闭环演示请求
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class CustomOptionsDemoRequest {

    /**
     * 受保护主体标识
     */
    @NotBlank(message = "subjectKey 不能为空")
    private String subjectKey;

    /**
     * 用户账号标识
     */
    @NotBlank(message = "account 不能为空")
    private String account;

    /**
     * 自定义算法（默认演示 SHA256）
     */
    private TotpAlgorithm algorithm = TotpAlgorithm.SHA256;

    /**
     * 自定义位数（默认演示 8 位）
     */
    @Min(value = 6, message = "digits 最小为 6")
    @Max(value = 8, message = "digits 最大为 8")
    private Integer digits = 8;

    /**
     * 自定义时间步长（默认演示 60 秒）
     */
    @Min(value = 1, message = "periodSeconds 最小为 1 秒")
    @Max(value = 300, message = "periodSeconds 最大为 300 秒")
    private Long periodSeconds = 60L;

    /**
     * 自定义漂移容忍窗口（默认演示 2 个步长）
     */
    @Min(value = 0, message = "allowedSkew 不能小于 0")
    @Max(value = 5, message = "allowedSkew 最大为 5")
    private Integer allowedSkew = 2;

    /**
     * 可选基准时间戳（秒）
     */
    @Min(value = 0, message = "epochSeconds 不能为负数")
    private Long epochSeconds;
}
