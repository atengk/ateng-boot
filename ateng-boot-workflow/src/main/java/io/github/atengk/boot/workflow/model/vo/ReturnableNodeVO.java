package io.github.atengk.boot.workflow.model.vo;

import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 合法可退回前置节点视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReturnableNodeVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 节点标识
     */
    private String nodeId;

    /**
     * 节点展示名称
     */
    private String nodeName;

    /**
     * 节点类型（仅 START 或 USER_TASK）
     */
    private WorkflowNodeType nodeType;
}
