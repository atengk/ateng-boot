package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 条件组逻辑组合运算符枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum ConditionLogic implements IBaseEnum<String> {

    /**
     * 逻辑与（全部分支均为 true 时返回 true）
     */
    AND("AND", "逻辑与"),

    /**
     * 逻辑或（任一分支为 true 时返回 true）
     */
    OR("OR", "逻辑或"),

    /**
     * 逻辑非（对子规则集合结果取反）
     */
    NOT("NOT", "逻辑非");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static ConditionLogic fromCode(String code) {
        return EnumUtil.fromCode(ConditionLogic.class, code).orElse(null);
    }
}
