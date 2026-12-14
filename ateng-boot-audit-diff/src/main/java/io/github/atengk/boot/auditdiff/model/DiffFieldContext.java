package io.github.atengk.boot.auditdiff.model;

import lombok.Builder;
import lombok.Getter;

/**
 * 传递给防线 3 动态遮蔽钩子 {@code DiffFieldRedactor} 的不可变只读字段上下文
 * 覆盖 {@code toString()} 以严格屏蔽原始值及宿主对象明文，防止日志意外外泄
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Builder
public class DiffFieldContext {

    /**
     * 业务对象类型编码
     */
    private final String bizType;

    /**
     * 业务主键标识
     */
    private final String bizId;

    /**
     * 字段层级路径
     */
    private final String fieldPath;

    /**
     * 字段属性短名或 Map 键名
     */
    private final String fieldName;

    /**
     * 字典类型编码
     */
    private final String dictType;

    /**
     * 当前宿主对象类型
     */
    private final Class<?> ownerClass;

    /**
     * 变更前宿主对象引用（供跨字段关联敏感键判断）
     */
    private final Object oldOwner;

    /**
     * 变更后宿主对象引用（供跨字段关联敏感键判断）
     */
    private final Object newOwner;

    /**
     * 当前字段变更前原始值引用（仅内存判定使用）
     */
    private final Object oldValue;

    /**
     * 当前字段变更后原始值引用（仅内存判定使用）
     */
    private final Object newValue;

    @Override
    public String toString() {
        return "DiffFieldContext{"
                + "bizType='" + bizType + '\''
                + ", bizId='" + bizId + '\''
                + ", fieldPath='" + fieldPath + '\''
                + ", fieldName='" + fieldName + '\''
                + ", dictType='" + dictType + '\''
                + ", ownerClass=" + (ownerClass != null ? ownerClass.getName() : null)
                + ", oldValue='***'"
                + ", newValue='***'"
                + '}';
    }
}
