package io.github.atengk.boot.sample.webhook.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

/**
 * 本地事务提交后异步投递演练请求参数
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
public class AfterCommitDemoRequest {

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
     * 是否模拟本地事务回滚（true 表示回滚并验证零外呼；false 表示提交并触发异步回调）
     */
    private boolean simulateRollback = false;

    /**
     * 可选目标回调 URL
     */
    private String targetUrl;

    /**
     * 可选签名密钥
     */
    private String secret;
}
