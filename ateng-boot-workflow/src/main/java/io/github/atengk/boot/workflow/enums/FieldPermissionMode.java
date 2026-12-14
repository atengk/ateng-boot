package io.github.atengk.boot.workflow.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import io.github.atengk.boot.core.util.EnumUtil;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 节点表单字段越权写入处置模式枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum FieldPermissionMode implements IBaseEnum<String> {

    /**
     * 严格拒绝模式：检测到写入 READONLY 或 HIDDEN 字段立即抛出异常
     */
    REJECT("REJECT", "严格拒绝越权写入"),

    /**
     * 静默过滤模式：自动剥离未授权写入字段，仅保留可写字段变更
     */
    IGNORE("IGNORE", "静默忽略未授权字段");

    private final String code;
    private final String label;

    /**
     * 根据编码解析枚举实例
     *
     * @param code 编码
     * @return 枚举实例，未匹配返回 null
     */
    public static FieldPermissionMode fromCode(String code) {
        return EnumUtil.fromCode(FieldPermissionMode.class, code).orElse(null);
    }
}
