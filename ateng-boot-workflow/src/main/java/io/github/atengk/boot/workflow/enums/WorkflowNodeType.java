package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 流程图核心节点类型枚举（7 类标准节点）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum WorkflowNodeType implements IBaseEnum<String> {

    /**
     * 发起节点
     */
    START("START", "发起节点"),

    /**
     * 人工审批节点
     */
    USER_TASK("USER_TASK", "人工审批节点"),

    /**
     * 自动抄送节点
     */
    CC_TASK("CC_TASK", "自动抄送节点"),

    /**
     * 排他条件分支网关
     */
    EXCLUSIVE_GATEWAY("EXCLUSIVE_GATEWAY", "排他条件网关"),

    /**
     * 并行分叉/汇聚网关
     */
    PARALLEL_GATEWAY("PARALLEL_GATEWAY", "并行网关"),

    /**
     * 自动服务节点
     */
    SERVICE_TASK("SERVICE_TASK", "自动服务节点"),

    /**
     * 结束节点
     */
    END("END", "结束节点");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static WorkflowNodeType fromCode(String code) {
        return EnumUtil.fromCode(WorkflowNodeType.class, code).orElse(null);
    }
}
