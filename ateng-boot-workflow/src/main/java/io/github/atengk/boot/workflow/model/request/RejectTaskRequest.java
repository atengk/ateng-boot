package io.github.atengk.boot.workflow.model.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 驳回终止待办任务请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class RejectTaskRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 目标待办任务 ID
     */
    private Long taskId;

    /**
     * 驳回原因说明
     */
    private String comment;

    /**
     * 驳回时附带人工抄送接收人列表
     */
    @Builder.Default
    private List<String> ccUserIds = new ArrayList<>();
}
