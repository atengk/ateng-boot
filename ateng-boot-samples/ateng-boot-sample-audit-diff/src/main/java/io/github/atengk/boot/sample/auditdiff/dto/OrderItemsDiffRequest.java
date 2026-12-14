package io.github.atengk.boot.sample.auditdiff.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;

/**
 * 销售订单主键对齐集合与批量字典对比请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class OrderItemsDiffRequest {

    /**
     * 订单号
     */
    @NotBlank(message = "订单号不能为空")
    private String orderNo = "SO-20261214-001";

    /**
     * 变更后订单状态编码（PAID / SHIPPED / CANCELLED）
     */
    @NotBlank(message = "变更后订单状态不能为空")
    private String newStatusCode = "SHIPPED";

    /**
     * 变更后主责部门编码
     */
    @NotBlank(message = "主责部门编码不能为空")
    private String newOwnerDept = "D004";

    /**
     * 商品 SKU-A01 调整后的购买数量
     */
    @NotNull(message = "SKU-A01 数量不能为空")
    @Min(value = 1, message = "购买数量必须大于等于 1")
    private Integer item1NewQty = 5;

    /**
     * 商品 SKU-A01 调整后的单价
     */
    @NotNull(message = "SKU-A01 单价不能为空")
    @DecimalMin(value = "0.01", message = "单价必须大于 0")
    private BigDecimal item1NewPrice = new BigDecimal("299.00");

    /**
     * 是否新增 SKU-C03 明细元素
     */
    private boolean addItem3 = true;

    /**
     * 是否移除 SKU-B02 明细元素
     */
    private boolean removeItem2 = false;
}
