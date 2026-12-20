package io.github.atengk.boot.sample.auditdiff.model;

import io.github.atengk.boot.auditdiff.annotation.DiffField;
import io.github.atengk.boot.auditdiff.annotation.DiffObject;
import io.github.atengk.boot.sample.auditdiff.enums.OrderStatusEnum;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;

/**
 * 销售订单聚合根领域模型（演示枚举状态译文、集合字典批量解析与复合集合 elementKey 对齐）
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@DiffObject(bizType = "SALES_ORDER", name = "销售订单")
public class OrderAggregate {

    /**
     * 订单号
     */
    @DiffField(label = "订单号", order = 1)
    private String orderNo;

    /**
     * 订单状态码（自动通过 OrderStatusEnum 翻译为中文状态名称）
     */
    @DiffField(label = "订单状态", enumClass = OrderStatusEnum.class, order = 2)
    private String statusCode;

    /**
     * 主责部门编码
     */
    @DiffField(label = "主责部门", dictType = "DEPT", order = 3)
    private String ownerDept;

    /**
     * 订单总金额
     */
    @DiffField(label = "订单总额", order = 4)
    private BigDecimal totalAmount;

    /**
     * 订单标签列表（无序集合差集拆条并批量翻译 ORDER_TAG 字典）
     */
    @DiffField(label = "订单标签", dictType = "ORDER_TAG", order = 5)
    private List<String> tags;

    /**
     * 订单商品明细集合（按 skuId 主键对齐并下钻变更字段）
     */
    @DiffField(label = "订单明细", elementKey = "skuId", order = 6)
    private List<OrderLineItem> items;

    /**
     * 审批流节点顺序（ordered = true 严格按索引位置对比）
     */
    @DiffField(label = "审批流节点", ordered = true, order = 7)
    private List<String> approvalSteps;
}
