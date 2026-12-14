package io.github.atengk.boot.workflow.model.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审批通过待办任务请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ApproveTaskRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 目标待办任务 ID
     */
    private Long taskId;

    /**
     * 审批意见
     */
    private String comment;

    /**
     * 审批环节提交的表单增量更新（受当前节点字段权限守卫保护）
     */
    @Builder.Default
    private Map<String, Object> formData = new LinkedHashMap<>();

    /**
     * 审批环节附带的人工抄送接收人列表
     */
    @Builder.Default
    private List<String> ccUserIds = new ArrayList<>();
}
