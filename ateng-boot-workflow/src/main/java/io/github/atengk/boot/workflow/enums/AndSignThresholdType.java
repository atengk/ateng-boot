package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 会签同意阈值类型枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum AndSignThresholdType implements IBaseEnum<String> {

    /**
     * 全票通过
     */
    ALL("ALL", "全票通过"),

    /**
     * 比例阈值通过（向上取整）
     */
    PERCENTAGE("PERCENTAGE", "比例通过"),

    /**
     * 指定票数通过（上限钳位为实际人数）
     */
    COUNT("COUNT", "指定票数通过");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static AndSignThresholdType fromCode(String code) {
        return EnumUtil.fromCode(AndSignThresholdType.class, code).orElse(null);
    }
}
