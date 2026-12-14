package io.github.atengk.boot.workflow.model.domain;

import io.github.atengk.boot.workflow.enums.FieldPermission;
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
 * 不可变流程发布版本快照领域模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcessDefinitionVersion implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;
    private String tenantId;
    private Long processDefId;
    private String processKey;
    private Integer versionNo;
    private String name;
    private String category;
    private ProcessGraph graph;
    @Builder.Default
    private Map<String, Object> formSchema = new LinkedHashMap<>();
    @Builder.Default
    private Map<String, Map<String, FieldPermission>> fieldPermissions = new LinkedHashMap<>();
    @Builder.Default
    private ProcessPolicy policy = new ProcessPolicy();
    private String createBy;
    private String updateBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
}
