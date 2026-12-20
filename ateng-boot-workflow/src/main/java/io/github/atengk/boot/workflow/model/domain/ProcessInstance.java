package io.github.atengk.boot.workflow.model.domain;

import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 流程实例运行领域聚合
 * 物理分离受权限守卫保护的业务表单数据 formData 与引擎控制变量 variables
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProcessInstance implements Serializable {

    private static final long serialVersionUID = 1L;

    private Long id;
    private String tenantId;
    private Long processDefId;
    private String processKey;
    private Integer versionNo;
    private String businessKey;
    private String title;
    private String starterId;
    @Builder.Default
    private ProcessInstanceStatus status = ProcessInstanceStatus.RUNNING;
    @Builder.Default
    private Map<String, Object> formData = new LinkedHashMap<>();
    @Builder.Default
    private Map<String, Object> variables = new LinkedHashMap<>();
    @Builder.Default
    private Map<String, List<String>> starterSelectedAssignees = new LinkedHashMap<>();
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private String createBy;
    private String updateBy;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    @Builder.Default
    private Long deleted = 0L;
    @Builder.Default
    private Integer version = 0;
}
