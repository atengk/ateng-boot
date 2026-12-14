package io.github.atengk.boot.sample.workflow.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 发起人工抄送通知请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class SendCcHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotNull(message = "流程实例 instanceId 不能为空")
    private Long instanceId;

    private Long taskId;

    @NotEmpty(message = "抄送目标用户列表 targetUserIds 不能为空")
    private List<String> targetUserIds = new ArrayList<>();

    private String comment;
}
