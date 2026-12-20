package io.github.atengk.boot.auditdiff.spi;

import io.github.atengk.boot.auditdiff.model.AuditDiffResult;

/**
 * 人类可读变更摘要格式化扩展 SPI 契约
 * 默认提供 {@link DefaultDiffSummaryFormatter}，宿主可通过注册自定义 Bean 覆盖展示格式
 *
 * @author Ateng
 * @since 2026-12-14
 */
@FunctionalInterface
public interface DiffSummaryFormatter {

    /**
     * 将结构化变更结果格式化为受长度约束的可读摘要文本
     *
     * @param result           变更计算结果
     * @param maxSummaryLength 摘要最大字符数上限
     * @return 可读摘要文本；无有效变更时返回空字符串
     */
    String format(AuditDiffResult result, int maxSummaryLength);
}
