package io.github.atengk.boot.sample.webhook.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.webhook.dto.DualKeySignRequest;
import io.github.atengk.boot.sample.webhook.dto.SignatureVerifyRequest;
import io.github.atengk.boot.sample.webhook.service.WebhookScenarioService;
import io.github.atengk.boot.sample.webhook.vo.WebhookSecretVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookSignedPayloadVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookVerifyVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Webhook 双密钥轮换加签与对称无状态验签领域演示控制器
 *
 * @author Ateng
 * @since 2026-12-09
 */
@RestController
@RequestMapping("/sample/webhook/verify")
@RequiredArgsConstructor
public class WebhookVerifyController {

    private final WebhookScenarioService scenarioService;

    /**
     * 生成 256-bit {@code whsec_} 前缀高熵签名密钥
     *
     * @return 生成的密钥视图
     */
    @PostMapping("/generate-secret")
    public Result<WebhookSecretVO> generateSecret() {
        return Result.success(scenarioService.generateSecret());
    }

    /**
     * 对原始 JSON 载荷执行双密钥（v1/v0）线缆签名
     *
     * @param request 加签参数
     * @return 标准签名头集合与原文视图
     */
    @PostMapping("/sign-dual")
    public Result<WebhookSignedPayloadVO> signDual(@Valid @RequestBody DualKeySignRequest request) {
        return Result.success(scenarioService.signDualKey(request));
    }

    /**
     * 无状态探测对称验签（失败返回结构化 {@code WebhookVerifyFailureReason}）
     *
     * @param request 验签参数
     * @return 结构化验签结果视图
     */
    @PostMapping("/check")
    public Result<WebhookVerifyVO> verify(@Valid @RequestBody SignatureVerifyRequest request) {
        return Result.success(scenarioService.verifySignature(request, false));
    }

    /**
     * 快速失败严苛对称验签（校验未通过时抛出 {@code 64009~64012} 业务异常）
     *
     * @param request 验签参数
     * @return 校验通过结果视图
     */
    @PostMapping("/check-strict")
    public Result<WebhookVerifyVO> verifyStrict(@Valid @RequestBody SignatureVerifyRequest request) {
        return Result.success(scenarioService.verifySignature(request, true));
    }
}
