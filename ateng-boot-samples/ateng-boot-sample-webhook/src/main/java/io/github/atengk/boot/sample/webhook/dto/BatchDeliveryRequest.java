package io.github.atengk.boot.sample.webhook.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.List;

/**
 * 多合作方物流发货并发扇出投递请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class BatchDeliveryRequest {

    /**
     * 物流发货单号
     */
    @NotBlank(message = "shipmentNo 不能为空")
    private String shipmentNo;

    /**
     * 承运商编码（如 SF / JD / ZTO）
     */
    @NotBlank(message = "carrierCode 不能为空")
    private String carrierCode;

    /**
     * 可选显式租户标识
     */
    private String tenantId;

    /**
     * 可选自定义合作方端点 URL 列表（为空时自动组装混合健康/慢速/SSRF 隔离端点演练）
     */
    private List<String> targetUrls;
}
