package io.github.atengk.boot.sample.webhook.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.webhook.dto.AfterCommitDemoRequest;
import io.github.atengk.boot.sample.webhook.dto.BatchDeliveryRequest;
import io.github.atengk.boot.sample.webhook.dto.OrderPaidDeliveryRequest;
import io.github.atengk.boot.sample.webhook.service.WebhookScenarioService;
import io.github.atengk.boot.sample.webhook.vo.AfterCommitDemoVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookAuditTrailVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookDeliveryVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Webhook 投递与并发扇出领域演示控制器
 *
 * @author Ateng
 * @since 2026-12-09
 */
@RestController
@RequestMapping("/sample/webhook/delivery")
@RequiredArgsConstructor
public class WebhookDeliveryController {

    private final WebhookScenarioService scenarioService;

    /**
     * 同步投递订单支付事件（返回结构化回执）
     *
     * @param request 订单支付投递参数
     * @return 结构化投递回执视图
     */
    @PostMapping("/order-paid")
    public Result<WebhookDeliveryVO> deliverOrderPaid(@Valid @RequestBody OrderPaidDeliveryRequest request) {
        return Result.success(scenarioService.deliverOrderPaid(request, false));
    }

    /**
     * 严苛同步投递订单支付事件（失败时抛出保留原始 cause 的 BusinessException）
     *
     * @param request 订单支付投递参数
     * @return 成功投递回执视图
     */
    @PostMapping("/order-paid-strict")
    public Result<WebhookDeliveryVO> deliverOrderPaidStrict(@Valid @RequestBody OrderPaidDeliveryRequest request) {
        return Result.success(scenarioService.deliverOrderPaid(request, true));
    }

    /**
     * 在 Core 受管线程池中异步投递订单支付事件
     *
     * @param request 订单支付投递参数
     * @return 投递回执视图
     */
    @PostMapping("/async")
    public Result<WebhookDeliveryVO> deliverAsync(@Valid @RequestBody OrderPaidDeliveryRequest request) {
        return Result.success(scenarioService.deliverOrderPaidAsync(request));
    }

    /**
     * 演练本地事务提交后异步投递（支持模拟事务提交与回滚对比）
     *
     * @param request 事务后投递演练参数
     * @return 演练结果视图
     */
    @PostMapping("/after-commit")
    public Result<AfterCommitDemoVO> deliverAfterCommit(@Valid @RequestBody AfterCommitDemoRequest request) {
        return Result.success(scenarioService.demonstrateAfterCommit(request));
    }

    /**
     * 单次序列化物流发货事件后有界并发扇出至多个合作方端点
     *
     * @param request 批量扇出参数
     * @return 保序且单点故障隔离的投递回执视图列表
     */
    @PostMapping("/batch")
    public Result<List<WebhookDeliveryVO>> deliverBatch(@Valid @RequestBody BatchDeliveryRequest request) {
        return Result.success(scenarioService.deliverShipmentBatch(request));
    }

    /**
     * 查看监听器采集的本地审计流水与领域事件统计
     *
     * @return 审计流水总览
     */
    @GetMapping("/audit-trail")
    public Result<WebhookAuditTrailVO> auditTrail() {
        return Result.success(scenarioService.getAuditTrail());
    }
}
