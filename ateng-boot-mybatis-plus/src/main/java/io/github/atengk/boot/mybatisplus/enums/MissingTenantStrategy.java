package io.github.atengk.boot.mybatisplus.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 行级多租户上下文缺失时的安全兜底策略枚举
 * 决定当 {@code tenant.enabled=true} 且当前线程未绑定有效租户（且未处于忽略租户态）时的处理方式。
 *
 * @author Ateng
 * @since 2026-12-25
 */
@Getter
@AllArgsConstructor
public enum MissingTenantStrategy implements IBaseEnum<String> {

    /**
     * 安全拒止（默认）：查询语句注入 {@code 1 = 0} 恒假条件返回空集；
     * 写操作（INSERT / UPDATE / DELETE）立即抛出受控 {@link io.github.atengk.boot.core.exception.BusinessException}，
     * 杜绝写入 {@code tenant_id = NULL} 孤儿数据或覆写合法租户归属
     */
    DENY_ALL("deny_all", "安全拒止：读返回空集、写快速失败阻断"),

    /**
     * 全面快速失败：无论读写操作，缺失有效租户上下文一律立即抛出受控 {@link io.github.atengk.boot.core.exception.BusinessException}
     */
    THROW("throw", "全面快速失败：读写一律抛异常阻断"),

    /**
     * 兼容回退 NULL：沿用历史回退 {@code NullValue} 行为（仅建议存量迁移过渡使用）
     */
    ALLOW_NULL("allow_null", "兼容模式：回退 NULL 表达式");

    /**
     * 策略编码
     */
    private final String code;

    /**
     * 策略说明
     */
    private final String label;
}
