package io.github.atengk.boot.sample.workflow.dto;

import io.github.atengk.boot.workflow.model.graph.ProcessGraph;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.io.Serializable;

/**
 * 流程图拓扑结构干跑预检请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class ValidateGraphHttpRequest implements Serializable {

    private static final long serialVersionUID = 1L;

    @NotNull(message = "流程图 graph 不能为空")
    private ProcessGraph graph;
}
