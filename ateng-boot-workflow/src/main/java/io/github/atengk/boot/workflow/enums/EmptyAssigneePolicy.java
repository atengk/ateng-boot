package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 节点审批人为空时的兜底策略枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum EmptyAssigneePolicy implements IBaseEnum<String> {

    /**
     * 快速失败阻断回滚（默认）
     */
    FAIL_FAST("FAIL_FAST", "快速失败阻断"),

    /**
     * 自动审批通过并向下游推进
     */
    AUTO_PASS("AUTO_PASS", "自动通过"),

    /**
     * 自动驳回终止实例
     */
    AUTO_REJECT("AUTO_REJECT", "自动驳回"),

    /**
     * 转派给预设兜底人列表（兜底仍为空时回退 FAIL_FAST）
     */
    FALLBACK_ASSIGNEE("FALLBACK_ASSIGNEE", "转派兜底审批人");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static EmptyAssigneePolicy fromCode(String code) {
        return EnumUtil.fromCode(EmptyAssigneePolicy.class, code).orElse(null);
    }
}
