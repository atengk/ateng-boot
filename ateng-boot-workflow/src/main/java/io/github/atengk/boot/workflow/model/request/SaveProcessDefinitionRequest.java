package io.github.atengk.boot.workflow.model.request;

import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.ProcessPolicy;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 保存或更新流程定义草稿请求模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SaveProcessDefinitionRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 流程唯一编码（租户内唯一）
     */
    private String processKey;

    /**
     * 流程显示名称
     */
    private String name;

    /**
     * 流程分类
     */
    private String category;

    /**
     * 流程图定义
     */
    private ProcessGraph graph;

    /**
     * 表单 Schema 元数据
     */
    @Builder.Default
    private Map<String, Object> formSchema = new LinkedHashMap<>();

    /**
     * 节点级字段权限矩阵（nodeId -> fieldName -> FieldPermission）
     */
    @Builder.Default
    private Map<String, Map<String, FieldPermission>> fieldPermissions = new LinkedHashMap<>();

    /**
     * 流程治理策略配置
     */
    @Builder.Default
    private ProcessPolicy policy = new ProcessPolicy();
}
