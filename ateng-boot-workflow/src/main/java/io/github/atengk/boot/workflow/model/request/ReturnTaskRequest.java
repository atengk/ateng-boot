package io.github.atengk.boot.workflow.model.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * 退回待办任务请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReturnTaskRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 当前待办任务 ID
     */
    private Long taskId;

    /**
     * 目标退回节点标识（须位于 {@code getReturnableNodes} 合法候选清单内）
     */
    private String targetNodeId;

    /**
     * 退回原因说明
     */
    private String comment;

    /**
     * 退回时附带的人工抄送接收人列表
     */
    @Builder.Default
    private List<String> ccUserIds = new ArrayList<>();
}
