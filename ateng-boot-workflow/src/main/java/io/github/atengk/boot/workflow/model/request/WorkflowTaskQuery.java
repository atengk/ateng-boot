package io.github.atengk.boot.workflow.model.request;

import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 待办/已办任务分页查询条件
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
public class WorkflowTaskQuery extends PageQuery {

    private static final long serialVersionUID = 1L;

    private Long instanceId;
    private String assigneeId;
    private String nodeId;
    private WorkflowTaskStatus status;
}
