package io.github.atengk.boot.sample.webhook.controller;

import io.github.atengk.boot.core.model.Result;
import io.github.atengk.boot.sample.webhook.dto.SsrfDrillRequest;
import io.github.atengk.boot.sample.webhook.dto.ValidateEndpointRequest;
import io.github.atengk.boot.sample.webhook.service.WebhookScenarioService;
import io.github.atengk.boot.sample.webhook.vo.EndpointValidationVO;
import io.github.atengk.boot.sample.webhook.vo.WebhookDeliveryVO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Webhook SSRF 纵深防线、端点预检、3xx 阻断与超大响应截断领域演示控制器
 *
 * @author Ateng
 * @since 2026-12-09
 */
@RestController
@RequestMapping("/sample/webhook/security")
@RequiredArgsConstructor
public class WebhookSecurityController {

    private final WebhookScenarioService scenarioService;

    /**
     * 订阅端点保存前实时合规与 SSRF/DNS 安全预检
     *
     * @param request 预检请求参数
     * @return 校验结果视图（拦截时抛出语义化 BusinessException）
     */
    @PostMapping("/validate-endpoint")
    public Result<EndpointValidationVO> validateEndpoint(@Valid @RequestBody ValidateEndpointRequest request) {
        return Result.success(scenarioService.validateEndpoint(request));
    }

    /**
     * 演练 302 跳转至云元数据地址被阻断且仅发 1 次物理请求
     *
     * @return {@code REDIRECT_BLOCKED} 投递回执视图
     */
    @PostMapping("/drill-redirect")
    public Result<WebhookDeliveryVO> drillRedirect() {
        return Result.success(scenarioService.drillRedirectBlocked());
    }

    /**
     * 演练元数据 IP、私网地址、明文 HTTP、DNS Rebinding 与内嵌凭据 URL 拦截
     *
     * @param request SSRF 演练场景参数
     * @return {@code SECURITY_BLOCKED} 投递回执视图
     */
    @PostMapping("/drill-ssrf")
    public Result<WebhookDeliveryVO> drillSsrf(@Valid @RequestBody SsrfDrillRequest request) {
        return Result.success(scenarioService.drillSsrf(request));
    }

    /**
     * 演练 64KB 恶意超大响应流按 {@code maxResponseBytes=16KB} 流式截断并 abort 底层连接
     *
     * @return 带截断标识的投递回执视图
     */
    @PostMapping("/drill-oversized")
    public Result<WebhookDeliveryVO> drillOversized() {
        return Result.success(scenarioService.drillOversizedResponse());
    }
}
