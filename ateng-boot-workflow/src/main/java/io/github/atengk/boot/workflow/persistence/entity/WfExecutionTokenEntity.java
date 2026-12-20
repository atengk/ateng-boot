package io.github.atengk.boot.workflow.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.atengk.boot.mybatisplus.entity.BaseFullEntity;
import io.github.atengk.boot.workflow.persistence.WorkflowTableNames;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

/**
 * 工作流执行令牌持久层实体（继承 BaseFullEntity 含主键占位软删与乐观锁）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Setter
@ToString(callSuper = true)
@TableName(WorkflowTableNames.EXECUTION_TOKEN)
public class WfExecutionTokenEntity extends BaseFullEntity {

    private static final long serialVersionUID = 1L;

    @TableField("tenant_id")
    private String tenantId;

    private Long instanceId;
    private Long parentTokenId;
    private String forkNodeId;
    private String joinNodeId;
    private String currentNodeId;
    private String status;
}
