package io.github.atengk.boot.sample.realtime.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;
import java.util.Set;

/**
 * 签发一次性 WebSocket 握手短票据请求 DTO
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IssueWsTicketRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 可选绑定的目标 WebSocket 逻辑端点标识（例如 default），防止跨端点重放
     */
    private String endpointId;

    /**
     * 可选细粒度作用域集合
     */
    private Set<String> scopes;

    /**
     * 可选票据有效期（秒，范围 5~300，留空使用全局默认 30s）
     */
    @Min(value = 5, message = "票据有效期不能小于 5 秒")
    @Max(value = 300, message = "票据有效期不能超过 300 秒")
    private Long ttlSeconds;
}
