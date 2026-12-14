package io.github.atengk.boot.sample.auditdiff.enums;

import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 订单状态强类型业务枚举（演示 {@code @DiffField(enumClass = ...)} 自动译文能力）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Getter
@AllArgsConstructor
public enum OrderStatusEnum implements IBaseEnum<String> {

    /**
     * 待支付
     */
    CREATED("CREATED", "待支付"),

    /**
     * 已支付
     */
    PAID("PAID", "已支付"),

    /**
     * 已发货
     */
    SHIPPED("SHIPPED", "已发货"),

    /**
     * 已取消
     */
    CANCELLED("CANCELLED", "已取消");

    /**
     * 状态编码
     */
    private final String code;

    /**
     * 状态可读说明
     */
    private final String description;

    @Override
    public String getLabel() {
        return description;
    }
}
