package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 流程实例运行状态枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum ProcessInstanceStatus implements IBaseEnum<String> {

    /**
     * 审批流转中
     */
    RUNNING("RUNNING", "审批中"),

    /**
     * 已退回至发起人等待重提或撤回
     */
    RETURNED("RETURNED", "已退回待重提"),

    /**
     * 已审批通过归档（终态）
     */
    APPROVED("APPROVED", "已通过"),

    /**
     * 已驳回终止（终态）
     */
    REJECTED("REJECTED", "已驳回"),

    /**
     * 发起人已撤回终止（终态）
     */
    WITHDRAWN("WITHDRAWN", "已撤回"),

    /**
     * 管理员已强制终止（终态）
     */
    TERMINATED("TERMINATED", "已强制终止");

    private final String code;
    private final String label;

    /**
     * 判断实例是否仍处于在途活跃态（RUNNING 或 RETURNED）
     *
     * @return true 表示仍在途
     */
    public boolean isActive() {
        return this == RUNNING || this == RETURNED;
    }

    /**
     * 判断实例是否已进入终态
     *
     * @return true 表示已结束
     */
    public boolean isTerminal() {
        return !isActive();
    }

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static ProcessInstanceStatus fromCode(String code) {
        return EnumUtil.fromCode(ProcessInstanceStatus.class, code).orElse(null);
    }
}
