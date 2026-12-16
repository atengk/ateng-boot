package io.github.atengk.boot.sample.i18n.vo;

import org.apache.fesod.sheet.annotation.ExcelProperty;

import java.math.BigDecimal;

/**
 * 订单导出国际化表头示例视图。
 *
 * @author Ateng
 * @since 2026-12-16
 */
public class OrderExportRowVO {

    @ExcelProperty("{i18n:excel.order.no:订单编号}")
    private String orderNo;

    @ExcelProperty("{i18n:excel.order.customer:客户姓名}")
    private String customerName;

    @ExcelProperty("{i18n:excel.order.amount:实付金额}")
    private BigDecimal amount;

    public OrderExportRowVO() {
    }

    public OrderExportRowVO(String orderNo, String customerName, BigDecimal amount) {
        this.orderNo = orderNo;
        this.customerName = customerName;
        this.amount = amount;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
    }

    public String getCustomerName() {
        return customerName;
    }

    public void setCustomerName(String customerName) {
        this.customerName = customerName;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }
}
