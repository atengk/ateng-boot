package io.github.atengk.boot.storage.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.Collections;
import java.util.List;

/**
 * 存储生命周期清理调度单轮汇总结果模型
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StorageLifecycleCleanupSummary implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 本轮调度是否因并发重入或未抢到分布式锁而跳过
     */
    private boolean skipped;

    /**
     * 本轮所有规则累计扫描的对象总数
     */
    private long totalScanned;

    /**
     * 本轮所有规则累计匹配的超期对象总数
     */
    private long totalExpired;

    /**
     * 本轮所有规则累计成功删除的对象总数
     */
    private long totalDeleted;

    /**
     * 本轮所有规则累计删除失败的对象总数
     */
    private long totalFailed;

    /**
     * 本轮所有规则累计安全回收的空子目录总数
     */
    private long totalPrunedDirectories;

    /**
     * 各存储源与前缀规则的明细清理结果列表
     */
    @Builder.Default
    private List<PrefixCleanupResult> results = Collections.emptyList();

    /**
     * 构造因并发防重入或未获锁而跳过的汇总结果
     *
     * @return 跳过状态的汇总结果
     */
    public static StorageLifecycleCleanupSummary skipped() {
        return StorageLifecycleCleanupSummary.builder()
                .skipped(true)
                .results(Collections.emptyList())
                .build();
    }

    /**
     * 构造空执行（无可用规则或无可用驱动）汇总结果
     *
     * @return 空汇总结果
     */
    public static StorageLifecycleCleanupSummary empty() {
        return StorageLifecycleCleanupSummary.builder()
                .skipped(false)
                .results(Collections.emptyList())
                .build();
    }
}
