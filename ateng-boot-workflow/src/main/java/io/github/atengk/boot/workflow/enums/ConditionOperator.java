package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 结构化条件规则比较操作符枚举（13 类安全比较算子）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum ConditionOperator implements IBaseEnum<String> {

    EQ("EQ", "等于"),
    NE("NE", "不等于"),
    GT("GT", "大于"),
    GE("GE", "大于等于"),
    LT("LT", "小于"),
    LE("LE", "小于等于"),
    IN("IN", "包含于集合"),
    NOT_IN("NOT_IN", "不包含于集合"),
    CONTAINS("CONTAINS", "包含子串或元素"),
    STARTS_WITH("STARTS_WITH", "前缀匹配"),
    ENDS_WITH("ENDS_WITH", "后缀匹配"),
    IS_NULL("IS_NULL", "为空"),
    NOT_NULL("NOT_NULL", "非空");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static ConditionOperator fromCode(String code) {
        return EnumUtil.fromCode(ConditionOperator.class, code).orElse(null);
    }
}
