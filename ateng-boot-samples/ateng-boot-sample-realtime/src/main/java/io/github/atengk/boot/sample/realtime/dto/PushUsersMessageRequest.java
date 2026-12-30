package io.github.atengk.boot.sample.realtime.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 批量多用户去重单次预序列化推送请求 DTO
 *
 * @author Ateng
 * @since 2026-12-26
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PushUsersMessageRequest {

    /**
     * 目标用户标识列表（自动去重并单次预序列化）
     */
    @NotEmpty(message = "目标用户列表不能为空")
    private List<@NotBlank(message = "用户标识不能为空白") String> userIds;

    /**
     * 可选租户作用域隔离标识
     */
    private Long tenantId;

    /**
     * 业务事件名称
     */
    @NotBlank(message = "事件名称不能为空")
    private String event;

    /**
     * 推送消息正文内容
     */
    @NotBlank(message = "消息内容不能为空")
    private String content;
}
