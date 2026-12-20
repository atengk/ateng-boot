package io.github.atengk.boot.sample.mfa.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

/**
 * 一次性紧急恢复码签发与绑定演示请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class RecoveryGenerateRequest {

    /**
     * 可选账户主体标识（提供时同步登记演示账户的剩余恢复码哈希池以便后续体验 /consume 核销）
     */
    private String subjectKey;

    /**
     * 生成恢复码组数（1 ~ 100）
     */
    @Min(value = 1, message = "count 最小为 1")
    @Max(value = 100, message = "count 最大为 100")
    private Integer count;

    /**
     * 单条恢复码去除分隔符后的有效字符长度（8 ~ 32）
     */
    @Min(value = 8, message = "codeLength 最小为 8")
    @Max(value = 32, message = "codeLength 最大为 32")
    private Integer codeLength;

    /**
     * 分组步长（0 表示不分组）
     */
    @Min(value = 0, message = "groupSize 不能为负数")
    @Max(value = 32, message = "groupSize 最大为 32")
    private Integer groupSize;

    /**
     * 分组分隔符（启用分组时生效，如 "-" 或 "_"）
     */
    private String separator;
}
