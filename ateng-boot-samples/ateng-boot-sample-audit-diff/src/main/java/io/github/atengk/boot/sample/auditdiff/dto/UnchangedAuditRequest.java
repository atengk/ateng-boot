package io.github.atengk.boot.sample.auditdiff.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 无变更静默跳过与强制留痕对照请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class UnchangedAuditRequest {

    /**
     * 员工主键 ID
     */
    @NotBlank(message = "员工主键不能为空")
    private String employeeId = "EMP-SAME-01";

    /**
     * 无变更时是否强制分发留痕（false 时静默跳过返回 null，true 时强制冻结并发往异步存储）
     */
    private boolean recordWhenUnchanged = false;
}
