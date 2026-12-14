package io.github.atengk.boot.workflow.model.vo;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.github.atengk.boot.core.jackson.NumericLongSerializer;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WorkflowTaskStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 人工审批任务只读视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkflowTaskVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @JsonSerialize(using = NumericLongSerializer.class)
    private Long id;
    private String tenantId;
    @JsonSerialize(using = NumericLongSerializer.class)
    private Long instanceId;
    @JsonSerialize(using = NumericLongSerializer.class)
    private Long tokenId;
    private String nodeId;
    private String nodeName;
    private String assigneeId;
    private SignType signType;
    private WorkflowTaskStatus status;
    private String comment;
    private LocalDateTime dueTime;
    private LocalDateTime finishTime;
    private LocalDateTime createTime;
}
