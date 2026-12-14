package io.github.atengk.boot.workflow.model.graph;

import io.github.atengk.boot.workflow.enums.EmptyAssigneePolicy;
import io.github.atengk.boot.workflow.enums.ParallelGatewayRole;
import io.github.atengk.boot.workflow.enums.ProcessInstanceStatus;
import io.github.atengk.boot.workflow.enums.SignType;
import io.github.atengk.boot.workflow.enums.WorkflowNodeType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 流程图标准节点定义模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WorkflowNode implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 节点唯一标识（同图内唯一）
     */
    private String nodeId;

    /**
     * 节点展示名称
     */
    private String nodeName;

    /**
     * 节点类型（7 类标准节点之一）
     */
    private WorkflowNodeType nodeType;

    /**
     * 并行网关角色（FORK 或 JOIN；未显式填写时由图校验器按入出度推导并与结构校验）
     */
    private ParallelGatewayRole gatewayRole;

    /**
     * 人工节点多人协同模式（仅 USER_TASK 生效，默认 SINGLE）
     */
    private SignType signType;

    /**
     * 会签阈值与否决策略配置（当 signType 为 AND_SIGN 时生效）
     */
    private AndSignConfig andSignConfig;

    /**
     * 审批人或抄送人选人配置（USER_TASK / CC_TASK 生效）
     */
    private AssigneeConfig assigneeConfig;

    /**
     * 空审批人兜底策略（仅 USER_TASK 生效；为 null 时回退全局默认策略）
     */
    private EmptyAssigneePolicy emptyAssigneePolicy;

    /**
     * 节点级兜底审批人用户标识列表（FALLBACK_ASSIGNEE 生效）
     */
    @Builder.Default
    private List<String> fallbackAssignees = new ArrayList<>();

    /**
     * 自动服务节点白名单处理器唯一标识（仅 SERVICE_TASK 生效）
     */
    private String handlerKey;

    /**
     * 结束节点触发的实例终态（仅 END 生效，默认 APPROVED）
     */
    private ProcessInstanceStatus endStatus;

    /**
     * 节点扩展属性元数据
     */
    @Builder.Default
    private Map<String, Object> properties = new LinkedHashMap<>();
}
