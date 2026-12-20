package io.github.atengk.boot.workflow.model.domain;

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
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 流程定义主模板领域聚合
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcessDefinition implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;
    private String tenantId;
    private String processKey;
    private String name;
    private String category;
    @Builder.Default
    private ProcessDefinitionStatus status = ProcessDefinitionStatus.DRAFT;
    @Builder.Default
    private Integer latestVersion = 0;
    private Integer publishedVersion;
    private ProcessGraph draftGraph;
    @Builder.Default
    private Map<String, Object> draftFormSchema = new LinkedHashMap<>();
    @Builder.Default
    private Map<String, Map<String, FieldPermission>> draftFieldPermissions = new LinkedHashMap<>();
    @Builder.Default
    private ProcessPolicy draftPolicy = new ProcessPolicy();
    private String createBy;
    private String updateBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    @Builder.Default
    private Long deleted = 0L;
    @Builder.Default
    private Integer version = 0;
}
