package io.github.atengk.boot.auditdiff.model;

import io.github.atengk.boot.auditdiff.enums.DiffChangeType;
import io.github.atengk.boot.auditdiff.enums.DiffProtectionMode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.io.Serializable;

/**
 * 单字段或单集合元素变更明细不可变值对象
 * 前后原始值与展示值统一收敛为受安全防线与长度护栏约束的字符串
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@Builder(toBuilder = true)
@NoArgsConstructor(force = true)
@AllArgsConstructor
@EqualsAndHashCode
@ToString
public class AuditDiffItem implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 字段层级路径（如 name、profile.city、items[skuId=A1].quantity）
     */
    private final String fieldPath;

    /**
     * 字段属性短名
     */
    private final String fieldName;

    /**
     * 字段可读展示标签
     */
    private final String fieldLabel;

    /**
     * 字段或元素级变更类型（ADDED / MODIFIED / REMOVED）
     */
    private final DiffChangeType changeType;

    /**
     * 变更前规范原始值（受安全防线与截断护栏约束）
     */
    private final String oldRawValue;

    /**
     * 变更后规范原始值（受安全防线与截断护栏约束）
     */
    private final String newRawValue;

    /**
     * 变更前人类可读展示译文（受安全防线与截断护栏约束）
     */
    private final String oldDisplayValue;

    /**
     * 变更后人类可读展示译文（受安全防线与截断护栏约束）
     */
    private final String newDisplayValue;

    /**
     * 当前字段命中的安全保护级别
     */
    private final DiffProtectionMode protectionMode;

    /**
     * 当前字段值是否触发单值长度截断
     */
    private final boolean truncated;

    /**
     * 排序权重
     */
    private final int order;
}
