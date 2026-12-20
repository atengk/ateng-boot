package io.github.atengk.boot.sample.oauth2.server.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 撤销用户对客户端历史授权同意记录请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConsentRevokeRequest {

    /**
     * 资源拥有者主体标识
     */
    @NotBlank(message = "subjectId 不能为空")
    private String subjectId;

    /**
     * 可选多租户标识
     */
    private String tenantId;

    /**
     * 客户端标识
     */
    @NotBlank(message = "clientId 不能为空")
    private String clientId;
}
