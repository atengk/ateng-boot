package io.github.atengk.boot.sample.oauth2.server.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 门户员工模拟登录请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PortalLoginRequest {

    /**
     * 员工主体标识（如 emp-10086）
     */
    @NotBlank(message = "employeeId 不能为空")
    private String employeeId;

    /**
     * 员工展示姓名
     */
    private String displayName;

    /**
     * 所属多租户标识
     */
    private String tenantId;
}
