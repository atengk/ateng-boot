package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 节点级表单字段权限枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum FieldPermission implements IBaseEnum<String> {

    /**
     * 可编辑
     */
    EDITABLE("EDITABLE", "可编辑"),

    /**
     * 只读（禁止表单提交修改）
     */
    READONLY("READONLY", "只读"),

    /**
     * 隐藏（禁止前端展示与服务端写入）
     */
    HIDDEN("HIDDEN", "隐藏"),

    /**
     * 必填且可编辑
     */
    REQUIRED("REQUIRED", "必填");

    private final String code;
    private final String label;

    /**
     * 判断当前权限是否允许写入该字段
     *
     * @return true 表示允许写入
     */
    public boolean isWritable() {
        return this == EDITABLE || this == REQUIRED;
    }

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static FieldPermission fromCode(String code) {
        return EnumUtil.fromCode(FieldPermission.class, code).orElse(null);
    }
}
