package io.github.atengk.boot.workflow.model.domain;

import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 人工待办工作项领域实体
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkflowTask implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;
    private String tenantId;
    private Long instanceId;
    private Long tokenId;
    private String nodeId;
    private String nodeName;
    private String assigneeId;
    private SignType signType;
    @Builder.Default
    private WorkflowTaskStatus status = WorkflowTaskStatus.PENDING;
    private String comment;
    private LocalDateTime dueTime;
    private LocalDateTime finishTime;
    private String createBy;
    private String updateBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    @Builder.Default
    private Long deleted = 0L;
    @Builder.Default
    private Integer version = 0;
}
