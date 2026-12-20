package io.github.atengk.boot.workflow.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.atengk.boot.mybatisplus.entity.BaseFullEntity;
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
 * 工作流主模板持久层实体（继承 BaseFullEntity 含主键占位软删与乐观锁）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Setter
@ToString(callSuper = true)
@TableName(value = WorkflowTableNames.PROCESS_DEF, autoResultMap = true)
public class WfProcessDefEntity extends BaseFullEntity {

    private static final long serialVersionUID = 1L;

    @TableField("tenant_id")
    private String tenantId;

    private String processKey;
    private String name;
    private String category;
    private String status;
    private Integer latestVersion;
    private Integer publishedVersion;

    @TableField(value = "draft_graph_json", typeHandler = AtengJacksonTypeHandler.class)
    private ProcessGraph draftGraph;

    @TableField(value = "draft_form_schema_json", typeHandler = AtengJacksonTypeHandler.class)
    private Map<String, Object> draftFormSchema;

    @TableField(value = "draft_field_permissions_json", typeHandler = FieldPermissionsJsonTypeHandler.class)
    private Map<String, Map<String, FieldPermission>> draftFieldPermissions;

    @TableField(value = "draft_policy_json", typeHandler = AtengJacksonTypeHandler.class)
    private ProcessPolicy draftPolicy;
}
