package io.github.atengk.boot.workflow.model.domain;

import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 只追加不可变审批审计流水领域实体
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskHistory implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;
    private String tenantId;
    private Long instanceId;
    private Long taskId;
    private String nodeId;
    private String nodeName;
    private WorkflowActionType actionType;
    private String operatorId;
    private String targetUserId;
    private String targetNodeId;
    private String comment;
    private LocalDateTime operateTime;
    private String createBy;
    private String updateBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
