package io.github.atengk.boot.sample.webhook.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 失败分类、限流退避与死信触发模拟请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class FailureSimulationRequest {

    /**
     * 失败模拟场景：RATE_LIMIT_429 / SERVER_503 / CLIENT_400 / EXHAUSTED_DLQ
     */
    @NotBlank(message = "scenario 不能为空")
    private String scenario;

    /**
     * 业务订单号（可为空，自动生成示例单号）
     */
    private String orderNo;

    /**
     * 当前尝试序号（默认 1）
     */
    @Min(value = 1, message = "attempt 必须大于或等于 1")
    private Integer attempt;

    /**
     * 最大尝试次数上限（可选）
     */
    @Min(value = 1, message = "maxAttempts 必须大于或等于 1")
    private Integer maxAttempts;
}
