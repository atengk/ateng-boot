package io.github.atengk.boot.sample.oauth2.server.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * SPA 同意页拒绝授权请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConsentDenyRequest {

    /**
     * 待决授权请求标识
     */
    @NotBlank(message = "authReqId 不能为空")
    private String authReqId;

    /**
     * 可选拒绝原因
     */
    private String reason;
}
