package io.github.atengk.boot.sample.workflow.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 待办任务退回指定前置节点请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class ReturnTaskHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotBlank(message = "退回目标节点 targetNodeId 不能为空")
    private String targetNodeId;

    private String comment;

    private List<String> ccUserIds = new ArrayList<>();
}
