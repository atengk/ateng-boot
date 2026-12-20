package io.github.atengk.boot.sample.i18n.enums;

import io.github.atengk.boot.core.annotation.EnumAlias;
import io.github.atengk.boot.core.enums.IBaseEnum;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * 订单支付状态枚举（用于演示枚举字典与动态国际化联动热刷新）
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Getter
@AllArgsConstructor
@EnumAlias("orderPaymentStatus")
public enum OrderPaymentStatusEnum implements IBaseEnum<String> {

    PENDING("PENDING", "待支付"),
    PAID("PAID", "已支付"),
    REFUNDED("REFUNDED", "已退款");

    private final String code;
    private final String label;
}
