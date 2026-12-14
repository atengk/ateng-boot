package io.github.atengk.boot.workflow.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.atengk.boot.mybatisplus.entity.BaseEntity;
import io.github.atengk.boot.mybatisplus.handler.AtengJacksonTypeHandler;
import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.ProcessPolicy;
import io.github.atengk.boot.workflow.persistence.WorkflowTableNames;
import io.github.atengk.boot.workflow.persistence.handler.FieldPermissionsJsonTypeHandler;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

import java.util.Map;

/**
 * 工作流不可变发布版本快照持久层实体（继承 BaseEntity）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Setter
@ToString(callSuper = true)
@TableName(value = WorkflowTableNames.PROCESS_DEF_VERSION, autoResultMap = true)
public class WfProcessDefVersionEntity extends BaseEntity {

    private static final long serialVersionUID = 1L;

    @TableField("tenant_id")
    private String tenantId;

    private Long processDefId;
    private String processKey;
    private Integer versionNo;
    private String name;
    private String category;

    @TableField(value = "graph_json", typeHandler = AtengJacksonTypeHandler.class)
    private ProcessGraph graph;

    @TableField(value = "form_schema_json", typeHandler = AtengJacksonTypeHandler.class)
    private Map<String, Object> formSchema;

    @TableField(value = "field_permissions_json", typeHandler = FieldPermissionsJsonTypeHandler.class)
    private Map<String, Map<String, FieldPermission>> fieldPermissions;

    @TableField(value = "policy_json", typeHandler = AtengJacksonTypeHandler.class)
    private ProcessPolicy policy;
}
