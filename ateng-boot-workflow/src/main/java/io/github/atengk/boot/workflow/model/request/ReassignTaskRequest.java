package io.github.atengk.boot.workflow.model.request;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 管理员特权改派待办任务请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReassignTaskRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 待改派任务 ID
     */
    private Long taskId;

    /**
     * 改派后的目标审批人用户标识
     */
    private String targetUserId;

    /**
     * 管理员改派原因说明
     */
    private String comment;
}
