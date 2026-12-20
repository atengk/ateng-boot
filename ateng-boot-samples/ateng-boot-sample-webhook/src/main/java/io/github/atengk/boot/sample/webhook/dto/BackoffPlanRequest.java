package io.github.atengk.boot.sample.webhook.dto;

import jakarta.validation.constraints.Min;
import lombok.Data;

/**
 * 退避阶梯与 Retry-After 计算演练请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class BackoffPlanRequest {

    /**
     * 模拟最大尝试次数上限（默认 8）
     */
    @Min(value = 1, message = "maxAttempts 必须大于或等于 1")
    private int maxAttempts = 8;

    /**
     * 可选远端返回的 Retry-After 响应头（支持秒数或 RFC 7231 HTTP-Date）
     */
    private String retryAfterHeader;
}
