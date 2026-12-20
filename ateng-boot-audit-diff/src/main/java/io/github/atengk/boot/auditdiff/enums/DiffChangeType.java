package io.github.atengk.boot.auditdiff.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 字段与集合元素级变更类型枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum DiffChangeType implements IBaseEnum<String> {

    /**
     * 新增字段或集合新增元素
     */
    ADDED("ADDED", "新增"),

    /**
     * 修改字段值或嵌套子属性
     */
    MODIFIED("MODIFIED", "修改"),

    /**
     * 移除字段值或集合移除元素
     */
    REMOVED("REMOVED", "移除");

    /**
     * 编码标识
     */
    private final String code;

    /**
     * 展示标签
     */
    private final String label;
}
