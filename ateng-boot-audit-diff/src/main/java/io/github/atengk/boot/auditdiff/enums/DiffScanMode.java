package io.github.atengk.boot.auditdiff.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 业务对象字段扫描策略枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum DiffScanMode implements IBaseEnum<String> {

    /**
     * 跟随全局配置或上游选项（默认标记，仅用于类级注解缺省态）
     */
    DEFAULT("DEFAULT", "跟随全局默认"),

    /**
     * 扫描全部非静态非瞬态字段，并叠加默认噪音字段排除基线与 @DiffIgnore 过滤
     */
    ALL_FIELDS("ALL_FIELDS", "全字段扫描"),

    /**
     * 严格白名单模式，仅扫描显式标注 @DiffField 的字段
     */
    ANNOTATED_ONLY("ANNOTATED_ONLY", "仅标注字段");

    /**
     * 编码标识
     */
    private final String code;

    /**
     * 展示标签
     */
    private final String label;
}
