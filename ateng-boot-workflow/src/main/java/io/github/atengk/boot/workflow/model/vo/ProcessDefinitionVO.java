package io.github.atengk.boot.workflow.model.vo;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import io.github.atengk.boot.core.jackson.NumericLongSerializer;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.enums.ProcessDefinitionStatus;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.ProcessPolicy;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Map;

/**
 * 流程定义主模板只读视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcessDefinitionVO implements Serializable {

    private static final long serialVersionUID = 1L;

    @JsonSerialize(using = NumericLongSerializer.class)
    private Long id;
    private String tenantId;
    private String processKey;
    private String name;
    private String category;
    private ProcessDefinitionStatus status;
    private Integer latestVersion;
    private Integer publishedVersion;
    private ProcessGraph draftGraph;
    private Map<String, Object> draftFormSchema;
    private Map<String, Map<String, FieldPermission>> draftFieldPermissions;
    private ProcessPolicy draftPolicy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
