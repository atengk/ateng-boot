package io.github.atengk.boot.sample.realtime.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;

/**
 * 签发只读大屏共享票据（share_ticket）请求 DTO
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class IssueScreenShareTicketRequest implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 允许观察的目标大屏房间编号（将自动授予 screen:view 与 screen:<screenId> 作用域）
     */
    @NotBlank(message = "目标大屏标识不能为空")
    private String screenId;

    /**
     * 可选票据有效期（秒，范围 5~300）
     */
    @Min(value = 5, message = "票据有效期不能小于 5 秒")
    @Max(value = 300, message = "票据有效期不能超过 300 秒")
    private Long ttlSeconds;
}
