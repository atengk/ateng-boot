package io.github.atengk.boot.sample.auditdiff.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.auditdiff.dto.OrderItemsDiffRequest;
import io.github.atengk.boot.sample.auditdiff.dto.TruncationPreviewRequest;
import io.github.atengk.boot.sample.auditdiff.service.SampleAuditScenarioService;
import io.github.atengk.boot.sample.auditdiff.vo.AuditDiffResultVO;
import io.github.atengk.boot.sample.auditdiff.vo.DictBatchStatsVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 复合集合主键对齐、批量字典防 N+1 与防爆截断护栏控制器
 *
 * @author Ateng
 * @since 2026-12-14
 */
@RestController
@RequestMapping("/sample/audit-diff/complex")
@RequiredArgsConstructor
public class AuditDiffComplexController {

    private final SampleAuditScenarioService scenarioService;

    /**
     * 演示复合集合按 elementKey=skuId 主键对齐下钻及批量字典防 N+1 译文双存
     *
     * @param request 订单明细变更请求
     * @return 订单差异结果及批量字典触发次数统计
     */
    @PostMapping("/order-items")
    public Result<DictBatchStatsVO> orderItems(@Valid @RequestBody OrderItemsDiffRequest request) {
        return Result.success(scenarioService.diffOrderItemsWithBatchDict(request));
    }

    /**
     * 演示单值长度、明细条数与摘要长度三重截断防爆护栏
     *
     * @param request 截断阈值预览请求
     * @return 截断保护后的差异计算结果视图
     */
    @PostMapping("/truncation-preview")
    public Result<AuditDiffResultVO> truncationPreview(@Valid @RequestBody TruncationPreviewRequest request) {
        return Result.success(scenarioService.previewTruncationGuard(request));
    }
}
