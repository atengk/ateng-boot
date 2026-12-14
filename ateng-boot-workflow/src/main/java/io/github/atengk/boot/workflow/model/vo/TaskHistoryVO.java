package io.github.atengk.boot.workflow.model.vo;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.github.atengk.boot.core.jackson.NumericLongSerializer;
import io.github.atengk.boot.workflow.enums.WorkflowActionType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 审批流转历史只读视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TaskHistoryVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @JsonSerialize(using = NumericLongSerializer.class)
    private Long id;
    private String tenantId;
    @JsonSerialize(using = NumericLongSerializer.class)
    private Long instanceId;
    @JsonSerialize(using = NumericLongSerializer.class)
    private Long taskId;
    private String nodeId;
    private String nodeName;
    private WorkflowActionType actionType;
    private String operatorId;
    private String targetUserId;
    private String targetNodeId;
    private String comment;
    private LocalDateTime operateTime;
}
