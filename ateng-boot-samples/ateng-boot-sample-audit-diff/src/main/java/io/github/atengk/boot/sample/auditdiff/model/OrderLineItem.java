package io.github.atengk.boot.sample.auditdiff.model;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 销售订单商品明细元素模型（用于 elementKey = skuId 主键对齐下钻）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderLineItem {

    /**
     * SKU 主键编码
     */
    @DiffField(label = "SKU 编码", order = 1)
    private String skuId;

    /**
     * 商品名称
     */
    @DiffField(label = "商品名称", order = 2)
    private String skuName;

    /**
     * 购买数量
     */
    @DiffField(label = "数量", order = 3)
    private Integer quantity;

    /**
     * 商品单价
     */
    @DiffField(label = "单价", order = 4)
    private BigDecimal unitPrice;

    /**
     * 发货仓所属部门编码
     */
    @DiffField(label = "发货仓部门", dictType = "DEPT", order = 5)
    private String warehouseDept;
}
