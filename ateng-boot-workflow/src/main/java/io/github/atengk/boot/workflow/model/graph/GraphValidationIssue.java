package io.github.atengk.boot.workflow.model.graph;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 流程图拓扑或配置预检问题明细
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GraphValidationIssue implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 问题分类编码
     */
    private String code;

    /**
     * 关联节点标识（无具体节点时可为 null）
     */
    private String nodeId;

    /**
     * 关联连线标识（无具体连线时可为 null）
     */
    private String edgeId;

    /**
     * 人类可读的诊断说明
     */
    private String message;
}
