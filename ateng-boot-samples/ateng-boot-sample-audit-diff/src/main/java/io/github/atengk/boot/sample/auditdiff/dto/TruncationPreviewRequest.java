package io.github.atengk.boot.sample.auditdiff.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Data;

/**
 * 大报文单值长度、明细条数与摘要长度防爆截断预览请求 DTO
 *
 * @author Ateng
 * @since 2026-12-14
 */
@Data
public class TruncationPreviewRequest {

    /**
     * 单字段值最大保留字符数
     */
    @Min(value = 10, message = "maxValueLength 不能小于 10")
    @Max(value = 500, message = "maxValueLength 不能大于 500")
    private int maxValueLength = 32;

    /**
     * 单次结果最多保留的变更明细条目数
     */
    @Min(value = 1, message = "maxDiffItems 不能小于 1")
    @Max(value = 50, message = "maxDiffItems 不能大于 50")
    private int maxDiffItems = 4;

    /**
     * 摘要最大字符数
     */
    @Min(value = 20, message = "maxSummaryLength 不能小于 20")
    @Max(value = 300, message = "maxSummaryLength 不能大于 300")
    private int maxSummaryLength = 80;

    /**
     * 构造的待比对大段文本字符长度
     */
    @Min(value = 10, message = "textLength 不能小于 10")
    @Max(value = 1000, message = "textLength 不能大于 1000")
    private int textLength = 120;

    /**
     * 构造的动态 Map 变更条目数
     */
    @Min(value = 1, message = "mapEntryCount 不能小于 1")
    @Max(value = 60, message = "mapEntryCount 不能大于 60")
    private int mapEntryCount = 8;
}
