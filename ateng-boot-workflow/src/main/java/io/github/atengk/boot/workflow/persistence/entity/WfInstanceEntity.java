package io.github.atengk.boot.workflow.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.atengk.boot.mybatisplus.entity.BaseFullEntity;
import io.github.atengk.boot.mybatisplus.handler.AtengJacksonTypeHandler;
import io.github.atengk.boot.workflow.persistence.WorkflowTableNames;
import io.github.atengk.boot.workflow.persistence.handler.StarterAssigneesJsonTypeHandler;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 工作流运行实例持久层实体（继承 BaseFullEntity，物理拆分 formData 与 variables）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Setter
@ToString(callSuper = true)
@TableName(value = WorkflowTableNames.INSTANCE, autoResultMap = true)
public class WfInstanceEntity extends BaseFullEntity {

    private static final long serialVersionUID = 1L;

    @TableField("tenant_id")
    private String tenantId;

    private Long processDefId;
    private String processKey;
    private Integer versionNo;
    private String businessKey;
    private String title;
    private String starterId;
    private String status;

    @TableField(value = "form_data_json", typeHandler = AtengJacksonTypeHandler.class)
    private Map<String, Object> formData;

    @TableField(value = "variables_json", typeHandler = AtengJacksonTypeHandler.class)
    private Map<String, Object> variables;

    @TableField(value = "starter_selected_assignees_json", typeHandler = StarterAssigneesJsonTypeHandler.class)
    private Map<String, List<String>> starterSelectedAssignees;

    private LocalDateTime startTime;
    private LocalDateTime endTime;
}
