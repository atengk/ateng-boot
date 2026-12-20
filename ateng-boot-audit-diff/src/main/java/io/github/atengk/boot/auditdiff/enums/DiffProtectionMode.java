package io.github.atengk.boot.auditdiff.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 字段差异安全保护级别枚举
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum DiffProtectionMode implements IBaseEnum<String> {

    /**
     * 无特殊敏感遮蔽，正常输出原值与译文
     */
    NONE("NONE", "无遮蔽"),

    /**
     * 触发防线 1（PII 脱敏对照）
     */
    MASKED("MASKED", "脱敏对照"),

    /**
     * 触发防线 2（加密字段及高敏属性默认熔断）
     */
    ENCRYPTED("ENCRYPTED", "加密与高敏熔断"),

    /**
     * 触发防线 3（动态条件遮蔽钩子或 Fail-Closed 兜底遮蔽）
     */
    REDACTED("REDACTED", "动态条件遮蔽");

    /**
     * 编码标识
     */
    private final String code;

    /**
     * 展示标签
     */
    private final String label;
}
