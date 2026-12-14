package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 发起人撤回权限策略枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum WithdrawPolicy implements IBaseEnum<String> {

    /**
     * 首条人工审批通过前或退回重提态可撤回（默认）
     */
    BEFORE_FIRST_APPROVAL("BEFORE_FIRST_APPROVAL", "首条同意前或退回态可撤"),

    /**
     * 终态前随时允许发起人撤回
     */
    ANYTIME_RUNNING("ANYTIME_RUNNING", "终态前随时可撤"),

    /**
     * 禁止发起人撤回
     */
    DISABLED("DISABLED", "禁止撤回");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static WithdrawPolicy fromCode(String code) {
        return EnumUtil.fromCode(WithdrawPolicy.class, code).orElse(null);
    }
}
