package io.github.atengk.boot.workflow.model.graph;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 流程图有向连线定义模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkflowEdge implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 连线唯一标识
     */
    private String edgeId;

    /**
     * 源节点标识
     */
    private String sourceNodeId;

    /**
     * 目标节点标识
     */
    private String targetNodeId;

    /**
     * 连线名称
     */
    private String edgeName;

    /**
     * 排他网关出边求值优先级（数值越小越优先，默认 0）
     */
    @Builder.Default
    private Integer priority = 0;

    /**
     * 是否为排他网关唯一默认兜底边（默认 false）
     */
    @Builder.Default
    private Boolean defaultEdge = Boolean.FALSE;

    /**
     * 首选结构化条件树 DSL 表达式
     */
    private ConditionGroup conditionGroup;

    /**
     * 备选受控只读 SpEL 布尔表达式（默认物理关闭，仅在显式开启时生效）
     */
    private String spelExpression;

    /**
     * 连线扩展属性元数据（如可视化设计器折线拐点、标签偏移或自定义业务元数据）
     */
    @Builder.Default
    private Map<String, Object> properties = new LinkedHashMap<>();
}
