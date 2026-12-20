package io.github.atengk.boot.sample.webhook.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

/**
 * 电商订单支付成功 Webhook 投递请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class OrderPaidDeliveryRequest {

    /**
     * 业务订单号
     */
    @NotBlank(message = "orderNo 不能为空")
    private String orderNo;

    /**
     * 实付金额（分）
     */
    @NotNull(message = "amountFen 不能为空")
    @Positive(message = "amountFen 必须为正数")
    private Long amountFen;

    /**
     * 可选显式租户标识
     */
    private String tenantId;

    /**
     * 可选自定义目标端点 URL（为空时自动指向本地离线接收端）
     */
    private String targetUrl;

    /**
     * 可选签名主密钥（为空时采用样例演示密钥）
     */
    private String secret;

    /**
     * 可选端点业务标识
     */
    private String endpointId;

    /**
     * 可选合作方 Bearer 鉴权令牌（用于演示合规自定义 Authorization 头透传）
     */
    private String partnerAuthToken;
}
