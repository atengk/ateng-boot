package io.github.atengk.boot.sample.webhook.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.webhook.dto.BackoffPlanRequest;
import io.github.atengk.boot.sample.webhook.dto.DeadLetterReplayRequest;
import io.github.atengk.boot.sample.webhook.dto.FailureSimulationRequest;
import io.github.atengk.boot.sample.webhook.service.WebhookScenarioService;
import io.github.atengk.boot.sample.webhook.vo.BackoffPlanVO;
import io.github.atengk.boot.sample.webhook.vo.DeadLetterSummaryVO;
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
 * Webhook 退避延迟演算、失败模拟与死信原文重放领域演示控制器
 *
 * @author Ateng
 * @since 2026-12-09
 */
@RestController
@RequestMapping("/sample/webhook/retry")
@RequiredArgsConstructor
public class WebhookRetryController {

    private final WebhookScenarioService scenarioService;

    /**
     * 演算抖动指数退避阶梯计划与有界 {@code Retry-After} 解析
     *
     * @param request 退避计算请求参数
     * @return 全阶梯退避计划视图
     */
    @PostMapping("/backoff-plan")
    public Result<BackoffPlanVO> backoffPlan(@Valid @RequestBody BackoffPlanRequest request) {
        return Result.success(scenarioService.calculateBackoffPlan(request));
    }

    /**
     * 模拟 429 限流、503 维护、400 直入死信及耗尽尝试上限落死信场景
     *
     * @param request 失败模拟请求参数
     * @return 结构化失败回执视图
     */
    @PostMapping("/simulate-failure")
    public Result<WebhookDeliveryVO> simulateFailure(@Valid @RequestBody FailureSimulationRequest request) {
        return Result.success(scenarioService.simulateFailure(request));
    }

    /**
     * 查询近期死信池脱敏快照列表（含精确 {@code payloadJson}）
     *
     * @return 死信快照摘要列表
     */
    @GetMapping("/dead-letters")
    public Result<List<DeadLetterSummaryVO>> deadLetters() {
        return Result.success(scenarioService.listDeadLetters());
    }

    /**
     * 提取死信 {@code payloadJson} 通过 {@code WebhookDeliveryRequest.ofRaw} 执行无损重放
     *
     * @param request 重放请求参数
     * @return 重放投递回执视图
     */
    @PostMapping("/replay")
    public Result<WebhookDeliveryVO> replay(@Valid @RequestBody DeadLetterReplayRequest request) {
        return Result.success(scenarioService.replayDeadLetter(request));
    }
}
