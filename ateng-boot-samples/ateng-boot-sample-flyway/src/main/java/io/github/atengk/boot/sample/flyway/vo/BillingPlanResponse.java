package io.github.atengk.boot.sample.flyway.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 计费套餐插件配置响应视图对象（Zero-Entity-Leakage）
 *
 * @author Ateng
 * @since 2026-12-02
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BillingPlanResponse {

    private Long id;
    private String planCode;
    private String planName;
    private String currency;
    private Integer monthlyPrice;
    private String moduleName;
    private String status;
}
