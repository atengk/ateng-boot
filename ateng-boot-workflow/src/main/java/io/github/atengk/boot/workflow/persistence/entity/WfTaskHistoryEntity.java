package io.github.atengk.boot.workflow.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.atengk.boot.mybatisplus.entity.BaseEntity;
import io.github.atengk.boot.workflow.persistence.WorkflowTableNames;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;

/**
 * 工作流只追加不可变审批审计流水持久层实体（继承 BaseEntity）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Setter
@ToString(callSuper = true)
@TableName(WorkflowTableNames.TASK_HISTORY)
public class WfTaskHistoryEntity extends BaseEntity {

    private static final long serialVersionUID = 1L;

    @TableField("tenant_id")
    private String tenantId;

    private Long instanceId;
    private Long taskId;
    private String nodeId;
    private String nodeName;
    private String actionType;
    private String operatorId;
    private String targetUserId;
    private String targetNodeId;
    private String comment;
    private LocalDateTime operateTime;
}
