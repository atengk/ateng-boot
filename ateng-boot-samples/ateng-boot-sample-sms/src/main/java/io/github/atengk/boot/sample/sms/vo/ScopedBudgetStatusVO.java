package io.github.atengk.boot.sample.sms.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 分作用域单日短信预算熔断状态视图对象
 *
 * @author Ateng
 * @since 2026-12-09
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ScopedBudgetStatusVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 预算作用域标识（为空或 global 表示全局作用域）
     */
    private String scope;

    /**
     * 该作用域生效的日预算上限阈值（<= 0 表示不设硬上限）
     */
    private long dailyMaxQuota;

    /**
     * 今日累计已消耗计数
     */
    private long currentDailyCount;

    /**
     * 今日剩余可用额度（-1 表示不设硬上限）
     */
    private long remainingQuota;

    /**
     * 本次申请扣减是否放行（仅 tryAcquire 响应时非空）
     */
    private Boolean acquired;
}
