package io.github.atengk.boot.sample.i18n.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * 订单结算校验请求体（演示 Bean Validation 多语种占位符解析）
 *
 * @author Ateng
 * @since 2026-12-16
 */
@Data
public class OrderCheckoutRequest {

    /**
     * 客户名称（使用 {i18n:code:defaultMsg} 复合占位符）
     */
    @NotBlank(message = "{i18n:order.customer.required:客户名称不能为空}")
    private String customerName;

    /**
     * 商品 SKU 编码（使用 i18n: 前缀键）
     */
    @NotBlank(message = "i18n:order.sku.required")
    private String skuCode;
}
