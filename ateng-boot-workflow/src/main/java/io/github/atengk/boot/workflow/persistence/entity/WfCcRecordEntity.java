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
 * 工作流抄送收件箱记录持久层实体（继承 BaseEntity）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Setter
@ToString(callSuper = true)
@TableName(WorkflowTableNames.CC_RECORD)
public class WfCcRecordEntity extends BaseEntity {

    private static final long serialVersionUID = 1L;

    @TableField("tenant_id")
    private String tenantId;

    private Long instanceId;
    private Long taskId;
    private String nodeId;
    private String nodeName;
    private String receiverId;
    private String senderId;
    private String comment;
    private String readStatus;
    private LocalDateTime readTime;
}
