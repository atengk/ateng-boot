package io.github.atengk.boot.sample.job.local.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 手动补单重跑任务请求参数
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ManualBackfillRequest implements Serializable {

    /**
     * 补单业务日期（如 2026-12-16）
     */
    @NotBlank(message = "补单业务日期不能为空")
    private String bizDate;

    /**
     * 可选单批处理条数（为空时自动沿用 YAML 静态默认参数）
     */
    @Min(value = 1, message = "单批处理条数至少为 1")
    @Max(value = 5000, message = "单批处理条数不能超过 5000")
    private Integer batchSize;
}
