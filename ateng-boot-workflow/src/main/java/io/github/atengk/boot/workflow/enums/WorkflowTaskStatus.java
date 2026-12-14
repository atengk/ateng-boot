package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 人工待办任务状态枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum WorkflowTaskStatus implements IBaseEnum<String> {

    /**
     * 待处理
     */
    PENDING("PENDING", "待处理"),

    /**
     * 已同意
     */
    APPROVED("APPROVED", "已同意"),

    /**
     * 已驳回
     */
    REJECTED("REJECTED", "已驳回"),

    /**
     * 已退回
     */
    RETURNED("RETURNED", "已退回"),

    /**
     * 已取消（因或签抢办、会签短路、驳回、撤回、退回跨分支或强终注销）
     */
    CANCELLED("CANCELLED", "已取消");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static WorkflowTaskStatus fromCode(String code) {
        return EnumUtil.fromCode(WorkflowTaskStatus.class, code).orElse(null);
    }
}
