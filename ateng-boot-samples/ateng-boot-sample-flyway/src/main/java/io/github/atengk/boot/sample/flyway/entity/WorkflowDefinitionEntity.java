package io.github.atengk.boot.sample.flyway.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import io.github.atengk.boot.mybatisplus.entity.BaseIdEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;

/**
 * 工作流插件定义持久层实体（严禁透出 Controller 边界）
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@TableName("plugin_workflow_definition")
public class WorkflowDefinitionEntity extends BaseIdEntity {

    @TableField("process_code")
    private String processCode;

    @TableField("process_name")
    private String processName;

    @TableField("host_ds_key")
    private String hostDsKey;

    @TableField("module_name")
    private String moduleName;

    @TableField("status")
    private String status;
}
