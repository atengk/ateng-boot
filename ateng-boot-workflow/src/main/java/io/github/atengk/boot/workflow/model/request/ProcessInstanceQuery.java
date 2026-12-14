package io.github.atengk.boot.workflow.model.request;

import io.github.atengk.boot.core.model.PageQuery;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 流程实例分页查询条件
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
public class ProcessInstanceQuery extends PageQuery {

    private static final long serialVersionUID = 1L;

    private String processKey;
    private String businessKey;
    private String starterId;
    private ProcessInstanceStatus status;
    private String titleKeyword;
}
