package io.github.atengk.boot.sample.auditdiff.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 订单复合集合比对与批量字典防 N+1 统计视图对象
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DictBatchStatsVO {

    /**
     * 对象变更计算结果明细
     */
    private AuditDiffResultVO diffResult;

    /**
     * 本次计算触发 {@code DiffDictResolver.resolveBatch} 的实际次数（按 dictType 聚合，防 N+1）
     */
    private int resolveBatchCalls;
}
