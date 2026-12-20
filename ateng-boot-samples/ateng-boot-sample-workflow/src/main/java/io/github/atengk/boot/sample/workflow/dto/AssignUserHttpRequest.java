package io.github.atengk.boot.sample.workflow.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 任务转办或管理员改派请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class AssignUserHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotBlank(message = "目标受派人 targetUserId 不能为空")
    private String targetUserId;

    private String comment;

    private List<String> ccUserIds = new ArrayList<>();
}
