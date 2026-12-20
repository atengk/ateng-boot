package io.github.atengk.boot.workflow.model.vo;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.github.atengk.boot.core.jackson.NumericLongSerializer;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 流程实例只读视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcessInstanceVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @JsonSerialize(using = NumericLongSerializer.class)
    private Long id;
    private String tenantId;
    @JsonSerialize(using = NumericLongSerializer.class)
    private Long processDefId;
    private String processKey;
    private Integer versionNo;
    private String businessKey;
    private String title;
    private String starterId;
    private ProcessInstanceStatus status;
    private Map<String, Object> formData;
    private Map<String, Object> variables;
    private LocalDateTime startTime;
    private LocalDateTime endTime;
}
