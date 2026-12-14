package io.github.atengk.boot.sample.auditdiff.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 订单先预览再显式投递留痕（含 compareField / compareKeyedCollection / addItem / record）请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class OrderPreviewRecordRequest {

    /**
     * 订单号
     */
    @NotBlank(message = "订单号不能为空")
    private String orderNo = "SO-20261214-009";

    /**
     * 原审批备注
     */
    private String oldRemark = "常规发货";

    /**
     * 新审批备注
     */
    @NotBlank(message = "新审批备注不能为空")
    private String newRemark = "加急冷链直发";

    /**
     * 明细 SKU-A01 调整后的购买数量
     */
    @NotNull(message = "购买数量不能为空")
    @Min(value = 1, message = "购买数量必须大于等于 1")
    private Integer item1NewQty = 3;

    /**
     * 人工复核附加说明（通过 addItem 显式追加）
     */
    @NotBlank(message = "人工复核说明不能为空")
    private String manualConfirmItemLabel = "客户加急确认";
}
