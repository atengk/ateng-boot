package io.github.atengk.boot.sample.workflow.dto;

import io.github.atengk.boot.workflow.enums.FieldPermission;
import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import io.github.atengk.boot.workflow.model.graph.ProcessPolicy;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 保存流程定义草稿请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class SaveDefinitionHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotBlank(message = "流程编码 processKey 不能为空")
    private String processKey;

    @NotBlank(message = "流程名称 name 不能为空")
    private String name;

    private String category;

    @NotNull(message = "流程图 graph 不能为空")
    private ProcessGraph graph;

    private Map<String, Object> formSchema = new LinkedHashMap<>();

    private Map<String, Map<String, FieldPermission>> fieldPermissions = new LinkedHashMap<>();

    private ProcessPolicy policy = new ProcessPolicy();
}
